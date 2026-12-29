package com.example.sdlc.stage;

import com.example.sdlc.agent.AgentClient;
import com.example.sdlc.agent.ModelRouter;
import com.example.sdlc.engine.AuditLog;
import com.example.sdlc.engine.Graph;
import com.example.sdlc.engine.NodeContext;
import com.example.sdlc.engine.NodeSpec;
import com.example.sdlc.engine.NodeSpec.Approval;
import com.example.sdlc.engine.Steps;
import com.example.sdlc.engine.Steps.RepairNeeded;
import com.example.sdlc.engine.WorkflowEngine;
import com.example.sdlc.engine.WorkflowEngine.Registry;
import com.example.sdlc.model.Artifacts.*;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** Defines the SDLC on top of the generic engine: which steps exist, what runs them and what gates them. */
public final class StageRegistry {
    private static final int MAX_TASKS = 12;
    private final AgentClient agents;
    private final Optional<ModelRouter> router;
    private final Path releases;

    /** @param router empty in replay mode, where no model is chosen and claiming one would be misleading */
    public StageRegistry(AgentClient agents, Optional<ModelRouter> router, Path releases) {
        this.agents = agents;
        this.router = router;
        this.releases = releases;
    }

    public static String taskNode(String taskId) { return "task:" + taskId; }

    /** The fixed skeleton. Planning inserts tasks between plan and verify, and can never remove a control. */
    public static List<NodeSpec> skeleton() {
        return List.of(
                NodeSpec.of("requirements").exit("requirement-complete").attempts(3),
                NodeSpec.of("impact").attempts(1),
                NodeSpec.of("design", "requirements", "impact").exit("design-grounded").attempts(3).approval(Approval.OUTPUT),
                NodeSpec.of(WorkflowEngine.PLAN, "requirements", "impact", "design").exit("plan-valid").attempts(3)
                        .approval(Approval.OUTPUT_IF_HIGH_IMPACT),
                NodeSpec.of("verify", WorkflowEngine.PLAN).exit("tests-meaningful").attempts(2),
                NodeSpec.of("review", "requirements", "design", "verify").exit("review-usable").attempts(2).fallbackTo("review-fallback"),
                NodeSpec.of("readiness", "requirements", "impact", "verify"),
                NodeSpec.of("release", "review", "readiness", "verify").entry("all-checks-passed").attempts(2)
                        .approval(Approval.BEFORE_EXECUTION));
    }

    public Registry registry() {
        Map<String, Steps.Handler> handlers = new LinkedHashMap<>();
        handlers.put("requirements", ctx -> ask(ctx, Prompts.REQUIREMENTS, Requirement.class));
        handlers.put("impact", ctx -> ImpactAnalyzer.analyze(ctx.baseline()));
        handlers.put("design", ctx -> ask(ctx, Prompts.DESIGN, Design.class));
        handlers.put("plan", ctx -> ask(ctx, Prompts.PLAN, Plan.class));
        handlers.put("implement", ctx -> ask(ctx, Prompts.CODE, ChangeSet.class));
        handlers.put("verify", Verifier::run);
        handlers.put("review", this::review);
        handlers.put("review-fallback", ctx -> new Review(Verdict.NEEDS_HUMAN_ATTENTION,
                "The review agent was unavailable. No independent review took place; the release approver must do it.", List.of()));
        handlers.put("readiness", StageRegistry::readiness);
        handlers.put("release", new Releaser(releases)::run);

        Map<String, Steps.Gate> gates = new LinkedHashMap<>();
        gates.put("requirement-complete", (ctx, o) -> requirementGate((Requirement) o));
        gates.put("design-grounded", (ctx, o) -> designGate(ctx, (Design) o));
        gates.put("plan-valid", (ctx, o) -> planGate((Plan) o));
        gates.put("policy", (ctx, o) -> Policy.check((ChangeSet) o, ctx.spec().task(), ctx.baseline()));
        gates.put("tests-meaningful", (ctx, o) -> testsGate((Verification) o));
        gates.put("review-usable", (ctx, o) -> ((Review) o).verdict() == null ? List.of("no verdict") : List.of());
        gates.put("all-checks-passed", (ctx, o) -> ctx.upstream("readiness", Readiness.class).checks().stream()
                .filter(c -> !c.passed()).map(c -> c.name() + ": " + c.evidence()).toList());

        return new Registry(handlers, gates, StageRegistry::expand, StageRegistry::highImpact, StageRegistry::questions);
    }

    private <T> T ask(NodeContext ctx, String role, Class<T> type) throws Exception {
        boolean afterVerify = ctx.versions().containsKey("verify");
        ModelRouter.Model model = null;
        if (router.isPresent()) {
            var route = router.get().route(ctx.spec().id(), ctx.spec().task() == null ? null : ctx.spec().task().kind(), ctx.feedback().size());
            model = route.model();
            ctx.audit().record("MODEL_SELECTED", ctx.spec().id(), "router", Map.of("model", model.toString(), "reason", route.reason()));
        }
        var response = agents.call(new AgentClient.Request(ctx.scenario(), ctx.runId(), ctx.spec().id(), ctx.invocation(), model,
                Prompts.system(role), Prompts.user(ctx, afterVerify ? ctx.workspace() : ctx.baseline())), type);
        ctx.tokens().addAndGet(response.tokens());
        return response.value();
    }

    private Review review(NodeContext ctx) throws Exception {
        if (ctx.fault("review")) throw new java.io.IOException("Injected fault: review agent unavailable");
        Review review = ask(ctx, Prompts.REVIEW, Review.class);
        if (review.verdict() != Verdict.REQUEST_CHANGES) return review;
        Map<String, String> feedback = new LinkedHashMap<>();
        for (Finding f : review.findings()) {
            for (NodeSpec s : ctx.graph().nodes()) {
                if (s.task() != null && s.task().ownedPaths().stream().anyMatch(p -> Policy.covers(p, String.valueOf(f.path())))) {
                    feedback.merge(s.id(), f.path() + ": " + f.detail(), (a, b) -> a + "\n" + b);
                }
            }
        }
        // A blocking finding nobody owns cannot be repaired automatically, so a person has to look.
        if (feedback.isEmpty()) return new Review(Verdict.NEEDS_HUMAN_ATTENTION, review.summary(), review.findings());
        throw new RepairNeeded("Reviewer requested changes", feedback);
    }

    private static Readiness readiness(NodeContext ctx) {
        Verification v = ctx.upstream("verify", Verification.class);
        List<String> paths = v.changedFiles().stream().map(s -> s.substring(2)).toList();
        String chain = AuditLog.verify(ctx.dir().resolve("audit.jsonl"));
        List<String> untested = v.changedFiles().stream().anyMatch(p -> p.contains("src/test/")) ? List.of() : List.of("no test changed");
        boolean apiChanged = paths.stream().anyMatch(StageRegistry::definesApi);
        return new Readiness(List.of(
                new Check("tests pass", v.failures() == 0 && v.tests() > 0, v.tests() + " run, " + v.failures() + " failed, " + v.skipped() + " skipped"),
                new Check("change is tested", untested.isEmpty(), untested.isEmpty() ? "test sources changed" : untested.getFirst()),
                new Check("API contract is current", !apiChanged || paths.contains("openapi.yaml"),
                        apiChanged ? "API sources changed; openapi.yaml " + (paths.contains("openapi.yaml") ? "updated" : "not updated") : "no API change"),
                new Check("runbook is current", paths.contains("README.md"), paths.contains("README.md") ? "README.md updated" : "README.md not updated"),
                new Check("audit chain is intact", chain == null, chain == null ? "all hashes verified" : chain)));
    }

    /** Error handlers count too: they decide which status codes a client can receive. */
    static boolean definesApi(String path) {
        return path.startsWith("src/main/") && path.matches(".*(Controller|ExceptionHandler)\\.java");
    }

    // ------------------------------------------------------------------ gates

    private static List<String> requirementGate(Requirement r) {
        List<String> v = new ArrayList<>();
        if (blank(r.problemStatement())) v.add("problem statement missing");
        if (empty(r.functional())) v.add("no functional requirements");
        if (empty(r.acceptanceCriteria())) v.add("no acceptance criteria");
        return v;
    }

    private static List<String> designGate(NodeContext ctx, Design d) {
        List<String> v = new ArrayList<>();
        if (empty(d.components())) v.add("no components");
        if (empty(d.decisions())) v.add("no decisions recorded");
        if (empty(d.risks())) v.add("no risks identified");
        Impact impact = ctx.upstream("impact", Impact.class);
        if (impact.brownfield()) {
            if (empty(d.impactedPaths())) v.add("existing codebase but no impacted paths listed");
            for (String p : orEmpty(d.impactedPaths())) {
                if (!java.nio.file.Files.isRegularFile(Workspace.resolve(ctx.baseline(), p))) v.add("impacted path does not exist: " + p);
            }
        }
        return v;
    }

    static List<String> planGate(Plan p) {
        if (empty(p.tasks())) return List.of("no tasks");
        List<String> v = new ArrayList<>();
        if (p.tasks().size() > MAX_TASKS) v.add("more than " + MAX_TASKS + " tasks");
        for (TaskKind required : List.of(TaskKind.TEST, TaskKind.DOCS)) {
            if (p.tasks().stream().noneMatch(t -> t.kind() == required)) v.add("no " + required + " task");
        }
        for (Task t : p.tasks()) {
            if (t.id() == null || !t.id().matches("[A-Za-z0-9_-]{1,20}")) return List.of("invalid task id: " + t.id());
            if (empty(t.ownedPaths())) v.add(t.id() + " owns no paths");
            for (String path : orEmpty(t.ownedPaths())) {
                if (Policy.WRITABLE.stream().noneMatch(w -> Policy.covers(w, path))) v.add(t.id() + " claims protected path " + path);
            }
        }
        if (!v.isEmpty()) return v;
        Graph g;
        try {
            g = new Graph(p.tasks().stream().map(t -> NodeSpec.of(t.id(), orEmpty(t.dependsOn()).toArray(String[]::new))).toList());
        } catch (IllegalArgumentException e) {
            return List.of(e.getMessage());
        }
        for (Task a : p.tasks()) {
            for (Task b : p.tasks()) {
                if (a.id().compareTo(b.id()) >= 0 || g.ancestors(a.id()).contains(b.id()) || g.ancestors(b.id()).contains(a.id())) continue;
                Set<String> shared = new HashSet<>();
                for (String x : a.ownedPaths()) for (String y : b.ownedPaths()) if (Policy.covers(x, y) || Policy.covers(y, x)) shared.add(y);
                if (!shared.isEmpty()) v.add("parallel tasks " + a.id() + " and " + b.id() + " both own " + shared);
            }
        }
        return v;
    }

    private static List<String> testsGate(Verification r) {
        List<String> v = new ArrayList<>();
        if (r.tests() == 0) v.add("no tests ran");
        if (r.skipped() > 0) v.add(r.skipped() + " tests skipped");
        return v;
    }

    // --------------------------------------------------------------- planning

    static List<NodeSpec> expand(List<NodeSpec> current, Object output) {
        List<Task> tasks = ((Plan) output).tasks();
        List<NodeSpec> out = new ArrayList<>();
        for (NodeSpec s : current) {
            if (s.task() != null) continue;
            if (!s.id().equals("verify")) {
                out.add(s);
                continue;
            }
            List<String> deps = new ArrayList<>(List.of(WorkflowEngine.PLAN));
            for (Task t : tasks) {
                List<String> on = new ArrayList<>(List.of(WorkflowEngine.PLAN));
                orEmpty(t.dependsOn()).forEach(d -> on.add(taskNode(d)));
                out.add(NodeSpec.of(taskNode(t.id()), on.toArray(String[]::new)).handledBy("implement").exit("policy").attempts(3).forTask(t));
                deps.add(taskNode(t.id()));
            }
            out.add(NodeSpec.of("verify", deps.toArray(String[]::new)).exit(s.exitGates().toArray(String[]::new)).attempts(s.maxAttempts()));
        }
        return out;
    }

    /** Schema changes to an existing system touch live data, so a person approves that plan. */
    private static boolean highImpact(NodeContext ctx, Object output) {
        return output instanceof Plan p && ctx.upstream("impact", Impact.class).brownfield()
                && p.tasks().stream().anyMatch(t -> t.kind() == TaskKind.MIGRATION);
    }

    private static List<String> questions(Object output) {
        if (!(output instanceof Requirement r)) return List.of();
        return orEmpty(r.ambiguities()).stream().filter(Ambiguity::blocking).map(a -> a.id() + ": " + a.question()).toList();
    }

    private static boolean blank(String s) { return s == null || s.isBlank(); }

    private static boolean empty(List<?> l) { return l == null || l.isEmpty(); }

    private static <T> List<T> orEmpty(List<T> l) { return l == null ? List.of() : l; }
}
