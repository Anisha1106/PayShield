package com.payshield;

import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.lang.reflect.Proxy;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class LedgerServiceTest {
    @Test void depositsCapturesAndReversalsKeepCustomerBalanceAndBalancedEntries(){
        List<LedgerEntry> stored=new ArrayList<>();
        LedgerRepository repository=(LedgerRepository)Proxy.newProxyInstance(getClass().getClassLoader(),new Class[]{LedgerRepository.class},(proxy,method,args)->{
            if(method.getName().equals("save")){stored.add((LedgerEntry)args[0]);return args[0];}
            if(method.getName().equals("findByAccountId"))return stored.stream().filter(e->e.accountId.equals(args[0])).toList();
            if(method.getName().equals("existsByTransactionIdAndEntryType"))return false;
            return null;
        });
        LedgerService ledger=new LedgerService(repository);UUID account=UUID.randomUUID(),tx=UUID.randomUUID();
        ledger.openingBalance(account,UUID.randomUUID(),new BigDecimal("100.00"));ledger.capture(account,tx,new BigDecimal("40.00"));
        assertEquals(new BigDecimal("60.00"),ledger.availableBalance(account));assertEquals(new BigDecimal("0.00"),sum(stored));
        ledger.reverse(account,tx,new BigDecimal("40.00"));assertEquals(new BigDecimal("100.00"),ledger.availableBalance(account));assertEquals(new BigDecimal("0.00"),sum(stored));
    }
    private BigDecimal sum(List<LedgerEntry> entries){return entries.stream().map(e->"DEBIT".equals(e.entryType)?e.amount:e.amount.negate()).reduce(BigDecimal.ZERO,BigDecimal::add);}
}
