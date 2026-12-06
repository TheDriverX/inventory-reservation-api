# Handoff — independent review, 6 December 2026

## Ready for owner review

Started from clean commit 4994a37903dc22faeccf1722c67d29b148b4b4f4.
No production Java, endpoint, migration, dependency or workflow changes were made.
Local commit be4f294 strengthens two existing concurrency tests with persisted-state
and stock-conservation assertions. A separate documentation/ignore-file commit follows.
Nothing from this review has been pushed. Local project containers are stopped and
the synthetic database volume is retained.

README now has six demonstration points, explicit design trade-offs, reviewable curl
examples and links to CODE_MAP.md, docs/TESTS_PROVE_RULES.md and docs/LEARNING.md.
CODE_MAP.md maps six rules to actual methods, migrations and exact test methods.
The Docker context excludes Python bytecode/cache and macOS metadata.

## Exact test counts

| Verification | Surefire methods | Failsafe methods | Failures | Errors | Skips |
| --- | --- | --- | --- | --- | --- |
| Local baseline | 0 | 27 | 0 | 0 | 0 |
| Final correct implementation | 0 | 27 | 0 | 0 | 0 |
| Hosted baseline at 4994a37903dc22faeccf1722c67d29b148b4b4f4 | No unit-test result logged | 27 | 0 | 0 | 0 |

Local counts were parsed from target/failsafe-reports/TEST-*.xml.
InventoryIT has 26 test methods and MigrationIT has one. No Surefire TEST XML
reports exist. The hosted logs independently show 26 plus one and the total 27. Hosted counts come from accessible logs; no hosted XML report artifacts were inspected.
HTTP requests, assertion failures and scenarios inside a method are not additional methods.

Accessible hosted run
https://github.com/TheDriverX/inventory-reservation-api/actions/runs/47643444791

That published commit passed Maven verification, Docker build/start and packaged smoke
verification. Its initial Maven-bootstrap download failure cleared on rerun.
Hosted logs were accessed during this review. Local review commits have no hosted
CI result because pushing requires owner approval. The README badge tracks published main.

Environment is macOS arm64, Oracle Java 21.0.7, Maven Wrapper 3.9.12 and Docker Desktop
engine 27.4.0. Hosted verification used Ubuntu and Java 21.

## Mutation evidence

All mutations ran in separate disposable git-archive copies with independent
Testcontainers PostgreSQL databases. Production files in the main tree never changed.

| Mutation | Methods run | Failed methods | Errors/skips | Committed-state evidence |
| --- | --- | --- | --- | --- |
| A, reserve without product lock | 1 | 1 | 0/0 | 50 reservations, stock 7, available plus reserved 57 instead of 10 |
| B, remove key uniqueness and adapt ON CONFLICT | 2 | 2 | 0/0 | Two rows for one key, both products deducted, stock total 16 instead of 18 |
| C, release before the replay guard | 2 | 2 | 0/0 | Successful cancellation replays inflate stock to 9 instead of 7 and 37 instead of 10 |

Each final runtime mutation reached application startup and served relevant requests.
No mutation survived. Preliminary test-only compilation failures from a missing static
import were fixed and excluded from this evidence. The A race uses coordinated starts,
not a controlled post-read interleaving. B and C also fail sequentially.
The temporary copies were removed only after reading their reports.
See docs/TESTS_PROVE_RULES.md for exact commands, modifications and limitations.

## Publication hygiene and review scope

Reviewed tracked project files and every reachable Git commit tree for token/private-key
patterns, real connection strings and accidental personal/employer material. Found only
explicitly disposable development database settings. No real secret, CV, salary record,
application tracker, personal contact document or employer document was found.
docs/CV_NOTES.md contains the synthetic project's requested wording.

Git author metadata contains existing author names and email identifiers, including
local-machine attribution. Values are omitted here. Attribution/history was retained.
This repository review cannot establish all account activity. Related-session review
was limited to the supplied project conversation. Authentication files were not opened
during this review. No account-wide activity audit was performed.

Wrapper bytes match the starting commit, including Apache licensing notices and all
189 Windows CRLF lines. Windows execution itself was not tested.
git diff --check passed on the review changes. Production source and pom.xml are
byte-unchanged relative to the reviewed baseline.

The public repository description accurately describes the implementation.
Repository topics are empty and were left unchanged. Suggested topics for later owner
approval are java, spring-boot, postgresql, testcontainers and portfolio.
No project license exists. A license choice requires owner approval.

TestRestTemplate and AutoConfigureTestRestTemplate are deprecated for removal since
Boot 4.2. Replacing the shared HTTP client/helpers and response assertions is deferred
as minor maintenance to keep this review focused and preserve equivalent coverage.

## Commands and actual outcomes

- ./mvnw -B verify passed both before and after the mutation exercise.
- Mutation commands and meaningful failures are recorded in docs/TESTS_PROVE_RULES.md.
- docker compose config --quiet passed.
- docker compose up --build -d --wait built and started the real working-directory app.
- curl -fsS http://localhost:8080/actuator/health returned UP; app and db were healthy.
- python3 scripts/smoke.py passed health, creation, replay, cancellation, conflict,
  restored stock, history, pagination, request-ID and metrics checks.
- README normal-use and correctness shell blocks were extracted and executed together.
  Responses matched replay 200, KEY_REUSED 409 and INSUFFICIENT_STOCK 409.
  Available stock stayed 10 and history contained one RESERVED and one CANCELLED event.
- docker compose down stopped only project containers and retained the database volume.
- git diff --check passed; neither Maven wrapper changed.

## Exact next commands

For local execution

```sh
./mvnw -B verify
docker compose config --quiet
docker compose up --build -d --wait
python3 scripts/smoke.py
docker compose down
```

After reviewing the local commits, the owner may authorize git push origin main.
Then follow the new hosted run and verify its own commit/count. This review performed
no push, repository metadata update or deployment.

## Remaining limitations

Unauthenticated synthetic local demo. Hot-product locking serializes traffic. Keys
persist indefinitely. Offset pages can shift during concurrent inserts. Metrics reset
at restart. A fully failing earliest expiry batch can delay later work. Historical V1
rows have fixed 15-minute backfilled deadlines and no invented historical events.
No production throughput, latency or customer-use claims.
