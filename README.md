# Inventory Reservation API

[![Verify](https://github.com/TheDriverX/inventory-reservation-api/actions/workflows/verify.yml/badge.svg?branch=main)](https://github.com/TheDriverX/inventory-reservation-api/actions/workflows/verify.yml)

A synthetic portfolio project for practising entry-level Java backend interviews. Each reservation holds one product and a positive integer quantity. Products, reservations and stock changes live in one Spring application and one PostgreSQL database.

## What this demonstrates

- Stock safety through PostgreSQL product-row locks.
- Durable retries through a unique idempotency key.
- Conflicting-key rejection by comparing product and quantity.
- Exactly-once stock release for cancellation and expiry.
- Atomic rollback of stock, reservation and history writes.
- Deadline-aware lifecycle decisions under concurrent requests.

[CODE_MAP.md](CODE_MAP.md) maps these six rules to methods, migrations and exact tests.
[Mutation evidence](docs/TESTS_PROVE_RULES.md) records deliberately broken implementations and the failures that detected them.
[Learning guide](docs/LEARNING.md) includes explanations and a seven-day practice plan.

## Stack

Java 21, Spring Boot 4.2.0, Maven 3.9.12 through Wrapper 3.3.4, Spring MVC, JPA/Hibernate, Bean Validation, PostgreSQL 17, Flyway, JUnit and Testcontainers. The Spring Boot parent manages dependency versions.

Java 21 satisfies Boot's Java 17 minimum and Maven 3.9.12 satisfies its Maven 3.6.3 minimum. Boot 4 uses Jackson 3 and modular test support. Sources checked during implementation.

- [Official system requirements](https://docs.spring.io/spring-boot/system-requirements.html)
- [Managed dependencies](https://docs.spring.io/spring-boot/appendix/dependency-versions/coordinates.html)
- [Testcontainers PostgreSQL](https://java.testcontainers.org/modules/databases/postgres/)

## Architecture

```mermaid
flowchart LR
  Client[curl or HTTP client] --> API[Api controller and validation]
  API --> Service[InventoryService transaction boundary]
  Service --> JPA[EntityManager and PostgreSQL native insert]
  JPA --> DB[(PostgreSQL)]
  Flyway[Flyway migrations] --> DB
  Scheduler[Bounded expiry scheduler] --> Service
  Service --> Events[Transactional event history]
  Events --> DB
```

## Data and lifecycle

Products have UUID IDs, names, bigint available stock and creation/update timestamps. Reservations have UUID IDs, a product foreign key, integer quantity, status, a globally unique key and timestamps. API response records keep persistence internals out of responses. Flyway creates tables and constraints. Hibernate validates their mapping at startup.

```mermaid
stateDiagram-v2
  [*] --> PENDING
  PENDING --> CONFIRMED
  PENDING --> CANCELLED
  PENDING --> EXPIRED
```

Reserve subtracts available stock. Confirm leaves it unchanged. Cancel releases it once. Repeating the same terminal action returns 200 with the current reservation. Switching terminal states returns 409. At or after its deadline, a pending reservation is expired by confirm/cancel or a sweep, releasing stock once. See expiry semantics below.

## HTTP contract

All paths below start with /api/v1.

| Method | Path | Success |
| --- | --- | --- |
| POST | /products | 201 and Location |
| GET | /products/{id} | 200 |
| GET | /products?page=0&size=20 | 200, bounded page |
| POST | /reservations | 201 first creation, 200 replay, Location on both |
| GET | /reservations/{id} | 200 |
| GET | /reservations/{id}/events | 200, ordered lifecycle history |
| POST | /reservations/{id}/confirm | 200 |
| POST | /reservations/{id}/cancel | 200 |

Requests require JSON. Product fields are name and availableStock. Reservation fields are productId and quantity. UUIDs, integer ranges and bean constraints are validated. Unknown properties, fractional integers and malformed JSON are rejected. A key must match [A-Za-z0-9._:-]{1,128}.

Errors contain status, code and message. Invalid input or absent/invalid key returns 400. Missing resources return 404. Insufficient stock, a conflicting terminal action or key reuse for a different request returns 409. Unexpected failures return a generic 500. Stack traces and SQL are excluded from responses.

## Concurrency and idempotency

InventoryService methods execute inside Spring transactions at PostgreSQL's default READ COMMITTED isolation. Every stock mutation locks its product row first. Lifecycle operations then lock and refresh the reservation, observing the latest committed status after waiting. This serializes changes for one product and permits independent products to progress concurrently. It trades throughput on popular products for a short, explainable critical section. A conditional atomic stock update could instead check and decrement in one statement and use the affected-row count to detect insufficient stock. This implementation uses row locking so reservation transitions, stock release and expiry share one readable product-first locking pattern.

Creation claims the globally unique key using INSERT ... ON CONFLICT DO NOTHING. PostgreSQL waits for an uncommitted competing claim. A successful insert and stock deduction commit together. Insufficient stock or an exception rolls back both.

A duplicate claim leaves the transaction usable. A subsequent SELECT gets a new READ COMMITTED snapshot and reads the committed original. Matching product and quantity return its ID, timestamps and current status with 200. A different payload returns 409. A replay after cancellation returns CANCELLED and performs no deduction. Failed creation does not retain its key. Keys have no expiration.

No constraint exception is caught and queried through an aborted transaction. All claim resolution occurs in the same healthy transaction. The unique index enforces correctness across application instances. The cross-product key race test exercises competing inserts while holding different product locks.

The product-first lock order avoids a reservation/product lock inversion. There is no delete API or stock adjustment API. Lock waits are bounded at 10 seconds, transactions at 20 seconds and connection acquisition at 10 seconds. Database checks provide a second defence for nonnegative stock and positive quantity. Transient database contention returns 503 with Retry-After: 1; retry the same request and key. Unexpected failures remain generic 500s.

## Run locally

Install Java 21 and start Docker Desktop or a compatible Docker daemon. The example credentials are explicitly disposable. Compose reads .env automatically. A Java process uses the documented defaults or exported DB_URL, DB_USER and DB_PASSWORD environment variables.

```sh
test -f .env || cp .env.example .env
docker compose up -d --wait db
./mvnw spring-boot:run
```

Run the complete container setup with the multi-stage image.

```sh
docker compose up --build -d --wait
curl -fsS http://localhost:8080/actuator/health
docker compose down
```

Compose publishes ports 8080 and 5432 on loopback. The app waits for the database health check, then Flyway migrates and Hibernate validates before the application becomes healthy. Database data stays in the project-specific inventory_demo_data volume. Changing credentials after first initialization requires updating the existing database separately. Use fresh disposable project data for experiments.

## curl walkthrough

Requires curl and Python 3 for extracting IDs. Run against either startup mode.

```sh
BASE=http://localhost:8080/api/v1
KEY=$(python3 -c "import uuid; print(uuid.uuid4())")
PRODUCT=$(curl -fsS "$BASE/products" -H 'Content-Type: application/json' -d '{"name":"Synthetic notebook","availableStock":10}')
PID=$(printf '%s' "$PRODUCT" | python3 -c 'import json,sys; print(json.load(sys.stdin)["id"])')
curl -fsS "$BASE/products/$PID"
RESERVATION=$(curl -fsS "$BASE/reservations" -H 'Content-Type: application/json' -H "Idempotency-Key: $KEY" -d "{\"productId\":\"$PID\",\"quantity\":2}")
RID=$(printf '%s' "$RESERVATION" | python3 -c 'import json,sys; print(json.load(sys.stdin)["id"])')
curl -i "$BASE/reservations" -H 'Content-Type: application/json' -H "Idempotency-Key: $KEY" -d "{\"productId\":\"$PID\",\"quantity\":2}"
curl -fsS "$BASE/reservations/$RID"
curl -fsS -X POST "$BASE/reservations/$RID/cancel"
curl -fsS -X POST "$BASE/reservations/$RID/cancel"
curl -i -X POST "$BASE/reservations/$RID/confirm"
curl -fsS "$BASE/products/$PID"
```

The retry returns 200. Both cancellations return 200. Confirmation after cancellation returns 409. Stock finishes at 10. To demonstrate confirmation, create another reservation with demo-002 and confirm its ID.

## Copy-paste correctness walkthrough

Run the preceding curl walkthrough first so BASE, PID, RID and KEY are set. These commands illustrate sequential API contracts. Concurrent guarantees are exercised by InventoryIT.overselling, concurrentSameKey, concurrentKeyWithDifferentProducts, concurrentKeyWithDifferentQuantities and expiryConfirmCancelRace, linked through CODE_MAP.md.

```sh
# Same key and payload returns the original, now-cancelled reservation with 200.
curl -i "$BASE/reservations" -H 'Content-Type: application/json' -H "Idempotency-Key: $KEY" -d "{\"productId\":\"$PID\",\"quantity\":2}"

# Same key with a different quantity returns 409 KEY_REUSED.
curl -i "$BASE/reservations" -H 'Content-Type: application/json' -H "Idempotency-Key: $KEY" -d "{\"productId\":\"$PID\",\"quantity\":1}"

# A fresh request larger than available stock returns 409 INSUFFICIENT_STOCK.
FAIL_KEY=$(python3 -c "import uuid; print(uuid.uuid4())")
curl -i "$BASE/reservations" -H 'Content-Type: application/json' -H "Idempotency-Key: $FAIL_KEY" -d "{\"productId\":\"$PID\",\"quantity\":11}"
curl -fsS "$BASE/products/$PID"

# History contains one RESERVED and one CANCELLED event despite replays.
curl -fsS "$BASE/reservations/$RID/events"
```

Stock stays at 10. Run the executable packaged examples with python3 scripts/smoke.py.
Rollback and exact-deadline behaviour use test-only failures and an injected test clock. Their reproducible commands are in docs/TESTS_PROVE_RULES.md and CODE_MAP.md.

## Verification

```sh
./mvnw -B test
./mvnw -B verify
```

Surefire currently has zero unit-test methods. Failsafe runs 26 HTTP integration test methods in InventoryIT and one migration test method in MigrationIT during verify. One method may exercise several requests, scenarios and assertions. Those are not counted as separate tests. Docker is required. There is no H2 dependency or Docker-disabled test bypass. GitHub Actions runs the same verify command, builds and starts Compose, and runs the synthetic HTTP smoke script.

The suite covers validation, missing resources, deduction, insufficient-stock rollback, sequential replay, conflicting payloads, identical-key concurrency, cross-product uniqueness races, lifecycle replay, cancellation concurrency, confirm/cancel races and controlled rollback after a flushed stock change. The overselling test coordinates 50 workers outside database transactions, expects exactly ten 201 responses and forty INSUFFICIENT_STOCK 409 responses, then checks PostgreSQL stock and reservation counts. Worker futures and coordination waits are bounded. A 12-connection pool queues work without holding connections at the start barrier.

Local verification on macOS arm64, Oracle Java 21.0.7 and Docker Desktop 27.4.0 passed **27 PostgreSQL integration test methods**, with zero failures, errors or skips. This includes V1 upgrade coverage, direct constraints, bounded pagination, request-ID/error-log correlation and multi-batch expiry recovery. The independent review reran local verification. Hosted GitHub Actions passed 27 test methods at commit 4994a37903dc22faeccf1722c67d29b148b4b4f4, including the image build/start and smoke verification. Local review changes await approval to push and have no hosted run yet. [Passing hosted run](https://github.com/TheDriverX/inventory-reservation-api/actions/runs/47643444791). Full commands are recorded in HANDOFF.md.

## Limitations

Synthetic-data demo with no authentication or production-readiness claim. Scope excludes carts, warehouses, multi-product orders, payments and distributed services. Keys persist indefinitely. Operational alerting and authorization remain future work. Metrics reset on process restart. Offset pages can shift when concurrent inserts occur. A permanently failing earliest expiry batch can delay later records and requires investigation.

## Deadline-based expiry

Reservations include expiresAt. The default TTL is 15 minutes (RESERVATION_TTL=PT15M),
validated as positive and at most one day. Clock is injected, so tests advance time without sleeping.
At now >= expiresAt, confirmation or cancellation first expires a pending reservation and commits
the stock release. The controller then returns 409 RESERVATION_EXPIRED **after** that transaction.
Throwing that conflict inside the service transaction would incorrectly undo the stock release.
Confirmed/cancelled reservations remain terminal even after their original deadline.

A fixed-delay scheduler selects at most 100 due IDs, then calls a transactional service once per
reservation. Every worker locks product before reservation and refreshes the status. Competing
schedulers may select the same ID; only one performs the transition and releases stock. One failed
item is logged and retried on a later sweep without rolling back successful items.
The pending-expiry index bounds database scanning. This simple design can duplicate work across
instances; it prioritizes clarity over maximum throughput and does not claim distributed leadership.

GET and identical creation retries are observational: they return the currently persisted status.
An overdue PENDING record can remain visible until cleanup or a confirm/cancel action materializes
expiry. Until that happens, its units stay reserved. Expired keys remain bound to their original
request; create a new key for a genuinely new reservation.

## Transactional lifecycle history

GET /api/v1/reservations/{id}/events returns ordered RESERVED, CONFIRMED, CANCELLED or
EXPIRED events with timestamps. Events commit in the same transaction as stock/status updates.
Replays add no event. Failed transactions leave no event. A database uniqueness constraint prevents
duplicate event types per reservation, which is valid for this one-way lifecycle.
V2 adds expiry and history without editing the previously applied V1 migration. Historical V1
reservations receive deadlines, but historical lifecycle events are not invented or backfilled.
This is application lifecycle history, not a tamper-proof compliance log or an external message queue.

## Interview evidence

- Real PostgreSQL HTTP integration tests, including fifty competing one-unit requests against stock ten.
- Concurrent identical and conflicting idempotency payloads, including different products.
- Confirm/cancel/expiry races and exactly-once stock release.
- Rollback after stock deduction and after an event insert.
- Deterministic deadline tests and failed-expiry recovery.
- Real database lock timeout followed by successful retry with the same key.

These are correctness tests, not a throughput benchmark. No latency or production-scale claims are made.

## Reproducible packaged smoke check

```sh
docker compose up --build -d --wait
python3 scripts/smoke.py
docker compose down
```

The script creates synthetic records with a fresh key and checks health, replay, cancellation,
conflict handling, stock restoration, history, pagination, request IDs and metrics. It never deletes an existing database volume.
The API is unauthenticated and bound to loopback for local demonstration; do not expose it publicly
as an operational stock service. A public source repository is distinct from a public application deployment.

## Development and attribution

This learning project was developed with AI assistance. Its claims are backed by reproducible tests;
understanding and explaining the implementation remains the author's responsibility.

## Product pages and operational visibility

GET /api/v1/products defaults to page=0 and size=20. Page is bounded to 0–10000 and size to 1–100. Responses contain items, page, size and hasNext. Rows are ordered by createdAt then UUID, backed by the V3 index. Timestamps can tie, so the UUID tie-breaker is necessary. An empty page returns an empty items list. Invalid parameters return 400. Offset pagination is deterministic for unchanged data and does not provide a snapshot across requests during concurrent inserts.

Every handled HTTP response carries a fresh server-generated X-Request-ID. Client-supplied IDs are replaced. Unexpected-error logs include the same ID and exception type. Application logs omit request bodies, credentials and keys. The ID lives in MDC only for the request and is removed afterward.

Actuator exposes health and metrics on the local demo port. Inspect counters after exercising the API.

```sh
curl -fsS 'http://localhost:8080/api/v1/products?page=0&size=2'
curl -fsS http://localhost:8080/actuator/metrics/inventory.reservation.requests
curl -fsS http://localhost:8080/actuator/metrics/inventory.expiry.items
curl -fsS http://localhost:8080/actuator/metrics/inventory.expiry.sweeps
```

inventory.reservation.requests counts completed reservation HTTP attempts by operation (reserve, confirm, cancel) and HTTP status. Retries count as separate attempts. It records the HTTP result after the transactional service returns. inventory.expiry.items counts expired, unchanged and failed items after individual service calls. inventory.expiry.sweeps counts completed batches, including empty batches. Item metrics appear after the first attempted item. Counters reset at restart and use fixed labels without identifiers. Metrics are operational observations and are independent of the durable lifecycle history. The default in-memory registry requires no external monitoring service. [Actuator metrics documentation](https://docs.spring.io/spring-boot/reference/actuator/metrics.html)

scripts/smoke.py is the executable HTTP request collection. Each run uses new synthetic records and keys, preserves existing rows and verifies packaged responses. See docs/LEARNING.md for a seven-day practice plan and docs/CV_NOTES.md for factual project wording.

## Review status and maintenance

The branch CI badge reflects published main. Local review commits remain unpublished until owner approval. See HANDOFF.md for the distinction between hosted baseline and final local evidence.

TestRestTemplate and its configuration annotation are deprecated for removal since Boot 4.2. A RestTestClient migration would touch the shared HTTP helpers and response assertions across the integration suite. It remains a minor maintenance task to preserve the independently verified coverage in this focused review.

No project license has been selected. Owner approval is required before adding one. Maven wrapper license notices remain intact.
