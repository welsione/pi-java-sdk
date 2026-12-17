package welsione.pi.sdk.ai.api;

import welsione.pi.sdk.ai.AssistantMessageEventStream;
import welsione.pi.sdk.ai.Content;
import welsione.pi.sdk.ai.Message;
import welsione.pi.sdk.ai.Model;
import welsione.pi.sdk.ai.StopReason;
import welsione.pi.sdk.ai.StreamOptions;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Codex Responses WebSocket transport test using OkHttp MockWebServer. */
class CodexWebSocketTest {

    @Test
    void streamsEventsOverWebSocket() throws Exception {
        MockWebServer server = new MockWebServer();
        AtomicReference<String> sentFrame = new AtomicReference<>();
        AtomicReference<String> betaHeader = new AtomicReference<>();
        AtomicReference<String> requestIdHeader = new AtomicReference<>();
        AtomicReference<String> path = new AtomicReference<>();
        server.enqueue(new MockResponse().withWebSocketUpgrade(new WebSocketListener() {
            @Override
            public void onOpen(WebSocket webSocket, Response response) {
                // Server waits for the client's response.create frame in onMessage.
            }

            @Override
            public void onMessage(WebSocket webSocket, String text) {
                sentFrame.set(text);
                webSocket.send("{\"type\":\"response.created\",\"response\":{\"id\":\"resp_ws\",\"status\":\"in_progress\"}}");
                webSocket.send("{\"type\":\"response.output_item.added\",\"output_index\":0,"
                        + "\"item\":{\"type\":\"message\",\"id\":\"msg_1\",\"role\":\"assistant\",\"status\":\"in_progress\",\"content\":[]}}");
                webSocket.send("{\"type\":\"response.output_text.delta\",\"output_index\":0,\"delta\":\"ws ok\"}");
                webSocket.send("{\"type\":\"response.output_item.done\",\"output_index\":0,"
                        + "\"item\":{\"type\":\"message\",\"id\":\"msg_1\",\"role\":\"assistant\",\"status\":\"completed\","
                        + "\"content\":[{\"type\":\"output_text\",\"text\":\"ws ok\"}]}}");
                webSocket.send("{\"type\":\"response.done\",\"response\":{\"id\":\"resp_ws\",\"status\":\"completed\","
                        + "\"usage\":{\"input_tokens\":4,\"output_tokens\":2}}}");
                webSocket.close(1000, "done");
            }
        }));
        server.start();
        try {
            String baseUrl = server.url("/").toString();
            String header = java.util.Base64.getUrlEncoder().withoutPadding()
                    .encodeToString("{\"alg\":\"none\"}".getBytes(StandardCharsets.UTF_8));
            String payload = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(
                    ("{\"https://api.openai.com/auth\":{\"chatgpt_account_id\":\"acct_ws\"}}").getBytes(StandardCharsets.UTF_8));
            String jwt = header + "." + payload + ".sig";

            Model model = new Model();
            model.id = "codex-model";
            model.name = "Codex Model";
            model.provider = "openai-codex";
            model.api = "openai-codex-responses";
            model.baseUrl = baseUrl;
            model.input = java.util.List.of("text");
            StreamOptions options = StreamOptions.defaults().withApiKey(jwt);
            options.transport = "websocket";
            AssistantMessageEventStream stream = new OpenAiCodexResponsesApi().stream(
                    model, java.util.List.of(new Message.UserMessage(
                            java.util.List.of(new Content.TextContent("hi")), System.currentTimeMillis())), options);
            Message.AssistantMessage result = stream.awaitResult();
            assertEquals(StopReason.STOP, result.stopReason, "error=" + result.errorMessage);
            assertEquals("ws ok", Content.contentText(result.content));
            assertEquals("resp_ws", result.responseId);
            assertEquals(4, result.usage.input);
            assertEquals(2, result.usage.output);
            assertNotNull(sentFrame.get());
            assertTrue(sentFrame.get().contains("\"type\":\"response.create\""));
            assertTrue(sentFrame.get().contains("\"model\":\"codex-model\""));

            var request = server.takeRequest();
            path.set(request.getPath());
            betaHeader.set(request.getHeader("OpenAI-Beta"));
            requestIdHeader.set(request.getHeader("x-client-request-id"));
            assertEquals("/codex/responses", path.get());
            assertEquals("responses_websockets=2026-02-06", betaHeader.get());
            assertNotNull(requestIdHeader.get());
        } finally {
            server.shutdown();
        }
    }
}
