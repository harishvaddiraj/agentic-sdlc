package com.example.sdlc.stage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.sdlc.agent.AgentClient;
import com.example.sdlc.agent.ModelRouter;
import com.example.sdlc.engine.NodeSpec;
import com.example.sdlc.engine.RunState;
import com.example.sdlc.engine.RunStore;
import com.example.sdlc.engine.WorkflowEngine;
import com.example.sdlc.model.Artifacts.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ModelRoutingTest {
    private static final ModelRouter.Tiers TIERS = new ModelRouter.Tiers(
            List.of("a:fast", "b:fast"), List.of("a:balanced", "b:balanced"), List.of("a:strong", "b:strong"));
    @TempDir Path tmp;

    private static String pick(Set<String> available, String step, TaskKind kind, int rejections) {
        return new ModelRouter(TIERS, available, "").route(step, kind, rejections).model().toString();
    }

    @Test
    void startsByStepAndRisesWithRejections() {
        Set<String> a = Set.of("a");
        assertThat(pick(a, "design", null, 0)).isEqualTo("a:strong");
        assertThat(pick(a, "task:M", TaskKind.MIGRATION, 0)).isEqualTo("a:strong");
        assertThat(pick(a, "task:C", TaskKind.CODE, 0)).isEqualTo("a:balanced");
        assertThat(pick(a, "task:T", TaskKind.TEST, 0)).isEqualTo("a:balanced");
        assertThat(pick(a, "task:D", TaskKind.DOCS, 0)).isEqualTo("a:fast");
        assertThat(pick(a, "task:D", TaskKind.DOCS, 1)).isEqualTo("a:balanced");
        assertThat(pick(a, "task:D", TaskKind.DOCS, 9)).isEqualTo("a:strong");
    }

    @Test
    void movesToTheNextProviderOnceAtTheTop() {
        Set<String> both = Set.of("a", "b");
        assertThat(pick(both, "task:C", TaskKind.CODE, 1)).isEqualTo("a:strong");
        assertThat(pick(both, "task:C", TaskKind.CODE, 2)).isEqualTo("b:strong");
        assertThat(pick(both, "design", null, 1)).isEqualTo("b:strong");
    }

    @Test
    void anotherProviderReviewsTheCodeWhenThereIsOne() {
        assertThat(pick(Set.of("a", "b"), "review", null, 0)).isEqualTo("b:strong");
        assertThat(pick(Set.of("a", "b"), "review", null, 1)).isEqualTo("a:strong");
        assertThat(pick(Set.of("a"), "review", null, 0)).isEqualTo("a:strong");
    }

    @Test
    void usesOnlyProvidersWithAKey() {
        assertThat(pick(Set.of("b"), "task:C", TaskKind.CODE, 0)).isEqualTo("b:balanced");
        assertThatThrownBy(() -> pick(Set.of("c"), "design", null, 0)).hasMessageContaining("No FAST model");
    }

    @Test
    void aPinnedModelTurnsRoutingOff() {
        ModelRouter router = new ModelRouter(TIERS, Set.of("a", "claude"), "only");
        assertThat(router.route("task:D", TaskKind.DOCS, 0).model()).hasToString("claude:only");
        assertThat(router.route("review", null, 3).model()).hasToString("claude:only");
        assertThatThrownBy(() -> new ModelRouter(TIERS, Set.of("a"), "b:x")).hasMessageContaining("API key for 'b'");
    }

    @Test
    void aBlockedOutputIsRetriedOnAStrongerModelAndBothChoicesAreAudited() throws Exception {
        List<String> used = new ArrayList<>();
        AgentClient agent = new AgentClient() {
            @Override
            public <T> Response<T> call(Request r, Class<T> type) {
                used.add(r.model().toString());
                // The first answer writes to a file the task does not own, so the policy gate refuses it.
                String path = used.size() == 1 ? "src/main/java/Other.java" : "README.md";
                return new Response<>(type.cast(new ChangeSet("", List.of(new FileChange(path, ChangeAction.WRITE, "text")))), 1);
            }
        };
        RunStore store = new RunStore(tmp, Clock.systemUTC());
        RunState run = new RunState();
        run.id = "r";
        run.scenario = "s";
        run.requirement = "x";
        Task task = new Task("D", "Docs", TaskKind.DOCS, "", List.of(), List.of("README.md"));
        run.graph = new ArrayList<>(List.of(NodeSpec.of("task:D").handledBy("implement").exit("policy").attempts(3).forTask(task)));
        run.node("task:D");
        store.save(run);
        Files.createDirectories(store.dir("r").resolve("baseline"));

        var registry = new StageRegistry(agent, Optional.of(new ModelRouter(TIERS, Set.of("a"), "")), tmp.resolve("releases")).registry();
        var limits = new WorkflowEngine.Limits(1, 1, 1000, Duration.ofMinutes(1), Duration.ZERO);
        assertThat(new WorkflowEngine(store, registry, limits).drive("r").status).isEqualTo(RunState.Status.COMPLETED);

        assertThat(used).containsExactly("a:fast", "a:balanced");
        assertThat(store.audit("r").events()).filteredOn(e -> e.type().equals("MODEL_SELECTED"))
                .extracting(e -> e.data().get("model")).containsExactly("a:fast", "a:balanced");
    }
}
