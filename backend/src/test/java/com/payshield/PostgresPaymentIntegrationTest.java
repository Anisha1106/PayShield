package com.payshield;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@EnabledIfSystemProperty(named = "payshield.integration", matches = "true")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class PostgresPaymentIntegrationTest {
    @LocalServerPort
    private int port;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private CustomerRepository customers;

    @Autowired
    private AccountRepository accounts;

    @Autowired
    private TransactionRepository transactions;

    @Autowired
    private LedgerRepository ledgerEntries;

    @Autowired
    private LedgerService ledger;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private PasswordEncoder passwordEncoder;

    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    @Test
    void concurrentPaymentRetriesCreateOnePaymentAndCaptureBalancedEntries() throws Exception {
        AuthResponse registration = registerCustomer();
        UUID customerId = UUID.fromString(
                io.jsonwebtoken.Jwts.parser()
                        .verifyWith(io.jsonwebtoken.security.Keys.hmacShaKeyFor(
                                System.getenv("JWT_SECRET").getBytes(java.nio.charset.StandardCharsets.UTF_8)))
                        .build()
                        .parseSignedClaims(registration.token())
                        .getPayload()
                        .getSubject());
        String key = UUID.randomUUID().toString();
        Map<String, Object> paymentBody = paymentBody("12.50");
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);

        try (var executor = Executors.newFixedThreadPool(2)) {
            Future<HttpResponse<String>> first = executor.submit(() -> payWhenReady(
                    registration.token(), key, paymentBody, ready, start));
            Future<HttpResponse<String>> second = executor.submit(() -> payWhenReady(
                    registration.token(), key, paymentBody, ready, start));
            assertTrue(ready.await(5, java.util.concurrent.TimeUnit.SECONDS));
            start.countDown();

            HttpResponse<String> firstResponse = first.get();
            HttpResponse<String> secondResponse = second.get();
            assertEquals(201, firstResponse.statusCode());
            assertEquals(201, secondResponse.statusCode());
            TxResponse firstPayment = objectMapper.readValue(firstResponse.body(), TxResponse.class);
            TxResponse secondPayment = objectMapper.readValue(secondResponse.body(), TxResponse.class);
            assertEquals(firstPayment.id(), secondPayment.id());
            assertEquals(
                    firstPayment.id(),
                    transactions.findByCustomerIdAndIdempotencyKey(customerId, key).orElseThrow().id);

            HttpResponse<String> conflict = post(
                    "/api/payments", registration.token(), key, paymentBody("13.50"));
            assertEquals(409, conflict.statusCode());

            HttpResponse<String> captured = post(
                    "/api/payments/" + firstPayment.id() + "/capture",
                    registration.token(),
                    null,
                    null);
            assertEquals(200, captured.statusCode());
            assertEquals(
                    "SUCCESS",
                    objectMapper.readValue(captured.body(), TxResponse.class).status());

            String refundPath = "/api/payments/" + firstPayment.id() + "/refund";
            HttpResponse<String> partialRefund = post(
                    refundPath,
                    registration.token(),
                    "refund-" + key,
                    Map.of("amount", "5.00"));
            assertEquals(201, partialRefund.statusCode());
            RefundResponse originalRefund = objectMapper.readValue(partialRefund.body(), RefundResponse.class);

            HttpResponse<String> refundRetry = post(
                    refundPath,
                    registration.token(),
                    "refund-" + key,
                    Map.of("amount", "5.00"));
            assertEquals(originalRefund.id(), objectMapper.readValue(refundRetry.body(), RefundResponse.class).id());

            HttpResponse<String> excessiveRefund = post(
                    refundPath,
                    registration.token(),
                    "refund-too-large-" + key,
                    Map.of("amount", "8.00"));
            assertEquals(409, excessiveRefund.statusCode());

            HttpResponse<String> remainingRefund = post(
                    refundPath,
                    registration.token(),
                    "refund-remaining-" + key,
                    Map.of("amount", "7.50"));
            assertEquals(201, remainingRefund.statusCode());
            assertEquals(
                    TxStatus.REFUNDED,
                    transactions.findById(firstPayment.id()).orElseThrow().status);

            AccountResponse account = objectMapper.readValue(
                    get("/api/account", registration.token()).body(),
                    AccountResponse.class);
            assertEquals(new BigDecimal("5000.00"), account.availableBalance());
            HttpResponse<String> refundHistory = get("/api/refunds?page=0&size=10", registration.token());
            assertEquals(2, objectMapper.readTree(refundHistory.body()).get("content").size());

            Map<String, Object> totals = jdbc.queryForMap(
                    """
                    SELECT
                      SUM(CASE WHEN entry_type = 'DEBIT' THEN amount ELSE 0 END) AS debits,
                      SUM(CASE WHEN entry_type = 'CREDIT' THEN amount ELSE 0 END) AS credits,
                      COUNT(*) AS entry_count
                    FROM ledger_entries
                    WHERE transaction_id = ?
                    """,
                    firstPayment.id());
            assertEquals(new BigDecimal("25.00"), totals.get("debits"));
            assertEquals(new BigDecimal("25.00"), totals.get("credits"));
            assertEquals(6L, ((Number) totals.get("entry_count")).longValue());
        }
    }

    @Test
    void authorizationErrorsAreConsistentAndCustomerCannotUseAdminRoutes() throws Exception {
        AuthResponse registration = registerCustomer();

        HttpResponse<String> anonymous = get("/api/admin/dashboard", null);
        HttpResponse<String> customer = get("/api/admin/dashboard", registration.token());
        HttpResponse<String> swagger = get("/v3/api-docs", null);
        String adminEmail = "integration-admin-" + UUID.randomUUID() + "@example.test";
        String adminPassword = "integration-admin-password";
        customers.saveAndFlush(new Customer(
                adminEmail, passwordEncoder.encode(adminPassword), "Integration Admin", Role.ADMIN));
        HttpResponse<String> adminLogin = post(
                "/api/auth/login",
                null,
                null,
                Map.of("email", adminEmail, "password", adminPassword));
        AuthResponse admin = objectMapper.readValue(adminLogin.body(), AuthResponse.class);
        HttpResponse<String> adminDashboard = get("/api/admin/dashboard", admin.token());

        assertEquals(401, anonymous.statusCode());
        assertTrue(anonymous.body().contains("\"timestamp\""));
        assertTrue(anonymous.body().contains("\"message\""));
        assertEquals(403, customer.statusCode());
        assertEquals(200, swagger.statusCode());
        assertEquals(200, adminLogin.statusCode());
        assertEquals(200, adminDashboard.statusCode());
    }

    @Test
    void paymentValidationAndCustomerOwnershipAreEnforcedOverHttp() throws Exception {
        AuthResponse owner = registerCustomer();
        AuthResponse otherCustomer = registerCustomer();

        HttpResponse<String> invalidAmount = post(
                "/api/payments",
                owner.token(),
                UUID.randomUUID().toString(),
                paymentBody("0.00"));
        assertEquals(400, invalidAmount.statusCode());

        HttpResponse<String> created = post(
                "/api/payments",
                owner.token(),
                UUID.randomUUID().toString(),
                paymentBody("10.00"));
        assertEquals(201, created.statusCode());
        UUID paymentId = objectMapper.readValue(created.body(), TxResponse.class).id();

        assertEquals(404, get("/api/payments/" + paymentId, otherCustomer.token()).statusCode());
        assertEquals(404, get("/api/transactions/" + paymentId, otherCustomer.token()).statusCode());
        HttpResponse<String> history = get("/api/payments?page=0&size=10", owner.token());
        assertEquals(200, history.statusCode());
        assertEquals(2, objectMapper.readTree(history.body()).get("content").size());
    }

    @Test
    void paymentFailureDoesNotCreateLedgerEntriesAndTransactionalFailureRollsBack() {
        Customer customer = saveCustomer();
        Account account = accounts.saveAndFlush(new Account(customer.id, "USD"));
        PaymentTransaction payment = new PaymentTransaction(
                customer.id,
                account.id,
                "Rollback test",
                new BigDecimal("20.00"),
                "USD",
                "RETAIL",
                UUID.randomUUID().toString());
        transactions.saveAndFlush(payment);

        TransactionTemplate template = new TransactionTemplate(transactionManager);
        assertThrows(IllegalStateException.class, () -> template.executeWithoutResult(status -> {
            PaymentTransaction locked = transactions.findByIdForUpdate(payment.id).orElseThrow();
            locked.status = TxStatus.SUCCESS;
            transactions.save(locked);
            ledger.capture(account.id, payment.id, payment.amount);
            ledgerEntries.flush();
            throw new IllegalStateException("Simulated failure after ledger writes");
        }));

        assertEquals(TxStatus.PENDING, transactions.findById(payment.id).orElseThrow().status);
        assertEquals(
                0,
                jdbc.queryForObject(
                        "SELECT COUNT(*) FROM ledger_entries WHERE transaction_id = ?",
                        Integer.class,
                        payment.id));
    }

    @Test
    void databaseRejectsLedgerMutation() {
        Customer customer = saveCustomer();
        Account account = accounts.saveAndFlush(new Account(customer.id, "USD"));
        PaymentTransaction payment = new PaymentTransaction(
                customer.id,
                account.id,
                "Immutable ledger test",
                new BigDecimal("10.00"),
                "USD",
                "OPENING",
                UUID.randomUUID().toString());
        transactions.saveAndFlush(payment);
        LedgerEntry entry = ledgerEntries.saveAndFlush(
                new LedgerEntry(account.id, payment.id, "CREDIT", new BigDecimal("10.00")));

        assertThrows(DataAccessException.class, () -> jdbc.update(
                "UPDATE ledger_entries SET amount = 11.00 WHERE id = ?", entry.id));
        assertThrows(DataAccessException.class, () -> jdbc.update(
                "DELETE FROM ledger_entries WHERE id = ?", entry.id));
        assertEquals(
                new BigDecimal("10.00"),
                jdbc.queryForObject(
                        "SELECT amount FROM ledger_entries WHERE id = ?",
                        BigDecimal.class,
                        entry.id));
    }

    private HttpResponse<String> payWhenReady(
            String token,
            String idempotencyKey,
            Map<String, Object> body,
            CountDownLatch ready,
            CountDownLatch start) throws Exception {
        ready.countDown();
        assertTrue(start.await(5, java.util.concurrent.TimeUnit.SECONDS));
        return post("/api/payments", token, idempotencyKey, body);
    }

    private AuthResponse registerCustomer() throws Exception {
        HttpRequest request = HttpRequest.newBuilder(uri("/api/auth/register"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(Map.of(
                        "email", "integration-" + UUID.randomUUID() + "@example.test",
                        "password", "integration-password",
                        "fullName", "Integration Customer"))))
                .build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(201, response.statusCode());
        return objectMapper.readValue(response.body(), AuthResponse.class);
    }

    private Customer saveCustomer() {
        return customers.saveAndFlush(new Customer(
                "integration-" + UUID.randomUUID() + "@example.test",
                "not-used",
                "Integration Customer",
                Role.CUSTOMER));
    }

    private Map<String, Object> paymentBody(String amount) {
        return Map.of(
                "merchant", "Integration merchant",
                "amount", amount,
                "currency", "USD",
                "category", "RETAIL",
                "paymentToken", "tok_test_approved");
    }

    private HttpResponse<String> post(
            String path, String token, String idempotencyKey, Map<String, Object> body) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(uri(path))
                .header("Content-Type", "application/json");
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        if (idempotencyKey != null) {
            request.header("Idempotency-Key", idempotencyKey);
        }
        request.POST(HttpRequest.BodyPublishers.ofString(
                body == null ? "" : objectMapper.writeValueAsString(body)));
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> get(String path, String token) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(uri(path));
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        return http.send(request.GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    private URI uri(String path) {
        return URI.create("http://localhost:" + port + path);
    }
}
