package com.example.sdlc.cli;

import com.example.sdlc.agent.AgentClient;
import com.example.sdlc.agent.LiveAgentClient;
import com.example.sdlc.agent.ModelProvider;
import com.example.sdlc.agent.ModelRouter;
import com.example.sdlc.agent.ReplayAgentClient;
import com.example.sdlc.engine.RunStore;
import com.example.sdlc.engine.WorkflowEngine;
import com.example.sdlc.engine.WorkflowEngine.Limits;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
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
                           @DefaultValue("") String model, ModelRouter.Tiers tiers, Map<String, Provider> providers, @DefaultValue("64000") int maxOutputTokens,
                           @DefaultValue("10m") Duration modelTimeout) {}

    public enum Api { RESPONSES, CHAT_COMPLETIONS }

    /** A provider with an OpenAI-style API. Claude is configured under spring.ai.anthropic instead. */
    public record Provider(Api api, String baseUrl, String apiKey) {
        @Override public String toString() { return "Provider[" + baseUrl + "]"; }
    }

    /** Builds an engine for the mode a run was started in, so resuming can never silently switch modes. */
    public interface EngineFactory { WorkflowEngine create(String mode); }

    @Bean
    RunStore runStore(Settings s) { return new RunStore(s.runs(), Clock.systemUTC()); }

    @Bean
    EngineFactory engines(Settings s, RunStore store, ObjectProvider<ChatModel> chatModel) {
        return mode -> {
            AgentClient agents = new ReplayAgentClient(s.scenarios());
            Optional<ModelRouter> router = Optional.empty();
            if (mode.equals("live")) {
                Map<String, ModelProvider> providers = providers(s, System.getenv("ANTHROPIC_API_KEY"), chatModel);
                agents = new LiveAgentClient(providers, s.modelTimeout(), store.root());
                router = Optional.of(new ModelRouter(s.tiers(), providers.keySet(), s.model()));
            }
            return new WorkflowEngine(store, new com.example.sdlc.stage.StageRegistry(agents, router, s.releases()).registry(),
                    new Limits(s.maxParallel(), s.maxRepairCycles(), s.maxTokens(), s.maxWallClock(), s.backoff()));
        };
    }

    /** Only providers with a key take part, so code is never sent to one that was not chosen. */
    static Map<String, ModelProvider> providers(Settings s, String claudeKey, ObjectProvider<ChatModel> claude) {
        Map<String, ModelProvider> available = new LinkedHashMap<>();
        if (claudeKey != null && !claudeKey.isBlank()) {
            available.put("claude", ModelProvider.claude(claude.getObject(), s.maxOutputTokens()));
        }
        s.providers().forEach((name, p) -> {
            if (p.apiKey() != null && !p.apiKey().isBlank()) {
                available.put(name, switch (p.api()) {
                    case RESPONSES -> ModelProvider.responses(p.baseUrl(), p.apiKey(), s.modelTimeout());
                    case CHAT_COMPLETIONS -> ModelProvider.chatCompletions(p.baseUrl(), p.apiKey(), s.modelTimeout());
                });
            }
        });
        if (available.isEmpty()) {
            throw new IllegalStateException("--live needs at least one of ANTHROPIC_API_KEY, OPENAI_API_KEY, GEMINI_API_KEY or XAI_API_KEY");
        }
        return available;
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
