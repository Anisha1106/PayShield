package com.payshield;

import org.springframework.stereotype.Component;
record ProcessorDecision(boolean approved,boolean review,String code) {}
interface PaymentProcessor { ProcessorDecision authorize(String token); }
@Component class LocalPaymentProcessorSimulator implements PaymentProcessor {
    public ProcessorDecision authorize(String token){return switch(token){case "tok_test_approved"->new ProcessorDecision(true,false,"APPROVED");case "tok_test_declined"->new ProcessorDecision(false,false,"DO_NOT_HONOR");case "tok_test_review"->new ProcessorDecision(false,true,"PROCESSOR_REVIEW");default->new ProcessorDecision(false,false,"INVALID_TOKEN");};}
}
