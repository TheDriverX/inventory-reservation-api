# Tests that detect broken rules

## Scope and result

On 6 December 2026, three isolated copies of baseline 4994a37903dc22faeccf1722c67d29b148b4b4f4 were mutated one mechanism at a time. They used disposable Testcontainers PostgreSQL databases. The production source and migrations in the main working tree were unchanged.

All three runtime mutations were detected. Each application reached Tomcat startup and executed the relevant HTTP calls. The reported failures below are assertion failures about successful responses and committed stock/reservation state. There were zero test errors or skips in each final mutation run.

The review retained stronger assertions in InventoryIT.overselling and concurrentKeyWithDifferentProducts. Soft assertions report database state even when a response assertion fails. They do not relax expected outcomes. The overselling test now also asserts available stock plus persisted reservation quantities equals the initial ten units.

## A — bypass the product lock during reservation creation

In InventoryService.reserve only, replace the product lookup using PESSIMISTIC_WRITE with em.find(Product.class, request.productId()). Leave all transactions, stock checks, constraints, lifecycle locking and key uniqueness intact.

Command executed from disposable copy A.

```sh
./mvnw -B -Dit.test=InventoryIT#overselling verify
```

Final report recorded one test method, one failure, zero errors and zero skips.

InventoryIT.overselling observed 50 HTTP 201 responses and zero insufficient-stock responses, with 50 persisted reservations and available stock 7. Available plus reserved units was 57 instead of 10. Negative-stock checks remained active, illustrating why that check alone cannot prevent lost updates and over-allocation.

The original test already failed on 50 successes. A second runtime run with the improved diagnostics supplied the persisted-state evidence above. No repetition was needed to obtain a detection. The two runtime executions are evidence from specific schedules. Their coordinated start does not impose a controlled interleaving after the product read and does not prove every possible race schedule fails.

## B — remove database uniqueness for the idempotency key

Remove only CONSTRAINT reservations_key_unique UNIQUE from V1's idempotency_key column. In the native reservation insert, replace ON CONFLICT (idempotency_key) DO NOTHING with ON CONFLICT DO NOTHING. This is the minimal SQL adaptation needed because PostgreSQL cannot target a missing unique constraint. Keep event uniqueness, foreign keys, stock locks, transactions and payload comparisons.

Hibernate schema validation allows this missing uniqueness constraint, so startup still succeeds. The entity annotation remains unchanged and schema generation stays disabled.

Command executed from disposable copy B.

```sh
./mvnw -B '-Dit.test=InventoryIT#reserveAndReplay+concurrentKeyWithDifferentProducts' verify
```

Final report recorded two test methods, two failures, zero errors and zero skips.

- reserveAndReplay received 201 on the identical retry instead of 200.
- concurrentKeyWithDifferentProducts received two 201 responses instead of one 201 and one 409. PostgreSQL contained two reservations for the shared key, and combined available stock was 16 instead of 18.

Both the original and stronger diagnostic tests detected this mutation. The sequential replay failure is deterministic. Removing the unique index makes each insert successful even if the concurrent calls happen to serialize, so this particular mutation does not require forcing an insert race. It demonstrates the application's reliance on durable uniqueness. It does not test every possible alternative check-then-insert implementation.

## C — restore stock before the same-status lifecycle replay guard

The actual implementation uses Java guards under row locks, including if (reservation.status == target) return reservation. It has no conditional status-update SQL.

In InventoryService.transition, move the existing CANCELLED stock-restoration block immediately before that same-status replay guard. Remove its original later location. Keep all other guards, locks, transaction boundaries and event inserts intact.

This mutation bypasses the guard's protection of the release side effect. A repeated cancellation still returns through the replay branch without writing a duplicate event, so the event uniqueness constraint cannot turn the experiment into an unrelated 500.

Command executed from disposable copy C.

```sh
./mvnw -B '-Dit.test=InventoryIT#lifecycle+concurrentCancellationRestoresOnce' verify
```

Final report recorded two test methods, two failures, zero errors and zero skips.

- lifecycle received the expected successful replay responses, but persisted available stock was 9 instead of 7.
- concurrentCancellationRestoresOnce received ten HTTP 200 responses, but persisted stock was 37 instead of 10.

The sequential case detects the failure without timing assumptions. The concurrent case confirms the bad release repeats even while product/reservation locks serialize requests.

## Experimental controls and limitations

The temporary root was /private/tmp/inventory-rule-review-dkixm16p, with independent A, B and C copies created from git archive. No shared development database or Compose volume was used by mutation tests. Testcontainers cleaned up their databases. Copies were removed after extracting evidence.

A missing static import in the new soft-assertion diagnostics caused preliminary test-compilation failures. Those attempts were corrected and excluded from mutation detection. Only successfully started runtime runs are counted above.

To reproduce, archive the current reviewed commit into three fresh disposable directories, apply exactly one mutation described above per directory, then run its command. Run the unchanged full suite separately. Never apply mutation patches to the working application or an existing database.

These experiments establish sensitivity to the three specified broken mechanisms. They are not a formal proof, an exhaustive mutation score or a throughput benchmark. A test method can contain many HTTP calls and assertions. Assertion counts and requests are not additional test methods.

## Correct implementation verification

```sh
./mvnw -B verify
```

The baseline report contains 26 InventoryIT methods and one MigrationIT method, all passing. The final reviewed implementation retains 27 methods. Exact final totals, Docker/smoke results and hosted baseline evidence are in HANDOFF.md. Local review commits have not been pushed or verified in hosted CI.
