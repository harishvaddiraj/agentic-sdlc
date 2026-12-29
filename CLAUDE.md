# Agentic SDLC

An orchestrator (`src/`) takes a requirement through design, code, tests, review and release. `url-shortener/` is the
service it builds. Read `README.md` for usage and `docs/ARCHITECTURE.md` for the design before changing the engine.

## Commands

Needs JDK 25. No credentials are needed unless you pass `--live`.

```bash
./gradlew test                                # orchestrator
(cd url-shortener && ./gradlew test)          # service, on H2
./sdlc run brownfield --auto-approve          # end to end, about 30 seconds
./gradlew test --tests '*EngineTest'          # one class
docker/test.sh                                # container checks, needs Docker running
```

To test the service on PostgreSQL, set `SHORTENER_TEST_DB_URL`, `SHORTENER_DB_URL`, `SHORTENER_DB_USER` and
`SHORTENER_DB_PASSWORD`.

## Rules that are easy to break

- **`url-shortener/` is generated output.** It must equal the workspace of a finished `ambiguous` run. To change the
  service, change every copy: `scenarios/*/baseline`, `scenarios/*/replay` and `url-shortener/`. Check it with
  `diff -r --exclude=build --exclude=.gradle var/runs/<ambiguous-run>/workspace url-shortener`.
- **Container files live in `docker/`**, not in `url-shortener/`, for the same reason.
- **Scenario baselines chain.** Brownfield starts from greenfield's result, and ambiguous from brownfield's.
- **`replay/task_T2/1` in greenfield is wrong on purpose**, as is brownfield's first `B1`. They show repair and policy
  blocks. Do not fix them.
- **`evidence/` comes from real runs.** Regenerate it by running the scenarios. Never edit it by hand.
- **`engine/` must not depend on `stage/`, `agent/` or anything about software delivery.** Its one shared type is the
  `Task` record in `model/`.
- Agents only return change sets. Only `Verifier` and `Releaser` may write code to disk.
- A new step belongs in `StageRegistry.skeleton()`. Plans must never be able to remove a gate or an approval.
- Never weaken a `Policy` rule to make a scenario pass.

## Conventions

- Test behaviour that matters if it breaks, not lines. A new guardrail needs a test that fails without it.
- Do not claim live-model results that were not measured. Replay responses are not recordings.
- Never commit `var/`, API keys or absolute local paths.
