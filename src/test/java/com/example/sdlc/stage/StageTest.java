package com.example.sdlc.stage;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.sdlc.engine.NodeSpec;
import com.example.sdlc.engine.NodeSpec.Approval;
import com.example.sdlc.model.Artifacts.*;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

class StageTest {
    private static Task task(String id, TaskKind kind, List<String> deps, String... paths) {
        return new Task(id, id, kind, "", deps, List.of(paths));
    }

    @Test
    void planGateRejectsUnsafePlans() {
        Task test = task("T8", TaskKind.TEST, List.of(), "src/test/");
        Task docs = task("T9", TaskKind.DOCS, List.of(), "README.md");
        assertThat(StageRegistry.planGate(new Plan("", List.of(docs)))).anyMatch(v -> v.contains("no TEST task"));
        assertThat(StageRegistry.planGate(new Plan("", List.of(test, docs, task("A", TaskKind.CODE, List.of(), "build.gradle")))))
                .anyMatch(v -> v.contains("protected path"));
        assertThat(StageRegistry.planGate(new Plan("", List.of(test, docs, task("A", TaskKind.CODE, List.of("A"), "src/main/a/")))))
                .anyMatch(v -> v.contains("Cycle"));
        Task a = task("A", TaskKind.CODE, List.of(), "src/main/x/");
        assertThat(StageRegistry.planGate(new Plan("", List.of(test, docs, a, task("B", TaskKind.CODE, List.of(), "src/main/x/B.java")))))
                .anyMatch(v -> v.contains("both own"));
        assertThat(StageRegistry.planGate(new Plan("", List.of(test, docs, a, task("B", TaskKind.CODE, List.of("A"), "src/main/x/B.java")))))
                .isEmpty();
    }

    @Test
    void planningCannotRemoveControls() {
        Plan plan = new Plan("", List.of(task("release", TaskKind.CODE, List.of(), "src/main/")));
        List<NodeSpec> graph = StageRegistry.expand(StageRegistry.skeleton(), plan);
        assertThat(graph).extracting(NodeSpec::id).contains("verify", "review", "readiness", "release", "task:release");
        NodeSpec release = graph.stream().filter(n -> n.id().equals("release")).findFirst().orElseThrow();
        assertThat(release.approval()).isEqualTo(Approval.BEFORE_EXECUTION);
        assertThat(release.dependsOn()).contains("verify", "review", "readiness");
    }

    @Test
    void impactAnalysisFindsTransitiveUsers() throws Exception {
        Impact impact = ImpactAnalyzer.analyze(Path.of("scenarios/brownfield/baseline"));
        String root = "src/main/java/com/example/shortener/";
        assertThat(impact.brownfield()).isTrue();
        assertThat(impact.endpoints()).anyMatch(e -> e.startsWith("GET /api/links/{code}/stats"));
        assertThat(ImpactAnalyzer.blastRadius(impact, List.of(root + "link/LinkRepository.java")))
                .contains(root + "link/LinkService.java", root + "api/RedirectController.java");
        assertThat(ImpactAnalyzer.affectedEndpoints(impact, List.of(root + "link/LinkRepository.java")))
                .anyMatch(e -> e.endsWith("RedirectController"));
        assertThat(ImpactAnalyzer.affectedEndpoints(impact, List.of("README.md"))).isEmpty();
    }

    @Test
    void errorHandlersCountAsApiChanges() {
        assertThat(StageRegistry.definesApi("src/main/java/x/ApiExceptionHandler.java")).isTrue();
        assertThat(StageRegistry.definesApi("src/main/java/x/LinkController.java")).isTrue();
        assertThat(StageRegistry.definesApi("src/main/java/x/LinkService.java")).isFalse();
        assertThat(StageRegistry.definesApi("src/test/java/x/LinkControllerTest.java")).isFalse();
    }
}
