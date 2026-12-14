package com.payshield;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.jsonwebtoken.Jwts;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.Date;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import javax.crypto.SecretKey;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

record RegisterRequest(
        @NotBlank @Email @Size(max = 254) String email,
        @NotBlank @Size(min = 10, max = 72) String password,
        @NotBlank @Size(max = 120) String fullName) {}

record LoginRequest(@NotBlank @Email @Size(max = 254) String email, @NotBlank String password) {}

record AuthResponse(String token, String role, String name) {}

record PaymentRequest(
        @NotBlank @Size(max = 120) String merchant,
        @NotNull @DecimalMin("0.01") @Digits(integer = 17, fraction = 2) BigDecimal amount,
        @NotBlank @Pattern(regexp = "[A-Z]{3}") String currency,
        @NotBlank @Size(max = 40) String category,
        @NotBlank @Size(max = 100) String paymentToken) {}

record TxResponse(
        UUID id,
        String merchant,
        BigDecimal amount,
        String currency,
        String status,
        String processorCode,
        int riskScore,
        String riskExplanation,
        Instant createdAt) {}

record ProfileResponse(
        UUID id, String email, String fullName, String role, String currency, BigDecimal availableBalance) {}

record ProfileUpdateRequest(@NotBlank @Size(max = 120) String fullName) {}

record AccountResponse(UUID id, String currency, String status, BigDecimal availableBalance) {}

record AccountBalanceResponse(String currency, BigDecimal availableBalance) {}

record RefundRequest(
        @NotNull @DecimalMin("0.01") @Digits(integer = 17, fraction = 2) BigDecimal amount) {}

record RefundResponse(UUID id, UUID paymentId, BigDecimal amount, String status, Instant createdAt) {}

@RestController
@RequestMapping("/api/auth")
class AuthController {
    private static final int BCRYPT_MAX_PASSWORD_BYTES = 72;

    private final CustomerRepository customers;
    private final AccountRepository accounts;
    private final TransactionRepository transactions;
    private final LedgerService ledger;
    private final PasswordEncoder encoder;
    private final SecretKey key;
    private final long expiryMinutes;

    AuthController(
            CustomerRepository customers,
            AccountRepository accounts,
            TransactionRepository transactions,
            LedgerService ledger,
            PasswordEncoder encoder,
            SecretKey key,
            @Value("${app.jwt-expiration-minutes}") long expiryMinutes) {
        this.customers = customers;
        this.accounts = accounts;
        this.transactions = transactions;
        this.ledger = ledger;
        this.encoder = encoder;
        this.key = key;
        this.expiryMinutes = expiryMinutes;
    }

    @PostMapping("/register")
    @Transactional
    @ResponseStatus(HttpStatus.CREATED)
    AuthResponse register(@Valid @RequestBody RegisterRequest request) {
        validateBcryptPasswordLength(request.password());
        String email = normalizeEmail(request.email());
        if (customers.findByEmail(email).isPresent()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Email already registered");
        }

        Customer customer = customers.save(new Customer(
                email,
                encoder.encode(request.password()),
                request.fullName().strip(),
                Role.CUSTOMER));
        Account account = accounts.save(new Account(customer.id, "USD"));
        PaymentTransaction opening = new PaymentTransaction(
                customer.id,
                account.id,
                "Synthetic opening balance",
                new BigDecimal("5000.00"),
                "USD",
                "OPENING",
                "opening-" + customer.id);
        opening.status = TxStatus.SUCCESS;
        opening.processorCode = "LOCAL_SEED";
        transactions.save(opening);
        ledger.openingBalance(account.id, opening.id, opening.amount);

        return issueToken(customer);
    }

    @PostMapping("/login")
    AuthResponse login(@Valid @RequestBody LoginRequest request) {
        validateBcryptPasswordLength(request.password());
        Customer customer = customers.findByEmail(normalizeEmail(request.email()))
                .filter(candidate -> encoder.matches(request.password(), candidate.passwordHash))
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.UNAUTHORIZED, "Invalid email or password"));

        if (!"ACTIVE".equals(customer.status)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Account is not active");
        }
        return issueToken(customer);
    }

    private AuthResponse issueToken(Customer customer) {
        Instant now = Instant.now();
        String token = Jwts.builder()
                .subject(customer.id.toString())
                .claim("role", customer.role.name())
                .issuedAt(Date.from(now))
                .expiration(Date.from(now.plusSeconds(expiryMinutes * 60)))
                .signWith(key)
                .compact();
        return new AuthResponse(token, customer.role.name(), customer.fullName);
    }

    private static String normalizeEmail(String email) {
        return email.strip().toLowerCase(Locale.ROOT);
    }

    private static void validateBcryptPasswordLength(String password) {
        if (password.getBytes(StandardCharsets.UTF_8).length > BCRYPT_MAX_PASSWORD_BYTES) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "Password must not exceed 72 UTF-8 bytes");
        }
    }
}

@RestController
@RequestMapping("/api")
@SecurityRequirement(name = "bearerAuth")
class CustomerController {
    private final CustomerRepository customers;
    private final AccountRepository accounts;
    private final LedgerService ledger;
    private final TransactionRepository transactions;
    private final RefundRepository refunds;

    CustomerController(
            CustomerRepository customers,
            AccountRepository accounts,
            LedgerService ledger,
            TransactionRepository transactions,
            RefundRepository refunds) {
        this.customers = customers;
        this.accounts = accounts;
        this.ledger = ledger;
        this.transactions = transactions;
        this.refunds = refunds;
    }

    @GetMapping("/profile")
    ProfileResponse profile(Authentication authentication) {
        UUID customerId = id(authentication);
        Customer customer = customers.findById(customerId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Customer not found"));
        Account account = accountFor(customerId);
        return new ProfileResponse(
                customer.id,
                customer.email,
                customer.fullName,
                customer.role.name(),
                account.currency,
                ledger.availableBalance(account.id));
    }

    @PutMapping("/profile")
    ProfileResponse update(
            Authentication authentication,
            @Valid @RequestBody ProfileUpdateRequest request) {
        UUID customerId = id(authentication);
        Customer customer = customers.findById(customerId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Customer not found"));
        customer.fullName = request.fullName().strip();
        customers.save(customer);
        return profile(authentication);
    }

    @GetMapping("/account")
    AccountResponse account(Authentication authentication) {
        Account account = accountFor(id(authentication));
        return new AccountResponse(
                account.id,
                account.currency,
                account.status,
                ledger.availableBalance(account.id));
    }

    @GetMapping("/account/balance")
    AccountBalanceResponse balance(Authentication authentication) {
        Account account = accountFor(id(authentication));
        return new AccountBalanceResponse(account.currency, ledger.availableBalance(account.id));
    }

    @GetMapping("/transactions")
    PageResponse<TxResponse> history(
            Authentication authentication,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(defaultValue = "createdAt") String sort,
            @RequestParam(defaultValue = "DESC") String direction) {
        UUID customerId = id(authentication);
        Pageable pageable = ApiPage.pageable(page, size, sort, direction);
        return PageResponse.from(
                transactions.findByCustomerId(customerId, pageable),
                TransactionController::dto);
    }

    @GetMapping("/transactions/{id}")
    TxResponse transactionDetails(Authentication authentication, @PathVariable UUID id) {
        UUID customerId = id(authentication);
        PaymentTransaction transaction = transactions.findById(id)
                .filter(candidate -> candidate.customerId.equals(customerId))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Transaction not found"));
        return TransactionController.dto(transaction);
    }

    @GetMapping("/refunds")
    PageResponse<RefundResponse> refundHistory(
            Authentication authentication,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(defaultValue = "createdAt") String sort,
            @RequestParam(defaultValue = "DESC") String direction) {
        UUID customerId = id(authentication);
        Pageable pageable = ApiPage.pageable(page, size, sort, direction);
        return PageResponse.from(refunds.findByCustomerId(customerId, pageable), TransactionController::refundDto);
    }

    private Account accountFor(UUID customerId) {
        return accounts.findByCustomerId(customerId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Account not found"));
    }

    static UUID id(Authentication authentication) {
        return UUID.fromString(authentication.getName());
    }
}

@RestController @RequestMapping("/api/payments")
@SecurityRequirement(name = "bearerAuth")
class TransactionController {
    private final AccountRepository accounts;
    private final TransactionRepository transactions;
    private final RefundRepository refunds;
    private final LedgerService ledger;
    private final RiskEvaluationService riskEngine;
    private final PaymentProcessor processor;
    private final AuditRepository audits;
    private final ObjectMapper objectMapper;

    TransactionController(
            AccountRepository accounts,
            TransactionRepository transactions,
            RefundRepository refunds,
            LedgerService ledger,
            RiskEvaluationService riskEngine,
            PaymentProcessor processor,
            AuditRepository audits,
            ObjectMapper objectMapper) {
        this.accounts = accounts;
        this.transactions = transactions;
        this.refunds = refunds;
        this.ledger = ledger;
        this.riskEngine = riskEngine;
        this.processor = processor;
        this.audits = audits;
        this.objectMapper = objectMapper;
    }

    @GetMapping
    PageResponse<TxResponse> list(
            Authentication auth,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(defaultValue = "createdAt") String sort,
            @RequestParam(defaultValue = "DESC") String direction) {
        UUID customerId = CustomerController.id(auth);
        Pageable pageable = ApiPage.pageable(page, size, sort, direction);
        return PageResponse.from(
                transactions.findByCustomerId(customerId, pageable),
                TransactionController::dto);
    }

    @PostMapping
    @Transactional
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(
            summary = "Initiate a simulated payment",
            description = """
                    Uses the authenticated customer's account. Approved payments remain PENDING until captured.
                    Repeating the same Idempotency-Key and payload returns the original response; changing the
                    payload with the same key returns HTTP 409.
                    """)
    @ApiResponses({
        @ApiResponse(responseCode = "201", description = "Payment authorization result"),
        @ApiResponse(responseCode = "400", description = "Invalid payment or missing idempotency key"),
        @ApiResponse(responseCode = "401", description = "Missing or invalid JWT"),
        @ApiResponse(responseCode = "409", description = "Idempotency key reused with a different payload")
    })
    TxResponse pay(
            Authentication auth,
            @Parameter(
                            name = "Idempotency-Key",
                            description = "Unique per customer and request; reuse unchanged when retrying",
                            required = true)
                    @RequestHeader("Idempotency-Key") String suppliedKey,
            @Valid @RequestBody PaymentRequest request) {
        String idempotencyKey = suppliedKey.strip();
        if (idempotencyKey.isEmpty() || idempotencyKey.length() > 100) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "Idempotency-Key must contain 1 to 100 characters");
        }
        String requestFingerprint = requestFingerprint(request);
        UUID customerId = CustomerController.id(auth);
        Account account = accounts.findByCustomerIdForUpdate(customerId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Account not found"));
        if (!"ACTIVE".equals(account.status)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Account is not active");
        }
        if (!account.currency.equals(request.currency())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Currency does not match account");
        }

        var existing = transactions.findByCustomerIdAndIdempotencyKey(customerId, idempotencyKey);
        if (existing.isPresent()) {
            PaymentTransaction previous = existing.get();
            if (!requestFingerprint.equals(previous.requestFingerprint)) {
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT, "Idempotency-Key was already used with a different request");
            }
            return originalResponse(previous);
        }

        RiskAssessment assessment = riskEngine.evaluate(customerId, request.amount(), request.category());
        PaymentTransaction transaction = new PaymentTransaction(
                customerId,
                account.id,
                request.merchant().trim(),
                request.amount(),
                request.currency(),
                request.category().trim().toUpperCase(Locale.ROOT),
                idempotencyKey);
        transaction.requestFingerprint = requestFingerprint;
        transaction.riskScore = assessment.score();
        transaction.riskExplanation = String.join("; ", assessment.explanations());

        if (ledger.availableBalance(account.id).compareTo(request.amount()) < 0) {
            transaction.status = TxStatus.FAILED;
            transaction.processorCode = "INSUFFICIENT_FUNDS";
        } else if (assessment.score() >= 70) {
            transaction.status = TxStatus.REVIEW;
            transaction.processorCode = "RISK_REVIEW";
        } else {
            ProcessorDecision decision = processor.authorize(request.paymentToken());
            transaction.processorCode = decision.code();
            if (decision.review() || decision.approved() && assessment.score() >= 40) {
                transaction.status = TxStatus.REVIEW;
            } else {
                transaction.status = decision.approved() ? TxStatus.PENDING : TxStatus.FAILED;
            }
        }

        TxResponse initialResponse = dto(transaction);
        transaction.idempotencyResponse = serializeResponse(initialResponse);
        PaymentTransaction saved = transactions.save(transaction);
        audits.save(new AuditLog(customerId, "PAYMENT_" + saved.status, saved.id, "Payment authorization processed"));
        return initialResponse;
    }

    @GetMapping("/{id}")
    TxResponse details(Authentication auth, @PathVariable UUID id) {
        return dto(owned(auth, id));
    }

    @PostMapping("/{id}/capture")
    @Transactional
    TxResponse capture(Authentication auth, @PathVariable UUID id) {
        PaymentTransaction transaction = ownedForUpdate(auth, id);
        accounts.findByCustomerIdForUpdate(transaction.customerId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Account not found"));
        if (transaction.status != TxStatus.PENDING) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Only pending payments can be captured");
        }

        BigDecimal available = ledger.availableBalance(transaction.accountId);
        if (available.compareTo(transaction.amount) < 0) {
            transaction.status = TxStatus.FAILED;
            transaction.processorCode = "INSUFFICIENT_FUNDS";
            transactions.save(transaction);
            audits.save(new AuditLog(
                    CustomerController.id(auth),
                    "PAYMENT_FAILED",
                    transaction.id,
                    "Insufficient available balance at capture"));
            return dto(transaction);
        }

        transaction.status = TxStatus.SUCCESS;
        transactions.save(transaction);
        ledger.capture(transaction.accountId, transaction.id, transaction.amount);
        audits.save(new AuditLog(
                CustomerController.id(auth), "PAYMENT_SUCCESS", transaction.id, "Payment captured"));
        return dto(transaction);
    }

    @PostMapping("/{id}/reverse")
    @Transactional
    TxResponse reverse(Authentication auth, @PathVariable UUID id) {
        PaymentTransaction transaction = ownedForUpdate(auth, id);
        if (transaction.status == TxStatus.PENDING) {
            transaction.status = TxStatus.FAILED;
            transaction.processorCode = "CANCELLED";
            transactions.save(transaction);
            audits.save(new AuditLog(
                    CustomerController.id(auth),
                    "PAYMENT_CANCELLED",
                    transaction.id,
                    "Pending payment cancelled"));
            return dto(transaction);
        }
        if (transaction.status != TxStatus.SUCCESS) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT, "Only pending or successful payments can be reversed");
        }

        accounts.findByCustomerIdForUpdate(transaction.customerId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Account not found"));
        BigDecimal remaining = refundableAmount(transaction);
        if (remaining.signum() <= 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Payment has no refundable amount remaining");
        }
        recordRefund(
                transaction,
                CustomerController.id(auth),
                remaining,
                "legacy-reverse-" + UUID.randomUUID(),
                refundFingerprint(remaining));
        return dto(transaction);
    }

    @PostMapping("/{id}/refund")
    @Transactional
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(
            summary = "Refund part or all of a successful payment",
            description = "Refund amounts are capped at the original amount minus successful prior refunds.")
    @ApiResponses({
        @ApiResponse(responseCode = "201", description = "Refund result"),
        @ApiResponse(responseCode = "400", description = "Invalid amount or idempotency key"),
        @ApiResponse(responseCode = "401", description = "Missing or invalid JWT"),
        @ApiResponse(responseCode = "404", description = "Payment not found for this customer"),
        @ApiResponse(responseCode = "409", description = "Payment is not refundable or amount exceeds refundable balance")
    })
    RefundResponse refund(
            Authentication auth,
            @PathVariable UUID id,
            @Parameter(
                            name = "Idempotency-Key",
                            description = "Unique per customer and refund; reuse unchanged when retrying",
                            required = true)
                    @RequestHeader("Idempotency-Key") String suppliedKey,
            @Valid @RequestBody RefundRequest request) {
        String idempotencyKey = suppliedKey.strip();
        if (idempotencyKey.isEmpty() || idempotencyKey.length() > 100) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "Idempotency-Key must contain 1 to 100 characters");
        }
        UUID customerId = CustomerController.id(auth);
        PaymentTransaction transaction = ownedForUpdate(auth, id);
        String fingerprint = refundFingerprint(request.amount());

        var existing = refunds.findByCustomerIdAndIdempotencyKey(customerId, idempotencyKey);
        if (existing.isPresent()) {
            Refund previous = existing.get();
            if (!previous.paymentId.equals(transaction.id)
                    || !previous.requestFingerprint.equals(fingerprint)) {
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT, "Idempotency-Key was already used with a different refund request");
            }
            return refundDto(previous);
        }

        if (transaction.status != TxStatus.SUCCESS) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Only successful payments can be refunded");
        }
        accounts.findByCustomerIdForUpdate(customerId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Account not found"));
        BigDecimal remaining = refundableAmount(transaction);
        if (request.amount().compareTo(remaining) > 0) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT, "Refund amount exceeds the remaining refundable amount");
        }
        Refund refund = recordRefund(transaction, customerId, request.amount(), idempotencyKey, fingerprint);
        return refundDto(refund);
    }

    private PaymentTransaction owned(Authentication auth, UUID id) {
        return transactions.findById(id)
                .filter(transaction -> transaction.customerId.equals(CustomerController.id(auth)))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Transaction not found"));
    }

    private PaymentTransaction ownedForUpdate(Authentication auth, UUID id) {
        return transactions.findByIdForUpdate(id)
                .filter(transaction -> transaction.customerId.equals(CustomerController.id(auth)))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Transaction not found"));
    }

    private BigDecimal refundableAmount(PaymentTransaction transaction) {
        BigDecimal refunded = refunds.sumByPaymentIdAndStatus(transaction.id, RefundStatus.SUCCESS);
        return transaction.amount.subtract(refunded);
    }

    private Refund recordRefund(
            PaymentTransaction transaction,
            UUID customerId,
            BigDecimal amount,
            String idempotencyKey,
            String fingerprint) {
        Refund refund = refunds.save(new Refund(
                customerId, transaction.id, amount, idempotencyKey, fingerprint));
        ledger.reverse(transaction.accountId, transaction.id, amount);

        BigDecimal totalRefunded = transaction.amount.subtract(refundableAmount(transaction));
        if (totalRefunded.compareTo(transaction.amount) >= 0) {
            transaction.status = TxStatus.REFUNDED;
            transaction.processorCode = "REFUNDED";
        } else {
            transaction.processorCode = "PARTIALLY_REFUNDED";
        }
        transactions.save(transaction);
        audits.save(new AuditLog(
                customerId,
                totalRefunded.compareTo(transaction.amount) >= 0
                        ? "PAYMENT_REFUNDED"
                        : "PAYMENT_PARTIALLY_REFUNDED",
                transaction.id,
                "Refund recorded for " + amount.toPlainString()));
        return refund;
    }

    static RefundResponse refundDto(Refund refund) {
        return new RefundResponse(
                refund.id, refund.paymentId, refund.amount, refund.status.name(), refund.createdAt);
    }

    private static String refundFingerprint(BigDecimal amount) {
        String normalizedAmount = amount.setScale(2).toPlainString();
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(normalizedAmount.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("The Java runtime does not provide SHA-256", exception);
        }
    }

    static TxResponse dto(PaymentTransaction transaction) {
        return new TxResponse(
                transaction.id,
                transaction.merchant,
                transaction.amount,
                transaction.currency,
                transaction.status.name(),
                transaction.processorCode,
                transaction.riskScore,
                transaction.riskExplanation,
                transaction.createdAt);
    }

    private static String requestFingerprint(PaymentRequest request) {
        List<String> fields = List.of(
                request.merchant().trim(),
                request.amount().setScale(2).toPlainString(),
                request.currency(),
                request.category().trim().toUpperCase(Locale.ROOT),
                request.paymentToken());
        String canonicalRequest = fields.stream()
                .map(field -> field.length() + ":" + field)
                .collect(java.util.stream.Collectors.joining());
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(canonicalRequest.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("The Java runtime does not provide SHA-256", exception);
        }
    }

    private String serializeResponse(TxResponse response) {
        try {
            return objectMapper.writeValueAsString(response);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Could not store the original payment response", exception);
        }
    }

    private TxResponse originalResponse(PaymentTransaction transaction) {
        if (transaction.idempotencyResponse == null) {
            throw new IllegalStateException("Payment is missing its original idempotency response");
        }
        try {
            return objectMapper.readValue(transaction.idempotencyResponse, TxResponse.class);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Stored idempotency response is invalid", exception);
        }
    }
}
