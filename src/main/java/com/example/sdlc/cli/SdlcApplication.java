package com.example.sdlc.cli;

import com.example.sdlc.agent.AgentClient;
import com.example.sdlc.agent.ClaudeAgentClient;
import com.example.sdlc.agent.ReplayAgentClient;
import com.example.sdlc.engine.RunStore;
import com.example.sdlc.engine.WorkflowEngine;
import com.example.sdlc.engine.WorkflowEngine.Limits;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.ExitCodeGenerator;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.context.annotation.Bean;

@SpringBootApplication
@EnableConfigurationProperties(SdlcApplication.Settings.class)
public class SdlcApplication {

    @ConfigurationProperties("sdlc")
    public record Settings(@DefaultValue("var/runs") Path runs, @DefaultValue("var/releases") Path releases,
                           @DefaultValue("scenarios") Path scenarios, @DefaultValue("4") int maxParallel,
                           @DefaultValue("3") int maxRepairCycles, @DefaultValue("2000000") long maxTokens,
                           @DefaultValue("45m") Duration maxWallClock, @DefaultValue("1s") Duration backoff,
                           @DefaultValue("claude-opus-5-6") String model, @DefaultValue("64000") int maxOutputTokens,
                           @DefaultValue("10m") Duration modelTimeout) {}

    /** Builds an engine for the mode a run was started in, so resuming can never silently switch modes. */
    public interface EngineFactory { WorkflowEngine create(String mode); }

    @Bean
    RunStore runStore(Settings s) { return new RunStore(s.runs(), Clock.systemUTC()); }

    @Bean
    EngineFactory engines(Settings s, RunStore store, ObjectProvider<ChatModel> chatModel) {
        return mode -> {
            if (mode.equals("live") && (System.getenv("ANTHROPIC_API_KEY") == null || System.getenv("ANTHROPIC_API_KEY").isBlank())) {
                throw new IllegalStateException("--live needs ANTHROPIC_API_KEY to be set");
            }
            AgentClient agents = mode.equals("live")
                    ? new ClaudeAgentClient(chatModel.getObject(), s.model(), s.maxOutputTokens(), s.modelTimeout(), store.root())
                    : new ReplayAgentClient(s.scenarios());
            return new WorkflowEngine(store, new com.example.sdlc.stage.StageRegistry(agents, s.releases()).registry(),
                    new Limits(s.maxParallel(), s.maxRepairCycles(), s.maxTokens(), s.maxWallClock(), s.backoff()));
        };
    }

    @Bean
    Cli cli(Settings s, RunStore store, EngineFactory engines) { return new Cli(s, store, engines); }

    public static void main(String[] args) {
        System.exit(SpringApplication.exit(SpringApplication.run(SdlcApplication.class, args)));
    }

    static class Cli implements CommandLineRunner, ExitCodeGenerator {
        private final Commands commands;
        private int exit;

        Cli(Settings s, RunStore store, EngineFactory engines) { commands = new Commands(s, store, engines); }

        @Override
        public void run(String... args) {
            if (args.length == 1 && args[0].equals("--context-check")) return;
            try {
                exit = commands.execute(args);
            } catch (Exception e) {
                System.err.println("Error: " + e.getMessage());
                exit = 1;
            }
        }

        @Override
        public int getExitCode() { return exit; }
    }
}
