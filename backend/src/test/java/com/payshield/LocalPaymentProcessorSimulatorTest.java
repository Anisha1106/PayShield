package com.payshield;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LocalPaymentProcessorSimulatorTest {
    private final LocalPaymentProcessorSimulator processor = new LocalPaymentProcessorSimulator();
    @Test void approvedTokenProducesDeterministicApproval(){assertEquals(new ProcessorDecision(true,false,"APPROVED"),processor.authorize("tok_test_approved"));}
    @Test void declinedTokenProducesDecline(){assertEquals(new ProcessorDecision(false,false,"DO_NOT_HONOR"),processor.authorize("tok_test_declined"));}
    @Test void reviewTokenProducesReview(){assertEquals(new ProcessorDecision(false,true,"PROCESSOR_REVIEW"),processor.authorize("tok_test_review"));}
    @Test void unknownTokenIsDeclined(){assertEquals(new ProcessorDecision(false,false,"INVALID_TOKEN"),processor.authorize("unknown"));}
}
