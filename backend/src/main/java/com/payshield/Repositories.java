package com.payshield;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import jakarta.persistence.LockModeType;
import java.util.*;

interface CustomerRepository extends JpaRepository<Customer,UUID>{Optional<Customer> findByEmail(String email);}
interface AccountRepository extends JpaRepository<Account,UUID>{Optional<Account> findByCustomerId(UUID customerId);@Lock(LockModeType.PESSIMISTIC_WRITE) @org.springframework.data.jpa.repository.Query("select a from Account a where a.customerId=:customerId") Optional<Account> findByCustomerIdForUpdate(java.util.UUID customerId);}
interface TransactionRepository extends JpaRepository<PaymentTransaction,UUID>{@Lock(LockModeType.PESSIMISTIC_WRITE) @org.springframework.data.jpa.repository.Query("select t from PaymentTransaction t where t.id=:id") Optional<PaymentTransaction> findByIdForUpdate(UUID id);Optional<PaymentTransaction> findByCustomerIdAndIdempotencyKey(UUID customer,String key);List<PaymentTransaction> findTop50ByCustomerIdOrderByCreatedAtDesc(UUID customer);List<PaymentTransaction> findTop200ByOrderByCreatedAtDesc();long countByCustomerIdAndCreatedAtAfter(UUID customer,java.time.Instant after);long countByCustomerIdAndStatusAndCreatedAtAfter(UUID customer,TxStatus status,java.time.Instant after);}
interface LedgerRepository extends JpaRepository<LedgerEntry,UUID>{List<LedgerEntry> findByAccountId(UUID accountId);boolean existsByTransactionIdAndEntryType(UUID tx,String type);}
interface RiskRuleRepository extends JpaRepository<RiskRule,String>{}
interface AuditRepository extends JpaRepository<AuditLog,UUID>{List<AuditLog> findTop200ByOrderByCreatedAtDesc();}
