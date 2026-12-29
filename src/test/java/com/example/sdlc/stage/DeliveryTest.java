package com.example.sdlc.stage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.sdlc.agent.AgentClient;
import com.example.sdlc.engine.Graph;
import com.example.sdlc.engine.NodeContext;
import com.example.sdlc.engine.NodeSpec;
import com.example.sdlc.engine.RunStore;
import com.example.sdlc.engine.Steps;
import com.example.sdlc.engine.Steps.RepairNeeded;
import com.example.sdlc.engine.WorkflowEngine.Registry;
import com.example.sdlc.model.Artifacts.*;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Verification, review and release, with a small shell script standing in for the Gradle build. */
class DeliveryTest {
    private static final Task CODE = task("C", TaskKind.CODE, "src/main/java/Widget.java");
    private static final Task OTHER = task("O", TaskKind.CODE, "src/main/java/Other.java");
    private static final Task TESTS = task("T", TaskKind.TEST, "src/test/");
    @TempDir Path tmp;
    RunStore store;
    AgentClient agent;
    final Map<String, Integer> versions = new HashMap<>();

    @BeforeEach
    void setUp() throws Exception {
        store = new RunStore(tmp.resolve("runs"), Clock.systemUTC());
        write("src/main/java/Existing.java", "class Existing {}");
        artifact("task:C", change(CODE.ownedPaths().getFirst()));
        artifact("task:O", change(OTHER.ownedPaths().getFirst()));
        artifact("task:T", change("src/test/java/WidgetTest.java"));
    }

    private static Task task(String id, TaskKind kind, String path) { return new Task(id, id, kind, "", List.of(), List.of(path)); }

    private static ChangeSet change(String path) {
        return new ChangeSet("", List.of(new FileChange(path, ChangeAction.WRITE, "// new")));
    }

    private void write(String path, String text) throws IOException {
        Path file = store.dir("r").resolve("baseline").resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, text);
        assertThat(file.toFile().setExecutable(true)).isTrue();
    }

    private void build(String script) throws IOException { write("gradlew", "#!/bin/sh\n" + script + "\n"); }

    private static String results(String testClass, int failures) {
        String failure = failures == 0 ? "" : "<failure>expected 1 but was 2</failure>";
        return "mkdir -p build/test-results/test; echo '<testsuite tests=\"3\" failures=\"" + failures + "\" errors=\"0\" skipped=\"0\">"
                + "<testcase name=\"works\" classname=\"" + testClass + "\">" + failure + "</testcase></testsuite>' > build/test-results/test/a.xml";
    }

    private void artifact(String node, Object value) {
        store.writeArtifact("r", node, 1, value);
        versions.put(node, 1);
    }

    private NodeContext context(String node) {
        List<NodeSpec> nodes = new ArrayList<>();
        for (Task t : List.of(CODE, OTHER, TESTS)) nodes.add(NodeSpec.of("task:" + t.id()).handledBy("implement").forTask(t));
        nodes.add(NodeSpec.of("requirements"));
        nodes.add(NodeSpec.of("impact"));
        nodes.add(NodeSpec.of("design", "impact"));
        nodes.add(NodeSpec.of("verify", "task:C", "task:O", "task:T"));
        nodes.add(NodeSpec.of("review", "verify"));
        nodes.add(NodeSpec.of("readiness", "verify"));
        nodes.add(NodeSpec.of("release", "review", "readiness", "verify"));
        Graph graph = new Graph(nodes);
        return new NodeContext("r", "s", "x", List.of(), List.of(), graph.node(node), graph, 1, 1, List.of(),
                Map.copyOf(versions), store, store.audit("r"), new AtomicLong());
    }

    private Registry registry() { return new StageRegistry(agent, Optional.empty(), tmp.resolve("releases")).registry(); }

    private Object run(String node) throws Exception { return registry().handlers().get(node).run(context(node)); }

    private Map<String, String> repairs(String node) {
        try {
            run(node);
        } catch (RepairNeeded e) {
            return e.feedbackByNode;
        } catch (Exception e) {
            throw new AssertionError(e);
        }
        throw new AssertionError("no repair was requested");
    }

    private void agentReviews(Verdict verdict, String path) {
        artifact("verify", new Verification(3, 0, 0, "h", List.of(), "log"));
        agent = new AgentClient() {
            @Override
            public <T> Response<T> call(Request r, Class<T> type) {
                return new Response<>(type.cast(new Review(verdict, "s", List.of(new Finding("HIGH", path, "unsafe")))), 0);
            }
        };
    }

    // ---------------------------------------------------------------- verify

    @Test
    void verificationCombinesEveryTaskAndReportsWhatRan() throws Exception {
        build(results("WidgetTest", 0));
        Verification v = (Verification) run("verify");
        assertThat(v.tests()).isEqualTo(3);
        assertThat(v.changedFiles()).containsExactly("A src/main/java/Other.java", "A src/main/java/Widget.java", "A src/test/java/WidgetTest.java");
        assertThat(v.treeHash()).isEqualTo(Workspace.treeHash(store.dir("r").resolve("workspace")));
    }

    @Test
    void aFailingTestGoesBackToTheTaskThatOwnsTheClassAndTheWorkspaceIsRolledBack() throws Exception {
        build(results("com.example.WidgetTest", 1) + "; exit 1");
        assertThat(repairs("verify")).containsOnlyKeys("task:C").hasEntrySatisfying("task:C", f -> assertThat(f).contains("expected 1 but was 2"));
        Path run = store.dir("r");
        assertThat(Workspace.changed(run.resolve("baseline"), run.resolve("workspace"))).isEmpty();
        assertThat(store.audit("r").events()).anyMatch(e -> e.type().equals("ROLLBACK"));
    }

    @Test
    void anUnattributableTestFailureGoesToAllCodeAndTestTasks() throws Exception {
        build(results("com.example.EverythingTest", 1) + "; exit 1");
        assertThat(repairs("verify")).containsOnlyKeys("task:C", "task:O", "task:T");
    }

    @Test
    void aCompileErrorGoesToTheOwnerOfTheFile() throws Exception {
        build("echo '/w/src/main/java/Other.java:3: error: cannot find symbol'; exit 1");
        assertThat(repairs("verify")).containsOnlyKeys("task:O");
    }

    @Test
    void aBrokenBuildToolIsRetriedInsteadOfBlamingAnAgent() throws Exception {
        build("echo 'Could not resolve dependencies'; exit 1");
        assertThatThrownBy(() -> run("verify")).isInstanceOf(IOException.class).hasMessageContaining("outside the change");
    }

    @Test
    void parallelTasksCannotOverwriteEachOther() throws Exception {
        build("exit 0");
        artifact("task:O", change("src/main/java/Widget.java"));
        assertThat(repairs("verify")).hasSize(1).allSatisfy((task, f) -> assertThat(f).contains("also written by"));
    }

    @Test
    void noTestsOrSkippedTestsFailTheGate() {
        Steps.Gate gate = registry().gates().get("tests-meaningful");
        assertThat(gate.check(null, new Verification(0, 0, 0, "h", List.of(), "l"))).contains("no tests ran");
        assertThat(gate.check(null, new Verification(5, 0, 1, "h", List.of(), "l"))).contains("1 tests skipped");
        assertThat(gate.check(null, new Verification(5, 0, 0, "h", List.of(), "l"))).isEmpty();
    }

    @Test
    void buildsSeeOnlyTheAllowedEnvironment() throws Exception {
        Path log = tmp.resolve("env.log");
        ProcessRunner.run(List.of("/usr/bin/env"), tmp, log, Duration.ofSeconds(10));
        assertThat(Files.readAllLines(log)).allMatch(l -> l.matches("(?s)(PATH|HOME|JAVA_HOME|TMPDIR|LANG|SystemRoot|__CF_USER_TEXT_ENCODING)=.*"));
    }

    // ---------------------------------------------------------------- design, review and readiness

    @Test
    void aDesignMayNotNameFilesThatDoNotExist() {
        artifact("impact", new Impact(true, List.of(), List.of(), List.of()));
        Steps.Gate gate = registry().gates().get("design-grounded");
        assertThat(gate.check(context("design"), design("src/main/java/Ghost.java"))).containsExactly("impacted path does not exist: src/main/java/Ghost.java");
        assertThat(gate.check(context("design"), design("src/main/java/Existing.java"))).isEmpty();
    }

    private static Design design(String path) {
        return new Design("o", List.of(path), List.of(new Component("c", "r")), List.of(), List.of(),
                List.of(new Decision("a", "b", "c")), List.of(new Risk("a", "b", "c")));
    }

    @Test
    void requestedChangesGoToTheOwnerAndUnownedOnesToAPerson() throws Exception {
        build("exit 0");
        Files.createDirectories(store.dir("r").resolve("workspace"));
        agentReviews(Verdict.REQUEST_CHANGES, "src/main/java/Widget.java");
        assertThat(repairs("review")).containsOnlyKeys("task:C");
        agentReviews(Verdict.REQUEST_CHANGES, "build.gradle");
        assertThat(((Review) run("review")).verdict()).isEqualTo(Verdict.NEEDS_HUMAN_ATTENTION);
    }

    @Test
    void aChangeThatIsNotReadyCannotBeReleased() throws Exception {
        artifact("verify", new Verification(3, 0, 0, "h", List.of("M src/main/java/x/LinkController.java"), "l"));
        artifact("readiness", run("readiness"));
        artifact("review", new Review(Verdict.APPROVE, "", List.of()));
        assertThat(registry().gates().get("all-checks-passed").check(context("release"), null))
                .anyMatch(v -> v.startsWith("change is tested")).anyMatch(v -> v.startsWith("API contract is current"))
                .anyMatch(v -> v.startsWith("runbook is current")).noneMatch(v -> v.startsWith("tests pass"));
    }

    // ---------------------------------------------------------------- release

    private void readyToRelease() throws Exception {
        Path workspace = store.dir("r").resolve("workspace");
        Workspace.reset(workspace, store.dir("r").resolve("baseline"));
        artifact("verify", new Verification(3, 0, 0, Workspace.treeHash(workspace), List.of(), "l"));
    }

    @Test
    void codeChangedAfterVerificationIsNeverReleased() throws Exception {
        readyToRelease();
        Files.writeString(store.dir("r").resolve("workspace/src/main/java/Existing.java"), "class Tampered {}");
        assertThatThrownBy(() -> run("release")).isInstanceOf(Steps.Fatal.class);
        assertThat(tmp.resolve("releases/s")).doesNotExist();
    }

    @Test
    void aFailedReleaseRestoresThePreviousVersion() throws Exception {
        Path live = tmp.resolve("releases/s");
        Files.createDirectories(live);
        Files.writeString(live.resolve("version.txt"), "previous");
        build("exit 1");
        readyToRelease();
        assertThatThrownBy(() -> run("release")).hasMessageContaining("Release build failed");
        assertThat(Workspace.files(live).keySet()).containsExactly("version.txt");
        assertThat(live.resolve("version.txt")).hasContent("previous");
    }
}
