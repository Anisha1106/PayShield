package com.payshield;

import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import java.lang.reflect.Proxy;
import java.util.concurrent.atomic.AtomicInteger;

class RiskEvaluationServiceTest {
    private final UUID customer=UUID.randomUUID();

    @Test void highValueRuleReturnsScoreAndExplanation(){RiskAssessment result=engine(List.of(rule("HIGH_VALUE",true,"1000","High amount")),0).evaluate(customer,new BigDecimal("1000.01"),"RETAIL");assertEquals(40,result.score());assertEquals(List.of("High amount"),result.explanations());}
    @Test void disabledRuleDoesNotAddRisk(){RiskAssessment result=engine(List.of(rule("HIGH_VALUE",false,"1000","High amount")),0).evaluate(customer,new BigDecimal("9000"),"RETAIL");assertEquals(0,result.score());assertTrue(result.explanations().isEmpty());}
    @Test void rapidActivityAndHighRiskCategoryAreExplained(){RiskAssessment result=engine(List.of(rule("RAPID_REPEAT",true,"2","Rapid activity"),rule("HIGH_RISK_CATEGORY",true,"0","Risky category")),2).evaluate(customer,new BigDecimal("25"),"GAMBLING");assertEquals(65,result.score());assertEquals(List.of("Risky category","Rapid activity"),result.explanations());}

    private RiskEvaluationService engine(List<RiskRule> configured,long recentCount){
        RiskRuleRepository rules=(RiskRuleRepository)Proxy.newProxyInstance(getClass().getClassLoader(),new Class[]{RiskRuleRepository.class},(proxy,method,args)->method.getName().equals("findAll")?configured:defaultValue(method.getReturnType()));
        AtomicInteger recentCalls=new AtomicInteger();
        TransactionRepository transactions=(TransactionRepository)Proxy.newProxyInstance(getClass().getClassLoader(),new Class[]{TransactionRepository.class},(proxy,method,args)->{
            if(method.getName().equals("countByCustomerIdAndCreatedAtAfter"))return recentCalls.getAndIncrement()==0?recentCount:0L;
            if(method.getName().equals("countByCustomerIdAndStatusAndCreatedAtAfter"))return 0L;
            return defaultValue(method.getReturnType());
        });
        return new RiskEvaluationService(rules,transactions);
    }
    private Object defaultValue(Class<?> type){if(type==long.class)return 0L;if(type==int.class)return 0;if(type==boolean.class)return false;return null;}

    private RiskRule rule(String key,boolean enabled,String threshold,String explanation){RiskRule rule=new RiskRule();rule.ruleKey=key;rule.enabled=enabled;rule.threshold=new BigDecimal(threshold);rule.explanation=explanation;return rule;}
}
