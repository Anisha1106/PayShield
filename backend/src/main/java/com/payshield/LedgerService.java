package com.payshield;

import org.springframework.stereotype.Service;
import java.math.BigDecimal;
import java.util.UUID;

@Service
class LedgerService {
    static final UUID PLATFORM_ACCOUNT=UUID.fromString("00000000-0000-0000-0000-000000000001");
    private final LedgerRepository entries;
    LedgerService(LedgerRepository entries){this.entries=entries;}
    void openingBalance(UUID customerAccount,UUID transactionId,BigDecimal amount){entries.save(new LedgerEntry(customerAccount,transactionId,"CREDIT",amount));entries.save(new LedgerEntry(PLATFORM_ACCOUNT,transactionId,"DEBIT",amount));}
    void capture(UUID customerAccount,UUID transactionId,BigDecimal amount){entries.save(new LedgerEntry(customerAccount,transactionId,"DEBIT",amount));entries.save(new LedgerEntry(PLATFORM_ACCOUNT,transactionId,"CREDIT",amount));}
    void reverse(UUID customerAccount,UUID transactionId,BigDecimal amount){entries.save(new LedgerEntry(customerAccount,transactionId,"CREDIT",amount));entries.save(new LedgerEntry(PLATFORM_ACCOUNT,transactionId,"DEBIT",amount));}
    BigDecimal availableBalance(UUID customerAccount){return entries.findByAccountId(customerAccount).stream().map(e->"CREDIT".equals(e.entryType)?e.amount:e.amount.negate()).reduce(BigDecimal.ZERO,BigDecimal::add);}
}
