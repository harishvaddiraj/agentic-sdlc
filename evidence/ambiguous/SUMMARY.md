# Engineering summary: ambiguous

- **Run:** `ambiguous-20261229-232139-d2ad`, status **COMPLETED**
- **Agent mode:** replay of checked-in responses; builds, tests, gates and release ran for real
- **Request:** Make our short links safer and faster.
- **Human input:** Safer means refusing destinations on a domain blocklist we configure, including links that already exist. Faster means fewer database reads when redirecting; an in-memory cache is fine if other instances catch up within 30 seconds, but switching a link off must work immediately on the instance that handled it.
- **Human input:** Operations also needs a metric that counts refused destinations.

## Problem

Visitors can be sent to domains the organisation has decided to refuse, and every redirect reads the link from the database. Refuse configured domains for new and existing links, and avoid the repeated read without letting a switched-off link linger.

**Acceptance criteria**

- Creating a link to a blocked domain returns 403
- An existing link to a blocked domain returns 403
- Blocking bad.example does not affect notbad.example
- A second lookup within 30 seconds does not read the link from the database
- A link read during deactivation is not served afterwards
- Each refusal increases shortener.destinations.refused by one

**Assumptions**

- Changing the blocklist by restarting is acceptable
- A latency target was not given, so success is measured as database reads avoided

**Out of scope / limitations**

- Reputation feeds and malware scanning
- A shared cache across instances
- Following redirect chains

## Design

A DestinationPolicy decides whether a URL's host is allowed and LinkService asks it at creation and at redirect. A bounded in-process LinkCache sits in front of link lookups. The policy runs after the cache, so caching never bypasses it. The policy also counts refusals, since every refusal passes through it.

| Decision | Why | Rejected |
|---|---|---|
| Check at redirect as well as creation | Existing links must be covered | Creation only, which leaves old links live |
| In-process cache with a 30 second limit | Meets the stated tolerance with no new infrastructure | Redis, which adds a network dependency to every redirect |
| Load under the key's lock | Eviction cannot race with a load in progress | Separate get and put, which can store a stale link after eviction |
| One counter without a domain label | Bounded metric cardinality | A label per host, which attackers could inflate |

| Risk | Mitigation | Validation |
|---|---|---|
| A switched-off link keeps working | Evict after commit; TTL covers other instances | evictionDuringALoadLeavesNothingStale |
| Overblocking similar names | Match whole labels | blocksTheDomainAndItsSubdomainsOnly |
| Memory growth | Entry limit, and unknown codes are not cached | doesNotCacheUnknownCodesAndStaysBounded |

**API**

- 403 added to POST /api/links and GET /{code}

**Files to change:** src/main/java/com/example/shortener/link/LinkService.java, src/main/java/com/example/shortener/api/ApiExceptionHandler.java

**Blast radius (computed from source):** src/main/java/com/example/shortener/analytics/StatsService.java, src/main/java/com/example/shortener/api/LinkController.java, src/main/java/com/example/shortener/api/RedirectController.java

**Existing endpoints affected (computed from source)**

- POST /api/links -> LinkController
- GET /api/links/{code} -> LinkController
- DELETE /api/links/{code} -> LinkController
- GET /api/links/{code}/stats -> LinkController
- GET /{code:[A-Za-z0-9_-]{4,32}} -> RedirectController

## Plan

Only the blocklist, its tests and the documentation change for the metric. The cache contract is unchanged, so that work is kept.

| Task | Kind | Depends on | Executions | Versions |
|---|---|---|---|---|
| C1 Destination blocklist | CODE |  | 2 | 2 |
| C2 Link lookup cache | CODE |  | 1 | 1 |
| C3 Apply policy and cache in the link service | CODE | C1, C2 | 2 | 2 |
| C4 Policy, cache and API tests | TEST | C3 | 2 | 2 |
| C5 Document settings and behaviour | DOCS |  | 2 | 2 |

## Validation

39 tests run, 0 failed, 0 skipped.

- `M README.md`
- `M openapi.yaml`
- `M src/main/java/com/example/shortener/api/ApiExceptionHandler.java`
- `A src/main/java/com/example/shortener/link/LinkCache.java`
- `A src/main/java/com/example/shortener/link/LinkCacheProperties.java`
- `M src/main/java/com/example/shortener/link/LinkService.java`
- `A src/main/java/com/example/shortener/safety/BlockedDestinationException.java`
- `A src/main/java/com/example/shortener/safety/DestinationPolicy.java`
- `A src/main/java/com/example/shortener/safety/SafetyProperties.java`
- `A src/test/java/com/example/shortener/api/BlockedDestinationTest.java`
- `A src/test/java/com/example/shortener/link/LinkCacheTest.java`
- `A src/test/java/com/example/shortener/safety/DestinationPolicyTest.java`

**Review: APPROVE** The policy runs on every redirect, after the cache, and eviction is ordered correctly against loads in progress.

- LOW `src/main/java/com/example/shortener/link/LinkCache.java`: When full of live entries the cache clears completely, causing a short burst of database reads. Consider an LRU library if the hot set exceeds the limit.
- INFO `src/main/java/com/example/shortener/analytics/ClickRecorder.java`: The click write is now the main database cost of a redirect, so further speed-ups should start there.

| Readiness check | Result | Evidence |
|---|---|---|
| tests pass | pass | 39 run, 0 failed, 0 skipped |
| change is tested | pass | test sources changed |
| API contract is current | pass | API sources changed; openapi.yaml updated |
| runbook is current | pass | README.md updated |
| audit chain is intact | pass | all hashes verified |

**Post-release smoke checks:** health is UP; create returns 201; redirect returns 302 to the original URL

## Governance and recovery events

| # | Event | Step | Actor | Detail |
|---|---|---|---|---|
| 0 | RUN_CREATED | - | cli | {baseline=546d798c3648eae76c1dfcd110536d8e2e9d8103ef0faa05787f6556d96c3c8a, faults=[], mode=replay, scenario=ambiguous} |
| 6 | INPUT_REQUESTED | requirements | engine | {questions=[Q1: What should 'safer' protect against: harmful destinations, abuse of the API, or guessing of codes?, Q2: What should be faster, and how out of date may a redirect be?]} |
| 8 | RUN_WAITING_FOR_INPUT | - | engine | {reason=null} |
| 9 | REQUIREMENT_AMENDED | - | auto-approver (demo, not a human) | {text=Safer means refusing destinations on a domain blocklist we configure, including links that already exist. Faster means fewer database reads when redirecting; an in-memory cache is fine if other instances catch up w… |
| 11 | NODE_INVALIDATED | requirements | engine | {reason=upstream output changed} |
| 12 | NODE_INVALIDATED | impact | engine | {reason=upstream output changed} |
| 21 | APPROVAL_REQUESTED | design | engine | {hash=367bf47f7c89afc1e3ac900d0a53c029406bdb446a86105c1c4fdd4f1a4df80f, kind=output} |
| 22 | RUN_WAITING_FOR_APPROVAL | - | engine | {reason=null} |
| 23 | APPROVED | design | auto-approver (demo, not a human) | {hash=367bf47f7c89afc1e3ac900d0a53c029406bdb446a86105c1c4fdd4f1a4df80f} |
| 28 | GRAPH_PLANNED | plan | engine | {added=[task:C1, task:C2, task:C3, task:C4, task:C5], changed=[verify], removed=[]} |
| 52 | APPROVAL_REQUESTED | release | engine | {hash=c10a71170cafc214b8ba2ff452b60018c8ab61bca51d08c75a39802121480a37, kind=before-execution} |
| 53 | RUN_WAITING_FOR_APPROVAL | - | engine | {reason=null} |
| 54 | REQUIREMENT_AMENDED | - | auto-approver (demo, not a human) | {text=Operations also needs a metric that counts refused destinations.} |
| 56 | NODE_INVALIDATED | requirements | engine | {reason=upstream output changed} |
| 57 | NODE_INVALIDATED | impact | engine | {reason=upstream output changed} |
| 63 | NODE_INVALIDATED | design | engine | {reason=upstream output changed} |
| 67 | APPROVAL_REQUESTED | design | engine | {hash=d0627b0b9073d7cf63b7a05db9cba68b2bee79355c1b8cdcb6c8665f8726254e, kind=output} |
| 68 | RUN_WAITING_FOR_APPROVAL | - | engine | {reason=null} |
| 69 | APPROVED | design | auto-approver (demo, not a human) | {hash=d0627b0b9073d7cf63b7a05db9cba68b2bee79355c1b8cdcb6c8665f8726254e} |
| 71 | NODE_INVALIDATED | plan | engine | {reason=upstream output changed} |
| 75 | GRAPH_REPLANNED | plan | engine | {added=[], changed=[task:C1, task:C4, task:C5], removed=[]} |
| 76 | NODE_INVALIDATED | task:C1 | engine | {reason=upstream output changed} |
| 77 | NODE_INVALIDATED | task:C5 | engine | {reason=upstream output changed} |
| 83 | NODE_INVALIDATED | task:C3 | engine | {reason=upstream output changed} |
| 88 | NODE_INVALIDATED | task:C4 | engine | {reason=upstream output changed} |
| 92 | NODE_INVALIDATED | verify | engine | {reason=upstream output changed} |
| 96 | NODE_INVALIDATED | review | engine | {reason=upstream output changed} |
| 97 | NODE_INVALIDATED | readiness | engine | {reason=upstream output changed} |
| 103 | NODE_INVALIDATED | release | engine | {reason=upstream output changed} |
| 104 | APPROVAL_REQUESTED | release | engine | {hash=47182485440da2cbfafa83fa2fb1c94d38de96132e57df636d5d927cf7e940a2, kind=before-execution} |
| 105 | RUN_WAITING_FOR_APPROVAL | - | engine | {reason=null} |
| 106 | APPROVED | release | auto-approver (demo, not a human) | {hash=47182485440da2cbfafa83fa2fb1c94d38de96132e57df636d5d927cf7e940a2} |
| 111 | RUN_COMPLETED | - | engine | {reason=null} |

## Metrics

| Metric | Value |
|---|---|
| executions | 26 |
| executionSuccessRate | 1.0 |
| retries | 0 |
| repairCycles | 0 |
| fallbacks | 0 |
| rollbacks | 0 |
| replans | 1 |
| policyBlocks | 0 |
| approvals | 3 |
| recoveries | 0 |
| mttrSeconds | 0.0 |
| endToEndSeconds | 104.168 |
| activeSeconds | 103.769 |

Audit chain: intact, 112 events.
