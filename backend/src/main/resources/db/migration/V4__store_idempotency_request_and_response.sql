ALTER TABLE transactions ADD COLUMN request_fingerprint VARCHAR(64);
ALTER TABLE transactions ADD COLUMN idempotency_response TEXT;
