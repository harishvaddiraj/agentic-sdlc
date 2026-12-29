package com.example.sdlc.stage;

import static org.assertj.core.api.Assertions.assertThat;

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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ModelRoutingTest {
    private static final ModelRouter.Models MODELS = new ModelRouter.Models("fast", "balanced", "strong");
    @TempDir Path tmp;

    @Test
    void startsByStepAndRisesWithRejectionsUpToTheStrongest() {
        ModelRouter router = new ModelRouter(MODELS, "");
        assertThat(router.route(null, 0).model()).isEqualTo("strong");
        assertThat(router.route(TaskKind.MIGRATION, 0).model()).isEqualTo("strong");
        assertThat(router.route(TaskKind.CODE, 0).model()).isEqualTo("balanced");
        assertThat(router.route(TaskKind.TEST, 0).model()).isEqualTo("balanced");
        assertThat(router.route(TaskKind.DOCS, 0).model()).isEqualTo("fast");
        assertThat(router.route(TaskKind.DOCS, 1).model()).isEqualTo("balanced");
        assertThat(router.route(TaskKind.DOCS, 9).model()).isEqualTo("strong");
    }

    @Test
    void aPinnedModelTurnsRoutingOff() {
        ModelRouter router = new ModelRouter(MODELS, "only");
        assertThat(router.route(TaskKind.DOCS, 0).model()).isEqualTo("only");
        assertThat(router.route(null, 3).model()).isEqualTo("only");
    }

    @Test
    void aBlockedOutputIsRetriedOnAStrongerModelAndBothChoicesAreAudited() throws Exception {
        List<String> used = new ArrayList<>();
        AgentClient agent = new AgentClient() {
            @Override
            public <T> Response<T> call(Request r, Class<T> type) {
                used.add(r.model());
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

        var registry = new StageRegistry(agent, Optional.of(new ModelRouter(MODELS, "")), tmp.resolve("releases")).registry();
        var limits = new WorkflowEngine.Limits(1, 1, 1000, Duration.ofMinutes(1), Duration.ZERO);
        assertThat(new WorkflowEngine(store, registry, limits).drive("r").status).isEqualTo(RunState.Status.COMPLETED);

        assertThat(used).containsExactly("fast", "balanced");
        assertThat(store.audit("r").events()).filteredOn(e -> e.type().equals("MODEL_SELECTED"))
                .extracting(e -> e.data().get("model")).containsExactly("fast", "balanced");
    }
}
