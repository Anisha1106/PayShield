# PayShield

PayShield is an educational payment-processing simulation. Customers can create an account, submit local test payments, review transaction history, and request refunds. A deterministic rules engine highlights activity for administrator review. The system does not connect to a payment network or process real money.

## Problem and scope

Payment backends must handle retries, concurrent requests, balance consistency, authorization, refunds, and auditability. PayShield demonstrates these concepts in a single Spring Boot application backed by PostgreSQL. It is not a real banking system and is not production-certified.

The local simulator accepts only test tokens. Do not enter real payment card numbers, CVVs, bank credentials, or other financial secrets.

## Features

- Customer registration and login with BCrypt password hashing and JWT authentication.
- Customer-scoped profile, account, balance, transaction, and refund-history endpoints.
- Simulated payment authorization, capture, cancellation, and partial/full refunds.
- Database-enforced payment and refund idempotency, with account/payment row locking.
- Append-only double-entry ledger with balanced debit and credit entries.
- Explainable risk scores, review queue, administrator decisions, and audit logs.
- Paginated and sortable customer/admin transaction and refund history.
- PostgreSQL schema managed by Flyway; OpenAPI/Swagger documentation.
- Responsive React interface, Docker Compose, and GitHub Actions CI.

## Technology

- Java 25, Spring Boot 3.5, Maven
- Spring Security, JWT, Spring Data JPA/Hibernate
- PostgreSQL 16 and Flyway
- React 18 and Vite
- JUnit 5, Mockito, PostgreSQL-backed integration tests
- Docker Compose, GitHub Actions

## Architecture

```mermaid
flowchart LR
    Browser[React UI] -->|REST + JWT| Controllers[Spring REST controllers]
    Controllers --> Security[Spring Security and JWT filter]
    Controllers --> Services[Payment, ledger, risk and admin logic]
    Services --> Processor[Local payment simulator]
    Services --> Repositories[Spring Data JPA]
    Repositories --> PostgreSQL[(PostgreSQL)]
    Services --> Audit[Audit records]
```

The backend is a modular monolith. Controllers handle HTTP and DTO validation; business operations execute in transactional service/controller methods; JPA repositories persist the data. PostgreSQL row locks and unique constraints complement `@Transactional`: the account lock serializes balance-sensitive payment operations, and the unique key is the final database guard against duplicate requests.

## Data model

```mermaid
erDiagram
    CUSTOMERS ||--|| ACCOUNTS : owns
    CUSTOMERS ||--o{ TRANSACTIONS : initiates
    ACCOUNTS ||--o{ TRANSACTIONS : pays
    TRANSACTIONS ||--o{ REFUNDS : refunded_by
    TRANSACTIONS ||--o{ LEDGER_ENTRIES : records
    ACCOUNTS ||--o{ LEDGER_ENTRIES : posts_to
    CUSTOMERS ||--o{ REFUNDS : requests
    CUSTOMERS ||--o{ AUDIT_LOGS : acts

    CUSTOMERS {
        uuid id PK
        string email UK
        string password_hash
        string role
        string status
    }
    ACCOUNTS {
        uuid id PK
        uuid customer_id FK
        string currency
        string status
    }
    TRANSACTIONS {
        uuid id PK
        uuid customer_id FK
        uuid account_id FK
        decimal amount
        string status
        string idempotency_key
        string request_fingerprint
    }
    REFUNDS {
        uuid id PK
        uuid customer_id FK
        uuid payment_id FK
        decimal amount
        string status
        string idempotency_key
    }
    LEDGER_ENTRIES {
        uuid id PK
        uuid account_id FK
        uuid transaction_id FK
        string entry_type
        decimal amount
    }
    RISK_RULES {
        string rule_key PK
        boolean enabled
        decimal threshold
    }
    AUDIT_LOGS {
        uuid id PK
        uuid actor_id
        uuid target_id
        string action
    }
```

All monetary fields use PostgreSQL `NUMERIC(19,2)` and Java `BigDecimal`. Flyway migrations define schema constraints, indexes, refund ownership, and a database trigger that prevents updates/deletes of ledger entries.

## Payment workflow

```mermaid
sequenceDiagram
    participant C as Customer
    participant A as Spring API
    participant D as PostgreSQL
    participant P as Local simulator
    C->>A: POST /api/payments + Idempotency-Key
    A->>D: Lock account; look up customer/key
    alt Existing key and same request
        D-->>A: Original transaction and saved response
        A-->>C: Original response
    else New request
        A->>D: Check ledger balance and risk signals
        A->>P: Authorize test token (unless held for review)
        A->>D: Save transaction, request fingerprint and audit
        A-->>C: PENDING, FAILED, or REVIEW
    end
    C->>A: POST /api/payments/{id}/capture
    A->>D: Lock transaction and account; re-check balance
    A->>D: Atomically mark SUCCESS and post balanced ledger entries
    A-->>C: Captured payment response
```

An approved authorization is `PENDING`; capture records the actual simulated transfer and changes it to `SUCCESS`. Processor declines and insufficient funds are persisted as `FAILED` without ledger entries. Risk rules can place an item in `REVIEW`. Administrator approval returns it to `PENDING`; it still requires capture. Refunds append compensating ledger entries; historical entries are not edited.

## Idempotency and concurrency

`POST /api/payments` requires an `Idempotency-Key` (1–100 characters), scoped to the authenticated customer. PayShield stores the key, a SHA-256 fingerprint of normalized request fields, and the initial response snapshot. It does not store the simulator token. A retry with the same key and payload returns the original response; changing the payload with that key returns HTTP 409.

The account row is pessimistically locked during payment initiation and capture, so parallel operations for one account perform the balance check in sequence. A database unique constraint on `(customer_id, idempotency_key)` is a second line of defense. Refunds use the same retry rule and are serialized by locking the original payment row. These controls matter in addition to the database transaction: a transaction alone does not prevent two requests from both reading the same available balance.

## Ledger and balance

Each transfer has debit and credit entries tied to its transaction reference. A capture debits the customer account and credits the platform account; a refund credits the customer and debits the platform. For each completed movement, total debits equal total credits. The database rejects ledger updates and deletes.

The **ledger** is the history of balance-changing entries. The **account balance** is a derived value: sum of credits minus debits for that account. PayShield does not overwrite a stored balance counter, which keeps the calculation traceable to its entries.

## Fraud detection

The rules are configurable by administrators and return a numeric risk score plus explanations. Current defaults are seeded by Flyway:

| Rule | Default condition | Score |
|---|---|---:|
| High value | Amount greater than USD 1,000 | +40 |
| High-risk category | Gambling, crypto, or money transfer | +35 |
| Rapid repeat | At least 3 earlier transactions in 60 seconds | +30 |
| Unusual frequency | At least 10 earlier transactions in 24 hours | +25 |
| Repeated declines | At least 3 failed transactions in one hour | +30 |
| Different amounts | At least 3 distinct amounts in 10 minutes | +25 |

The configured suspicious-pattern rule can add 25 more points when multiple signals reach its threshold. A score of 70 or higher is held for review; a lower score may also require review if the processor approves but the risk score is at least 40. A rule signal is not a claim that a customer committed fraud. Admin decisions are audited.

## API

Protected endpoints require `Authorization: Bearer <JWT>`. Registration assigns the `CUSTOMER` role; administrator accounts are seeded through environment variables. Customer ownership is derived from the verified JWT subject, never from a customer ID submitted by the browser. Missing/invalid authentication returns HTTP 401; insufficient role returns HTTP 403. Request validation errors return HTTP 400; conflicting idempotency keys and invalid state transitions return HTTP 409.

Registration, payment initiation, and refund creation return HTTP 201. Reads and state transitions return HTTP 200. A request can create a payment resource whose business outcome is `FAILED` or `REVIEW`; that outcome is represented in the response body rather than as an HTTP server error. Other common responses are 400 for invalid input, 401 for missing/invalid JWT, 403 for insufficient role, 404 for an unknown or non-owned customer resource, and 409 for conflicting idempotency/state.

| Method | Endpoint | Access | Purpose |
|---|---|---|---|
| `POST` | `/api/auth/register` | Public | Create customer/account and issue JWT |
| `POST` | `/api/auth/login` | Public | Authenticate and issue JWT |
| `GET`, `PUT` | `/api/profile` | Customer | Read/update permitted profile fields |
| `GET` | `/api/account`, `/api/account/balance` | Customer | Read account and derived balance |
| `GET` | `/api/transactions` | Customer | Paginated/sortable transaction history |
| `GET` | `/api/transactions/{id}` | Customer | Read an owned transaction |
| `GET` | `/api/payments` | Customer | Paginated/sortable payment history |
| `POST` | `/api/payments` | Customer | Authorize; requires `Idempotency-Key` |
| `GET` | `/api/payments/{id}` | Customer | Read an owned payment |
| `POST` | `/api/payments/{id}/capture` | Customer | Capture pending payment |
| `POST` | `/api/payments/{id}/reverse` | Customer | Cancel pending payment or refund remaining amount |
| `POST` | `/api/payments/{id}/refund` | Customer | Request partial/full refund; amount body and `Idempotency-Key` required |
| `GET` | `/api/refunds` | Customer | Paginated refund history |
| `GET` | `/api/admin/dashboard` | Admin | Aggregate customer, payment, refund and volume totals |
| `GET` | `/api/admin/customers` | Admin | Paginated, limited customer summaries (no email/name) |
| `GET` | `/api/admin/transactions` | Admin | Paginated transaction list |
| `GET` | `/api/admin/transactions/{id}` | Admin | Read transaction details |
| `GET` | `/api/admin/fraud-alerts` | Admin | Paginated review queue |
| `POST` | `/api/admin/transactions/{id}/decision` | Admin | Approve or decline review |
| `GET` | `/api/admin/refunds` | Admin | Paginated refund records |
| `GET` | `/api/admin/risk-rules` | Admin | Read fraud rules |
| `PUT` | `/api/admin/risk-rules/{key}` | Admin | Update fraud rule |
| `GET` | `/api/admin/audit` | Admin | Read recent audit events |
| `GET` | `/actuator/health` | Public | Health status |
| `GET` | `/swagger-ui/index.html` | Public | Swagger UI |

Pagination parameters: `page` (zero-based), `size` (1–100), `sort` (`createdAt`, `amount`, or `status`), and `direction` (`ASC`/`DESC`). OpenAPI JSON is at `/v3/api-docs`.

## Local setup

Prerequisites: Docker Compose, Java 25, Maven, and Node.js 20+.

1. Copy `.env.example` to `.env`.
2. Set `DATABASE_PASSWORD` and a private random `JWT_SECRET` of at least 32 bytes. Optionally set `ADMIN_EMAIL` and `ADMIN_PASSWORD` (at least 12 characters) to seed an administrator.
3. Start the stack: `docker compose up --build -d`.
4. Open the UI at `http://localhost:5174`, API at `http://localhost:8081`, and Swagger UI at `http://localhost:8081/swagger-ui/index.html`.
5. Stop services with `docker compose down`. The named PostgreSQL volume persists; `docker compose down -v` deletes local database data.

The database is private to the Compose network. Compose health checks wait for PostgreSQL and the API. Configuration variables are read from `.env` by Compose; `.env` is ignored by Git.

| Variable | Purpose |
|---|---|
| `DATABASE_URL` | JDBC URL (Compose sets the internal `db` host) |
| `DATABASE_USER`, `DATABASE_PASSWORD` | PostgreSQL credentials |
| `JWT_SECRET` | HMAC signing secret; no default is provided |
| `CORS_ALLOWED_ORIGIN` | Allowed frontend origin |
| `ADMIN_EMAIL`, `ADMIN_PASSWORD` | Optional administrator seed credentials |
| `API_PORT`, `FRONTEND_PORT` | Host ports; defaults 8081 and 5174 |

## Simulator tokens

- `tok_test_approved`: authorize to `PENDING`; capture separately to complete.
- `tok_test_declined`: creates a `FAILED` transaction.
- `tok_test_review`: places the payment in `REVIEW`.

These are synthetic local values, not payment credentials.

## Screenshots

Captured from the running local application. These screens contain no customer data.

### Sign in

[Open the full-size sign-in screenshot](./docs/payshield-login.png)

![PayShield sign-in screen](./docs/payshield-login.png)

### Create account

[Open the full-size registration screenshot](./docs/payshield-registration.png)

![PayShield registration screen](./docs/payshield-registration.png)

## Testing

Run unit tests and frontend checks:

```sh
export JAVA_HOME=/path/to/jdk-25
mvn -f backend/pom.xml test
cd frontend
npm ci
npm test
npm run build
```

PostgreSQL integration tests exercise HTTP authentication, concurrent idempotent requests, refund persistence, rollback, and ledger immutability. They are enabled in CI with a PostgreSQL 16 service:

```sh
mvn -f backend/pom.xml test -Dpayshield.integration=true
```

For local integration tests, provide `DATABASE_URL`, `DATABASE_USER`, `DATABASE_PASSWORD`, and `JWT_SECRET` for a disposable PostgreSQL database before running the command.

## Limitations and future work

- This is a local simulation; no external payment gateway or real funds are involved.
- JWTs expire after 60 minutes. Browser sign-out clears tab-scoped storage, but a copied token remains valid until expiry; there is no refresh or revocation store.
- The simulator supports a small fixed token set. Fraud rules are deterministic heuristics, not fraud verdicts.
- The UI is intentionally compact and does not replace a production account-security or customer-support workflow.
- Possible future work includes richer transaction/refund detail views, controlled token revocation, stronger integration coverage for more failure cases, and additional accessibility review.
