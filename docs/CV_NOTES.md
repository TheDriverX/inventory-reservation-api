# Portfolio wording

## Project entry

Inventory Reservation API — Java 21, Spring Boot, PostgreSQL, Flyway, Docker, GitHub Actions

- Implemented transactional stock reservations with PostgreSQL row locks, database-backed idempotency, deadline-based expiry and transactional lifecycle history.
- Verified stock conservation, concurrent requests, rollback and migration upgrades with 27 PostgreSQL/Testcontainers integration test methods, plus a packaged HTTP smoke check.

## LinkedIn project description

Built a focused Java/Spring Boot inventory reservation API using synthetic data. The project explores PostgreSQL transactions, row locking, idempotent retries, reservation expiry and exactly-once stock release. It includes database-backed integration tests, a repeatable Docker setup, request IDs, bounded metrics and paginated product lookup. The source includes an explanation of the design decisions and a seven-day practice plan. Developed with AI assistance.

## Claims to understand and demonstrate

Before using these bullets, demonstrate the fifty-request overselling test, explain the product-before-reservation lock order, show a retry returning the original reservation and explain why expiry commits before HTTP 409. Explain how rollback removes both stock changes and event rows, and how the V1 upgrade test works.

The tests establish correctness for their scenarios. This project uses synthetic data and makes no production traffic, latency or business-impact claims. Hosted CI status is linked from the repository README after its actual run.
