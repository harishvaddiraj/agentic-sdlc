package com.example.sdlc.agent;

import com.anthropic.models.messages.OutputConfig;
import com.example.sdlc.engine.Json;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.ai.anthropic.AnthropicChatOptions;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.converter.BeanOutputConverter;

/**
 * Live Claude through Spring AI. Responses are streamed (long outputs outlast HTTP timeouts), constrained to
 * the artifact's JSON schema, and saved in replay format so a good live run can become a fixture.
 */
public final class ClaudeAgentClient implements AgentClient {
    private final ChatClient chat;
    private final String model;
    private final int maxTokens;
    private final Duration timeout;
    private final Path runs;

    public ClaudeAgentClient(ChatModel chatModel, String model, int maxTokens, Duration timeout, Path runs) {
        this.chat = ChatClient.create(chatModel);
        this.model = model;
        this.maxTokens = maxTokens;
        this.timeout = timeout;
        this.runs = runs;
    }

    @Override
    public <T> Response<T> call(Request r, Class<T> type) throws Exception {
        var converter = new BeanOutputConverter<>(type);
        var options = AnthropicChatOptions.builder()
                .model(model)
                .maxTokens(maxTokens)
                .thinkingAdaptive()
                .effort(OutputConfig.Effort.MEDIUM)
                .outputSchema(converter.getJsonSchema());

        StringBuilder text = new StringBuilder();
        AtomicReference<String> finish = new AtomicReference<>("");
        AtomicLong tokens = new AtomicLong();
        chat.prompt().options(options).system(s -> s.text("{system}").param("system", r.system()))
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
