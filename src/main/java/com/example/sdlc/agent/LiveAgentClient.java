package com.example.sdlc.agent;

import com.example.sdlc.engine.Json;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.ai.converter.BeanOutputConverter;

/**
 * Live models through Spring AI. Responses are streamed (long outputs outlast HTTP timeouts), constrained to
 * the artifact's JSON schema, and saved in replay format so a good live run can become a fixture.
 */
public final class LiveAgentClient implements AgentClient {
    private final Map<String, ModelProvider> providers;
    private final Duration timeout;
    private final Path runs;

    public LiveAgentClient(Map<String, ModelProvider> providers, Duration timeout, Path runs) {
        this.providers = Map.copyOf(providers);
        this.timeout = timeout;
        this.runs = runs;
    }

    @Override
    public <T> Response<T> call(Request r, Class<T> type) throws Exception {
        var converter = new BeanOutputConverter<>(type);
        ModelProvider provider = providers.get(r.model().provider());
        var options = provider.options(r.model().name(), converter.getJsonSchema());

        StringBuilder text = new StringBuilder();
        AtomicReference<String> finish = new AtomicReference<>("");
        AtomicLong tokens = new AtomicLong();
        provider.chat().prompt().options(options).system(s -> s.text("{system}").param("system", r.system()))
                .user(u -> u.text("{user}").param("user", r.user()))
                .stream().chatResponse()
                .doOnNext(chunk -> {
                    if (chunk.getResult() != null) {
                        String part = chunk.getResult().getOutput().getText();
                        if (part != null) text.append(part);
                        String reason = chunk.getResult().getMetadata().getFinishReason();
                        if (reason != null && !reason.isBlank()) finish.set(reason);
                    }
                    var usage = chunk.getMetadata().getUsage();
                    if (usage != null && usage.getTotalTokens() != null) {
                        tokens.accumulateAndGet(usage.getTotalTokens(), Math::max);
                    }
                })
                .blockLast(timeout);

        // Truncated, refused or schema-failed output must never be parsed as if it were complete.
        if (!finish.get().equalsIgnoreCase("end_turn") && !finish.get().equalsIgnoreCase("stop")) {
            throw new IllegalStateException("Model stopped with '" + finish.get() + "' instead of finishing");
        }
        T value = Json.MAPPER.readValue(text.toString(), type);
        Path recording = runs.resolve(r.runId()).resolve("recording").resolve(r.node().replace(':', '_'));
        Files.createDirectories(recording);
        Files.writeString(recording.resolve(r.invocation() + ".json"), Json.pretty(value));
        return new Response<>(value, tokens.get());
    }
}
