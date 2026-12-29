package com.example.sdlc.stage;

import com.example.sdlc.engine.NodeContext;
import com.example.sdlc.engine.NodeSpec;
import com.example.sdlc.engine.Steps.RepairNeeded;
import com.example.sdlc.model.Artifacts.ChangeSet;
import com.example.sdlc.model.Artifacts.FileChange;
import com.example.sdlc.model.Artifacts.Task;
import com.example.sdlc.model.Artifacts.TaskKind;
import com.example.sdlc.model.Artifacts.Verification;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Element;

/** Synchronisation point: integrates all parallel change sets, then compiles and tests the result for real. */
final class Verifier {
    private static final Duration BUILD_TIMEOUT = Duration.ofMinutes(5);
    private static final int MAX_FEEDBACK = 6_000;

    private record Failure(String testClass, String detail) {}

    private Verifier() {}

    static Verification run(NodeContext ctx) throws Exception {
        List<Task> tasks = tasks(ctx);
        integrate(ctx, tasks);
        Path log = ctx.dir().resolve("logs/verify-" + ctx.invocation() + ".log");
        var result = ProcessRunner.run(List.of("./gradlew", "test", "--console=plain"), ctx.workspace(), log, BUILD_TIMEOUT);

        List<Failure> failures = new ArrayList<>();
        int[] counts = readResults(ctx.workspace().resolve("build/test-results/test"), failures);
        if (result.exitCode() != 0) {
            Map<String, String> feedback = attribute(result.output(), failures, tasks);
            Workspace.reset(ctx.workspace(), ctx.baseline());
            ctx.audit().record("ROLLBACK", ctx.spec().id(), "verifier",
                    Map.of("scope", "workspace", "to", "baseline", "log", ctx.dir().relativize(log).toString()));
            // Nothing in the output points at our code, so this is a tooling problem: retry it, don't blame an agent.
            if (feedback.isEmpty()) throw new IOException("Build failed outside the change; see " + log);
            throw new RepairNeeded(failures.isEmpty() ? "Compilation failed" : failures.size() + " test(s) failed: "
                    + failures.stream().map(Failure::testClass).distinct().toList(), feedback);
        }
        return new Verification(counts[0], counts[1], counts[2], Workspace.treeHash(ctx.workspace()),
                Workspace.changed(ctx.baseline(), ctx.workspace()), ctx.dir().relativize(log).toString());
    }

    private static List<Task> tasks(NodeContext ctx) {
        return ctx.graph().ancestors(ctx.spec().id()).stream().map(ctx.graph()::node).map(NodeSpec::task)
                .filter(java.util.Objects::nonNull).toList();
    }

    private static void integrate(NodeContext ctx, List<Task> tasks) throws IOException {
        Workspace.reset(ctx.workspace(), ctx.baseline());
        Map<String, String> writer = new HashMap<>();
        for (Task t : tasks) {
            String node = StageRegistry.taskNode(t.id());
            ChangeSet set = ctx.upstream(node, ChangeSet.class);
            for (FileChange c : set.changes()) {
                String earlier = writer.put(c.path(), node);
                if (earlier != null && !ctx.graph().ancestors(node).contains(earlier)) {
                    throw new RepairNeeded("Parallel tasks both wrote " + c.path(),
                            Map.of(node, c.path() + " was also written by " + earlier + "; do not write it"));
                }
            }
            Workspace.apply(ctx.workspace(), set);
        }
    }

    /** Sends each failure to the task owning the class under test, or to every code and test task if unclear. */
    private static Map<String, String> attribute(String output, List<Failure> failures, List<Task> tasks) {
        Map<String, String> out = new LinkedHashMap<>();
        if (failures.isEmpty()) {
            for (Task t : tasks) {
                String mine = output.lines().filter(l -> l.contains("error:") && mentions(l, t)).reduce("", (a, b) -> a + b + "\n");
                if (!mine.isEmpty()) add(out, t, "Compilation failed:\n" + mine);
            }
            return out;
        }
        for (Failure f : failures) {
            String subject = f.testClass().substring(f.testClass().lastIndexOf('.') + 1).replaceAll("Tests?$", "") + ".java";
            tasks.stream().filter(t -> t.kind() == TaskKind.CODE && t.ownedPaths().stream().anyMatch(p -> p.endsWith("/" + subject)))
                    .forEach(t -> add(out, t, f.testClass() + ": " + f.detail()));
        }
        // Integration failures are often symptoms of a unit failure, so they only widen the net when nothing is precise.
        if (out.isEmpty()) {
            for (Failure f : failures) {
                tasks.stream().filter(t -> t.kind() != TaskKind.DOCS).forEach(t -> add(out, t, f.testClass() + ": " + f.detail()));
            }
        }
        return out;
    }

    private static boolean mentions(String line, Task t) {
        return t.ownedPaths().stream().anyMatch(line::contains);
    }

    private static void add(Map<String, String> out, Task t, String text) {
        String merged = out.getOrDefault(StageRegistry.taskNode(t.id()), "") + text + "\n";
        out.put(StageRegistry.taskNode(t.id()), merged.substring(0, Math.min(merged.length(), MAX_FEEDBACK)));
    }

    private static final Pattern FRAMES = Pattern.compile("\\n\\s+at (?!com\\.example)[^\\n]*");

    private static int[] readResults(Path dir, List<Failure> failures) throws Exception {
        int[] c = new int[3];
        if (!Files.isDirectory(dir)) return c;
        var factory = DocumentBuilderFactory.newInstance();
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        try (Stream<Path> s = Files.list(dir)) {
            for (Path p : s.filter(f -> f.toString().endsWith(".xml")).sorted().toList()) {
                Element suite = factory.newDocumentBuilder().parse(p.toFile()).getDocumentElement();
                c[0] += Integer.parseInt(suite.getAttribute("tests"));
                c[1] += Integer.parseInt(suite.getAttribute("failures")) + Integer.parseInt(suite.getAttribute("errors"));
                c[2] += Integer.parseInt(suite.getAttribute("skipped"));
                for (String tag : List.of("failure", "error")) {
                    var nodes = suite.getElementsByTagName(tag);
                    for (int i = 0; i < nodes.getLength(); i++) {
                        Element test = (Element) nodes.item(i).getParentNode();
                        String trace = FRAMES.matcher(nodes.item(i).getTextContent()).replaceAll("");
                        failures.add(new Failure(test.getAttribute("classname"),
                                test.getAttribute("name") + "\n" + trace.substring(0, Math.min(trace.length(), 1_500))));
                    }
                }
            }
        }
        return c;
    }
}
