# Six rules in the code

Paths below are relative to the repository root. Tests live in src/test/java/dev/learning/inventory/InventoryIT.java unless specified otherwise.

| Rule | File, class and method | Database support | Exact test methods | Plain-English explanation |
| --- | --- | --- | --- | --- |
| Stock safety | src/main/java/dev/learning/inventory/InventoryService.java, InventoryService.reserve | V1__inventory.sql, products.available_stock >= 0 and reservations.quantity > 0 | overselling, insufficientStockRollsBackClaim, databaseConstraintsRejectInvalidWrites | Lock the product before checking and deducting. Fifty workers share stock ten. Persisted available plus reserved units must still equal ten. The nonnegative check alone cannot prevent lost updates. |
| Retry safety | InventoryService.java, InventoryService.reserve | V1__inventory.sql, reservations_key_unique | reserveAndReplay, concurrentSameKey | The unique key decides which insert wins. ON CONFLICT DO NOTHING leaves the losing transaction usable so it can read the original reservation. First creation returns 201 and replay returns 200. |
| Conflicting-key rejection | InventoryService.java, InventoryService.reserve, duplicate-claim branch | V1__inventory.sql, reservations_key_unique | reserveAndReplay, concurrentKeyWithDifferentProducts, concurrentKeyWithDifferentQuantities | Compare the existing product and quantity before returning a replay. Changed input gets 409 and no additional deduction. |
| Exactly-once release | InventoryService.java, InventoryService.transition and expireLocked | V2__expiry_and_events.sql, status check and reservation_event_unique | lifecycle, concurrentCancellationRestoresOnce, concurrentExpiryWorkersReleaseOnce, overlappingSweepsConserveStockAndEvents | Refresh under product-then-reservation locks. A terminal replay returns before release. Only PENDING can release units. Event uniqueness is an additional protection for history. |
| Transaction rollback | InventoryService.java, class-level @Transactional, reserve, afterStockDeduction and event | V1 reservation/product tables and V2 reservation_events share one database transaction | rollbackAfterStockWrite, failureAfterEventInsertRollsBackEverything, failedExpiryCanBeRetriedWithoutLosingStock, boundedBatchesContinueAfterPartialFailure | A flushed stock write or inserted event is still reversible until commit. Each scheduler item has a separate service transaction, so one failure leaves successful items committed. |
| Expiry/lifecycle races | InventoryService.java, transition, expire and expireLocked; Api.java, Api.transitionView; ReservationExpiry.java, sweep | V2 expires_at and reservations_expiry_idx | confirmAtDeadlineExpiresBeforeScheduler, confirmBeforeDeadlineRemainsConfirmed, expiryConfirmCancelRace, confirmCancelRace, overdueReadsAndRetriesObservePersistedState | At now >= expiresAt, a pending reservation becomes expired. The service commits release before the controller reports 409. Competing workers refresh the status. GET and creation replay observe persisted state without sweeping. |

InventoryService.java, Api.java and ReservationExpiry.java are in src/main/java/dev/learning/inventory/.
V1/V2 migration files are in src/main/resources/db/migration/.
MigrationIT.upgradesExistingV1DataWithoutInventingHistory verifies compatibility with existing V1 rows.

## Commands

```sh
./mvnw -B verify
./mvnw -B '-Dit.test=InventoryIT#overselling' verify
./mvnw -B '-Dit.test=InventoryIT#reserveAndReplay+concurrentKeyWithDifferentProducts+concurrentSameKey' verify
./mvnw -B '-Dit.test=InventoryIT#lifecycle+concurrentCancellationRestoresOnce' verify
./mvnw -B '-Dit.test=InventoryIT#rollbackAfterStockWrite+failureAfterEventInsertRollsBackEverything' verify
./mvnw -B '-Dit.test=InventoryIT#expiryConfirmCancelRace+confirmAtDeadlineExpiresBeforeScheduler' verify
```

Method counts are independent of the number of assertions or HTTP calls inside each method.
See docs/TESTS_PROVE_RULES.md for destructive mutations performed only in disposable copies.
