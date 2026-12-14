package com.payshield;

import jakarta.persistence.LockModeType;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

interface CustomerRepository extends JpaRepository<Customer, UUID> {
    Optional<Customer> findByEmail(String email);
}

interface AccountRepository extends JpaRepository<Account, UUID> {
    Optional<Account> findByCustomerId(UUID customerId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select a from Account a where a.customerId = :customerId")
    Optional<Account> findByCustomerIdForUpdate(@Param("customerId") UUID customerId);
}

interface TransactionRepository extends JpaRepository<PaymentTransaction, UUID> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select t from PaymentTransaction t where t.id = :id")
    Optional<PaymentTransaction> findByIdForUpdate(@Param("id") UUID id);

    Optional<PaymentTransaction> findByCustomerIdAndIdempotencyKey(UUID customerId, String idempotencyKey);

    Page<PaymentTransaction> findByCustomerId(UUID customerId, Pageable pageable);

    Page<PaymentTransaction> findByStatus(TxStatus status, Pageable pageable);

    @Query("""
            select count(t)
            from PaymentTransaction t
            where t.customerId = :customerId
              and t.createdAt > :after
              and t.category <> 'OPENING'
            """)
    long countCustomerPaymentsSince(
            @Param("customerId") UUID customerId,
            @Param("after") Instant after);

    long countByCustomerIdAndStatusAndCreatedAtAfter(UUID customerId, TxStatus status, Instant after);

    long countByStatus(TxStatus status);

    long countByStatusAndRiskScoreGreaterThan(TxStatus status, int riskScore);

    @Query("select coalesce(sum(t.amount), 0.00) from PaymentTransaction t where t.status = :status")
    BigDecimal sumAmountsByStatus(@Param("status") TxStatus status);

    @Query("""
            select count(distinct t.amount)
            from PaymentTransaction t
            where t.customerId = :customerId
              and t.createdAt > :after
              and t.category <> 'OPENING'
            """)
    long countDistinctAmountsByCustomerSince(
            @Param("customerId") UUID customerId,
            @Param("after") Instant after);
}

interface LedgerRepository extends JpaRepository<LedgerEntry, UUID> {
    List<LedgerEntry> findByAccountId(UUID accountId);

    boolean existsByTransactionIdAndEntryType(UUID transactionId, String entryType);
}

interface RefundRepository extends JpaRepository<Refund, UUID> {
    Optional<Refund> findByCustomerIdAndIdempotencyKey(UUID customerId, String idempotencyKey);

    Page<Refund> findByCustomerId(UUID customerId, Pageable pageable);

    @Query("""
            select coalesce(sum(r.amount), 0.00)
            from Refund r
            where r.paymentId = :paymentId and r.status = :status
            """)
    BigDecimal sumByPaymentIdAndStatus(
            @Param("paymentId") UUID paymentId,
            @Param("status") RefundStatus status);

    long countByStatus(RefundStatus status);

    @Query("select coalesce(sum(r.amount), 0.00) from Refund r where r.status = :status")
    BigDecimal sumAmountsByStatus(@Param("status") RefundStatus status);
}

interface RiskRuleRepository extends JpaRepository<RiskRule, String> {}

interface AuditRepository extends JpaRepository<AuditLog, UUID> {
    List<AuditLog> findTop200ByOrderByCreatedAtDesc();
}
