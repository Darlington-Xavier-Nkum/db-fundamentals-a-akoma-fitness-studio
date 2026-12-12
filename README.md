# Akoma Fitness Studio

PostgreSQL data foundation for the Database Fundamentals applied lab.

## Files

- `data/`: supplied CSV exports.
- [BUSINESS_QUESTIONS.md](BUSINESS_QUESTIONS.md): required reports and capacity rule.
- [MODEL.md](MODEL.md): approved ERDs, rules, and source assumptions.
- [sql/schema.sql](sql/schema.sql): tables, constraints, triggers, and permissions.
- [sql/seed.sql](sql/seed.sql): reconciled source data and labelled fixtures.
- [sql/reports.sql](sql/reports.sql): shared membership and booking-history lookups.
- [sql/queries.sql](sql/queries.sql): five annotated business answers.
- `src/main/java/com/akoma/`: JDBC CRUD, underfilled-session report, and demo.

## Setting up PostgreSQL

- Requires Docker with Compose.
- Uses PostgreSQL 17; local defaults: database `akoma`, user `postgres`, password `lab`.
- Override `POSTGRES_PASSWORD` or `POSTGRES_PORT` through the environment before startup.

```bash
docker compose up -d --wait
docker compose exec -T db psql -X -v ON_ERROR_STOP=1 -U postgres -d akoma -f /sql/schema.sql
```

- Run the schema once per fresh database; errors roll back the installation.
- Set the application account's password:

```sh
docker compose exec db psql -U postgres -d akoma -c '\password akoma_app'
```

- Connect clients to `localhost:5432`, database `akoma`, schema `akoma`.
- Use `akoma_app` for ordinary access; reserve `postgres` for setup and source loading.
- `docker compose down` preserves data; `docker compose down -v` deletes this project's database volume.

## Seeding

```sh
docker compose exec -T -w / db psql -X -v ON_ERROR_STOP=1 -U postgres -d akoma -f /sql/seed.sql
```

- Requires an empty schema and its owner; errors roll back the load.
- Uses client-relative CSV paths; run native `psql -f sql/seed.sql` from the repository root.
- Fixtures use `[Fixture]` names, fixture emails, IDs from 1001, and audit actor `fixture-seed`.

| Records | Source | Fixtures |
|---|---:|---:|
| Members | 11 | 3 |
| Sessions | 20 | 8 |
| Bookings | 94 | 6 |

- Fixture window `[2025-03-01, 2025-03-08)` covers empty, 25%, 50%, and full sessions.
- Additional fixtures cover virtual delivery, zero activity, known booking time, and a membership gap.
- Booking 1001 was reserved on MONTHLY before its February session on CLASS_PACK.

## Reports

```sh
docker compose exec -T db psql -X -v ON_ERROR_STOP=1 -U postgres -d akoma -f /sql/reports.sql
docker compose exec -T db psql -X -v ON_ERROR_STOP=1 -U akoma_app -d akoma -f /sql/queries.sql
```

- History shows session times at booking events alongside the current association and status.
- Class labels use current names, with audit fallback for deleted class types.

## Java demo

- Requires Java 17+ and Maven.
- Set `AKOMA_APP_PASSWORD` to the configured application password.
- Optional: `DB_URL` (default `jdbc:postgresql://localhost:5432/akoma`), `DB_USER` (default `akoma_app`).

```sh
mvn -q compile exec:java
```

- Exercises Trainer and ClassType CRUD, referenced deletion, and cleanup of its own records.
- Each DAO call commits one statement on its own connection; the demo uses separate transactions.
- Audit entries remain after cleanup.
- Defaults to the fixture window and a 50% threshold; accepts start, end, and threshold:

```sh
mvn -q compile exec:java "-Dexec.args=2025-03-01T00:00:00Z 2025-03-08T00:00:00Z 75"
```

## Improvement: underfilled sessions

- Identifies sessions needing promotion or review using current confirmed reservations.
- Accepts `[start,end)` and a threshold in `(0,100]`; includes empty sessions below the threshold.
- Filters before rounding, then sorts by occupancy, start, and ID.
- Returns trainer, delivery mode, capacity, bookings, remaining places, and occupancy.

## Database behaviour

- Booking and capacity changes coordinate through session-row locks at `READ COMMITTED`.
- Membership and coverage changes coordinate through member-row locks at `READ COMMITTED`.
- Unsupported isolation levels are rejected for these writes.
- Unknown source metadata requires schema-owner import context; ordinary inserts require actual values.
- New booking timestamps are database-assigned; owner imports may preserve historical or unknown timestamps.
- Establishing or backdating coverage requires transaction-local `akoma.coverage_evidence`, retained in the audit snapshot; owner imports are exempt.
- Application access cannot delete booking history or modify audit entries.

## Tests

- Requires Java 17+ and Maven.
- Local lab test defaults: `akoma_app` / `lab`; set `AKOMA_APP_PASSWORD` to match the configured password.
- Create the dedicated test database once:

```sh
docker compose exec -T db createdb -U postgres akoma_test
mvn test
```

- `akoma_test` must be disposable: tests destroy its application schema and may recreate `btree_gist`.
- Override `TEST_DB_URL`, `TEST_DB_USER`, and `TEST_DB_PASSWORD` for another PostgreSQL instance.
- Covers constraints, capacity races, reconciliation, rollback, report boundaries, and historical reconstruction.

## Design rationale

- 3NF: member details depend on member ID, session details on session ID, and historical assignments on period keys.
- Derive current plans and booking totals to avoid conflicting copies.
- Period exclusion and coverage boundaries distinguish changes, known gaps, and missing history.
- Session locks protect capacity through both direct SQL and JDBC.
- Restrictive foreign keys, retirement, and cancellation preserve referenced history.
- One JSONB audit table retains snapshots; trigger-written references trade foreign-key validation for a shared history mechanism.
- Keep notes as PostgreSQL text: member ownership stays enforced without another datastore.
- Delivery mode and a conditional join URL accommodate virtual sessions within the existing booking model.
- Index confirmed bookings by session for capacity checks and session starts for reporting windows.
