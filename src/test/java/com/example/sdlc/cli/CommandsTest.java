package com.example.sdlc.cli;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.sdlc.engine.RunState.Status;
import com.example.sdlc.engine.RunStore;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

/** The operator's path through a real scenario, up to the point where a build would start. */
class CommandsTest {
    @TempDir Path tmp;
    ConfigurableApplicationContext context;
    RunStore store;
    Commands commands;

    @BeforeEach
    void start() {
        context = new SpringApplicationBuilder(SdlcApplication.class)
                .run("--context-check", "--sdlc.runs=" + tmp.resolve("runs"), "--sdlc.releases=" + tmp.resolve("releases"));
        store = context.getBean(RunStore.class);
        commands = new Commands(context.getBean(SdlcApplication.Settings.class), store, context.getBean(SdlcApplication.EngineFactory.class));
    }

    @AfterEach
    void stop() { context.close(); }

    private String onlyRun() throws Exception {
        try (var runs = Files.list(tmp.resolve("runs"))) {
            return runs.toList().getFirst().getFileName().toString();
        }
    }

    @Test
    void anUnclearRequestStopsForAnswersThenForDesignApproval() throws Exception {
        assertThat(commands.execute("run", "ambiguous")).isZero();
        String id = onlyRun();
        assertThat(store.load(id).status).isEqualTo(Status.WAITING_FOR_INPUT);
        commands.execute("answer", id, "Block domains; cache for 30 seconds", "--as", "sam");
        assertThat(store.load(id).status).isEqualTo(Status.WAITING_FOR_APPROVAL);

        assertThatThrownBy(() -> commands.execute("approve", id, "design")).hasMessageContaining("named approver");
        assertThatThrownBy(() -> commands.execute("approve", id, "release", "--as", "sam")).hasMessageContaining("not awaiting");
        assertThatThrownBy(() -> commands.execute("reject", id, "design", "--as", "sam")).hasMessageContaining("--reason");
        int before = store.load(id).node("design").invocations;
        commands.execute("reject", id, "design", "--as", "sam", "--reason", "explain the cache");
        assertThat(store.load(id).node("design").invocations).isEqualTo(before + 1);
        assertThat(store.load(id).status).isEqualTo(Status.WAITING_FOR_APPROVAL);
        assertThat(store.dir(id).resolve("SUMMARY.md")).content().contains("explain the cache");
        assertThat(commands.execute("audit", id)).isZero();
    }

    @Test
    void badRequestsAreRefusedBeforeARunExists() throws Exception {
        assertThat(commands.execute("run")).isEqualTo(2);
        assertThatThrownBy(() -> commands.execute("run", "../etc")).hasMessageContaining("Unknown scenario");
        assertThatThrownBy(() -> commands.execute("run", "brownfield", "--inject", "nothing")).hasMessageContaining("Unknown fault");
        assertThatThrownBy(() -> commands.execute("run", "brownfield", "--requirement", "x")).hasMessageContaining("needs --live");
        assertThat(tmp.resolve("runs")).doesNotExist();
    }
}
