package com.example.sdlc.agent;

import com.anthropic.models.messages.OutputConfig;
import java.time.Duration;
import java.util.Map;
import org.springframework.ai.anthropic.AnthropicChatOptions;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.responses.OpenAiResponsesChatModel;
import org.springframework.ai.openai.responses.OpenAiResponsesChatOptions;

/** A company's API: how to reach it, and how to ask it for schema-constrained output. */
public interface ModelProvider {
    ChatClient chat();

    ChatOptions.Builder<?> options(String model, String jsonSchema);

    static ModelProvider claude(ChatModel chatModel, int maxTokens) {
        return of(chatModel, (model, schema) -> AnthropicChatOptions.builder()
                .model(model)
                .maxTokens(maxTokens)
                .thinkingAdaptive()
                .effort(OutputConfig.Effort.MEDIUM)
                .outputSchema(schema));
    }

    /**
     * The Responses API, used by OpenAI and Grok. Effort and output limits stay at each provider's default, and
     * unfinished output is refused by the client.
     */
    static ModelProvider responses(String baseUrl, String apiKey, Duration timeout) {
        ChatModel chatModel = OpenAiResponsesChatModel.builder()
                .options(OpenAiResponsesChatOptions.builder().baseUrl(baseUrl).apiKey(apiKey).timeout(timeout).build())
                .build();
        return of(chatModel, (model, schema) -> OpenAiResponsesChatOptions.builder()
                .model(model)
                // This API keeps a copy of every response unless told not to.
                .extraBody(Map.of("store", false))
                .outputSchema(schema));
    }

    /** The Chat Completions API, which is what Gemini offers to OpenAI-style clients. */
    static ModelProvider chatCompletions(String baseUrl, String apiKey, Duration timeout) {
        ChatModel chatModel = OpenAiChatModel.builder()
                .options(OpenAiChatOptions.builder().baseUrl(baseUrl).apiKey(apiKey).timeout(timeout).build())
                .build();
        return of(chatModel, (model, schema) -> OpenAiChatOptions.builder()
                .model(model)
                .streamUsage(true)
                .outputSchema(schema));
    }

    private static ModelProvider of(ChatModel chatModel, java.util.function.BiFunction<String, String, ChatOptions.Builder<?>> options) {
        ChatClient chat = ChatClient.create(chatModel);
        return new ModelProvider() {
            @Override public ChatClient chat() { return chat; }

            @Override public ChatOptions.Builder<?> options(String model, String schema) { return options.apply(model, schema); }
        };
    }
}
