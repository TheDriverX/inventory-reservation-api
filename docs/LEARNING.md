# Learning guide

Start with the migration, then the service and its integration tests. The project uses a small controller/service/persistence structure. EntityManager is the JPA persistence API, so a separate repository wrapper would add little here.

## Transactions

A transaction groups database writes into one outcome. InventoryService.reserve claims the key and deducts stock in a single transaction. Returning from the service crosses Spring's proxy, which commits before the controller constructs its response. A runtime exception causes rollback. Even a flushed SQL update remains reversible until commit.

Read InventoryService.java and rollbackAfterStockWrite in InventoryIT.java. The test spy throws after em.flush has written the stock change. A separate HTTP request sees 500, while direct PostgreSQL queries verify the original stock and no reservation. A retry can claim the same key.

## Locking

Two readers can both see ten units. A later check in Java alone cannot prevent both spending those units. PESSIMISTIC_WRITE obtains a PostgreSQL row lock, held until transaction completion. The next stock-changing request waits and then sees the committed stock.

Every mutation locks product before reservation. transition initially reads the reservation to discover its product, then locks the product and refreshes the reservation with a lock. The refresh matters because the first read may have preceded another request's commit. The lifecycle decision uses the refreshed status.

A product lock also serializes operations on separate reservations for that product. This is a deliberate simplicity/throughput trade-off. Read transition and the overselling, confirmCancelRace and concurrentCancellationRestoresOnce tests.

## Idempotency

A client may lose a successful HTTP response. Retrying with the same key and payload returns the original reservation with 200. The first request returns 201. Stock changes once. A key with different product or quantity returns 409. The original reservation's current state is returned, including a later cancellation.

The unique key in V1__inventory.sql enforces this across processes. A preliminary SELECT alone cannot enforce uniqueness because two transactions could both see no row. reserve uses PostgreSQL ON CONFLICT DO NOTHING. A competing insert waits for the first transaction. After the winner commits, the loser reads the original using a fresh READ COMMITTED statement snapshot. If the winner rolls back, the waiting insert can succeed.

A regular unique constraint violation aborts a PostgreSQL transaction. Catching it and querying in the same transaction would fail. This implementation uses a conflict-safe SQL statement that keeps the transaction usable. Read concurrentKeyWithDifferentProducts, which reaches this case with different product locks.

## File map

| File | What to understand |
| --- | --- |
| src/main/resources/db/migration/V1__inventory.sql | Checks, foreign key and unique key |
| src/main/java/dev/learning/inventory/InventoryService.java | Transactions, lock order, stock rules and key claim |
| src/main/java/dev/learning/inventory/Api.java | Validated request records, response contract and safe errors |
| src/main/java/dev/learning/inventory/Product.java | Product persistence mapping |
| src/main/java/dev/learning/inventory/Reservation.java | Reservation persistence mapping and statuses |
| src/test/java/dev/learning/inventory/InventoryIT.java | Real HTTP and PostgreSQL correctness checks |
| pom.xml | Boot dependency management and Failsafe execution |
| compose.yaml | Local database and app startup dependencies |

## Ten interview questions

1. Why use a transaction for reservation creation?

   The key claim and stock deduction must both commit or both roll back. Otherwise a failure could leave missing stock or an unusable reservation.

2. Why does checking stock in Java need a database lock?

   Multiple requests can read the same stock. The product row lock serializes the check and deduction across all application instances.

3. What does available stock mean?

   Units that have no pending or confirmed reservation. Reserve subtracts, confirm leaves it unchanged, and pending cancellation restores it.

4. Why is cancellation safe to retry?

   The service locks and refreshes the reservation, checks its terminal state, and restores stock only for PENDING to CANCELLED.

5. What happens when confirm and cancel race?

   Both require the product lock. The first commits a terminal status. The second refreshes it and receives 409 for a conflicting transition.

6. Is an idempotency key just a cache key?

   Here it is a durable unique database attribute tied to the product and quantity. It survives application restarts and is committed with stock.

7. How does this code avoid querying an aborted transaction?

   ON CONFLICT DO NOTHING handles a duplicate without raising a unique violation. The following SELECT runs in the same healthy transaction.

8. Does flush commit?

   No. Flush sends SQL to PostgreSQL. rollbackAfterStockWrite proves those writes disappear when the surrounding transaction fails.

9. Why test with PostgreSQL instead of H2?

   The implementation depends on PostgreSQL conflict handling, transaction snapshots and row locking. Tests need those exact behaviours.

10. How does the overselling test avoid a connection-pool deadlock?

    Fifty workers wait before sending HTTP requests. They acquire no connection at the latch. The twelve-connection pool then processes queued work. Futures have deadlines, unexpected outcomes fail assertions and the executor is shut down.

## Three exercises

1. Add a maximum reservable quantity business rule. Decide its error response and add an HTTP integration test proving stock stays unchanged on rejection.

2. Extend the product listing with an optional name prefix. Keep its ordering and page limits, and test it against PostgreSQL.

3. Add an expiry backlog gauge. Use a bounded query and explain how you would investigate a permanently failing earliest batch.

## Added design decisions: expiry, history and retries

Read ReservationExpiry.java, TimeConfiguration.java, InventoryService.expireLocked and Api.transitionView.

- Clock makes exact-deadline behaviour testable. Sleeping would make those tests slow and unreliable.
- An expiry release must commit before HTTP 409 is reported. Api.transitionView runs after the service transaction.
- The scheduler is deliberately outside a transaction; each service.expire call owns its transaction.
- Product-first locking and refreshing the reservation make competing expiry workers harmless.
- Lifecycle events are rows in the same database transaction. A failed request cannot leave a misleading success event.
- TransientDataAccessException maps to 503 plus Retry-After. The caller retains its original key for a safe retry.
- GET does not mutate an overdue record. Explain the difference between a deadline and delayed stock cleanup.
- Testcontainers verifies PostgreSQL behaviour; the 50-worker test verifies a specific correctness scenario, not production capacity.

Ask yourself: why can throwing a runtime exception after releasing stock undo the release? Why are timestamps alone insufficient to stop two workers releasing the same stock? Why is this event history not a Kafka replacement?


## Observability and pagination

RequestObservability generates X-Request-ID, puts it in MDC and clears it in finally. Errors logs that same value for unexpected exceptions. The response ID lets you find the corresponding log line without collecting the body or key. The requestIdsAndOutcomeMetricsCoverErrorsAndSuccess test checks header replacement, error correlation and counter increments. Counter assertions wait for the filter to finish with a bounded condition.

Metrics count attempts, so a successful creation and its replay are two HTTP observations. Lifecycle events describe committed business changes, so the same pair produces one RESERVED event. Labels have fixed vocabularies to prevent unbounded metric cardinality.

InventoryService.products orders by createdAt and id, reads size+1 rows and uses the extra row for hasNext. This avoids a separate count query. Api validates bounded page/size values before the service executes. paginationIsBoundedAndDeterministic fixes the clock so every timestamp ties and checks database UUID ordering across pages. Offset pagination can shift during concurrent inserts.

MigrationIT creates the V1 schema, seeds pending and terminal reservations, then applies later migrations. It verifies stock preservation, the fixed 15-minute historical deadline backfill and empty historical event rows. New reservations use configured TTL. Historical V1 deadlines use the migration's fixed policy.

## Seven-day reading and practice plan

1. Run Compose and scripts/smoke.py. Read Api.java and the README endpoint table. Explain every status returned by the walkthrough.
2. Read V1, V2 and V3 migrations with Product.java and Reservation.java. Use PostgreSQL queries to inspect synthetic rows and constraints.
3. Read InventoryService.reserve and the idempotency race tests. Draw two concurrent transactions and explain when ON CONFLICT waits.
4. Read transition and expireLocked. Walk through the exact-deadline case and explain why the controller raises the expired conflict after the service returns.
5. Run rollbackAfterStockWrite, failureAfterEventInsertRollsBackEverything and boundedBatchesContinueAfterPartialFailure. Explain flush versus commit and why one failed scheduler item cannot undo successful items.
6. Read RequestObservability, metrics checks and paginationIsBoundedAndDeterministic. Match a response ID to a log line, inspect counters and explain stable sorting.
7. Run the complete verification command and the smoke script. Practise the ten interview answers, demonstrate stock conservation in PostgreSQL and implement one small exercise without copying the solution.

Additional interview prompts

- Why are counters different from transactionally stored events? Counters track attempts and can reset. Event rows describe committed transitions and roll back with stock changes.
- Why is createdAt alone insufficient for pagination? Several rows can share the same timestamp. UUID supplies a deterministic tie-breaker.
- What happens if one scheduler item keeps failing? Other items in its selected batch can commit. A full batch of persistent failures can delay later rows, requiring investigation.
