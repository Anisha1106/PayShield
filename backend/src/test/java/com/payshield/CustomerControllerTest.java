package com.payshield;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;

class CustomerControllerTest {
    private final CustomerRepository customers = mock(CustomerRepository.class);
    private final AccountRepository accounts = mock(AccountRepository.class);
    private final LedgerService ledger = mock(LedgerService.class);
    private final TransactionRepository transactions = mock(TransactionRepository.class);
    private final RefundRepository refunds = mock(RefundRepository.class);
    private final CustomerController controller =
            new CustomerController(customers, accounts, ledger, transactions, refunds);

    private UUID customerId;
    private Account account;
    private Customer customer;
    private Authentication authentication;

    @BeforeEach
    void setUp() {
        customerId = UUID.randomUUID();
        customer = new Customer("person@example.com", "password-hash", "Pay Shield User", Role.CUSTOMER);
        customer.id = customerId;
        account = new Account(customerId, "USD");
        authentication = new UsernamePasswordAuthenticationToken(customerId.toString(), null, List.of());

        when(customers.findById(customerId)).thenReturn(Optional.of(customer));
        when(accounts.findByCustomerId(customerId)).thenReturn(Optional.of(account));
        when(customers.save(customer)).thenReturn(customer);
        when(ledger.availableBalance(account.id)).thenReturn(new BigDecimal("125.00"));
    }

    @Test
    void profileAndAccountAreLoadedUsingAuthenticatedCustomerIdentity() {
        ProfileResponse profile = controller.profile(authentication);
        AccountResponse accountDetails = controller.account(authentication);

        assertEquals(customerId, profile.id());
        assertEquals("person@example.com", profile.email());
        assertEquals(new BigDecimal("125.00"), profile.availableBalance());
        assertEquals(account.id, accountDetails.id());
        assertEquals("USD", accountDetails.currency());
        assertEquals("ACTIVE", accountDetails.status());
        assertEquals(new BigDecimal("125.00"), accountDetails.availableBalance());
        verify(customers).findById(customerId);
        verify(accounts, org.mockito.Mockito.times(2)).findByCustomerId(customerId);
    }

    @Test
    void profileUpdateChangesOnlyAuthenticatedCustomersPermittedField() {
        ProfileResponse response = controller.update(authentication, new ProfileUpdateRequest("  New Name  "));

        assertEquals("New Name", customer.fullName);
        assertEquals("New Name", response.fullName());
        verify(customers, org.mockito.Mockito.times(2)).findById(customerId);
        verify(customers).save(customer);
    }

    @Test
    void transactionHistoryIsScopedToAuthenticatedCustomer() {
        when(transactions.findByCustomerId(
                        org.mockito.ArgumentMatchers.eq(customerId),
                        org.mockito.ArgumentMatchers.any(org.springframework.data.domain.Pageable.class)))
                .thenReturn(org.springframework.data.domain.Page.empty());

        assertEquals(
                List.of(),
                controller.history(authentication, 0, 20, "createdAt", "DESC").content());

        verify(transactions).findByCustomerId(
                org.mockito.ArgumentMatchers.eq(customerId),
                org.mockito.ArgumentMatchers.any(org.springframework.data.domain.Pageable.class));
    }
}
