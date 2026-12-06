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

2. Add a paginated product listing. Use a stable ordering and test multiple pages against PostgreSQL.

3. Change the expiry batch size in a test and show that successive sweeps drain more due reservations than one batch can process.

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
