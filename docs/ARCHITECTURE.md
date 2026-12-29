# Architecture

## Principle

A model's output is a proposal. It becomes an artifact only after deterministic checks pass, and it causes a side effect
only after a person approves it.

## Control flow

```mermaid
flowchart LR
  R[requirements] --> D[design]
  I[impact] --> D
  D -->|human approval| P[plan]
  P -->|approval if it migrates live data| T1[task]
  P --> T2[task]
  P --> T3[task]
  T1 --> V[verify: build and test]
  T2 --> V
  T3 --> V
  V --> W[review]
  V --> C[readiness]
  W --> L[release]
  C --> L
  V -. repair .-> T1
  W -. repair .-> T2
  R -. blocking question .-> H((person))
  H -. answer or change .-> R
```

The tasks between `plan` and `verify` come from the plan itself, with their own dependencies. A plan can add tasks but
cannot remove `verify`, `review`, `readiness`, `release` or their gates.

## Components

| Package | Responsibility |
|---|---|
| `engine` | Generic workflow engine. Knows nothing about software delivery or AI |
| `stage` | The SDLC on that engine: steps, gates, policy, verification, release |
| `agent` | One interface to a model, with live (Spring AI) and replay versions, and the model router |
| `model` | Typed records passed between steps, which also define the model's JSON schema |
| `cli` | Commands and settings |

## How the engine works

- **State.** One coordinator thread owns all state. Workers run on virtual threads, receive a read-only view and report
  back through a queue. State is saved after every transition, so a run can resume after a crash.
- **Re-planning.** Every step records a hash of its inputs. When an upstream output changes, steps with different input
  hashes run again. If a re-run gives the same output, the change stops there. A task hashes its own definition, not the
  whole plan, so a new plan keeps work whose contract did not change.
- **Failure handling**, in order: retry with feedback, then a fallback if there is one, then stop the run. If the fault lies
  in earlier work, `verify` and `review` send feedback to the task that owns the code. Repairs are limited to 3 per run.
- **Parallel safety.** Agents return change sets and never write files. `verify` is the only place they are combined, and
  the plan gate refuses parallel tasks that own the same paths.
- **Approvals** apply to a content hash. If what was approved changes, approval is needed again. Release also checks that
  the files still match the tree that passed the tests.
- **Rollback.** A failed build resets the workspace to the baseline. A release that fails its smoke test restores the
  previous version.
- **Safe stop.** An operator, the token budget or the time budget can stop a run. No new steps start, and running ones finish.

## Guardrails

| Area | Controls |
|---|---|
| Security | No writes outside the workspace; secret and dangerous-API patterns; builds do not receive the model API key |
| Change control | Tasks write only to paths they own; build and CI files are locked; applied migrations cannot be edited |
| Compliance | No destructive SQL; no disabled, deleted or dropped tests; named approvers; hash-chained audit log |

Metrics (success rate, retries, repairs, rollbacks, MTTR, latency) are calculated from the audit log, so they can always
be recomputed. MTTR is the average time from a step's first failure to its next success.

## Key decisions

| Decision | Why | Cost |
|---|---|---|
| Custom engine | Content-hash re-planning and hash-bound approvals are the core of the problem, and it is small enough to explain fully | No distributed execution. At scale I would look at Temporal and keep the stage layer |
| Files, not a database | Reviewers can read every artifact and decision | One machine; a file lock allows one process per run |
| Impact analysis by code, not a model | Repeatable, and it catches designs that name files that do not exist | Matches type names, so it over-reports and misses reflection |
| Route models by rule, not by asking a model | Free, repeatable and explainable; gates and tests catch a weak first choice, and a retry uses a stronger model or another provider | Starting tiers are judgement, not yet tuned on live runs |
| Replay by default | Anyone can run it with no key and get the same result | Shows orchestration, not model quality |
| Unchanged tasks are kept after a design change | Avoids paying for the same work twice | Relies on the plan reflecting the design change; tests and review are the safety net |

## Risks and limitations

- **Generated code is only partly isolated.** Policy checks are patterns and can be evaded. The supplied container
  keeps it off your files and runs it as a normal user, but a live run has network access and shares that container with
  the API keys. Production needs a separate, offline container for each build.
- **Approver names are not authenticated.** Production needs single sign-on and a rule that authors cannot approve their own work.
- **The audit log detects edits, not replacement.** Someone with file access could rewrite the whole chain. Production needs
  write-once storage or signed checkpoints.
- **Release means a local directory** and a smoke test, not a real deployment. Database rollback is not automated.
- **Safe stop waits** for running steps, including a model call or build.
- **Three API styles behind one interface.** Claude uses its Messages API, OpenAI and Grok the Responses API, and Gemini its
  OpenAI-compatible API. The differences stay inside `ModelProvider`.
- **Failure attribution is a heuristic.** It uses test and file names. If nothing matches, all code and test tasks are redone.
- **The whole codebase goes into each prompt**, up to a fixed size, after which the run fails. Larger systems need retrieval.
