package com.payshield;

import org.springframework.stereotype.Service;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;

record RiskAssessment(int score,List<String> explanations) {}

/** Coordinates the configurable local rules used to flag simulated payments. */
@Service
class RiskEvaluationService {
    private final RiskRuleRepository rules;
    private final TransactionRepository transactions;
    RiskEvaluationService(RiskRuleRepository rules,TransactionRepository transactions){this.rules=rules;this.transactions=transactions;}

    RiskAssessment evaluate(UUID customerId,BigDecimal amount,String category){
        Map<String,RiskRule> config=new HashMap<>();rules.findAll().forEach(rule->config.put(rule.ruleKey,rule));
        List<String> explanations=new ArrayList<>();int score=0;
        if(enabled(config,"HIGH_VALUE")&&amount.compareTo(config.get("HIGH_VALUE").threshold)>0){score+=40;explanations.add(config.get("HIGH_VALUE").explanation);}
        if(enabled(config,"HIGH_RISK_CATEGORY")&&Set.of("GAMBLING","CRYPTO","MONEY_TRANSFER").contains(category.toUpperCase(Locale.ROOT))){score+=35;explanations.add(config.get("HIGH_RISK_CATEGORY").explanation);}
        if(countRule(config,"RAPID_REPEAT",transactions.countByCustomerIdAndCreatedAtAfter(customerId,Instant.now().minusSeconds(60)),explanations))score+=30;
        if(countRule(config,"UNUSUAL_FREQUENCY",transactions.countByCustomerIdAndCreatedAtAfter(customerId,Instant.now().minusSeconds(86400)),explanations))score+=25;
        if(countRule(config,"REPEATED_DECLINES",transactions.countByCustomerIdAndStatusAndCreatedAtAfter(customerId,TxStatus.DECLINED,Instant.now().minusSeconds(3600)),explanations))score+=30;
        RiskRule pattern=config.get("SUSPICIOUS_PATTERN");if(pattern!=null&&pattern.enabled&&score>=pattern.threshold.intValue()*20){score+=25;explanations.add(pattern.explanation);}
        return new RiskAssessment(score,List.copyOf(explanations));
    }
    private boolean enabled(Map<String,RiskRule> rules,String key){RiskRule rule=rules.get(key);return rule!=null&&rule.enabled;}
    private boolean countRule(Map<String,RiskRule> config,String key,long count,List<String> explanations){RiskRule rule=config.get(key);if(rule==null||!rule.enabled||count<rule.threshold.longValue())return false;explanations.add(rule.explanation);return true;}
}
