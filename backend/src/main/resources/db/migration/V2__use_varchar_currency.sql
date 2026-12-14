ALTER TABLE accounts ALTER COLUMN currency TYPE VARCHAR(3) USING trim(currency);
ALTER TABLE transactions ALTER COLUMN currency TYPE VARCHAR(3) USING trim(currency);
