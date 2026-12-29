package com.example.sdlc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.sdlc.engine.*;
import com.example.sdlc.engine.NodeSpec.Approval;
import com.example.sdlc.engine.RunState.NodeStatus;
import com.example.sdlc.engine.RunState.Status;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class EngineTest {
    @TempDir Path tmp;
    RunStore store;
    final Map<String, Steps.Handler> handlers = new HashMap<>();
    final Map<String, Steps.Gate> gates = new HashMap<>();
    Steps.Expander expander = (g, p) -> g;
    Steps.InputNeeded input = o -> List.of();
    int maxRepairs = 2;
    long maxTokens = 1000;

    @BeforeEach
    void setUp() { store = new RunStore(tmp, Clock.systemUTC()); }

    WorkflowEngine engine() {
        return new WorkflowEngine(store, new WorkflowEngine.Registry(handlers, gates, expander, (c, o) -> true, input),
                new WorkflowEngine.Limits(4, maxRepairs, maxTokens, Duration.ofMinutes(1), Duration.ZERO));
    }

    void create(NodeSpec... specs) {
        RunState r = new RunState();
        r.id = "r";
        r.requirement = "x";
        r.graph = new ArrayList<>(List.of(specs));
        r.graph.forEach(s -> { r.node(s.id()); handlers.putIfAbsent(s.handler(), c -> s.id()); });
        store.save(r);
    }

    long events(String type) { return store.audit("r").events().stream().filter(e -> e.type().equals(type)).count(); }

    @Test
    void independentStepsOverlapAndJoin() {
        var together = new CountDownLatch(2);
        Steps.Handler meet = c -> { together.countDown(); assertThat(together.await(5, TimeUnit.SECONDS)).isTrue(); return c.spec().id(); };
        handlers.put("a", meet);
        handlers.put("b", meet);
        handlers.put("join", c -> c.upstream("a", String.class) + c.upstream("b", String.class));
        create(NodeSpec.of("a"), NodeSpec.of("b"), NodeSpec.of("join", "a", "b"));
        assertThat(engine().drive("r").status).isEqualTo(Status.COMPLETED);
        assertThat(store.readArtifact("r", "join", 1, String.class)).isEqualTo("ab");
    }

    @Test
    void retriesAreBoundedAndCarryFeedback() {
        handlers.put("a", c -> { if (c.attempt() < 3) throw new IOException("boom" + c.attempt()); return c.feedback(); });
        create(NodeSpec.of("a").attempts(3));
        assertThat(engine().drive("r").status).isEqualTo(Status.COMPLETED);
        assertThat(store.readArtifact("r", "a", 1, List.class)).isEqualTo(List.of("boom1", "boom2"));
        assertThat(events("NODE_RETRY")).isEqualTo(2);
    }

    @Test
    void exhaustedRetriesUseTheFallbackOrFailTheRun() {
        handlers.put("a", c -> { throw new IOException("down"); });
        handlers.put("safe", c -> "fallback");
        create(NodeSpec.of("a").attempts(2).fallbackTo("safe"));
        assertThat(engine().drive("r").status).isEqualTo(Status.COMPLETED);

        create(NodeSpec.of("a").attempts(2), NodeSpec.of("b", "a"));
        RunState failed = engine().drive("r");
        assertThat(failed.status).isEqualTo(Status.FAILED);
        assertThat(failed.node("b").status).isEqualTo(NodeStatus.PENDING);
    }

    @Test
    void gateFailureBlocksOutput() {
        gates.put("no", (c, o) -> List.of("bad"));
        create(NodeSpec.of("a").exit("no"), NodeSpec.of("b", "a"));
        RunState r = engine().drive("r");
        assertThat(r.status).isEqualTo(Status.FAILED);
        assertThat(r.node("a").version).isZero();
    }

    @Test
    void approvalIsRequiredFromAHumanAndBoundToContent() {
        AtomicInteger released = new AtomicInteger();
        handlers.put("a", c -> "out" + c.humanInputs().size());
        handlers.put("release", c -> released.incrementAndGet());
        create(NodeSpec.of("a"), NodeSpec.of("release", "a").approval(Approval.BEFORE_EXECUTION), NodeSpec.of("end", "release"));
        assertThat(engine().drive("r").status).isEqualTo(Status.WAITING_FOR_APPROVAL);
        assertThatThrownBy(() -> engine().approve("r", "a", "sam")).hasMessageContaining("not awaiting approval");
        for (String notAPerson : new String[] {"agent-7", " Agent-7", "ENGINE", " ", null}) {
            assertThatThrownBy(() -> engine().approve("r", "release", notAPerson)).isInstanceOf(IllegalArgumentException.class);
        }
        engine().approve("r", "release", "sam");
        // The input changes after approval, so that approval must not carry over.
        engine().amend("r", "sam", "more");
        assertThat(engine().drive("r").status).isEqualTo(Status.WAITING_FOR_APPROVAL);
        assertThat(released).hasValue(0);
        engine().approve("r", "release", "sam");
        assertThat(engine().drive("r").status).isEqualTo(Status.COMPLETED);
        assertThat(released).hasValue(1);
    }

    @Test
    void rejectedOutputIsRedoneWithTheReason() {
        handlers.put("a", c -> "v" + c.invocation() + c.feedback());
        create(NodeSpec.of("a").approval(Approval.OUTPUT));
        engine().drive("r");
        engine().reject("r", "a", "sam", "too complex");
        engine().drive("r");
        assertThat(store.readArtifact("r", "a", 2, String.class)).contains("too complex");
    }

    @Test
    void rejectingASideEffectEndsTheRunWithoutRunningIt() {
        AtomicInteger released = new AtomicInteger();
        handlers.put("release", c -> released.incrementAndGet());
        create(NodeSpec.of("release").approval(Approval.BEFORE_EXECUTION));
        engine().drive("r");
        assertThat(engine().reject("r", "release", "sam", "not today").status).isEqualTo(Status.REJECTED);
        assertThat(engine().drive("r").status).isEqualTo(Status.REJECTED);
        assertThat(released).hasValue(0);
        assertThatThrownBy(() -> engine().amend("r", "sam", "more")).hasMessageContaining("closed");
    }

    @Test
    void aFailedEntryGateKeepsTheStepFromRunning() {
        AtomicInteger ran = new AtomicInteger();
        gates.put("closed", (c, o) -> List.of("not ready"));
        handlers.put("a", c -> ran.incrementAndGet());
        create(NodeSpec.of("a").entry("closed"));
        assertThat(engine().drive("r").status).isEqualTo(Status.FAILED);
        assertThat(ran).hasValue(0);
    }

    @Test
    void integrityFailuresAreNeverRetriedOrReplacedByAFallback() {
        handlers.put("a", c -> { throw new Steps.Fatal("tampered"); });
        handlers.put("safe", c -> "fallback");
        create(NodeSpec.of("a").attempts(3).fallbackTo("safe"));
        RunState r = engine().drive("r");
        assertThat(r.status).isEqualTo(Status.FAILED);
        assertThat(r.node("a").invocations).isEqualTo(1);
    }

    @Test
    void aFailedRunCanBeResumed() {
        AtomicInteger calls = new AtomicInteger();
        handlers.put("a", c -> { if (calls.incrementAndGet() == 1) throw new IOException("down"); return "ok"; });
        create(NodeSpec.of("a"), NodeSpec.of("b", "a"));
        assertThat(engine().drive("r").status).isEqualTo(Status.FAILED);
        assertThat(engine().drive("r").status).isEqualTo(Status.COMPLETED);
        assertThat(events("NODE_RESUMED")).isEqualTo(1);
    }

    @Test
    void changedUpstreamRerunsOnlyWhatDependsOnIt() {
        handlers.put("a", c -> "a" + c.humanInputs().size());
        handlers.put("same", c -> { c.upstream("a", String.class); return "constant"; });
        create(NodeSpec.of("a"), NodeSpec.of("same", "a"), NodeSpec.of("leaf", "same"),
                NodeSpec.of("gate", "leaf").approval(Approval.BEFORE_EXECUTION));
        engine().drive("r");
        engine().amend("r", "sam", "change");
        RunState r = engine().drive("r");
        assertThat(r.node("a").invocations).isEqualTo(2);
        assertThat(r.node("same").invocations).isEqualTo(2);
        assertThat(r.node("leaf").invocations).as("identical input, so not re-run").isEqualTo(1);
    }

    @Test
    void repairSendsFeedbackUpstreamAndIsBounded() {
        handlers.put("code", c -> c.feedback().isEmpty() ? "broken" : "fixed");
        handlers.put("verify", c -> {
            if (c.upstream("code", String.class).equals("broken")) throw new Steps.RepairNeeded("fail", Map.of("code", "fix it"));
            return "ok";
        });
        create(NodeSpec.of("code"), NodeSpec.of("verify", "code"));
        assertThat(engine().drive("r").status).isEqualTo(Status.COMPLETED);

        AtomicInteger runs = new AtomicInteger();
        handlers.put("verify", c -> { runs.incrementAndGet(); throw new Steps.RepairNeeded("fail", Map.of("code", "again")); });
        create(NodeSpec.of("code"), NodeSpec.of("verify", "code"));
        assertThat(engine().drive("r").status).isEqualTo(Status.FAILED);
        assertThat(runs).hasValue(maxRepairs + 1);
    }

    @Test
    void replanningAddsAndRemovesStepsAndKeepsUnchangedOnes() {
        handlers.put("plan", c -> c.humanInputs().isEmpty() ? List.of("x", "y") : List.of("x", "z"));
        handlers.put("work", c -> c.spec().id());
        expander = (g, plan) -> {
            List<NodeSpec> out = new ArrayList<>(List.of(NodeSpec.of("plan")));
            for (Object id : (List<?>) plan) {
                var task = new com.example.sdlc.model.Artifacts.Task((String) id, "", null, "", List.of(), List.of());
                out.add(NodeSpec.of((String) id, "plan").handledBy("work").forTask(task));
            }
            out.add(NodeSpec.of("gate", ((List<?>) plan).toArray(String[]::new)).approval(Approval.BEFORE_EXECUTION));
            return out;
        };
        create(NodeSpec.of("plan"));
        handlers.put("gate", c -> "done");
        engine().drive("r");
        engine().amend("r", "sam", "swap y for z");
        RunState r = engine().drive("r");
        assertThat(r.nodes).containsKeys("x", "z").doesNotContainKey("y");
        assertThat(r.node("x").invocations).isEqualTo(1);
        assertThat(events("GRAPH_REPLANNED")).isEqualTo(1);
    }

    @Test
    void waitsForHumanInputThenContinues() {
        input = o -> o.equals("unclear") ? List.of("which?") : List.of();
        handlers.put("a", c -> c.humanInputs().isEmpty() ? "unclear" : "clear");
        create(NodeSpec.of("a"), NodeSpec.of("b", "a"));
        assertThat(engine().drive("r").status).isEqualTo(Status.WAITING_FOR_INPUT);
        engine().amend("r", "sam", "this one");
        assertThat(engine().drive("r").status).isEqualTo(Status.COMPLETED);
    }

    @Test
    void safeStopAndTokenBudgetHaltBeforeTheNextStep() throws IOException {
        handlers.put("a", c -> { Files.writeString(c.store().stopFile("r"), ""); return "a"; });
        create(NodeSpec.of("a"), NodeSpec.of("b", "a"));
        RunState r = engine().drive("r");
        assertThat(r.status).isEqualTo(Status.SAFE_STOPPED);
        assertThat(r.node("b").invocations).isZero();
        Files.delete(store.stopFile("r"));
        assertThat(engine().drive("r").status).isEqualTo(Status.COMPLETED);

        handlers.put("a", c -> { c.tokens().addAndGet(5000); return "a"; });
        create(NodeSpec.of("a"), NodeSpec.of("b", "a"));
        assertThat(engine().drive("r").statusReason).contains("token budget");

        create(NodeSpec.of("a"));
        var noTime = new WorkflowEngine.Limits(4, 1, maxTokens, Duration.ofMillis(-1), Duration.ZERO);
        RunState late = new WorkflowEngine(store, new WorkflowEngine.Registry(handlers, gates, expander, (c, o) -> true, input), noTime).drive("r");
        assertThat(late.status).isEqualTo(Status.SAFE_STOPPED);
        assertThat(late.statusReason).contains("wall-clock");
    }

    @Test
    void recoversAStepInterruptedByACrash() {
        create(NodeSpec.of("a"));
        RunState r = store.load("r");
        r.node("a").status = NodeStatus.RUNNING;
        store.save(r);
        assertThat(engine().drive("r").status).isEqualTo(Status.COMPLETED);
        assertThat(events("NODE_RECOVERED")).isEqualTo(1);
    }

    @Test
    void onlyOneProcessMayDriveARun() throws Exception {
        create(NodeSpec.of("a"));
        try (var held = store.lock("r")) {
            assertThatThrownBy(() -> engine().drive("r")).hasMessageContaining("in use");
        }
    }

    @Test
    void hiddenDependenciesAreRefused() {
        handlers.put("b", c -> c.upstream("a", String.class));
        create(NodeSpec.of("a"), NodeSpec.of("b"));
        assertThat(engine().drive("r").status).isEqualTo(Status.FAILED);
    }

    @Test
    void auditDetectsTampering() throws IOException {
        create(NodeSpec.of("a"));
        engine().drive("r");
        Path log = store.dir("r").resolve("audit.jsonl");
        assertThat(AuditLog.verify(log)).isNull();
        Files.writeString(log, Files.readString(log).replace("NODE_SUCCEEDED", "NODE_APPROVED"));
        assertThat(AuditLog.verify(log)).contains("broken");
    }

    @Test
    void auditDetectsARemovedEventAndMetricsComeFromIt() throws IOException {
        handlers.put("a", c -> { if (c.attempt() == 1) throw new IOException("boom"); return "ok"; });
        create(NodeSpec.of("a").attempts(2));
        engine().drive("r");
        assertThat(Metrics.of(store.audit("r").events())).containsEntry("executions", 2L).containsEntry("executionSuccessRate", 0.5)
                .containsEntry("retries", 1L).containsEntry("recoveries", 1);
        Path log = store.dir("r").resolve("audit.jsonl");
        List<String> lines = new ArrayList<>(Files.readAllLines(log));
        lines.remove(1);
        Files.write(log, lines);
        assertThat(AuditLog.verify(log)).contains("broken at event 1");
    }

    @Test
    void cyclesAndUnknownDependenciesAreRejected() {
        assertThatThrownBy(() -> new Graph(List.of(NodeSpec.of("a", "b"), NodeSpec.of("b", "a")))).hasMessageContaining("Cycle");
        assertThatThrownBy(() -> new Graph(List.of(NodeSpec.of("a", "ghost")))).hasMessageContaining("Unknown");
    }
}
