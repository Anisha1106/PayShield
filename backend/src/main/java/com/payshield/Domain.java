package com.payshield;

import jakarta.persistence.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

enum Role { CUSTOMER, ADMIN }
enum TxStatus { PENDING, SUCCESS, FAILED, REFUNDED, REVIEW }
enum RefundStatus { PENDING, SUCCESS, FAILED }

@Entity @Table(name="customers") class Customer {
    @Id UUID id; @Column(nullable=false,unique=true) String email; @Column(name="password_hash",nullable=false) String passwordHash;
    @Column(name="full_name",nullable=false) String fullName; @Enumerated(EnumType.STRING) Role role;
    @Column(nullable=false) String status="ACTIVE"; @Column(name="created_at") Instant createdAt=Instant.now();
    protected Customer() {} Customer(String email,String hash,String name,Role role){this.id=UUID.randomUUID();this.email=email;this.passwordHash=hash;this.fullName=name;this.role=role;}
}
@Entity @Table(name="accounts") class Account {
    @Id UUID id; @Column(name="customer_id",unique=true) UUID customerId; String currency; String status="ACTIVE"; @Column(name="created_at") Instant createdAt=Instant.now();
    protected Account() {} Account(UUID owner,String currency){id=UUID.randomUUID();customerId=owner;this.currency=currency;}
}
@Entity @Table(name="transactions",uniqueConstraints=@UniqueConstraint(columnNames={"customer_id","idempotency_key"})) class PaymentTransaction {
    @Id UUID id; @Column(name="customer_id",nullable=false) UUID customerId; @Column(name="account_id",nullable=false) UUID accountId;
    @Column(nullable=false) String merchant; @Column(nullable=false,precision=19,scale=2) BigDecimal amount; @Column(nullable=false) String currency; @Column(nullable=false) String category;
    @Enumerated(EnumType.STRING) @Column(nullable=false) TxStatus status; @Column(name="idempotency_key",nullable=false) String idempotencyKey;
    @Column(name="request_fingerprint",length=64) String requestFingerprint;
    @Column(name="idempotency_response",columnDefinition="TEXT") String idempotencyResponse;
    @Column(name="processor_code") String processorCode; @Column(name="risk_score",nullable=false) int riskScore; @Column(name="risk_explanation",nullable=false) String riskExplanation=""; @Column(name="created_at") Instant createdAt=Instant.now();
    protected PaymentTransaction() {} PaymentTransaction(UUID customer,UUID account,String merchant,BigDecimal amount,String currency,String category,String key){id=UUID.randomUUID();customerId=customer;accountId=account;this.merchant=merchant;this.amount=amount;this.currency=currency;this.category=category;idempotencyKey=key;status=TxStatus.PENDING;}
}
@Entity @Table(name="ledger_entries") class LedgerEntry {
    @Id UUID id=UUID.randomUUID(); @Column(name="account_id") UUID accountId; @Column(name="transaction_id") UUID transactionId; @Column(name="entry_type") String entryType; @Column(precision=19,scale=2) BigDecimal amount; @Column(name="created_at") Instant createdAt=Instant.now();
    protected LedgerEntry() {} LedgerEntry(UUID account,UUID tx,String type,BigDecimal amount){accountId=account;transactionId=tx;entryType=type;this.amount=amount;}
}
@Entity @Table(name="risk_rules") class RiskRule { @Id @Column(name="rule_key") String ruleKey; boolean enabled; BigDecimal threshold; String explanation; protected RiskRule(){} }
@Entity @Table(name="audit_logs") class AuditLog { @Id UUID id=UUID.randomUUID(); @Column(name="actor_id") UUID actorId; String action; @Column(name="target_id") UUID targetId; String details; @Column(name="created_at") Instant createdAt=Instant.now(); protected AuditLog(){} AuditLog(UUID actor,String action,UUID target,String details){actorId=actor;this.action=action;targetId=target;this.details=details;} }
@Entity
@Table(name = "refunds", uniqueConstraints = @UniqueConstraint(columnNames = {"customer_id", "idempotency_key"}))
class Refund {
    @Id
    UUID id;

    @Column(name = "customer_id", nullable = false)
    UUID customerId;

    @Column(name = "payment_id", nullable = false)
    UUID paymentId;

    @Column(nullable = false, precision = 19, scale = 2)
    BigDecimal amount;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    RefundStatus status;

    @Column(name = "idempotency_key", nullable = false, length = 100)
    String idempotencyKey;

    @Column(name = "request_fingerprint", nullable = false, length = 64)
    String requestFingerprint;

    @Column(name = "created_at", nullable = false)
    Instant createdAt = Instant.now();

    protected Refund() {}

    Refund(UUID customerId, UUID paymentId, BigDecimal amount, String idempotencyKey, String requestFingerprint) {
        this.id = UUID.randomUUID();
        this.customerId = customerId;
        this.paymentId = paymentId;
        this.amount = amount;
        this.idempotencyKey = idempotencyKey;
        this.requestFingerprint = requestFingerprint;
        this.status = RefundStatus.SUCCESS;
    }
}
