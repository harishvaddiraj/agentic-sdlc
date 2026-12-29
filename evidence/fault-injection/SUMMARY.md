# Engineering summary: greenfield

- **Run:** `greenfield-20261229-232141-2d4e`, status **COMPLETED**
- **Agent mode:** replay of checked-in responses; builds, tests, gates and release ran for real
- **Injected faults:** [release, review]
- **Request:** Build a URL shortener service from scratch. It needs APIs to create short links and redirect visitors, click analytics, optional link expiry, and basic protection against abuse. Redirects must keep working when analytics does not.

## Problem

Give API clients a way to turn long web URLs into short codes, send visitors to the original address reliably, and report how often each link is used, without the service becoming an open redirect for dangerous URL schemes.

**Acceptance criteria**

- POST /api/links returns 201 with a Location header
- GET /{code} returns 302 to the original URL with no-store
- Unknown codes return 404 and expired codes 410
- javascript:, data:, file: and credential-bearing URLs return 400
- Management calls without a valid key return 401
- A redirect still returns 302 while click storage is failing

**Assumptions**

- One instance is enough for the first release
- Clients are trusted services sharing one key
- Should the same URL always get the same code? → No, each request creates a new link
- Permanent or temporary redirects? → Temporary (302) with no-store

**Out of scope / limitations**

- User accounts and link ownership
- Malware scanning of destinations
- Multi-region deployment

## Design

A layered Spring Boot service. The link package owns creation and resolution, analytics owns click recording and reporting, and api owns HTTP concerns. Flyway manages an H2 schema with one row per link and one row per click.

| Decision | Why | Rejected |
|---|---|---|
| Random 7-character base62 codes | About 3.5 trillion values, not enumerable; the primary key settles collisions | Encoded sequence, which exposes every link by counting |
| 302 with no-store | Every click is seen and expiry applies at once | 301, which is faster on repeat visits but cached by browsers |
| Record clicks synchronously, swallowing failures | Simple, and a crash loses at most the click in flight | In-memory queue, which is faster but loses its backlog on a crash |
| JdbcClient | Two tables and explicit SQL | JPA, whose mapping and caching add little here |

| Risk | Mitigation | Validation |
|---|---|---|
| Open redirect to dangerous schemes | Allow only http and https with a host and no credentials | UrlValidatorTest |
| Analytics outage breaks redirects | Catch and count failures | redirectSurvivesAnalyticsFailure |
| Service started without a key | Startup validation | Setting is @NotBlank |

**API**

- POST /api/links
- GET /api/links/{code}
- GET /api/links/{code}/stats
- GET /{code}

**Schema and data**

- links(code PK, target_url, created_at, expires_at, click_count)
- click_events(id PK, code FK, clicked_at, referrer_host)

## Plan

Persistence comes first because both domain packages build on it. Tests follow the API so they can exercise it end to end. Documentation needs only the design, so it runs in parallel.

| Task | Kind | Depends on | Executions | Versions |
|---|---|---|---|---|
| T1 Schema, settings and link persistence | MIGRATION |  | 1 | 1 |
| T2 Link creation and resolution | CODE | T1 | 2 | 2 |
| T3 Click analytics | CODE | T1 | 1 | 1 |
| T4 HTTP API and abuse protection | CODE | T2, T3 | 2 | 2 |
| T5 Unit and integration tests | TEST | T4 | 1 | 1 |
| T6 README and OpenAPI contract | DOCS |  | 1 | 1 |

## Validation

24 tests run, 0 failed, 0 skipped.

- `A README.md`
- `A openapi.yaml`
- `A src/main/java/com/example/shortener/analytics/ClickRecorder.java`
- `A src/main/java/com/example/shortener/analytics/ClickRepository.java`
- `A src/main/java/com/example/shortener/analytics/LinkStats.java`
- `A src/main/java/com/example/shortener/analytics/StatsService.java`
- `A src/main/java/com/example/shortener/api/ApiExceptionHandler.java`
- `A src/main/java/com/example/shortener/api/ApiKeyFilter.java`
- `A src/main/java/com/example/shortener/api/LinkController.java`
- `A src/main/java/com/example/shortener/api/RateLimitFilter.java`
- `A src/main/java/com/example/shortener/api/RedirectController.java`
- `A src/main/java/com/example/shortener/config/ShortenerProperties.java`
- `A src/main/java/com/example/shortener/link/CodeGenerator.java`
- `A src/main/java/com/example/shortener/link/InvalidUrlException.java`
- `A src/main/java/com/example/shortener/link/Link.java`
- `A src/main/java/com/example/shortener/link/LinkGoneException.java`
- `A src/main/java/com/example/shortener/link/LinkNotFoundException.java`
- `A src/main/java/com/example/shortener/link/LinkRepository.java`
- `A src/main/java/com/example/shortener/link/LinkService.java`
- `A src/main/java/com/example/shortener/link/UrlValidator.java`
- `A src/main/resources/application.yaml`
- `A src/main/resources/db/migration/V1__links_and_clicks.sql`
- `A src/test/java/com/example/shortener/api/CodeCollisionTest.java`
- `A src/test/java/com/example/shortener/api/RateLimitFilterTest.java`
- `A src/test/java/com/example/shortener/api/ShortenerIntegrationTest.java`
- `A src/test/java/com/example/shortener/link/UrlValidatorTest.java`

**Review: NEEDS_HUMAN_ATTENTION** The review agent was unavailable. No independent review took place; the release approver must do it.


| Readiness check | Result | Evidence |
|---|---|---|
| tests pass | pass | 24 run, 0 failed, 0 skipped |
| change is tested | pass | test sources changed |
| API contract is current | pass | API sources changed; openapi.yaml updated |
| runbook is current | pass | README.md updated |
| audit chain is intact | pass | all hashes verified |

**Post-release smoke checks:** health is UP; create returns 201; redirect returns 302 to the original URL

## Governance and recovery events

| # | Event | Step | Actor | Detail |
|---|---|---|---|---|
| 0 | RUN_CREATED | - | cli | {baseline=3e312793ec6a27448fab131587e8f0336149622d6c1e213d54adf51153c18db8, faults=[release, review], mode=replay, scenario=greenfield} |
| 10 | APPROVAL_REQUESTED | design | engine | {hash=049b972f94cf222461c03fba530171c80b5160eae255098234be2aa5b5b73b5f, kind=output} |
| 11 | RUN_WAITING_FOR_APPROVAL | - | engine | {reason=null} |
| 12 | APPROVED | design | auto-approver (demo, not a human) | {hash=049b972f94cf222461c03fba530171c80b5160eae255098234be2aa5b5b73b5f} |
| 17 | GRAPH_PLANNED | plan | engine | {added=[task:T1, task:T2, task:T3, task:T4, task:T5, task:T6], changed=[verify], removed=[]} |
| 37 | ROLLBACK | verify | verifier | {log=logs/verify-1.log, scope=workspace, to=baseline} |
| 38 | NODE_FAILED | verify | engine | {attempt=1, error=7 test(s) failed: [com.example.shortener.api.ShortenerIntegrationTest, com.example.shortener.link.UrlValidatorTest], millis=59062, tokens=0} |
| 39 | REPAIR_SCHEDULED | verify | engine | {cycle=1, targets=[task:T2]} |
| 43 | NODE_INVALIDATED | task:T4 | engine | {reason=upstream output changed} |
| 52 | NODE_FAILED | review | engine | {attempt=1, error=Injected fault: review agent unavailable, millis=0, tokens=0} |
| 53 | NODE_RETRY | review | engine | {nextAttempt=2} |
| 56 | NODE_FAILED | review | engine | {attempt=2, error=Injected fault: review agent unavailable, millis=1004, tokens=0} |
| 57 | NODE_FALLBACK | review | engine | {handler=review-fallback} |
| 61 | APPROVAL_REQUESTED | release | engine | {hash=819fff9cce339f34bf818ffe8ecf2a716cb8d5ddb2d40457969f5a8d2151d515, kind=before-execution} |
| 62 | RUN_WAITING_FOR_APPROVAL | - | engine | {reason=null} |
| 63 | APPROVED | release | auto-approver (demo, not a human) | {hash=819fff9cce339f34bf818ffe8ecf2a716cb8d5ddb2d40457969f5a8d2151d515} |
| 67 | ROLLBACK | release | releaser | {cause=Injected fault: post-release verification failed, scope=release, to=nothing deployed} |
| 68 | NODE_FAILED | release | engine | {attempt=1, error=Injected fault: post-release verification failed, millis=11085, tokens=0} |
| 69 | NODE_RETRY | release | engine | {nextAttempt=2} |
| 73 | RUN_COMPLETED | - | engine | {reason=null} |

## Metrics

| Metric | Value |
|---|---|
| executions | 20 |
| executionSuccessRate | 0.8 |
| retries | 2 |
| repairCycles | 1 |
| fallbacks | 1 |
| rollbacks | 2 |
| replans | 0 |
| policyBlocks | 0 |
| approvals | 2 |
| recoveries | 3 |
| mttrSeconds | 13.238 |
| endToEndSeconds | 110.309 |
| activeSeconds | 110.175 |

Audit chain: intact, 74 events.
