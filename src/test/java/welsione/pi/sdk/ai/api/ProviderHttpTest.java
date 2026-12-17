package welsione.pi.sdk.ai.api;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import welsione.pi.sdk.ai.AssistantMessageEventStream;
import welsione.pi.sdk.ai.Content;
import welsione.pi.sdk.ai.Message;
import welsione.pi.sdk.ai.Model;
import welsione.pi.sdk.ai.StopReason;
import welsione.pi.sdk.ai.StreamOptions;
import welsione.pi.sdk.util.CancellationToken;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end provider tests over real HTTP: a local server streams SSE frames so the full
 * transport stack (OkHttp + okhttp-sse) and each adapter's event mapping are exercised.
 */
class ProviderHttpTest {

    private HttpServer server;

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    private interface Handler {
        void handle(HttpExchange exchange) throws IOException;
    }

    /** Start a local server; returns its base URL. */
    private String startServer(Handler handler) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try {
                handler.handle(exchange);
            } catch (IOException e) {
                exchange.close();
            }
        });
        server.start();
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private static void sendSse(HttpExchange exchange, int status, List<String> frames) throws IOException {
        exchange.getResponseHeaders().add("Content-Type", "text/event-stream; charset=utf-8");
        if (status != 200) {
            byte[] body = String.join("", frames).getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
            return;
        }
        exchange.sendResponseHeaders(200, 0);
        try (OutputStream out = exchange.getResponseBody()) {
            for (String frame : frames) {
                out.write(frame.getBytes(StandardCharsets.UTF_8));
                out.flush();
            }
        }
    }

    private static Model model(String provider, String api, String baseUrl) {
        Model model = new Model();
        model.id = "test-model";
        model.name = "Test Model";
        model.provider = provider;
        model.api = api;
        model.baseUrl = baseUrl;
        model.maxTokens = 1024;
        model.contextWindow = 10000;
        model.input = List.of("text");
        return model;
    }

    private static List<Message> userContext(String text) {
        return List.of(new Message.UserMessage(List.of(new Content.TextContent(text)), System.currentTimeMillis()));
    }

    @Test
    void anthropicStreamsTextToolCallAndUsage() throws Exception {
        AtomicReference<String> requestBody = new AtomicReference<>();
        String baseUrl = startServer(exchange -> {
            requestBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            List<String> frames = new ArrayList<>();
            frames.add(": keepalive\n\n");
            frames.add("event: message_start\ndata: {\"type\":\"message_start\",\"message\":{\"id\":\"msg_1\",\"model\":\"claude-test\","
                    + "\"usage\":{\"input_tokens\":12,\"output_tokens\":1}}}\n\n");
            frames.add("event: content_block_start\ndata: {\"type\":\"content_block_start\",\"index\":0,"
                    + "\"content_block\":{\"type\":\"text\",\"text\":\"\"}}\n\n");
            frames.add("event: content_block_delta\ndata: {\"type\":\"content_block_delta\",\"index\":0,"
                    + "\"delta\":{\"type\":\"text_delta\",\"text\":\"Hello \"}}\n\n");
            frames.add("event: content_block_delta\ndata: {\"type\":\"content_block_delta\",\"index\":0,"
                    + "\"delta\":{\"type\":\"text_delta\",\"text\":\"world\"}}\n\n");
            frames.add("event: content_block_stop\ndata: {\"type\":\"content_block_stop\",\"index\":0}\n\n");
            frames.add("event: content_block_start\ndata: {\"type\":\"content_block_start\",\"index\":1,"
                    + "\"content_block\":{\"type\":\"tool_use\",\"id\":\"toolu_1\",\"name\":\"read\",\"input\":{}}}\n\n");
            frames.add("event: content_block_delta\ndata: {\"type\":\"content_block_delta\",\"index\":1,"
                    + "\"delta\":{\"type\":\"input_json_delta\",\"partial_json\":\"{\\\"path\\\":\\\"a.txt\\\"}\"}}\n\n");
            frames.add("event: content_block_stop\ndata: {\"type\":\"content_block_stop\",\"index\":1}\n\n");
            frames.add("event: message_delta\ndata: {\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"tool_use\"},"
                    + "\"usage\":{\"output_tokens\":5}}\n\n");
            frames.add("event: message_stop\ndata: {\"type\":\"message_stop\"}\n\n");
            sendSse(exchange, 200, frames);
        });

        Model model = model("anthropic", "anthropic-messages", baseUrl);
        AssistantMessageEventStream stream = new AnthropicApi().stream(model, userContext("hi"),
                StreamOptions.defaults().withApiKey("test-key"));
        Message.AssistantMessage result = stream.awaitResult();

        assertEquals(StopReason.TOOL_USE, result.stopReason);
        assertEquals("Hello world", Content.contentText(result.content));
        assertEquals("msg_1", result.responseId);
        assertEquals(12, result.usage.input);
        assertEquals(5, result.usage.output);
        assertTrue(result.content.stream().anyMatch(c -> c instanceof Content.ToolCall call
                && "toolu_1".equals(call.id) && "read".equals(call.name)
                && "a.txt".equals(call.arguments.path("path").asText())));
        assertTrue(requestBody.get().contains("\"stream\":true"));
    }

    @Test
    void openAiStreamsTextAndToolCalls() throws Exception {
        String baseUrl = startServer(exchange -> {
            exchange.getRequestBody().readAllBytes();
            List<String> frames = new ArrayList<>();
            frames.add("data: {\"choices\":[{\"index\":0,\"delta\":{\"role\":\"assistant\",\"content\":\"Hi \"}}]}\n\n");
            frames.add("data: {\"choices\":[{\"index\":0,\"delta\":{\"content\":\"there\"}}]}\n\n");
            frames.add("data: {\"choices\":[{\"index\":0,\"delta\":{\"tool_calls\":[{\"index\":0,"
                    + "\"id\":\"call_1\",\"type\":\"function\",\"function\":{\"name\":\"write\",\"arguments\":\"{\\\"path\\\":\"}}]}}]}\n\n");
            frames.add("data: {\"choices\":[{\"index\":0,\"delta\":{\"tool_calls\":[{\"index\":0,"
                    + "\"function\":{\"arguments\":\"\\\"out.txt\\\"}\"}}]}}]}\n\n");
            frames.add("data: {\"choices\":[{\"index\":0,\"delta\":{},\"finish_reason\":\"tool_calls\"}]}\n\n");
            frames.add("data: {\"choices\":[],\"usage\":{\"prompt_tokens\":7,\"completion_tokens\":3}}\n\n");
            frames.add("data: [DONE]\n\n");
            sendSse(exchange, 200, frames);
        });

        Model model = model("openai", "openai-completions", baseUrl);
        AssistantMessageEventStream stream = new OpenAiCompletionsApi().stream(model, userContext("go"),
                StreamOptions.defaults().withApiKey("test-key"));
        Message.AssistantMessage result = stream.awaitResult();

        assertEquals(StopReason.TOOL_USE, result.stopReason);
        assertEquals("Hi there", Content.contentText(result.content));
        assertEquals(7, result.usage.input);
        assertEquals(3, result.usage.output);
        assertTrue(result.content.stream().anyMatch(c -> c instanceof Content.ToolCall call
                && "call_1".equals(call.id) && "write".equals(call.name)
                && "out.txt".equals(call.arguments.path("path").asText())));
    }

    @Test
    void googleStreamsText() throws Exception {
        String baseUrl = startServer(exchange -> {
            exchange.getRequestBody().readAllBytes();
            List<String> frames = new ArrayList<>();
            frames.add("data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"Bonjour\"}]}}]}\n\n");
            frames.add("data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"!\"}]},\"finishReason\":\"STOP\"}],"
                    + "\"usageMetadata\":{\"promptTokenCount\":4,\"candidatesTokenCount\":2,\"totalTokenCount\":6}}\n\n");
            sendSse(exchange, 200, frames);
        });

        Model model = model("google", "google-generative-ai", baseUrl);
        AssistantMessageEventStream stream = new GoogleGenAiApi().stream(model, userContext("hi"),
                StreamOptions.defaults().withApiKey("test-key"));
        Message.AssistantMessage result = stream.awaitResult();

        assertEquals(StopReason.STOP, result.stopReason);
        assertEquals("Bonjour!", Content.contentText(result.content));
        assertEquals(4, result.usage.input);
    }

    @Test
    void openAiResponsesStreamsTextAndToolCallsAndReplaysToolResults() throws Exception {
        List<String> requestBodies = new ArrayList<>();
        String baseUrl = startServer(exchange -> {
            requestBodies.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            List<String> frames = new ArrayList<>();
            frames.add("event: response.created\ndata: {\"type\":\"response.created\",\"response\":{\"id\":\"resp_1\",\"status\":\"in_progress\"}}\n\n");
            frames.add("event: response.output_item.added\ndata: {\"type\":\"response.output_item.added\",\"output_index\":0,"
                    + "\"item\":{\"type\":\"message\",\"id\":\"msg_1\",\"role\":\"assistant\",\"status\":\"in_progress\",\"content\":[]}}\n\n");
            frames.add("event: response.output_text.delta\ndata: {\"type\":\"response.output_text.delta\",\"output_index\":0,"
                    + "\"delta\":\"Hello \"}\n\n");
            frames.add("event: response.output_text.delta\ndata: {\"type\":\"response.output_text.delta\",\"output_index\":0,"
                    + "\"delta\":\"world\"}\n\n");
            frames.add("event: response.output_item.done\ndata: {\"type\":\"response.output_item.done\",\"output_index\":0,"
                    + "\"item\":{\"type\":\"message\",\"id\":\"msg_1\",\"role\":\"assistant\",\"status\":\"completed\","
                    + "\"content\":[{\"type\":\"output_text\",\"text\":\"Hello world\"}]}}\n\n");
            frames.add("event: response.output_item.added\ndata: {\"type\":\"response.output_item.added\",\"output_index\":1,"
                    + "\"item\":{\"type\":\"function_call\",\"id\":\"fc_1\",\"call_id\":\"call_1\",\"name\":\"write\",\"arguments\":\"\"}}\n\n");
            frames.add("event: response.function_call_arguments.delta\ndata: {\"type\":\"response.function_call_arguments.delta\",\"output_index\":1,"
                    + "\"delta\":\"{\\\"path\\\":\\\"out.txt\\\"}\"}\n\n");
            frames.add("event: response.output_item.done\ndata: {\"type\":\"response.output_item.done\",\"output_index\":1,"
                    + "\"item\":{\"type\":\"function_call\",\"id\":\"fc_1\",\"call_id\":\"call_1\",\"name\":\"write\","
                    + "\"arguments\":\"{\\\"path\\\":\\\"out.txt\\\"}\"}}\n\n");
            frames.add("event: response.completed\ndata: {\"type\":\"response.completed\",\"response\":{\"id\":\"resp_1\","
                    + "\"status\":\"completed\",\"usage\":{\"input_tokens\":10,\"output_tokens\":4,"
                    + "\"input_tokens_details\":{\"cached_tokens\":2},\"output_tokens_details\":{\"reasoning_tokens\":1}}}}\n\n");
            sendSse(exchange, 200, frames);
        });
        Model model = model("openai", "openai-responses", baseUrl);
        AssistantMessageEventStream stream = new OpenAiResponsesApi().stream(model, userContext("go"),
                StreamOptions.defaults().withApiKey("test-key"));
        Message.AssistantMessage result = stream.awaitResult();
        assertEquals(StopReason.TOOL_USE, result.stopReason);
        assertEquals("Hello world", Content.contentText(result.content));
        assertEquals("resp_1", result.responseId);
        assertEquals(8, result.usage.input);
        assertEquals(4, result.usage.output);
        assertEquals(2, result.usage.cacheRead);
        assertTrue(result.content.stream().anyMatch(c -> c instanceof Content.ToolCall call
                && "call_1|fc_1".equals(call.id) && "write".equals(call.name)
                && "out.txt".equals(call.arguments.path("path").asText())));
        String body = requestBodies.get(0);
        assertTrue(body.contains("\"stream\":true"));
        assertTrue(body.contains("\"store\":false"));
        assertTrue(body.contains("\"input\":["));

        // Replay the assistant tool call and a tool result to verify Responses input conversion.
        Message.AssistantMessage assistant = result;
        Message.ToolResultMessage toolResult = new Message.ToolResultMessage(
                "call_1|fc_1", "write", List.of(new Content.TextContent("file written")), false, System.currentTimeMillis());
        List<Message> replayContext = new ArrayList<>();
        replayContext.add(new Message.UserMessage(List.of(new Content.TextContent("write it")), System.currentTimeMillis()));
        replayContext.add(assistant);
        replayContext.add(toolResult);
        new OpenAiResponsesApi().stream(model, replayContext, StreamOptions.defaults().withApiKey("test-key")).awaitResult();
        String replayBody = requestBodies.get(requestBodies.size() - 1);
        assertTrue(replayBody.contains("\"type\":\"function_call\""), replayBody.substring(0, Math.min(600, replayBody.length())));
        assertTrue(replayBody.contains("\"call_id\":\"call_1\""));
        assertTrue(replayBody.contains("\"type\":\"function_call_output\""));
        assertTrue(replayBody.contains("\"output\":\"file written\""));
    }

    @Test
    void piMessagesStreamsEventsAndConvertsContent() throws Exception {
        AtomicReference<String> requestBody = new AtomicReference<>();
        String baseUrl = startServer(exchange -> {
            requestBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            List<String> frames = new ArrayList<>();
            frames.add("data: {\"type\":\"start\"}\n\n");
            frames.add("data: {\"type\":\"text_start\",\"contentIndex\":0}\n\n");
            frames.add("data: {\"type\":\"text_delta\",\"contentIndex\":0,\"delta\":\"Pi \"}\n\n");
            frames.add("data: {\"type\":\"text_delta\",\"contentIndex\":0,\"delta\":\"messages\"}\n\n");
            frames.add("data: {\"type\":\"text_end\",\"contentIndex\":0,\"content\":\"Pi messages\"}\n\n");
            frames.add("data: {\"type\":\"toolcall_start\",\"contentIndex\":1,\"id\":\"call_1\",\"toolName\":\"read\"}\n\n");
            frames.add("data: {\"type\":\"toolcall_delta\",\"contentIndex\":1,\"delta\":\"{\\\"path\\\":\\\"x.txt\\\"}\"}\n\n");
            frames.add("data: {\"type\":\"toolcall_end\",\"contentIndex\":1,\"toolCall\":{\"id\":\"call_1\",\"name\":\"read\",\"arguments\":{\"path\":\"x.txt\"}}}\n\n");
            frames.add("data: {\"type\":\"done\",\"reason\":\"toolUse\",\"responseId\":\"resp-x\",\"usage\":{\"input\":3,\"output\":2,\"cacheRead\":0,\"cacheWrite\":0,\"totalTokens\":5}}\n\n");
            sendSse(exchange, 200, frames);
        });
        Model model = model("testprov", "pi-messages", baseUrl);
        AssistantMessageEventStream stream = new PiMessagesApi().stream(model, userContext("hi"),
                StreamOptions.defaults().withApiKey("test-key"));
        Message.AssistantMessage result = stream.awaitResult();
        assertEquals(StopReason.TOOL_USE, result.stopReason);
        assertEquals("Pi messages", Content.contentText(result.content));
        assertEquals("resp-x", result.responseId);
        assertEquals(3, result.usage.input);
        assertTrue(result.content.stream().anyMatch(c -> c instanceof Content.ToolCall call
                && "call_1".equals(call.id) && "read".equals(call.name)
                && "x.txt".equals(call.arguments.path("path").asText())));
        String body = requestBody.get();
        assertTrue(body.contains("\"model\":\"test-model\""));
        assertTrue(body.contains("\"context\":{"));
        assertTrue(body.contains("\"options\":{"));
    }

    @Test
    void mistralChatCompletionsStreamsTextAndToolCalls() throws Exception {
        AtomicReference<String> requestBody = new AtomicReference<>();
        AtomicReference<String> requestPath = new AtomicReference<>();
        String baseUrl = startServer(exchange -> {
            requestPath.set(exchange.getRequestURI().getPath());
            requestBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            List<String> frames = new ArrayList<>();
            frames.add("data: {\"id\":\"cmpl-1\",\"choices\":[{\"index\":0,\"delta\":{\"role\":\"assistant\",\"content\":\"Hel\"}}]}\n\n");
            frames.add("data: {\"id\":\"cmpl-1\",\"choices\":[{\"index\":0,\"delta\":{\"content\":\"lo\"}}]}\n\n");
            frames.add("data: {\"id\":\"cmpl-1\",\"choices\":[{\"index\":0,\"delta\":{\"tool_calls\":[{\"index\":0,"
                    + "\"id\":\"Abc123456\",\"type\":\"function\",\"function\":{\"name\":\"write\",\"arguments\":\"{\\\"path\\\":\\\"out.txt\\\"}\"}}]}}]}\n\n");
            frames.add("data: {\"id\":\"cmpl-1\",\"choices\":[],\"usage\":{\"prompt_tokens\":10,\"completion_tokens\":4,"
                    + "\"total_tokens\":14,\"prompt_tokens_details\":{\"cached_tokens\":2}}}\n\n");
            frames.add("data: {\"id\":\"cmpl-1\",\"choices\":[{\"index\":0,\"delta\":{},\"finish_reason\":\"tool_calls\"}]}\n\n");
            frames.add("data: [DONE]\n\n");
            sendSse(exchange, 200, frames);
        });
        Model model = model("mistral", "mistral-conversations", baseUrl);
        model.input = List.of("text", "image");
        AssistantMessageEventStream stream = new MistralConversationsApi().stream(model, userContext("hi"),
                StreamOptions.defaults().withApiKey("test-key"));
        Message.AssistantMessage result = stream.awaitResult();
        assertEquals(StopReason.TOOL_USE, result.stopReason);
        assertEquals("Hello", Content.contentText(result.content));
        assertEquals("cmpl-1", result.responseId);
        assertEquals(8, result.usage.input);
        assertEquals(4, result.usage.output);
        assertEquals(2, result.usage.cacheRead);
        assertTrue(result.content.stream().anyMatch(c -> c instanceof Content.ToolCall call
                && "Abc123456".equals(call.id) && "write".equals(call.name)
                && "out.txt".equals(call.arguments.path("path").asText())));
        assertEquals("/v1/chat/completions", requestPath.get());
        assertTrue(requestBody.get().contains("\"messages\""));
    }

    @Test
    void googleVertexStreamsWithAdcEndpointAndBearer() throws Exception {
        AtomicReference<String> requestPath = new AtomicReference<>();
        AtomicReference<String> authorization = new AtomicReference<>();
        String baseUrl = startServer(exchange -> {
            requestPath.set(exchange.getRequestURI().toString());
            authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            exchange.getRequestBody().readAllBytes();
            List<String> frames = new ArrayList<>();
            frames.add("data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"Vertex ok\"}]},\"finishReason\":\"STOP\"}],"
                    + "\"usageMetadata\":{\"promptTokenCount\":3,\"candidatesTokenCount\":2,\"totalTokenCount\":5}}\n\n");
            sendSse(exchange, 200, frames);
        });
        Model model = model("google-vertex", "google-vertex", baseUrl);
        model.id = "gemini-test";
        StreamOptions options = StreamOptions.defaults();
        options.env = new java.util.HashMap<>();
        options.env.put("GOOGLE_CLOUD_PROJECT", "proj");
        options.env.put("GOOGLE_CLOUD_LOCATION", "us-central1");
        options.env.put("GOOGLE_ACCESS_TOKEN", "adc-token");
        AssistantMessageEventStream stream = new GoogleGenAiApi().stream(model, userContext("hi"), options);
        Message.AssistantMessage result = stream.awaitResult();
        assertEquals(StopReason.STOP, result.stopReason);
        assertEquals("Vertex ok", Content.contentText(result.content));
        assertEquals("Bearer adc-token", authorization.get());
        assertTrue(requestPath.get().contains("/v1/projects/proj/locations/us-central1/publishers/google/models/gemini-test:streamGenerateContent"),
                requestPath.get());
    }

    @Test
    void googleInteractionsStreamsStepsAndToolCalls() throws Exception {
        AtomicReference<String> requestBody = new AtomicReference<>();
        AtomicReference<String> requestPath = new AtomicReference<>();
        String baseUrl = startServer(exchange -> {
            requestPath.set(exchange.getRequestURI().getPath());
            requestBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            List<String> frames = new ArrayList<>();
            frames.add("data: {\"event_type\":\"step.start\",\"index\":0,\"step\":{\"type\":\"model_output\"}}\n\n");
            frames.add("data: {\"event_type\":\"step.delta\",\"index\":0,\"delta\":{\"type\":\"text\",\"text\":\"Hello\"}}\n\n");
            frames.add("data: {\"event_type\":\"step.stop\",\"index\":0}\n\n");
            frames.add("data: {\"event_type\":\"step.start\",\"index\":1,\"step\":{\"type\":\"function_call\",\"id\":\"call_1\",\"name\":\"read\"}}\n\n");
            frames.add("data: {\"event_type\":\"step.delta\",\"index\":1,\"delta\":{\"type\":\"arguments_delta\",\"arguments\":\"{\\\"path\\\":\\\"a.txt\\\"}\"}}\n\n");
            frames.add("data: {\"event_type\":\"step.stop\",\"index\":1}\n\n");
            frames.add("data: {\"event_type\":\"interaction.completed\",\"interaction\":{\"id\":\"int_1\",\"status\":\"requires_action\","
                    + "\"usage\":{\"total_input_tokens\":10,\"total_cached_tokens\":2,\"total_output_tokens\":5,"
                    + "\"total_thought_tokens\":1,\"total_tokens\":16}}}\n\n");
            frames.add("data: [DONE]\n\n");
            sendSse(exchange, 200, frames);
        });
        Model model = model("google-ai-ultra", "google-interactions", baseUrl);
        StreamOptions options = StreamOptions.defaults().withApiKey("test-key");
        AssistantMessageEventStream stream = new GoogleInteractionsApi().stream(model, userContext("hi"), options);
        Message.AssistantMessage result = stream.awaitResult();
        assertEquals(StopReason.TOOL_USE, result.stopReason);
        assertEquals("Hello", Content.contentText(result.content));
        assertEquals("int_1", result.responseId);
        assertEquals(8, result.usage.input);
        assertEquals(6, result.usage.output);
        assertEquals(2, result.usage.cacheRead);
        assertTrue(result.content.stream().anyMatch(c -> c instanceof Content.ToolCall call
                && "call_1".equals(call.id) && "read".equals(call.name)
                && "a.txt".equals(call.arguments.path("path").asText())));
        assertEquals("/interactions:createPerUserQuota", requestPath.get());
        assertTrue(requestBody.get().contains("\"input\":[{\"type\":\"user_input\""));
    }

    @Test
    void openAiCodexResponsesStreamsViaSseWithJwtAccountHeader() throws Exception {
        AtomicReference<String> requestBody = new AtomicReference<>();
        AtomicReference<String> requestPath = new AtomicReference<>();
        AtomicReference<String> authorization = new AtomicReference<>();
        AtomicReference<String> accountId = new AtomicReference<>();
        AtomicReference<String> beta = new AtomicReference<>();
        String baseUrl = startServer(exchange -> {
            requestPath.set(exchange.getRequestURI().getPath());
            authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            accountId.set(exchange.getRequestHeaders().getFirst("chatgpt-account-id"));
            beta.set(exchange.getRequestHeaders().getFirst("OpenAI-Beta"));
            requestBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            List<String> frames = new ArrayList<>();
            frames.add("data: {\"type\":\"response.created\",\"response\":{\"id\":\"resp_codex\",\"status\":\"in_progress\"}}\n\n");
            frames.add("data: {\"type\":\"response.output_item.added\",\"output_index\":0,"
                    + "\"item\":{\"type\":\"message\",\"id\":\"msg_1\",\"role\":\"assistant\",\"status\":\"in_progress\",\"content\":[]}}\n\n");
            frames.add("data: {\"type\":\"response.output_text.delta\",\"output_index\":0,\"delta\":\"codex ok\"}\n\n");
            frames.add("data: {\"type\":\"response.output_item.done\",\"output_index\":0,"
                    + "\"item\":{\"type\":\"message\",\"id\":\"msg_1\",\"role\":\"assistant\",\"status\":\"completed\","
                    + "\"content\":[{\"type\":\"output_text\",\"text\":\"codex ok\"}]}}\n\n");
            frames.add("data: {\"type\":\"response.done\",\"response\":{\"id\":\"resp_codex\",\"status\":\"completed\","
                    + "\"usage\":{\"input_tokens\":5,\"output_tokens\":3,\"input_tokens_details\":{\"cached_tokens\":1}}}}\n\n");
            frames.add("data: [DONE]\n\n");
            sendSse(exchange, 200, frames);
        });
        String header = java.util.Base64.getUrlEncoder().withoutPadding()
                .encodeToString("{\"alg\":\"none\"}".getBytes(StandardCharsets.UTF_8));
        String payload = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(
                ("{\"https://api.openai.com/auth\":{\"chatgpt_account_id\":\"acct_123\"}}")
                        .getBytes(StandardCharsets.UTF_8));
        String jwt = header + "." + payload + ".sig";
        Model model = model("openai-codex", "openai-codex-responses", baseUrl);
        AssistantMessageEventStream stream = new OpenAiCodexResponsesApi().stream(model, userContext("hi"),
                StreamOptions.defaults().withApiKey(jwt));
        Message.AssistantMessage result = stream.awaitResult();
        assertEquals(StopReason.STOP, result.stopReason);
        assertEquals("codex ok", Content.contentText(result.content));
        assertEquals("resp_codex", result.responseId);
        assertEquals(4, result.usage.input);
        assertEquals(3, result.usage.output);
        assertEquals("/codex/responses", requestPath.get());
        assertEquals("Bearer " + jwt, authorization.get());
        assertEquals("acct_123", accountId.get());
        assertEquals("responses=experimental", beta.get());
        assertTrue(requestBody.get().contains("\"parallel_tool_calls\":true"));
        assertTrue(requestBody.get().contains("\"verbosity\":\"low\""));
        assertTrue(requestBody.get().contains("\"reasoning.encrypted_content\""));
    }

    @Test
    void piImageAndOpenRouterImageGeneration() throws Exception {
        AtomicReference<String> lastRequest = new AtomicReference<>();
        String baseUrl = startServer(exchange -> {
            lastRequest.set(exchange.getRequestURI().getPath() + "|"
                    + new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            String path = exchange.getRequestURI().getPath();
            String response;
            if (path.endsWith("/image")) {
                response = "{\"responseId\":\"img_1\",\"output\":[{\"type\":\"text\",\"text\":\"note\"},"
                        + "{\"type\":\"image\",\"data\":\"NQ==\",\"mimeType\":\"image/png\"}],"
                        + "\"usage\":{\"input\":2,\"output\":3,\"cacheRead\":0,\"cacheWrite\":0,\"totalTokens\":5}}";
            } else {
                response = "{\"data\":[{\"b64_json\":\"data:image/png;base64,NQ==\"}],"
                        + "\"usage\":{\"prompt_tokens\":3,\"completion_tokens\":4,\"total_tokens\":7,\"cost\":0.12}}";
            }
            byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) { out.write(bytes); }
        });
        // pi-image
        Model piImageModel = model("radius", "pi-image", baseUrl);
        piImageModel.input = List.of("text", "image");
        piImageModel.output = List.of("image");
        piImageModel.cost = new Model.ModelCost(1, 2, 0, 0);
        welsione.pi.sdk.ai.ImagesOptions options = new welsione.pi.sdk.ai.ImagesOptions();
        options.apiKey = "test-key";
        welsione.pi.sdk.ai.AssistantImages piResult = new PiImageApi().generateImages(piImageModel,
                welsione.pi.sdk.ai.ImagesContext.of(
                        new Content.TextContent("draw a cat"),
                        new Content.ImageContent("NQ==", "image/png")), options);
        assertEquals("stop", piResult.stopReason, piResult.errorMessage);
        assertEquals("img_1", piResult.responseId);
        assertEquals(2, piResult.output.size());
        assertTrue(piResult.output.get(0) instanceof Content.TextContent);
        assertTrue(piResult.output.get(1) instanceof Content.ImageContent);
        assertEquals(2, piResult.usage.input);
        assertEquals(3, piResult.usage.output);
        assertTrue(lastRequest.get().startsWith("/image|"));
        assertTrue(lastRequest.get().contains("\"model\":\"test-model\""));

        // openrouter-images
        Model orModel = model("openrouter", "openrouter-images", baseUrl);
        orModel.input = List.of("text", "image");
        orModel.output = List.of("image");
        Model.ModelCost cost = new Model.ModelCost(1, 2, 0, 0);
        orModel.cost = cost;
        welsione.pi.sdk.ai.AssistantImages orResult = new OpenRouterImagesApi().generateImages(orModel,
                welsione.pi.sdk.ai.ImagesContext.of(new Content.TextContent("a dog")), options);
        assertEquals("stop", orResult.stopReason, orResult.errorMessage);
        assertEquals(1, orResult.output.size());
        Content.ImageContent image = (Content.ImageContent) orResult.output.get(0);
        assertEquals("image/png", image.mimeType);
        assertEquals("NQ==", image.data);
        assertEquals(7, orResult.usage.totalTokens);
        assertEquals(0.12, orResult.usage.cost.total);
        assertTrue(lastRequest.get().startsWith("/images|"));
        assertTrue(lastRequest.get().contains("\"response_format\":\"b64_json\""));
    }

    @Test
    void httpErrorBecomesErrorStopReason() throws Exception {
        String baseUrl = startServer(exchange -> {
            exchange.getRequestBody().readAllBytes();
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            sendSse(exchange, 500, List.of("{\"error\":\"backend exploded\"}"));
        });

        Model model = model("anthropic", "anthropic-messages", baseUrl);
        AssistantMessageEventStream stream = new AnthropicApi().stream(model, userContext("hi"),
                StreamOptions.defaults().withApiKey("test-key"));
        Message.AssistantMessage result = stream.awaitResult();

        assertEquals(StopReason.ERROR, result.stopReason);
        assertNotNull(result.errorMessage);
        assertTrue(result.errorMessage.contains("500"), "expected HTTP 500 in: " + result.errorMessage);
        assertTrue(result.errorMessage.contains("backend exploded"), "expected body in: " + result.errorMessage);
    }

    @Test
    void cancellationAbortsStream() throws Exception {
        String baseUrl = startServer(exchange -> {
            exchange.getRequestBody().readAllBytes();
            exchange.getResponseHeaders().add("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, 0);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write("data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"partial\"}]}}]}\n\n"
                        .getBytes(StandardCharsets.UTF_8));
                out.flush();
                // Hold the stream open until the client disconnects.
                Thread.sleep(1_500);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            } catch (IOException ignored) {
                // Client closed.
            }
        });
        CancellationToken signal = CancellationToken.create();
        StreamOptions options = StreamOptions.defaults().withApiKey("test-key");
        options.signal = signal;
        Model model = model("google", "google-generative-ai", baseUrl);
        AssistantMessageEventStream stream = new GoogleGenAiApi().stream(model, userContext("hi"), options);
        Thread canceller = new Thread(() -> {
            try {
                Thread.sleep(200);
            } catch (InterruptedException ignored) {
                return;
            }
            signal.cancel();
        });
        canceller.start();
        Message.AssistantMessage result = stream.awaitResult();
        canceller.join();
        assertEquals(StopReason.ABORTED, result.stopReason);
    }
}
