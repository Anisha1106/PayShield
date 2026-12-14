package com.payshield;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;

record RiskAssessment(int score, List<String> explanations) {}

@Service
class RiskEvaluationService {
    private final RiskRuleRepository rules;
    private final TransactionRepository transactions;

    RiskEvaluationService(RiskRuleRepository rules, TransactionRepository transactions) {
        this.rules = rules;
        this.transactions = transactions;
    }

    RiskAssessment evaluate(UUID customerId, BigDecimal amount, String category) {
        Map<String, RiskRule> configuredRules = new HashMap<>();
        rules.findAll().forEach(rule -> configuredRules.put(rule.ruleKey, rule));

        List<String> explanations = new ArrayList<>();
        int score = 0;
        Instant now = Instant.now();

        RiskRule highValue = configuredRules.get("HIGH_VALUE");
        if (isEnabled(highValue) && amount.compareTo(highValue.threshold) > 0) {
            score += 40;
            explanations.add(highValue.explanation);
        }

        RiskRule highRiskCategory = configuredRules.get("HIGH_RISK_CATEGORY");
        if (isEnabled(highRiskCategory)
                && Set.of("GAMBLING", "CRYPTO", "MONEY_TRANSFER")
                        .contains(category.toUpperCase(Locale.ROOT))) {
            score += 35;
            explanations.add(highRiskCategory.explanation);
        }

        if (countRule(
                configuredRules,
                "RAPID_REPEAT",
                transactions.countCustomerPaymentsSince(customerId, now.minusSeconds(60)),
                explanations)) {
            score += 30;
        }
        if (countRule(
                configuredRules,
                "UNUSUAL_FREQUENCY",
                transactions.countCustomerPaymentsSince(customerId, now.minusSeconds(86_400)),
                explanations)) {
            score += 25;
        }
        if (countRule(
                configuredRules,
                "REPEATED_DECLINES",
                transactions.countByCustomerIdAndStatusAndCreatedAtAfter(
                        customerId, TxStatus.FAILED, now.minusSeconds(3_600)),
                explanations)) {
            score += 30;
        }

        RiskRule differentAmounts = configuredRules.get("DIFFERENT_AMOUNTS");
        if (isEnabled(differentAmounts)
                && transactions.countDistinctAmountsByCustomerSince(customerId, now.minusSeconds(600))
                        >= differentAmounts.threshold.longValue()) {
            score += 25;
            explanations.add(differentAmounts.explanation);
        }

        RiskRule suspiciousPattern = configuredRules.get("SUSPICIOUS_PATTERN");
        if (isEnabled(suspiciousPattern)
                && score >= suspiciousPattern.threshold.intValue() * 20) {
            score += 25;
            explanations.add(suspiciousPattern.explanation);
        }

        return new RiskAssessment(score, List.copyOf(explanations));
    }

    private boolean countRule(
            Map<String, RiskRule> configuredRules,
            String key,
            long count,
            List<String> explanations) {
        RiskRule rule = configuredRules.get(key);
        if (!isEnabled(rule) || count < rule.threshold.longValue()) {
            return false;
        }
        explanations.add(rule.explanation);
        return true;
    }

    private boolean isEnabled(RiskRule rule) {
        return rule != null && rule.enabled;
    }
}
