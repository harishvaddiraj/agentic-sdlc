package com.example.sdlc.engine;

import com.example.sdlc.engine.NodeSpec.Approval;
import com.example.sdlc.engine.RunState.Node;
import com.example.sdlc.engine.RunState.NodeStatus;
import com.example.sdlc.engine.RunState.Status;
import java.nio.file.Files;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Drives a run to its next resting point: finished, failed, stopped, or waiting for a person.
 *
 * <p>One coordinator thread owns all state; workers only compute and report back. Staleness is decided
 * by content hash, so changed upstream output re-runs exactly what depended on it.
 */
public final class WorkflowEngine {
    public record Limits(int maxParallel, int maxRepairCycles, long maxTokens, Duration maxWallClock, Duration backoff) {}

    public record Registry(Map<String, Steps.Handler> handlers, Map<String, Steps.Gate> gates, Steps.Expander expander,
                           Steps.HighImpact highImpact, Steps.InputNeeded inputNeeded) {}

    private record Completion(String node, String inputHash, Object output, Throwable error, long tokens, long millis) {}

    /** Id of the step whose output defines the dynamic part of the graph. */
    public static final String PLAN = "plan";
    private static final String ENGINE = "engine";

    private final RunStore store;
    private final Registry registry;
    private final Limits limits;

    public WorkflowEngine(RunStore store, Registry registry, Limits limits) {
        this.store = store;
        this.registry = registry;
        this.limits = limits;
    }

    // ---------------------------------------------------------------- driving

    public RunState drive(String runId) {
        return locked(runId, (run, audit) -> {
            if (run.status == Status.COMPLETED || run.status == Status.REJECTED) return;
            recoverInterrupted(run, audit);
            run.status = Status.ACTIVE;
            run.statusReason = null;
            audit.record("DRIVE_STARTED", null, ENGINE, Map.of());
            loop(run, audit);
            audit.record("RUN_" + run.status, null, ENGINE, Map.of("reason", String.valueOf(run.statusReason)));
        });
    }

    private void loop(RunState run, AuditLog audit) throws InterruptedException {
        Instant deadline = store.clock().instant().plus(limits.maxWallClock());
        var done = new LinkedBlockingQueue<Completion>();
        int inFlight = 0;
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            while (true) {
                invalidateStale(run, audit);
                String halt = haltReason(run, deadline);
                if (halt == null) {
                    Graph graph = new Graph(run.graph);
                    for (NodeSpec spec : graph.nodes()) {
                        if (inFlight >= limits.maxParallel()) break;
                        if (!isReady(run, graph, spec) || pauseForApproval(run, graph, spec, audit)) continue;
                        start(run, graph, spec, audit, pool, done);
                        inFlight++;
                    }
                }
                store.save(run);
                if (inFlight == 0) {
                    settle(run, halt);
                    return;
                }
                complete(run, done.take(), audit);
                inFlight--;
            }
        }
    }

    private String haltReason(RunState run, Instant deadline) {
        for (var e : run.nodes.entrySet()) {
            if (e.getValue().status == NodeStatus.FAILED) return "node failed: " + e.getKey();
        }
        if (Files.exists(store.stopFile(run.id))) return "stop requested by operator";
        if (run.tokens > limits.maxTokens()) return "token budget exhausted";
        if (store.clock().instant().isAfter(deadline)) return "wall-clock budget exhausted";
        return null;
    }

    private void settle(RunState run, String halt) {
        var states = run.nodes.values().stream().map(n -> n.status).toList();
        run.statusReason = halt;
        if (states.contains(NodeStatus.FAILED)) run.status = Status.FAILED;
        else if (states.stream().allMatch(s -> s == NodeStatus.SUCCEEDED)) run.status = Status.COMPLETED;
        else if (halt != null) run.status = Status.SAFE_STOPPED;
        else if (states.contains(NodeStatus.AWAITING_INPUT)) run.status = Status.WAITING_FOR_INPUT;
        else if (states.contains(NodeStatus.AWAITING_APPROVAL)) run.status = Status.WAITING_FOR_APPROVAL;
        else throw new IllegalStateException("Run is stuck: " + run.nodes.keySet());
    }

    private void recoverInterrupted(RunState run, AuditLog audit) {
        run.nodes.forEach((id, n) -> {
            if (n.status == NodeStatus.RUNNING) {
                n.status = NodeStatus.PENDING;
                audit.record("NODE_RECOVERED", id, ENGINE, Map.of("reason", "process ended mid-execution"));
            } else if (n.status == NodeStatus.FAILED) {
                reset(n);
                audit.record("NODE_RESUMED", id, ENGINE, Map.of("reason", "operator resumed a failed run"));
            }
        });
    }

    // ------------------------------------------------- readiness and staleness

    private boolean isReady(RunState run, Graph graph, NodeSpec spec) {
        return run.node(spec.id()).status == NodeStatus.PENDING
                && spec.dependsOn().stream().allMatch(d -> isSettled(run, graph, d));
    }

    /** Settled means succeeded with every ancestor settled too, so nothing starts on soon-to-change input. */
    private boolean isSettled(RunState run, Graph graph, String id) {
        return run.node(id).status == NodeStatus.SUCCEEDED
                && graph.node(id).dependsOn().stream().allMatch(d -> isSettled(run, graph, d));
    }

    private void invalidateStale(RunState run, AuditLog audit) {
        Graph graph = new Graph(run.graph);
        for (NodeSpec spec : graph.nodes()) {
            Node n = run.node(spec.id());
            boolean holdsResult = n.status == NodeStatus.SUCCEEDED || n.status == NodeStatus.AWAITING_APPROVAL
                    || n.status == NodeStatus.AWAITING_INPUT;
            if (holdsResult && spec.dependsOn().stream().allMatch(d -> isSettled(run, graph, d))
                    && !inputHash(run, spec).equals(n.inputHash)) {
                reset(n);
                audit.record("NODE_INVALIDATED", spec.id(), ENGINE, Map.of("reason", "upstream output changed"));
            }
        }
    }

    /**
     * A task node hashes its own task definition rather than the whole plan, so re-planning
     * preserves work whose contract did not change.
     */
    private String inputHash(RunState run, NodeSpec spec) {
        List<Object> parts = new ArrayList<>();
        parts.add(run.baselineHash == null ? "" : run.baselineHash);
        if (spec.dependsOn().isEmpty()) {
            parts.add(run.requirement);
            parts.add(run.humanInputs);
        }
        if (spec.task() != null) parts.add(spec.task());
        for (String d : spec.dependsOn()) {
            if (spec.task() != null && d.equals(PLAN)) continue;
            parts.add(List.of(d, String.valueOf(run.node(d).outputHash)));
        }
        return Json.hash(parts);
    }

    private static void reset(Node n) {
        n.status = NodeStatus.PENDING;
        n.attempts = 0;
        n.onFallback = false;
    }

    // --------------------------------------------------------------- execution

    private boolean pauseForApproval(RunState run, Graph graph, NodeSpec spec, AuditLog audit) {
        Node n = run.node(spec.id());
        String hash = inputHash(run, spec);
        if (spec.approval() != Approval.BEFORE_EXECUTION || hash.equals(n.approvedHash)) return false;
        n.status = NodeStatus.AWAITING_APPROVAL;
        n.inputHash = hash;
        audit.record("APPROVAL_REQUESTED", spec.id(), ENGINE, Map.of("hash", hash, "kind", "before-execution"));
        return true;
    }

    private void start(RunState run, Graph graph, NodeSpec spec, AuditLog audit,
                       java.util.concurrent.ExecutorService pool, LinkedBlockingQueue<Completion> done) {
        Node n = run.node(spec.id());
        n.status = NodeStatus.RUNNING;
        n.attempts++;
        n.invocations++;
        n.inputHash = inputHash(run, spec);
        String inputHash = n.inputHash;
        String handler = n.onFallback ? spec.fallback() : spec.handler();
        NodeContext ctx = context(run, graph, spec, audit);
        Map<String, Object> lineage = new LinkedHashMap<>();
        spec.dependsOn().forEach(d -> lineage.put(d, "v" + run.node(d).version));
        audit.record("NODE_STARTED", spec.id(), handler,
                Map.of("attempt", n.attempts, "inputHash", inputHash, "inputs", lineage));
        Duration wait = n.attempts > 1 ? limits.backoff().multipliedBy(1L << Math.min(n.attempts - 2, 5)) : Duration.ZERO;
        pool.submit(() -> {
            long t0 = System.nanoTime();
            Object out = null;
            Throwable error = null;
            try {
                Thread.sleep(wait);
                requireGates(spec.entryGates(), ctx, null);
                out = registry.handlers().get(handler).run(ctx);
                requireGates(spec.exitGates(), ctx, out);
            } catch (Throwable t) {
                error = t;
            }
            done.add(new Completion(spec.id(), inputHash, out, error, ctx.tokens().get(), (System.nanoTime() - t0) / 1_000_000));
        });
    }

    private NodeContext context(RunState run, Graph graph, NodeSpec spec, AuditLog audit) {
        Map<String, Integer> versions = new HashMap<>();
        graph.ancestors(spec.id()).forEach(a -> versions.put(a, run.node(a).version));
        Node n = run.node(spec.id());
        return new NodeContext(run.id, run.scenario, run.requirement, List.copyOf(run.humanInputs),
                List.copyOf(run.injectedFaults), spec, graph, n.attempts, n.invocations, List.copyOf(n.feedback),
                Map.copyOf(versions), store, audit, new AtomicLong());
    }

    private void requireGates(List<String> names, NodeContext ctx, Object output) {
        for (String name : names) {
            List<String> violations = registry.gates().get(name).check(ctx, output);
            ctx.audit().record(violations.isEmpty() ? "GATE_PASSED" : "GATE_FAILED", ctx.spec().id(), "gate:" + name,
                    Map.of("violations", violations));
            if (!violations.isEmpty()) {
                throw new IllegalStateException("Gate '" + name + "' failed: " + String.join("; ", violations));
            }
        }
    }

    private void complete(RunState run, Completion c, AuditLog audit) {
        Graph graph = new Graph(run.graph);
        NodeSpec spec = graph.node(c.node());
        Node n = run.node(c.node());
        run.tokens += c.tokens();
        if (c.error() == null) succeed(run, graph, spec, n, c, audit);
        else fail(run, spec, n, c, audit);
    }

    private void succeed(RunState run, Graph graph, NodeSpec spec, Node n, Completion c, AuditLog audit) {
        n.version++;
        n.outputHash = Json.hash(c.output());
        n.feedback.clear();
        store.writeArtifact(run.id, spec.id(), n.version, c.output());
        audit.record("NODE_SUCCEEDED", spec.id(), ENGINE, Map.of("version", n.version, "outputHash", n.outputHash,
                "millis", c.millis(), "tokens", c.tokens(), "fallback", n.onFallback));

        List<String> questions = registry.inputNeeded().questions(c.output());
        if (!questions.isEmpty()) {
            n.status = NodeStatus.AWAITING_INPUT;
            audit.record("INPUT_REQUESTED", spec.id(), ENGINE, Map.of("questions", questions));
            return;
        }
        boolean needsApproval = spec.approval() == Approval.OUTPUT
                || spec.approval() == Approval.OUTPUT_IF_HIGH_IMPACT
                && registry.highImpact().test(context(run, graph, spec, audit), c.output());
        if (needsApproval && !n.outputHash.equals(n.approvedHash)) {
            n.status = NodeStatus.AWAITING_APPROVAL;
            audit.record("APPROVAL_REQUESTED", spec.id(), ENGINE, Map.of("hash", n.outputHash, "kind", "output"));
        } else {
            n.status = NodeStatus.SUCCEEDED;
        }
        if (spec.id().equals(PLAN)) replan(run, n, c.output(), audit);
    }

    private void replan(RunState run, Node planNode, Object plan, AuditLog audit) {
        Map<String, NodeSpec> before = new LinkedHashMap<>();
        run.graph.forEach(s -> before.put(s.id(), s));
        run.graph = new ArrayList<>(new Graph(registry.expander().expand(run.graph, plan)).nodes());
        List<String> added = new ArrayList<>();
        List<String> changed = new ArrayList<>();
        for (NodeSpec s : run.graph) {
            NodeSpec old = before.remove(s.id());
            if (old == null) added.add(s.id());
            else if (!old.equals(s)) changed.add(s.id());
            run.node(s.id());
        }
        before.keySet().forEach(run.nodes::remove);
        audit.record(planNode.version == 1 ? "GRAPH_PLANNED" : "GRAPH_REPLANNED", PLAN, ENGINE,
                Map.of("added", added, "changed", changed, "removed", List.copyOf(before.keySet())));
    }

    private void fail(RunState run, NodeSpec spec, Node n, Completion c, AuditLog audit) {
        String message = c.error().getMessage() == null ? c.error().toString() : c.error().getMessage();
        audit.record("NODE_FAILED", spec.id(), ENGINE,
                Map.of("attempt", n.attempts, "error", message, "millis", c.millis(), "tokens", c.tokens()));

        if (c.error() instanceof Steps.RepairNeeded repair) {
            if (run.repairCycles >= limits.maxRepairCycles()) {
                n.status = NodeStatus.FAILED;
                audit.record("REPAIR_EXHAUSTED", spec.id(), ENGINE, Map.of("cycles", run.repairCycles));
                return;
            }
            run.repairCycles++;
            reset(n);
            repair.feedbackByNode.forEach((id, feedback) -> {
                Node target = run.node(id);
                reset(target);
                target.feedback.add(feedback);
            });
            audit.record("REPAIR_SCHEDULED", spec.id(), ENGINE,
                    Map.of("cycle", run.repairCycles, "targets", List.copyOf(repair.feedbackByNode.keySet())));
        } else if (!(c.error() instanceof Steps.Fatal) && n.attempts < spec.maxAttempts()) {
            n.status = NodeStatus.PENDING;
            n.feedback.add(message);
            audit.record("NODE_RETRY", spec.id(), ENGINE, Map.of("nextAttempt", n.attempts + 1));
        } else if (!(c.error() instanceof Steps.Fatal) && spec.fallback() != null && !n.onFallback) {
            n.status = NodeStatus.PENDING;
            n.onFallback = true;
            audit.record("NODE_FALLBACK", spec.id(), ENGINE, Map.of("handler", spec.fallback()));
        } else {
            n.status = NodeStatus.FAILED;
        }
    }

    // ----------------------------------------------------------- human actions

    public RunState approve(String runId, String nodeId, String actor) {
        requireHuman(actor);
        return locked(runId, (run, audit) -> {
            Node n = awaiting(run, nodeId);
            boolean before = new Graph(run.graph).node(nodeId).approval() == Approval.BEFORE_EXECUTION;
            n.approvedHash = before ? n.inputHash : n.outputHash;
            n.status = before ? NodeStatus.PENDING : NodeStatus.SUCCEEDED;
            audit.record("APPROVED", nodeId, actor, Map.of("hash", n.approvedHash));
        });
    }

    /** Rejecting an artifact sends it back with the reason. Rejecting a side effect ends the run. */
    public RunState reject(String runId, String nodeId, String actor, String reason) {
        requireHuman(actor);
        return locked(runId, (run, audit) -> {
            Node n = awaiting(run, nodeId);
            audit.record("REJECTED", nodeId, actor, Map.of("reason", reason));
            if (new Graph(run.graph).node(nodeId).approval() == Approval.BEFORE_EXECUTION) {
                run.status = Status.REJECTED;
                run.statusReason = reason;
            } else {
                reset(n);
                n.feedback.add("Rejected by " + actor + ": " + reason);
            }
        });
    }

    /** Adds an answer or changed requirement. Hash-based staleness then re-plans whatever it affects. */
    public RunState amend(String runId, String actor, String text) {
        requireHuman(actor);
        return locked(runId, (run, audit) -> {
            if (run.status == Status.COMPLETED || run.status == Status.REJECTED) {
                throw new IllegalStateException("Run is closed; start a new one");
            }
            run.humanInputs.add(text);
            audit.record("REQUIREMENT_AMENDED", null, actor, Map.of("text", text));
        });
    }

    private static Node awaiting(RunState run, String nodeId) {
        Node n = run.nodes.get(nodeId);
        if (n == null || n.status != NodeStatus.AWAITING_APPROVAL) {
            throw new IllegalStateException(nodeId + " is not awaiting approval");
        }
        return n;
    }

    private static void requireHuman(String actor) {
        if (actor == null || actor.isBlank() || actor.strip().toLowerCase(java.util.Locale.ROOT).startsWith("agent")
                || actor.strip().equalsIgnoreCase(ENGINE)) {
            throw new IllegalArgumentException("A named approver is required; agents cannot approve");
        }
    }

    private interface Action { void apply(RunState run, AuditLog audit) throws InterruptedException; }

    private RunState locked(String runId, Action action) {
        try (var ignored = store.lock(runId)) {
            RunState run = store.load(runId);
            action.apply(run, store.audit(runId));
            store.save(run);
            return run;
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
