package com.payshield;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class TransactionControllerTest {
    private AccountRepository accounts;
    private TransactionRepository transactions;
    private RefundRepository refunds;
    private LedgerService ledger;
    private RiskEvaluationService risk;
    private PaymentProcessor processor;
    private AuditRepository audits;
    private TransactionController controller;
    private UUID customerId;
    private Account account;
    private Authentication authentication;

    @BeforeEach
    void setUp() {
        accounts = mock(AccountRepository.class);
        transactions = mock(TransactionRepository.class);
        refunds = mock(RefundRepository.class);
        ledger = mock(LedgerService.class);
        risk = mock(RiskEvaluationService.class);
        processor = mock(PaymentProcessor.class);
        audits = mock(AuditRepository.class);
        controller = new TransactionController(
                accounts,
                transactions,
                refunds,
                ledger,
                risk,
                processor,
                audits,
                new ObjectMapper().findAndRegisterModules());
        customerId = UUID.randomUUID();
        account = new Account(customerId, "USD");
        authentication = new UsernamePasswordAuthenticationToken(
                customerId.toString(), null, List.of(new SimpleGrantedAuthority("ROLE_CUSTOMER")));
        when(transactions.save(any(PaymentTransaction.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
    }

    @Test
    void paymentIsPendingUntilCaptureAndUsesLockedAccount() {
        when(accounts.findByCustomerIdForUpdate(customerId)).thenReturn(Optional.of(account));
        when(transactions.findByCustomerIdAndIdempotencyKey(customerId, "request-1")).thenReturn(Optional.empty());
        when(ledger.availableBalance(account.id)).thenReturn(new BigDecimal("100.00"));
        when(risk.evaluate(customerId, new BigDecimal("12.50"), "RETAIL"))
                .thenReturn(new RiskAssessment(0, List.of()));
        when(processor.authorize("tok_test_approved"))
                .thenReturn(new ProcessorDecision(true, false, "APPROVED"));

        TxResponse response = controller.pay(authentication, "request-1", request("12.50"));

        assertEquals("PENDING", response.status());
        assertNotNull(response.id());
        verify(accounts).findByCustomerIdForUpdate(customerId);
        verify(processor).authorize("tok_test_approved");
    }

    @Test
    void insufficientBalanceIsPersistedAsFailedWithoutAuthorization() {
        when(accounts.findByCustomerIdForUpdate(customerId)).thenReturn(Optional.of(account));
        when(transactions.findByCustomerIdAndIdempotencyKey(customerId, "request-2")).thenReturn(Optional.empty());
        when(ledger.availableBalance(account.id)).thenReturn(new BigDecimal("1.00"));
        when(risk.evaluate(customerId, new BigDecimal("12.50"), "RETAIL"))
                .thenReturn(new RiskAssessment(0, List.of()));

        TxResponse response = controller.pay(authentication, "request-2", request("12.50"));

        assertEquals("FAILED", response.status());
        assertEquals("INSUFFICIENT_FUNDS", response.processorCode());
        verify(processor, never()).authorize(any());
        verify(transactions).save(argThat(tx -> tx.status == TxStatus.FAILED));
    }

    @Test
    void captureUpdatesStatusAndLedgerTogetherWhenFundsRemainAvailable() {
        PaymentTransaction tx = transaction();
        when(transactions.findByIdForUpdate(tx.id)).thenReturn(Optional.of(tx));
        when(accounts.findByCustomerIdForUpdate(customerId)).thenReturn(Optional.of(account));
        when(ledger.availableBalance(account.id)).thenReturn(new BigDecimal("100.00"));

        TxResponse response = controller.capture(authentication, tx.id);

        assertEquals("SUCCESS", response.status());
        verify(ledger).capture(account.id, tx.id, tx.amount);
        verify(transactions).save(argThat(saved -> saved.status == TxStatus.SUCCESS));
    }

    @Test
    void capturePersistsFailureWithoutLedgerEntriesIfConcurrentSpendingUsedFunds() {
        PaymentTransaction tx = transaction();
        when(transactions.findByIdForUpdate(tx.id)).thenReturn(Optional.of(tx));
        when(accounts.findByCustomerIdForUpdate(customerId)).thenReturn(Optional.of(account));
        when(ledger.availableBalance(account.id)).thenReturn(new BigDecimal("5.00"));

        TxResponse response = controller.capture(authentication, tx.id);

        assertEquals("FAILED", response.status());
        assertEquals("INSUFFICIENT_FUNDS", response.processorCode());
        verify(ledger, never()).capture(any(), any(), any());
        verify(transactions).save(argThat(saved -> saved.status == TxStatus.FAILED));
    }

    @Test
    void transactionDetailsAreRestrictedToTheAuthenticatedCustomer() {
        PaymentTransaction tx = transaction();
        when(transactions.findById(tx.id)).thenReturn(Optional.of(tx));

        assertEquals(tx.id, controller.details(authentication, tx.id).id());

        Authentication otherCustomer = new UsernamePasswordAuthenticationToken(
                UUID.randomUUID().toString(), null, List.of(new SimpleGrantedAuthority("ROLE_CUSTOMER")));
        ResponseStatusException error = assertThrows(
                ResponseStatusException.class, () -> controller.details(otherCustomer, tx.id));
        assertEquals(404, error.getStatusCode().value());
    }

    @Test
    void sameKeyAndPayloadReturnTheOriginalResponse() {
        AtomicReference<PaymentTransaction> stored = new AtomicReference<>();
        prepareApprovedPayment("request-3", "12.50", stored);

        TxResponse original = controller.pay(authentication, "request-3", request("12.50"));
        stored.get().status = TxStatus.SUCCESS;
        stored.get().processorCode = "CAPTURED";

        TxResponse retry = controller.pay(authentication, "request-3", request("12.50"));

        assertEquals(original, retry);
        assertEquals("PENDING", retry.status());
        verify(processor, times(1)).authorize("tok_test_approved");
        verify(transactions, times(1)).save(any(PaymentTransaction.class));
    }

    @Test
    void reusingKeyWithDifferentPayloadReturnsConflict() {
        AtomicReference<PaymentTransaction> stored = new AtomicReference<>();
        prepareApprovedPayment("request-4", "12.50", stored);
        controller.pay(authentication, "request-4", request("12.50"));

        ResponseStatusException error = assertThrows(
                ResponseStatusException.class,
                () -> controller.pay(authentication, "request-4", request("13.00")));

        assertEquals(409, error.getStatusCode().value());
        verify(processor, times(1)).authorize("tok_test_approved");
        verify(transactions, times(1)).save(any(PaymentTransaction.class));
    }

    @Test
    void concurrentDuplicateRequestsCreateOnePaymentAndReturnOneOriginalResponse() throws Exception {
        ReentrantLock accountLock = new ReentrantLock();
        AtomicReference<PaymentTransaction> stored = new AtomicReference<>();
        when(accounts.findByCustomerIdForUpdate(customerId)).thenAnswer(invocation -> {
            accountLock.lock();
            return Optional.of(account);
        });
        when(transactions.findByCustomerIdAndIdempotencyKey(customerId, "race-key"))
                .thenAnswer(invocation -> Optional.ofNullable(stored.get()));
        when(ledger.availableBalance(account.id)).thenReturn(new BigDecimal("100.00"));
        when(risk.evaluate(customerId, new BigDecimal("12.50"), "RETAIL"))
                .thenReturn(new RiskAssessment(0, List.of()));
        when(processor.authorize("tok_test_approved"))
                .thenReturn(new ProcessorDecision(true, false, "APPROVED"));
        when(transactions.save(any(PaymentTransaction.class))).thenAnswer(invocation -> {
            PaymentTransaction transaction = invocation.getArgument(0);
            if (!stored.compareAndSet(null, transaction)) {
                throw new IllegalStateException("Duplicate transaction was created");
            }
            return transaction;
        });

        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            var first = executor.submit(() -> payAfterStart(ready, start, accountLock));
            var second = executor.submit(() -> payAfterStart(ready, start, accountLock));
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();

            TxResponse firstResponse = first.get(5, TimeUnit.SECONDS);
            TxResponse secondResponse = second.get(5, TimeUnit.SECONDS);

            assertEquals(firstResponse, secondResponse);
            verify(processor, times(1)).authorize("tok_test_approved");
            verify(transactions, times(1)).save(any(PaymentTransaction.class));
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void refundIsRecordedOnceAndAnIdenticalRetryReturnsTheOriginalResult() {
        PaymentTransaction tx = transaction();
        tx.status = TxStatus.SUCCESS;
        AtomicReference<Refund> storedRefund = new AtomicReference<>();
        when(transactions.findByIdForUpdate(tx.id)).thenReturn(Optional.of(tx));
        when(refunds.findByCustomerIdAndIdempotencyKey(customerId, "refund-key"))
                .thenAnswer(invocation -> Optional.ofNullable(storedRefund.get()));
        when(refunds.sumByPaymentIdAndStatus(tx.id, RefundStatus.SUCCESS))
                .thenAnswer(invocation -> storedRefund.get() == null
                        ? BigDecimal.ZERO
                        : storedRefund.get().amount);
        when(refunds.save(any(Refund.class))).thenAnswer(invocation -> {
            Refund refund = invocation.getArgument(0);
            storedRefund.set(refund);
            return refund;
        });
        when(accounts.findByCustomerIdForUpdate(customerId)).thenReturn(Optional.of(account));

        RefundResponse first = controller.refund(
                authentication, tx.id, "refund-key", new RefundRequest(new BigDecimal("20.00")));
        RefundResponse retry = controller.refund(
                authentication, tx.id, "refund-key", new RefundRequest(new BigDecimal("20.00")));

        assertEquals(first, retry);
        assertEquals("SUCCESS", first.status());
        assertEquals(TxStatus.REFUNDED, tx.status);
        verify(refunds, times(1)).save(any(Refund.class));
        verify(ledger, times(1)).reverse(account.id, tx.id, new BigDecimal("20.00"));
    }

    @Test
    void refundCannotExceedTheRemainingPaymentAmount() {
        PaymentTransaction tx = transaction();
        tx.status = TxStatus.SUCCESS;
        when(transactions.findByIdForUpdate(tx.id)).thenReturn(Optional.of(tx));
        when(refunds.findByCustomerIdAndIdempotencyKey(customerId, "too-large"))
                .thenReturn(Optional.empty());
        when(refunds.sumByPaymentIdAndStatus(tx.id, RefundStatus.SUCCESS))
                .thenReturn(new BigDecimal("5.00"));
        when(accounts.findByCustomerIdForUpdate(customerId)).thenReturn(Optional.of(account));

        ResponseStatusException error = assertThrows(
                ResponseStatusException.class,
                () -> controller.refund(
                        authentication, tx.id, "too-large", new RefundRequest(new BigDecimal("15.01"))));

        assertEquals(409, error.getStatusCode().value());
        verify(refunds, never()).save(any(Refund.class));
        verify(ledger, never()).reverse(any(), any(), any());
    }

    private TxResponse payAfterStart(
            CountDownLatch ready, CountDownLatch start, ReentrantLock accountLock) throws Exception {
        ready.countDown();
        assertTrue(start.await(5, TimeUnit.SECONDS));
        try {
            return controller.pay(authentication, "race-key", request("12.50"));
        } finally {
            if (accountLock.isHeldByCurrentThread()) {
                accountLock.unlock();
            }
        }
    }

    private void prepareApprovedPayment(
            String key, String amount, AtomicReference<PaymentTransaction> stored) {
        when(accounts.findByCustomerIdForUpdate(customerId)).thenReturn(Optional.of(account));
        when(transactions.findByCustomerIdAndIdempotencyKey(customerId, key))
                .thenAnswer(invocation -> Optional.ofNullable(stored.get()));
        when(ledger.availableBalance(account.id)).thenReturn(new BigDecimal("100.00"));
        when(risk.evaluate(customerId, new BigDecimal(amount), "RETAIL"))
                .thenReturn(new RiskAssessment(0, List.of()));
        when(processor.authorize("tok_test_approved"))
                .thenReturn(new ProcessorDecision(true, false, "APPROVED"));
        when(transactions.save(any(PaymentTransaction.class))).thenAnswer(invocation -> {
            PaymentTransaction transaction = invocation.getArgument(0);
            stored.set(transaction);
            return transaction;
        });
    }

    private PaymentRequest request(String amount) {
        return new PaymentRequest("Test merchant", new BigDecimal(amount), "USD", "RETAIL", "tok_test_approved");
    }

    private PaymentTransaction transaction() {
        return new PaymentTransaction(customerId, account.id, "Test merchant",
                new BigDecimal("20.00"), "USD", "RETAIL", UUID.randomUUID().toString());
    }
}
