ALTER TABLE transactions
    ADD CONSTRAINT uq_transactions_id_customer_id UNIQUE (id, customer_id);

CREATE TABLE refunds (
    id UUID PRIMARY KEY,
    customer_id UUID NOT NULL REFERENCES customers(id),
    payment_id UUID NOT NULL,
    amount NUMERIC(19, 2) NOT NULL CHECK (amount > 0),
    status VARCHAR(20) NOT NULL CHECK (status IN ('PENDING', 'SUCCESS', 'FAILED')),
    idempotency_key VARCHAR(100) NOT NULL,
    request_fingerprint VARCHAR(64) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uq_refund_customer_idempotency UNIQUE (customer_id, idempotency_key),
    CONSTRAINT fk_refund_payment_owner
        FOREIGN KEY (payment_id, customer_id)
        REFERENCES transactions(id, customer_id)
);

CREATE INDEX idx_refunds_payment ON refunds(payment_id, created_at DESC);
CREATE INDEX idx_refunds_customer_time ON refunds(customer_id, created_at DESC);

ALTER TABLE ledger_entries
    ADD CONSTRAINT chk_ledger_entry_type CHECK (entry_type IN ('CREDIT', 'DEBIT'));

CREATE FUNCTION prevent_ledger_entry_mutation()
RETURNS trigger
LANGUAGE plpgsql
AS $$
BEGIN
    RAISE EXCEPTION 'ledger entries are immutable';
END;
$$;

CREATE TRIGGER trg_ledger_entries_immutable
BEFORE UPDATE OR DELETE ON ledger_entries
FOR EACH ROW EXECUTE FUNCTION prevent_ledger_entry_mutation();

INSERT INTO risk_rules (rule_key, enabled, threshold, explanation)
VALUES (
    'DIFFERENT_AMOUNTS',
    true,
    3,
    'Several distinct payment amounts were attempted in a short interval'
);
