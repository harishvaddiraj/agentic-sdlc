# Engineering summary: brownfield

- **Run:** `brownfield-20261229-225641-d386`, status **COMPLETED**
- **Agent mode:** replay of checked-in responses; builds, tests, gates and release ran for real
- **Request:** Totals in link statistics are lower than our access logs when a link gets busy. Fix that. Also let clients choose their own short code, and let them switch a link off without losing its history.

## Problem

Click totals are updated by reading and then writing a number, so simultaneous clicks overwrite each other. Make counting correct and repair existing totals. Add client-chosen codes and a way to disable a link while keeping its data.

**Acceptance criteria**

- 200 simultaneous clicks produce a total of 200
- A taken alias returns 409 and an unusable one 400
- A deactivated link returns 410 and still reports its statistics
- Creating without an alias behaves as before

**Assumptions**

- click_events is complete, because each event is a separate insert
- A short stop during the upgrade is acceptable
- Can a deactivated alias be reused? → No, it stays reserved

**Out of scope / limitations**

- Reactivating links
- Changing a link's destination

## Design

The undercount is a lost update: ClickRecorder reads click_count and writes back the value plus one, so two transactions can write the same number. Move the increment into a single UPDATE, which the database serialises per row. Rebuild old totals from click_events, which was never affected. The alias reuses the code column, so the primary key already guarantees uniqueness.

| Decision | Why | Rejected |
|---|---|---|
| Increment in SQL | One statement, correct with any number of instances | A Java lock, which only protects one instance |
| Keep the counter column | Reading totals stays constant-time | COUNT(*) on every read, which slows as clicks grow |
| Alias stored as the code | Uniqueness and lookup already work | A separate alias column needing a second index and lookup |
| Soft deactivation | History is kept, as requested | Deleting rows, which also breaks the click_events foreign key |

| Risk | Mitigation | Validation |
|---|---|---|
| An alias shadows a service route | Reserved names and a strict format | rejectsUnusableAliases |
| Clicks recorded during the backfill are missed | Stop the old version before upgrading; documented in the README | Operator step |
| The race returns | The absolute setter is removed, leaving only the increment | countsEverySimultaneousClick |

**API**

- POST /api/links gains optional alias
- DELETE /api/links/{code} returns 204

**Schema and data**

- links.active BOOLEAN DEFAULT TRUE NOT NULL
- Backfill links.click_count from click_events

**Files to change:** src/main/java/com/example/shortener/analytics/ClickRecorder.java, src/main/java/com/example/shortener/link/LinkRepository.java, src/main/java/com/example/shortener/link/Link.java, src/main/java/com/example/shortener/link/LinkService.java, src/main/java/com/example/shortener/api/LinkController.java, src/main/java/com/example/shortener/api/ApiExceptionHandler.java

**Blast radius (computed from source):** src/main/java/com/example/shortener/analytics/StatsService.java, src/main/java/com/example/shortener/api/RedirectController.java, src/main/java/com/example/shortener/link/LinkGoneException.java, src/test/java/com/example/shortener/api/ShortenerIntegrationTest.java

**Existing endpoints affected (computed from source)**

- POST /api/links -> LinkController
- GET /api/links/{code} -> LinkController
- GET /api/links/{code}/stats -> LinkController
- GET /{code:[A-Za-z0-9_-]{4,32}} -> RedirectController

## Plan

The migration, domain change and documentation are independent and run in parallel. Analytics and API both build on the new domain methods but not on each other. Tests come last.

| Task | Kind | Depends on | Executions | Versions |
|---|---|---|---|---|
| B1 Add active flag and repair totals | MIGRATION |  | 2 | 1 |
| B2 Atomic increment, alias and deactivation | CODE |  | 1 | 1 |
| B3 Record clicks atomically | CODE | B2 | 1 | 1 |
| B4 Expose alias and deactivation | CODE | B2 | 1 | 1 |
| B5 Concurrency regression and lifecycle tests | TEST | B1, B3, B4 | 1 | 1 |
| B6 Document API and upgrade | DOCS |  | 1 | 1 |

## Validation

32 tests run, 0 failed, 0 skipped.

- `M README.md`
- `M openapi.yaml`
- `M src/main/java/com/example/shortener/analytics/ClickRecorder.java`
- `M src/main/java/com/example/shortener/api/ApiExceptionHandler.java`
- `M src/main/java/com/example/shortener/api/LinkController.java`
- `A src/main/java/com/example/shortener/link/AliasPolicy.java`
- `A src/main/java/com/example/shortener/link/AliasUnavailableException.java`
- `A src/main/java/com/example/shortener/link/InvalidAliasException.java`
- `M src/main/java/com/example/shortener/link/Link.java`
- `M src/main/java/com/example/shortener/link/LinkRepository.java`
- `M src/main/java/com/example/shortener/link/LinkService.java`
- `A src/main/resources/db/migration/V2__link_deactivation.sql`
- `A src/test/java/com/example/shortener/analytics/ClickRecorderTest.java`
- `A src/test/java/com/example/shortener/api/LinkLifecycleTest.java`
- `M src/test/java/com/example/shortener/api/ShortenerIntegrationTest.java`

**Review: APPROVE** The cause is removed rather than masked: the absolute setter is gone and the increment is atomic. The migration is additive.

- LOW `src/main/resources/db/migration/V2__link_deactivation.sql`: The backfill touches every link in one transaction. Fine at this size; batch it for a very large table.

| Readiness check | Result | Evidence |
|---|---|---|
| tests pass | pass | 32 run, 0 failed, 0 skipped |
| change is tested | pass | test sources changed |
| API contract is current | pass | API sources changed; openapi.yaml updated |
| runbook is current | pass | README.md updated |
| audit chain is intact | pass | all hashes verified |

**Post-release smoke checks:** health is UP; create returns 201; redirect returns 302 to the original URL

## Governance and recovery events

| # | Event | Step | Actor | Detail |
|---|---|---|---|---|
| 0 | RUN_CREATED | - | cli | {baseline=bc38a6e84a0b21348514486118e6cdef8b920d4b8f912d1abebddfa5de88286c, faults=[], mode=replay, scenario=brownfield} |
| 10 | APPROVAL_REQUESTED | design | engine | {hash=2a1f2cc24e8317d7d125f9aa3b880c439253317a0b67998c4f753222143afcdf, kind=output} |
| 11 | RUN_WAITING_FOR_APPROVAL | - | engine | {reason=null} |
| 12 | APPROVED | design | auto-approver (demo, not a human) | {hash=2a1f2cc24e8317d7d125f9aa3b880c439253317a0b67998c4f753222143afcdf} |
| 17 | APPROVAL_REQUESTED | plan | engine | {hash=19462b976ef71798a7f5c6f52179d65dfae139488c745668f2605839a553a7c4, kind=output} |
| 18 | GRAPH_PLANNED | plan | engine | {added=[task:B1, task:B2, task:B3, task:B4, task:B5, task:B6], changed=[verify], removed=[]} |
| 19 | RUN_WAITING_FOR_APPROVAL | - | engine | {reason=null} |
| 20 | APPROVED | plan | auto-approver (demo, not a human) | {hash=19462b976ef71798a7f5c6f52179d65dfae139488c745668f2605839a553a7c4} |
| 25 | GATE_FAILED | task:B1 | gate:policy | {violations=[CHG-04 applied migrations are immutable; add a new version instead of editing src/main/resources/db/migration/V1__links_and_clicks.sql]} |
| 28 | NODE_FAILED | task:B1 | engine | {attempt=1, error=Gate 'policy' failed: CHG-04 applied migrations are immutable; add a new version instead of editing src/main/resources/db/migration/V1__links_and_clicks.sql, millis=16, tokens=0} |
| 29 | NODE_RETRY | task:B1 | engine | {nextAttempt=2} |
| 52 | APPROVAL_REQUESTED | release | engine | {hash=a9ccb1956c48aa7827fcad8251703fa49873f9f21aa3857ea8996b74ef0488ad, kind=before-execution} |
| 53 | RUN_WAITING_FOR_APPROVAL | - | engine | {reason=null} |
| 54 | APPROVED | release | auto-approver (demo, not a human) | {hash=a9ccb1956c48aa7827fcad8251703fa49873f9f21aa3857ea8996b74ef0488ad} |
| 59 | RUN_COMPLETED | - | engine | {reason=null} |

## Metrics

| Metric | Value |
|---|---|
| executions | 15 |
| executionSuccessRate | 0.933 |
| retries | 1 |
| repairCycles | 0 |
| fallbacks | 0 |
| rollbacks | 0 |
| replans | 0 |
| policyBlocks | 1 |
| approvals | 3 |
| recoveries | 1 |
| mttrSeconds | 1.026 |
| endToEndSeconds | 80.364 |
| activeSeconds | 80.087 |

Audit chain: intact, 60 events.
