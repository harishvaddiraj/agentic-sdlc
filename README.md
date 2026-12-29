# Agentic SDLC: from requirement to released service

An orchestrator that takes a requirement through analysis, design, planning, implementation, testing, review and
release. AI agents propose the work. Ordinary Java code decides what may run, and people approve what matters.
Its test subject is a URL shortener, built and then changed twice by the orchestrator.

| Path | What it is |
|---|---|
| `src/` | The orchestrator: Java 25, Spring Boot 4.2, Spring AI 2.1 |
| `scenarios/` | Three requests with their starting code and replay responses |
| `url-shortener/` | The finished service, after all three scenarios |
| `docker/`, `compose.yaml` | Containers for the orchestrator, and for the service with PostgreSQL |
| `loadtest/` | Load test and results |
| `evidence/` | Summaries and audit logs from real runs |
| `CLAUDE.md` | Commands and rules for anyone changing this with an AI assistant |
| `docs/ARCHITECTURE.md` | Components, control flow, decisions, risks and trade-offs |

## Where each requirement is met

| Requirement | Where to look |
|---|---|
| Requirement understanding | "Problem" in each [summary](evidence/ambiguous/SUMMARY.md); the ambiguous run stops to ask |
| Task decomposition | "Plan" in each summary; `planGate` in `StageRegistry` |
| Codebase reasoning | "Design" in the [brownfield summary](evidence/brownfield/SUMMARY.md): files, blast radius, endpoints, data changes |
| Orchestration, recovery, metrics | `engine/`; [fault-injection summary](evidence/fault-injection/SUMMARY.md) and its `audit.jsonl` |
| Engineering output | [`url-shortener/`](url-shortener/): code, `openapi.yaml`, migrations, tests, README |
| Validation and risk control | `Policy`, `Verifier`, [guardrails and risks](docs/ARCHITECTURE.md#guardrails) |
| Controlled autonomy | Approvals of design, live-data plans and release; `approve`, `reject`, `answer`, `stop` |
| Final engineering summary | `SUMMARY.md`, written for every run from recorded state |

**Assumptions:** the orchestrator is the main deliverable and the shortener is its test subject; one team on one machine is
enough for a prototype; a reviewer should be able to run everything without credentials.

The approvals in `evidence/` were made by `--auto-approve` and are labelled as not human.

## Setup

You need JDK 25 on `PATH` or in `JAVA_HOME`, and internet access for the first build. Works on macOS and Linux.

```bash
./sdlc run greenfield --auto-approve    # about a minute; no credentials needed
```

### With Docker instead

No Java needed. The first command runs the orchestrator, and the second starts the finished service with PostgreSQL:

```bash
docker compose run --rm sdlc run greenfield --auto-approve
SHORTENER_API_KEY=choose-a-key docker compose up --build    # http://localhost:8080
```

Every `./sdlc ...` command below works as `docker compose run --rm sdlc ...`. Runs are kept in a volume, so you can approve
a step from a new container. `docker compose --profile tools down --volumes` deletes everything.

## The three scenarios

| Scenario | Request | What it shows |
|---|---|---|
| `greenfield` | Build the service | Parallel tasks. The first URL validator accepts `javascript:` links, real tests fail, the workspace rolls back and only the responsible task and its dependents are redone |
| `brownfield` | Fix low click totals; add aliases and deactivation | Impact analysis of existing code. An edit to an applied migration is blocked by policy and redone as a new one. A concurrency test covers the fix |
| `ambiguous` | "Make our short links safer and faster" | The run stops to ask what that means. A later change re-plans the affected tasks and keeps the unaffected one |

Leave out `--auto-approve` to make the decisions yourself. The run stops at each checkpoint and prints the next command:

```bash
./sdlc run ambiguous
./sdlc answer  <run> "Block configured domains; cache lookups for 30 seconds" --as <name>
./sdlc show    <run> design
./sdlc approve <run> design --as <name>
./sdlc reject  <run> design --as <name> --reason "Explain the cache trade-off"
./sdlc audit   <run>      # every event, plus a tamper check
./sdlc metrics <run>
```

To see failure handling, add `--inject release` (release is rolled back, then retried) or `--inject review` (the review
agent is down, so a fallback hands the review to the approver). `stop` and `resume` pause and continue a run.

## Replay and live modes

**Replay is the default, and its agent responses are not recordings of live runs.** They were written with AI assistance
during development and include deliberate mistakes. Only the model is replaced: gates, builds, tests, approvals,
rollback and release all really run. Replay ignores the wording of your answers.

Live mode sends the same requests to real models through Spring AI. Set a key for one or more providers:

```bash
export ANTHROPIC_API_KEY=...   # and/or OPENAI_API_KEY, GEMINI_API_KEY, XAI_API_KEY
./sdlc run greenfield --live
./sdlc run brownfield --live --requirement "Add an endpoint that lists links created this week"
```

A router picks the model for each step:

| Tier | Starts here | Claude | OpenAI | Gemini | Grok |
|---|---|---|---|---|---|
| Strong | Requirements, design, plan, review, migrations | `claude-opus-5-6` | `gpt-6.3-astra` | `gemini-4-carbon` | `grok-4.7` |
| Balanced | Code and tests | `claude-sonnet-5-6` | `gpt-6.2-sol` | `gemini-4-neon` | `grok-4.7` |
| Fast | Documentation | `claude-haiku-5-5` | `gpt-6-luna` | `gemini-3.5-flash-lite` | `grok-4.3` |

- It uses the first provider that has a key, in the order shown. A rejected output moves up a tier, then to the next provider.
- With two or more providers, the review goes to a different one from the first choice for writing code.
- Every choice and its reason is in the audit log. Edit the lists under `sdlc.tiers` in `application.yaml`, or set
  `SDLC_MODEL=openai:gpt-6.2-sol` to use one model throughout.
- **Your code is sent to any provider whose key is set.** Unset keys you do not want used. Free tiers may train on what you send.
- `claude-opus-5-6` requires 30-day data retention.

So far, live mode has only been tested against local stubs of the APIs, not the real services. It runs model-written code,
so use the container: `docker compose run --rm sdlc run greenfield --live` passes on the keys you have exported.

## Trade-offs

| Choice | Why | What it costs |
|---|---|---|
| Spring AI, not direct API calls | One streaming and JSON-schema path for four providers, plus Spring configuration and testing | New provider features arrive later, and it adds many libraries. `AgentClient` keeps it replaceable |
| Own workflow engine, not Spring AI agents, LangGraph or Temporal | Re-planning by content hash and approvals tied to exact content are the core of the task, and it can be explained line by line | One machine only. At scale, Temporal could replace the engine and keep the steps |
| Rule-based model router, not an AI one | Free, repeatable and explained in the audit log | The starting tiers are judgement, not measured |
| Replay by default | Anyone can run it, and tests give the same result each time | Shows orchestration, not model quality |
| People approve design, live-data plans and release only | Approving every step teaches people to click yes | Code reaches the test stage unread; policy, tests and review stand in between |
| Pattern-based policy checks | Fast, clear and predictable | Can be evaded. They catch mistakes, not attacks, so production needs a sandbox |
| Each click is saved before redirecting | No lost clicks under load, on H2 or PostgreSQL | Every redirect waits for a database write ([figures](loadtest/README.md)) |
| `302` redirects with `no-store` | Every click is counted, and switching a link off works at once | Browsers cannot cache, so every visit reaches the service |

More decisions and known limits are in [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md#key-decisions).

## Testing

```bash
./gradlew test                       # engine, policy, stages, routing, and the model clients against stubs
(cd url-shortener && ./gradlew test) # the service
java loadtest/LoadTest.java url-shortener/build/libs/url-shortener.jar   # after ./gradlew bootJar there
docker/test.sh                       # builds both images and checks them
```

GitHub Actions runs both suites, the container checks, the service's tests on PostgreSQL, a load test, and all four runs in `evidence/` on every
push. The scenario and load-test jobs show their results on the run page. See [loadtest/](loadtest/README.md) for figures.

- **Engine tests** use small fake steps to cover parallelism, retries, fallback, repair limits, approvals, re-planning,
  safe stop, crash recovery and audit tampering.
- **Delivery tests** use a stand-in build script to cover who gets blamed for a failure, workspace and release rollback,
  tampering after approval, readiness checks and what a build can see of the environment.
- **Container checks** cover data surviving new containers, starting without a key, running as a normal user, and a full
  replay run with no network.
- **Scenario runs** are the end-to-end tests. Each builds and tests the service, starts it, and calls it over HTTP.
- **Not covered:** live model quality, whether the routing tiers are the best choice, sustained or multi-machine load, and databases other than H2 and PostgreSQL.
