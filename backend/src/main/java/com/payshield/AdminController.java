package com.payshield;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

record CustomerSummaryResponse(UUID id, String role, String status, Instant createdAt) {}

record AuditResponse(UUID id, String actorId, String action, String targetId, String details, Instant createdAt) {}

record DashboardResponse(
        long customerCount,
        long transactionCount,
        long successfulCount,
        long failedCount,
        long flaggedCount,
        long refundCount,
        BigDecimal capturedVolume,
        Map<String, Long> statusCounts) {}

record AdminDecisionRequest(@NotBlank @Pattern(regexp = "AUTHORIZE|DECLINE") String decision) {}

record RiskRuleUpdateRequest(
        boolean enabled,
        @NotNull @DecimalMin("0.00") BigDecimal threshold,
        @NotBlank @Size(max = 300) String explanation) {}

@RestController
@RequestMapping("/api/admin")
@SecurityRequirement(name = "bearerAuth")
class AdminController {
    private final CustomerRepository customers;
    private final TransactionRepository transactions;
    private final RefundRepository refunds;
    private final RiskRuleRepository rules;
    private final AuditRepository audits;

    AdminController(
            CustomerRepository customers,
            TransactionRepository transactions,
            RefundRepository refunds,
            RiskRuleRepository rules,
            AuditRepository audits) {
        this.customers = customers;
        this.transactions = transactions;
        this.refunds = refunds;
        this.rules = rules;
        this.audits = audits;
    }

    @GetMapping("/customers")
    PageResponse<CustomerSummaryResponse> customers(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(defaultValue = "createdAt") String sort,
            @RequestParam(defaultValue = "DESC") String direction) {
        Pageable pageable = ApiPage.pageable(page, size, sort, direction);
        return PageResponse.from(
                customers.findAll(pageable),
                customer -> new CustomerSummaryResponse(
                        customer.id, customer.role.name(), customer.status, customer.createdAt));
    }

    @GetMapping("/transactions")
    PageResponse<TxResponse> transactions(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(defaultValue = "createdAt") String sort,
            @RequestParam(defaultValue = "DESC") String direction) {
        Pageable pageable = ApiPage.pageable(page, size, sort, direction);
        return PageResponse.from(transactions.findAll(pageable), TransactionController::dto);
    }

    @GetMapping("/transactions/{id}")
    TxResponse transactionDetails(@PathVariable UUID id) {
        PaymentTransaction transaction = transactions.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Transaction not found"));
        return TransactionController.dto(transaction);
    }

    @GetMapping("/fraud-alerts")
    PageResponse<TxResponse> fraudAlerts(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(defaultValue = "createdAt") String sort,
            @RequestParam(defaultValue = "DESC") String direction) {
        Pageable pageable = ApiPage.pageable(page, size, sort, direction);
        return PageResponse.from(
                transactions.findByStatus(TxStatus.REVIEW, pageable),
                TransactionController::dto);
    }

    @PostMapping("/transactions/{id}/decision")
    @Transactional
    TxResponse decide(
            @PathVariable UUID id,
            @Valid @RequestBody AdminDecisionRequest request,
            Authentication authentication) {
        PaymentTransaction transaction = transactions.findByIdForUpdate(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Transaction not found"));
        if (transaction.status != TxStatus.REVIEW) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Transaction is not awaiting review");
        }

        transaction.status = "AUTHORIZE".equals(request.decision())
                ? TxStatus.PENDING
                : TxStatus.FAILED;
        transaction.processorCode = "ADMIN_" + request.decision();
        transactions.save(transaction);
        audits.save(new AuditLog(
                UUID.fromString(authentication.getName()),
                "REVIEW_" + request.decision(),
                transaction.id,
                "Administrator resolved a payment review"));
        return TransactionController.dto(transaction);
    }

    @GetMapping("/refunds")
    PageResponse<RefundResponse> refundRecords(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(defaultValue = "createdAt") String sort,
            @RequestParam(defaultValue = "DESC") String direction) {
        Pageable pageable = ApiPage.pageable(page, size, sort, direction);
        return PageResponse.from(refunds.findAll(pageable), TransactionController::refundDto);
    }

    @GetMapping("/risk-rules")
    java.util.List<Map<String, Object>> riskRules() {
        return rules.findAll().stream()
                .map(rule -> Map.<String, Object>of(
                        "key", rule.ruleKey,
                        "enabled", rule.enabled,
                        "threshold", rule.threshold,
                        "explanation", rule.explanation))
                .toList();
    }

    @PutMapping("/risk-rules/{key}")
    @Transactional
    Map<String, Object> updateRule(
            @PathVariable String key,
            @Valid @RequestBody RiskRuleUpdateRequest request,
            Authentication authentication) {
        RiskRule rule = rules.findById(key)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Rule not found"));
        rule.enabled = request.enabled();
        rule.threshold = request.threshold();
        rule.explanation = request.explanation().strip();
        rules.save(rule);
        audits.save(new AuditLog(
                UUID.fromString(authentication.getName()),
                "RISK_RULE_UPDATED",
                null,
                "Updated risk rule " + rule.ruleKey));
        return Map.of(
                "key", rule.ruleKey,
                "enabled", rule.enabled,
                "threshold", rule.threshold,
                "explanation", rule.explanation);
    }

    @GetMapping("/audit")
    java.util.List<AuditResponse> audit() {
        return audits.findTop200ByOrderByCreatedAtDesc().stream()
                .map(entry -> new AuditResponse(
                        entry.id,
                        String.valueOf(entry.actorId),
                        entry.action,
                        String.valueOf(entry.targetId),
                        entry.details,
                        entry.createdAt))
                .toList();
    }

    @GetMapping({"/analytics", "/dashboard"})
    DashboardResponse dashboard() {
        Map<String, Long> statusCounts = new TreeMap<>();
        for (TxStatus status : TxStatus.values()) {
            statusCounts.put(status.name(), transactions.countByStatus(status));
        }
        BigDecimal grossVolume = transactions.sumAmountsByStatus(TxStatus.SUCCESS)
                .add(transactions.sumAmountsByStatus(TxStatus.REFUNDED));
        BigDecimal completedRefunds = refunds.sumAmountsByStatus(RefundStatus.SUCCESS);

        return new DashboardResponse(
                customers.count(),
                transactions.count(),
                transactions.countByStatus(TxStatus.SUCCESS),
                transactions.countByStatus(TxStatus.FAILED),
                transactions.countByStatus(TxStatus.REVIEW),
                refunds.countByStatus(RefundStatus.SUCCESS),
                grossVolume.subtract(completedRefunds),
                statusCounts);
    }
}
