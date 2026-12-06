# Project handoff — 6 December 2026

## Implemented and verified locally

Java 21 / Spring Boot 4.2 / PostgreSQL 17 reservation API. Product row locks,
globally unique idempotency keys, conflict-safe inserts, validation, Flyway and
Hibernate validation. Deadline-based expiry, bounded scheduler, transactional event
history, explicit retryable contention responses, Docker and GitHub Actions.

The suite now contains 20 real-PostgreSQL HTTP integration tests, including:
- 50 distinct one-unit requests against stock 10: exactly 10 created and 40 insufficient-stock conflicts.
- Same-key races with identical, different-quantity and different-product requests.
- Confirm/cancel and confirm/cancel/expiry races.
- Repeated and concurrent expiry releases exactly once.
- Deterministic before/at-deadline behaviour using an injected Clock.
- Rollback after stock write, after event insertion and failed expiry recovery.
- Real product-row lock timeout: 503 plus Retry-After, no key/stock mutation, successful same-key retry.

`./mvnw -B verify` passed 20 tests, zero failures/errors/skips on macOS arm64,
Java 21.0.7 and Docker Desktop. Maven Failsafe executes InventoryIT; `mvn test`
alone does not execute these correctness tests.

## Verification commands

```sh
./mvnw -B verify
docker compose up --build -d --wait
python3 scripts/smoke.py
docker compose down
```

Use the current GitHub Actions result for hosted CI status; a workflow file alone
is not evidence of a passing hosted run. CI additionally builds Compose and runs
the HTTP smoke script.

## Important semantics

Reserve deducts available stock. Confirmation does not deduct it again.
Cancel/expiry restore pending units once. At the exact deadline expiry wins.
Service commits expiry before the controller reports 409 RESERVATION_EXPIRED.
GET/retry observes persisted status and does not itself sweep overdue records.
Failed creations do not retain keys. Successful keys do not expire or become reusable.
V2 preserves V1 and backfills deadlines for old records without inventing history.
Event history is transactional application history, not an immutable compliance log.

## Read first

1. README.md: contract, architecture and limitations.
2. InventoryService.java: locks, transactions, replay and expiry.
3. Api.java: validation and post-commit expired response.
4. ReservationExpiry.java: bounded per-item transactions and retries.
5. InventoryIT.java: behaviour and race assertions.
6. docs/LEARNING.md: explanations and exercises.

## Boundaries

No Redis, Kafka, authentication, frontend or external deployment. Compose exposes
only loopback ports. Synthetic data and disposable example credentials only.
No production throughput, latency, uptime or real-customer claims.
AI-assisted implementation; the owner must understand the decisions before
presenting the project in interviews.
