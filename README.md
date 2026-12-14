# PayShield

PayShield is a local payment authorization and transaction intelligence platform. It uses a Spring Boot modular monolith, PostgreSQL with Flyway, JWT authentication, and a React/Vite customer interface. The processor is a deterministic local simulator; it does not connect to payment networks.

## Run locally

Prerequisites: Docker Compose, Java 21, Maven, and Node.js 20 or newer.

1. Copy `.env.example` to `.env`, then set private `DATABASE_PASSWORD` and a `JWT_SECRET` of at least 32 characters. Optionally set `ADMIN_EMAIL` and `ADMIN_PASSWORD` (12 or more characters) to seed an administrator at startup.
2. Start PostgreSQL, the API, and the frontend with `docker compose up --build`.
3. Open http://localhost:5174. Swagger UI is at http://localhost:8081/swagger-ui/index.html. The database remains private to the Compose network. To run the frontend outside Docker on port 5173, set `CORS_ALLOWED_ORIGIN=http://localhost:5173` in `.env`, use `docker compose up -d db api`, then run `cd frontend && npm ci && npm run dev`.

Local database defaults are for development only. Customer registration creates a USD account with a synthetic $5,000 opening balance. Admin accounts are environment-seeded and can use `/api/admin/customers`, `/transactions`, `/risk-rules`, `/audit`, and `/analytics`.

## Payment simulator tokens

- `tok_test_approved`: processor approves; payment remains authorized until separately captured.
- `tok_test_declined`: processor declines.
- `tok_test_review`: processor sends the payment to manual review.

Payment requests include an `idempotencyKey`; repeat requests for the same customer return the original transaction. Customer transactions are scoped to the authenticated identity. Captures and reversals append balanced customer/platform ledger entries. Risk checks include configurable high-value, rapid-repeat, and high-risk category rules, plus repeated declines.

## API outline

- `POST /api/auth/register`, `POST /api/auth/login`
- `GET/PUT /api/profile`, `GET /api/account`, `GET /api/transactions`
- `POST /api/payments`, `POST /api/payments/{id}/capture`, `POST /api/payments/{id}/reverse`
- Admin API under `/api/admin` (requires `ADMIN` role)
- Health: `/actuator/health`; OpenAPI: `/v3/api-docs`

## Verification

Processor, risk engine, and ledger unit tests are in `backend/src/test`. Run `cd backend && mvn test`. Build the frontend with `cd frontend && npm ci && npm run build`. The pasted prompt was truncated during the risk engine section; this implementation covers the requirements available in the pasted text.
