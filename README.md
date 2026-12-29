# Agentic SDLC: from requirement to released service

An orchestrator that takes a requirement through analysis, design, planning, implementation, testing, review and
release. AI agents propose the work. Ordinary Java code decides what may run, and people approve what matters.
Its test subject is a URL shortener, built and then changed twice by the orchestrator.

| Path | What it is |
|---|---|
| `src/` | The orchestrator: Java 25, Spring Boot 4.2, Spring AI 2.1 |
| `scenarios/` | Three requests with their starting code and replay responses |
| `url-shortener/` | The finished service, after all three scenarios |
| `evidence/` | Summaries and audit logs from real runs |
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

## The three scenarios

| Scenario | Request | What it shows |
|---|---|---|
| `greenfield` | Build the service | Parallel tasks. The first URL validator accepts `javascript:` links, real tests fail, the workspace rolls back and only the responsible task and its dependents are redone |
| `brownfield` | Fix low click totals; add aliases and deactivation | Impact analysis of existing code. An edit to an applied migration is blocked by policy and redone as a new one. A concurrency test covers the fix |
| `ambiguous` | "Make our short links safer and faster" | The run stops to ask what that means. A later change re-plans the affected tasks and keeps the unaffected one |

Leave out `--auto-approve` to make the decisions yourself. The run stops at each checkpoint and prints the next command:

```bash
./sdlc run ambiguous
./sdlc answer  <run> "Block configured domains; cache lookups for 30 seconds" --as Priya
./sdlc show    <run> design
./sdlc approve <run> design --as Priya
./sdlc reject  <run> design --as Priya --reason "Explain the cache trade-off"
./sdlc audit   <run>      # every event, plus a tamper check
./sdlc metrics <run>
```

To see failure handling, add `--inject release` (release is rolled back, then retried) or `--inject review` (the review
agent is down, so a fallback hands the review to the approver). `stop` and `resume` pause and continue a run.

## Replay and live modes

**Replay is the default, and its agent responses are not recordings of live runs.** They were written with AI assistance
during development and include deliberate mistakes. Only the model is replaced: gates, builds, tests, approvals,
rollback and release all really run. Replay ignores the wording of your answers.

Live mode sends the same requests to Claude through Spring AI:

```bash
export ANTHROPIC_API_KEY=...
./sdlc run greenfield --live
./sdlc run brownfield --live --requirement "Add an endpoint that lists links created this week"
```

A router picks the model for each step, and moves up a tier whenever an output is rejected:

| Tier | Default model | Starts here |
|---|---|---|
| Strong | `claude-opus-5-6` | Requirements, design, plan, review, migrations |
| Balanced | `claude-sonnet-5-6` | Code and tests |
| Fast | `claude-haiku-5-5` | Documentation |

Every choice and its reason is in the audit log. Change the tiers under `sdlc.models` in `application.yaml`, or set
`SDLC_MODEL` to use one model throughout. `claude-opus-5-6` requires 30-day data retention.

So far, live mode has only been tested against a local stub of the API, not the real service. It runs model-written code
on your machine with your permissions, so use a container or a disposable machine.

## Testing

```bash
./gradlew test                       # engine, policy, stages, and the Claude client against a stub
(cd url-shortener && ./gradlew test) # the service
```

GitHub Actions runs both suites and all four runs in `evidence/` on every push. Each scenario job shows its summary.

- **Engine tests** use small fake steps to cover parallelism, retries, fallback, repair limits, approvals, re-planning,
  safe stop, crash recovery and audit tampering.
- **Scenario runs** are the end-to-end tests. Each builds and tests the service, starts it, and calls it over HTTP.
- **Not covered:** live model quality, whether the routing tiers are the best choice, load or latency, and databases other than H2.
