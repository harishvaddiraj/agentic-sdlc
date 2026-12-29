package com.example.sdlc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.sdlc.agent.AgentClient;
import com.example.sdlc.agent.LiveAgentClient;
import com.example.sdlc.agent.ModelProvider;
import com.example.sdlc.agent.ModelRouter.Model;
import com.example.sdlc.cli.SdlcApplication;
import com.example.sdlc.engine.Json;
import com.example.sdlc.model.Artifacts.ChangeSet;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import tools.jackson.databind.JsonNode;

/** Runs the real Spring AI client against a local stub of each API style. It does not prove live behaviour. */
class LiveAgentClientTest {
    private static final String REPLY = "{\"rationale\":\"r {braces}\",\"changes\":[{\"path\":\"README.md\",\"action\":\"WRITE\",\"content\":\"hi\"}]}";
    @TempDir Path runs;
    HttpServer server;
    ConfigurableApplicationContext context;
    volatile String requestBody;
    volatile String authorization;
    volatile String stopReason = "end_turn";

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            if (exchange.getRequestURI().getPath().endsWith("/chat/completions")) {
                openAiReply(exchange);
                return;
            }
            requestBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            StringBuilder sse = new StringBuilder();
            event(sse, "message_start", Map.of("message", new java.util.HashMap<>(Map.of("id", "msg_1", "type", "message", "role", "assistant",
                    "model", "claude-opus-5-6", "content", List.of(), "usage", Map.of("input_tokens", 100, "output_tokens", 1)))));
            event(sse, "content_block_start", Map.of("index", 0, "content_block", Map.of("type", "text", "text", "")));
            for (String part : List.of(REPLY.substring(0, 20), REPLY.substring(20))) {
                event(sse, "content_block_delta", Map.of("index", 0, "delta", Map.of("type", "text_delta", "text", part)));
            }
            event(sse, "content_block_stop", Map.of("index", 0));
            event(sse, "message_delta", Map.of("delta", Map.of("stop_reason", stopReason), "usage", Map.of("output_tokens", 50)));
            event(sse, "message_stop", Map.of());
            byte[] out = sse.toString().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, out.length);
            exchange.getResponseBody().write(out);
            exchange.close();
        });
        server.start();
        context = new SpringApplicationBuilder(SdlcApplication.class).run("--context-check",
                "--spring.ai.anthropic.base-url=http://127.0.0.1:" + server.getAddress().getPort(), "--spring.ai.anthropic.api-key=stub");
    }

    private static void event(StringBuilder sse, String type, Map<String, Object> fields) {
        var data = new java.util.LinkedHashMap<String, Object>(fields);
        data.put("type", type);
        sse.append("event: ").append(type).append("\ndata: ").append(Json.write(data)).append("\n\n");
    }

    @AfterEach
    void stop() {
        context.close();
        server.stop(0);
    }

    private void openAiReply(com.sun.net.httpserver.HttpExchange exchange) throws java.io.IOException {
        requestBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        authorization = exchange.getRequestHeaders().getFirst("Authorization");
        StringBuilder sse = new StringBuilder();
        for (String part : List.of(REPLY.substring(0, 20), REPLY.substring(20))) {
            chunk(sse, List.of(Map.of("index", 0, "delta", Map.of("role", "assistant", "content", part))), null);
        }
        chunk(sse, List.of(Map.of("index", 0, "delta", Map.of(), "finish_reason", stopReason)), null);
        chunk(sse, List.of(), Map.of("prompt_tokens", 100, "completion_tokens", 50, "total_tokens", 150));
        sse.append("data: [DONE]\n\n");
        byte[] out = sse.toString().getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "text/event-stream");
        exchange.sendResponseHeaders(200, out.length);
        exchange.getResponseBody().write(out);
        exchange.close();
    }

    private static void chunk(StringBuilder sse, List<?> choices, Map<String, Object> usage) {
        var data = new java.util.LinkedHashMap<String, Object>(Map.of("id", "c1", "object", "chat.completion.chunk", "created", 1,
                "model", "gpt-6.2-sol", "choices", choices));
        if (usage != null) data.put("usage", usage);
        sse.append("data: ").append(Json.write(data)).append("\n\n");
    }

    private AgentClient.Response<ChangeSet> call() throws Exception { return call("claude:claude-sonnet-5-6"); }

    private AgentClient.Response<ChangeSet> call(String model) throws Exception {
        String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
        var client = new LiveAgentClient(Map.of("claude", ModelProvider.claude(context.getBean(ChatModel.class), 64000),
                "openai", ModelProvider.openAiCompatible(url, "stub-key", Duration.ofSeconds(20))), Duration.ofSeconds(20), runs);
        return client.call(new AgentClient.Request("s", "run", "task:T1", 1, Model.parse(model), "system {x}", "user <y> {z}"), ChangeSet.class);
    }

    @Test
    void sendsASchemaConstrainedStreamingRequestAndRecordsTheReply() throws Exception {
        var response = call();
        assertThat(response.value().changes().getFirst().content()).isEqualTo("hi");
        assertThat(response.tokens()).isPositive();
        assertThat(runs.resolve("run/recording/task_T1/1.json")).exists();

        JsonNode sent = Json.MAPPER.readTree(requestBody);
        assertThat(sent.get("model").asString()).isEqualTo("claude-sonnet-5-6");
        assertThat(sent.get("stream").asBoolean()).isTrue();
        assertThat(sent.get("thinking").get("type").asString()).isEqualTo("adaptive");
        assertThat(sent.get("output_config").get("effort").asString()).isEqualTo("medium");
        assertThat(sent.get("output_config").get("format").get("type").asString()).isEqualTo("json_schema");
        assertThat(sent.has("temperature") || sent.has("top_p") || sent.has("top_k") || sent.has("tool_choice")).isFalse();
        assertThat(requestBody).contains("system {x}").contains("user <y> {z}");
        java.nio.file.Files.writeString(Path.of("build/last-request.json"), sent.toPrettyString());
    }

    @Test
    void openAiCompatibleProvidersGetTheSameSchemaAndOnlySharedSettings() throws Exception {
        stopReason = "stop";
        var response = call("openai:gpt-6.2-sol");
        assertThat(response.value().changes().getFirst().content()).isEqualTo("hi");
        assertThat(response.tokens()).isEqualTo(150);
        assertThat(authorization).isEqualTo("Bearer stub-key");

        JsonNode sent = Json.MAPPER.readTree(requestBody);
        assertThat(sent.get("model").asString()).isEqualTo("gpt-6.2-sol");
        assertThat(sent.get("stream").asBoolean()).isTrue();
        assertThat(sent.get("response_format").get("type").asString()).isEqualTo("json_schema");
        assertThat(sent.propertyNames()).containsExactlyInAnyOrder("model", "messages", "stream", "stream_options", "response_format");
        assertThat(requestBody).contains("system {x}").contains("user <y> {z}");
        java.nio.file.Files.writeString(Path.of("build/last-openai-request.json"), sent.toPrettyString());

        for (String reason : List.of("length", "content_filter")) {
            stopReason = reason;
            assertThatThrownBy(() -> call("openai:gpt-6.2-sol")).hasMessageContaining("instead of finishing");
        }
    }

    @Test
    void everyProviderHasAModelInEveryTierAndKeysStayOutOfLogs() {
        var settings = context.getBean(SdlcApplication.Settings.class);
        for (List<String> tier : List.of(settings.tiers().fast(), settings.tiers().balanced(), settings.tiers().strong())) {
            assertThat(tier).extracting(m -> Model.parse(m).provider()).containsExactly("claude", "openai", "gemini", "grok");
        }
        assertThat(settings.providers()).containsOnlyKeys("openai", "gemini", "grok");
        assertThat(new SdlcApplication.Provider("http://x", "secret").toString()).doesNotContain("secret");
    }

    @Test
    void neverParsesTruncatedOrRefusedOutput() {
        for (String reason : List.of("max_tokens", "refusal")) {
            stopReason = reason;
            assertThatThrownBy(this::call).isInstanceOf(IllegalStateException.class).hasMessageContaining("instead of finishing");
        }
    }
}
