package com.payshield;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import javax.crypto.SecretKey;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.web.server.ResponseStatusException;

class AuthControllerTest {
    private final CustomerRepository customers = mock(CustomerRepository.class);
    private final AccountRepository accounts = mock(AccountRepository.class);
    private final TransactionRepository transactions = mock(TransactionRepository.class);
    private final LedgerService ledger = mock(LedgerService.class);
    private final BCryptPasswordEncoder passwordEncoder = new BCryptPasswordEncoder();
    private final SecretKey key = Keys.hmacShaKeyFor(
            "a-test-secret-longer-than-thirty-two-bytes".getBytes(StandardCharsets.UTF_8));
    private final AuthController controller =
            new AuthController(customers, accounts, transactions, ledger, passwordEncoder, key, 60);

    @BeforeEach
    void setUp() {
        when(customers.save(any(Customer.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(accounts.save(any(Account.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(transactions.save(any(PaymentTransaction.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
    }

    @Test
    void registrationHashesPasswordCreatesCustomerAccountAndReturnsOnlyAuthData() throws Exception {
        when(customers.findByEmail("person@example.com")).thenReturn(Optional.empty());

        AuthResponse response = controller.register(new RegisterRequest(
                "Person@Example.com", "a-strong-password", "  Pay Shield User  "));

        var savedCustomer = org.mockito.ArgumentCaptor.forClass(Customer.class);
        verify(customers).save(savedCustomer.capture());
        assertEquals("person@example.com", savedCustomer.getValue().email);
        assertTrue(passwordEncoder.matches("a-strong-password", savedCustomer.getValue().passwordHash));
        assertFalse(savedCustomer.getValue().passwordHash.equals("a-strong-password"));
        assertEquals("Pay Shield User", savedCustomer.getValue().fullName);
        assertEquals(Role.CUSTOMER, savedCustomer.getValue().role);

        var savedAccount = org.mockito.ArgumentCaptor.forClass(Account.class);
        verify(accounts).save(savedAccount.capture());
        assertEquals(savedCustomer.getValue().id, savedAccount.getValue().customerId);
        verify(ledger).openingBalance(
                eq(savedAccount.getValue().id),
                any(java.util.UUID.class),
                eq(new java.math.BigDecimal("5000.00")));

        String responseJson = new ObjectMapper().writeValueAsString(response);
        assertFalse(responseJson.contains("passwordHash"));
        assertFalse(responseJson.contains(savedCustomer.getValue().passwordHash));

        var claims = Jwts.parser().verifyWith(key).build().parseSignedClaims(response.token()).getPayload();
        assertEquals(savedCustomer.getValue().id.toString(), claims.getSubject());
        assertEquals("CUSTOMER", claims.get("role", String.class));
    }

    @Test
    void registrationRejectsPasswordsThatExceedBcryptByteLimit() {
        String multibytePassword = "é".repeat(37);

        ResponseStatusException error = assertThrows(
                ResponseStatusException.class,
                () -> controller.register(new RegisterRequest(
                        "person@example.com", multibytePassword, "Pay Shield User")));

        assertEquals(400, error.getStatusCode().value());
        verify(customers, never()).save(any(Customer.class));
    }

    @Test
    void registrationRejectsAnExistingNormalizedEmail() {
        Customer existing = new Customer(
                "person@example.com",
                passwordEncoder.encode("an-existing-password"),
                "Existing Customer",
                Role.CUSTOMER);
        when(customers.findByEmail("person@example.com")).thenReturn(Optional.of(existing));

        ResponseStatusException error = assertThrows(
                ResponseStatusException.class,
                () -> controller.register(new RegisterRequest(
                        "Person@Example.com", "a-strong-password", "Another Customer")));

        assertEquals(409, error.getStatusCode().value());
        verify(customers, never()).save(any(Customer.class));
        verify(accounts, never()).save(any(Account.class));
    }

    @Test
    void loginWithValidCredentialsReturnsCustomerJwt() {
        Customer customer = new Customer(
                "person@example.com",
                passwordEncoder.encode("a-strong-password"),
                "Pay Shield User",
                Role.CUSTOMER);
        when(customers.findByEmail("person@example.com")).thenReturn(Optional.of(customer));

        AuthResponse response = controller.login(new LoginRequest(
                "Person@Example.com", "a-strong-password"));

        assertEquals(Role.CUSTOMER.name(), response.role());
        assertEquals(customer.fullName, response.name());
        assertEquals(
                customer.id.toString(),
                Jwts.parser().verifyWith(key).build().parseSignedClaims(response.token())
                        .getPayload().getSubject());
    }

    @Test
    void loginUsesSameGenericErrorForUnknownEmailAndWrongPassword() {
        when(customers.findByEmail("person@example.com")).thenReturn(Optional.empty());

        ResponseStatusException error = assertThrows(
                ResponseStatusException.class,
                () -> controller.login(new LoginRequest("Person@Example.com", "incorrect-password")));

        assertEquals(401, error.getStatusCode().value());
        assertEquals("Invalid email or password", error.getReason());
    }
}
