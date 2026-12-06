# Handoff — 6 December 2026

## Completed

Audited the authoritative project directory at baseline eff3bcc with a clean working tree.
Existing expiry commits its stock release before the controller reports 409.
Confirmed product-before-reservation locks, conflict-safe idempotency, transactional events
and Failsafe integration-test execution. Added bounded product pagination with a V3 index,
server-generated request IDs, correlated safe error logs and bounded Micrometer counters.
Creation now uses one Clock reading for its creation/deadline pair.

Added V1-to-current migration coverage, database constraint checks, deterministic pagination,
observational overdue reads/retries, overlapping expiry sweeps, partial batch recovery,
request-ID/log correlation and metrics checks. Kept the fifty-request overselling and
conflicting-key race tests. Expanded repeatable packaged smoke checks.

Corrected stale expiry documentation, added a seven-day study plan and docs/CV_NOTES.md.
Preserved Maven wrapper licensing and Windows wrapper bytes. Pattern scanning found no
credential patterns in project files. Disposable example database credentials are intentional.
AI-assisted development attribution remains in README.md.

## Actual local verification

Environment is macOS arm64, Oracle Java 21.0.7, Docker Desktop engine 27.4.0,
Maven 3.9.12 through the checked-in wrapper. All commands run from the real project directory.

- git status --short and git log -5 --oneline verified the clean baseline.
- ./mvnw -B verify passed the existing 20 tests before changes.
- ./mvnw -B verify passed the final 27 tests, zero failures/errors/skips.
- docker compose config --quiet passed.
- docker compose up --build -d --wait passed from the real directory; app and PostgreSQL became healthy.
- python3 scripts/smoke.py passed twice with fresh synthetic records, including pagination, request IDs and metrics.
- git diff --check passed. Maven wrapper files were unchanged.
- gh api user --jq .login returned TheDriverX. The requested destination did not exist at audit time.

Maven reports are under target/failsafe-reports. Concurrency tests assert persisted stock,
reservation counts and history in PostgreSQL. Their results establish scenario correctness.
They do not establish production throughput or latency.

## Trade-offs and limitations

Unauthenticated synthetic local demo, with loopback-published ports. No production readiness
or real-customer claims. Product row locks serialize hot-product traffic. Offset pages can shift
under concurrent inserts. Keys persist indefinitely. Counters reset on restart. History has no
invented events for V1 records. Legacy deadlines use the V2 fixed 15-minute backfill.
A full earliest batch of persistently failing expiry items can delay later work.
Expiry selection may overlap between workers, while stock release stays exactly once.
Operational alerting and authorization remain future work. Redis was unnecessary for this scope.

## Exact local commands

```sh
./mvnw -B verify
docker compose config --quiet
docker compose up --build -d --wait
python3 scripts/smoke.py
docker compose down
```

Cleanup preserves the project database volume. The smoke script adds synthetic rows and
does not delete existing data.

## Priority next steps

1. Read docs/LEARNING.md and practise the seven-day plan.
2. Demonstrate idempotency, expiry and rollback before using docs/CV_NOTES.md.
3. Complete one small learning exercise while retaining all concurrency assertions.

## Publication evidence

Local project containers are stopped after verification. The synthetic database volume is retained. Public repository https://github.com/TheDriverX/inventory-reservation-api
First hosted run passed on the published implementation.
https://github.com/TheDriverX/inventory-reservation-api/actions/runs/47643123915

Hosted logs report 27 tests, zero failures/errors/skips, followed by successful Compose
build/start and the expanded smoke check. Updated deprecated checkout/setup-java v4
actions to v5 for the final workflow. README includes a branch CI badge.
The final documentation/workflow commit triggers another full hosted verification.
Use the badge or Actions page for its latest result.

Publication commands used gh repo create with --public --source=. --remote=origin --push,
followed by gh run list, gh run view and gh run watch --exit-status.
No force push or application deployment was performed. Project/history token-pattern
scanning found no matches. The original baseline commit and AI attribution are retained.
