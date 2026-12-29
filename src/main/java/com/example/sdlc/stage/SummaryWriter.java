package com.example.sdlc.stage;

import com.example.sdlc.engine.AuditLog;
import com.example.sdlc.engine.Metrics;
import com.example.sdlc.engine.RunState;
import com.example.sdlc.engine.RunStore;
import com.example.sdlc.model.Artifacts.*;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;

/** Renders the final engineering summary from recorded state only; no model is involved. */
public final class SummaryWriter {
    private SummaryWriter() {}

    public static Path write(RunStore store, String runId) throws IOException {
        RunState run = store.load(runId);
        List<AuditLog.Event> events = store.audit(runId).events();
        StringBuilder s = new StringBuilder("# Engineering summary: " + run.scenario + "\n\n");
        line(s, "- **Run:** `" + run.id + "`, status **" + run.status + "**" + (run.statusReason == null ? "" : " (" + run.statusReason + ")"));
        line(s, "- **Agent mode:** " + (run.mode.equals("live") ? "live model calls" : "replay of checked-in responses; builds, tests, gates and release ran for real"));
        if (!run.injectedFaults.isEmpty()) line(s, "- **Injected faults:** " + run.injectedFaults);
        line(s, "- **Request:** " + run.requirement);
        run.humanInputs.forEach(h -> line(s, "- **Human input:** " + h));

        with(store, run, "requirements", Requirement.class, r -> {
            line(s, "\n## Problem\n\n" + r.problemStatement() + "\n\n**Acceptance criteria**\n");
            r.acceptanceCriteria().forEach(a -> line(s, "- " + a));
            line(s, "\n**Assumptions**\n");
            r.assumptions().forEach(a -> line(s, "- " + a));
            r.ambiguities().forEach(a -> line(s, "- " + a.question() + " → " + a.proposedDefault()));
            line(s, "\n**Out of scope / limitations**\n");
            r.outOfScope().forEach(a -> line(s, "- " + a));
        });
        with(store, run, "design", Design.class, d -> {
            line(s, "\n## Design\n\n" + d.overview() + "\n\n| Decision | Why | Rejected |\n|---|---|---|");
            d.decisions().forEach(x -> line(s, "| " + x.choice() + " | " + x.rationale() + " | " + x.rejectedAlternative() + " |"));
            line(s, "\n| Risk | Mitigation | Validation |\n|---|---|---|");
            d.risks().forEach(x -> line(s, "| " + x.risk() + " | " + x.mitigation() + " | " + x.validation() + " |"));
            bullets(s, "API", d.api());
            bullets(s, "Schema and data", d.schemaChanges());
            with(store, run, "impact", Impact.class, i -> {
                if (!i.brownfield()) return;
                line(s, "\n**Files to change:** " + String.join(", ", d.impactedPaths()));
                line(s, "\n**Blast radius (computed from source):** " + String.join(", ", ImpactAnalyzer.blastRadius(i, d.impactedPaths())));
                bullets(s, "Existing endpoints affected (computed from source)", ImpactAnalyzer.affectedEndpoints(i, d.impactedPaths()));
            });
        });
        with(store, run, "plan", Plan.class, p -> {
            line(s, "\n## Plan\n\n" + p.rationale() + "\n\n| Task | Kind | Depends on | Executions | Versions |\n|---|---|---|---|---|");
            p.tasks().forEach(t -> {
                var n = run.node(StageRegistry.taskNode(t.id()));
                line(s, "| " + t.id() + " " + t.title() + " | " + t.kind() + " | " + String.join(", ", t.dependsOn()) + " | " + n.invocations + " | " + n.version + " |");
            });
        });
        with(store, run, "verify", Verification.class, v -> {
            line(s, "\n## Validation\n\n" + v.tests() + " tests run, " + v.failures() + " failed, " + v.skipped() + " skipped.\n");
            v.changedFiles().forEach(f -> line(s, "- `" + f + "`"));
        });
        with(store, run, "review", Review.class, r -> {
            line(s, "\n**Review: " + r.verdict() + "** " + r.summary() + "\n");
            r.findings().forEach(f -> line(s, "- " + f.severity() + " `" + f.path() + "`: " + f.detail()));
        });
        with(store, run, "readiness", Readiness.class, r -> {
            line(s, "\n| Readiness check | Result | Evidence |\n|---|---|---|");
            r.checks().forEach(c -> line(s, "| " + c.name() + " | " + (c.passed() ? "pass" : "FAIL") + " | " + c.evidence() + " |"));
        });
        with(store, run, "release", Release.class, r -> {
            line(s, "\n**Post-release smoke checks:** " + String.join("; ", r.smokeChecks()));
        });

        line(s, "\n## Governance and recovery events\n\n| # | Event | Step | Actor | Detail |\n|---|---|---|---|---|");
        events.stream().filter(e -> !e.type().matches("NODE_STARTED|NODE_SUCCEEDED|GATE_PASSED|DRIVE_STARTED")).forEach(e ->
                line(s, "| " + e.seq() + " | " + e.type() + " | " + e.node() + " | " + e.actor() + " | " + shorten(e.data().toString()) + " |"));
        line(s, "\n## Metrics\n\n| Metric | Value |\n|---|---|");
        Metrics.of(events).forEach((k, v) -> line(s, "| " + k + " | " + v + " |"));
        String chain = AuditLog.verify(store.dir(runId).resolve("audit.jsonl"));
        line(s, "\nAudit chain: " + (chain == null ? "intact, " + events.size() + " events." : chain));
        Path out = store.dir(runId).resolve("SUMMARY.md");
        Files.writeString(out, s);
        return out;
    }

    private static <T> void with(RunStore store, RunState run, String node, Class<T> type, Consumer<T> body) {
        var n = run.nodes.get(node);
        if (n != null && n.version > 0) body.accept(store.readArtifact(run.id, node, n.version, type));
    }

    private static void bullets(StringBuilder s, String title, List<String> items) {
        if (items == null || items.isEmpty()) return;
        line(s, "\n**" + title + "**\n");
        items.forEach(i -> line(s, "- " + i));
    }

    private static String shorten(String v) {
        String one = v.replace('\n', ' ').replace("|", "\\|");
        return one.length() > 220 ? one.substring(0, 220) + "…" : one;
    }

    private static void line(StringBuilder s, String text) { s.append(text).append('\n'); }
}
