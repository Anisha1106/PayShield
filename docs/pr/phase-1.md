# Phase 1: baseline hardening

## Summary

This phase fixes portable Docker volume configuration while preserving the existing local database, establishes a uniform API error payload, ensures Maven test reports are retained by CI, documents editor defaults, and removes prompt-origin wording from the README. The existing frontend already reads `response.data.message`, so its display path was retained and verified against an invalid login response.

## Validation

- `mvn -Dmaven.repo.local=/private/tmp/payshield-m2 -f backend/pom.xml test`
- `cd frontend && npm ci && npm run build`
- `docker compose config`
- `docker compose up --build -d`
- `curl -fsS http://localhost:8081/actuator/health`
- Submit an invalid login and verify the UI displays `Invalid email or password`.

## Known follow-up

Phase 1 is not fully closed: `.editorconfig` is present, but all existing Java source and test files still need the requested manual standard formatting. Only the newly written error-handling Java files are formatted. Frontend automated tests and broader end-to-end scenarios are deferred to later phases. Verify CI artifact retention in GitHub Actions after pushing this branch.

## Requirement and evidence

| Requirement | Implementation | Evidence |
|---|---|---|
| D1: portable Docker volume | Compose-managed `payshield-data`; copied the existing database contents into the Compose-created volume | `docker compose config` resolves it to `payshield_payshield-data`; containers restart healthy |
| D2: keep `.env` private | `.env` is ignored, untracked, and mode 600; local placeholder credentials replaced with random secrets | `git check-ignore -v .env`; `git ls-files .env` has no match |
| D3: remove AI-origin wording | Removed the pasted-prompt caveat from README | `rg -n 'pasted prompt|requirements available in the pasted text' README.md` has no matches |
| D4: stable error contract | `ApiError` includes timestamp, status, error, message, and optional details | Bad login returned HTTP 401 with `message: Invalid email or password`; frontend already renders `message` |
| D16: retain backend reports | CI uploads Surefire reports with `if: always()` | Workflow YAML reviewed; actual hosted artifact retention awaits a GitHub Actions run |
| Editor defaults | Added `.editorconfig` | File is present at repository root |

## Executed checks and output

- `mvn -Dmaven.repo.local=/private/tmp/payshield-m2 -f backend/pom.xml test` — `Tests run: 8, Failures: 0, Errors: 0, Skipped: 0`; `BUILD SUCCESS`.
- `cd frontend && npm ci && npm run build` — `found 0 vulnerabilities`; Vite build completed successfully.
- `docker compose config && docker compose up --build -d` — configuration resolved and images built; all services started.
- `curl -fsS http://localhost:8081/actuator/health` — `{"status":"UP"}`.
- Invalid login POST to `/api/auth/login` — `HTTP 401`; JSON message `Invalid email or password`.

## Design decision

The local database uses a Compose-managed named volume whose name follows the project name. That keeps the data across restarts while allowing another checkout/project name to create its own volume without referring to this machine's former folder name.
