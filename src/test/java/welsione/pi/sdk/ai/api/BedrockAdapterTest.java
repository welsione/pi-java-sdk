package welsione.pi.sdk.ai.api;

import com.fasterxml.jackson.databind.node.ObjectNode;
import welsione.pi.sdk.ai.AssistantMessageEventStream;
import welsione.pi.sdk.ai.Content;
import welsione.pi.sdk.ai.Message;
import welsione.pi.sdk.ai.Model;
import welsione.pi.sdk.ai.StopReason;
import welsione.pi.sdk.ai.StreamOptions;
import welsione.pi.sdk.ai.ThinkingLevel;
import welsione.pi.sdk.ai.Tool;
import welsione.pi.sdk.ai.Transcript;
import welsione.pi.sdk.util.Json;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.core.async.SdkPublisher;
import software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeAsyncClient;
import software.amazon.awssdk.services.bedrockruntime.model.*;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Bedrock ConverseStream request mapping and event conversion using a fake AWS client. */
class BedrockAdapterTest {

    @Test
    void buildsConverseRequestAndMapsStreamEvents() {
        AtomicReference<ConverseStreamRequest> captured = new AtomicReference<>();
        BedrockRuntimeAsyncClient fakeClient = (BedrockRuntimeAsyncClient) Proxy.newProxyInstance(
                BedrockRuntimeAsyncClient.class.getClassLoader(),
                new Class<?>[]{BedrockRuntimeAsyncClient.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "converseStream": {
                            captured.set((ConverseStreamRequest) args[0]);
                            ConverseStreamResponseHandler handler = (ConverseStreamResponseHandler) args[1];
                            handler.responseReceived(ConverseStreamResponse.builder().build());
                            List<ConverseStreamOutput> events = List.of(
                                    MessageStartEvent.builder().role(ConversationRole.ASSISTANT).build(),
                                    ContentBlockDeltaEvent.builder().contentBlockIndex(0)
                                            .delta(ContentBlockDelta.fromText("Hello")).build(),
                                    ContentBlockStopEvent.builder().contentBlockIndex(0).build(),
                                    ContentBlockStartEvent.builder().contentBlockIndex(1)
                                            .start(ContentBlockStart.fromToolUse(ToolUseBlockStart.builder()
                                                    .toolUseId("tu_1").name("write").build())).build(),
                                    ContentBlockDeltaEvent.builder().contentBlockIndex(1)
                                            .delta(ContentBlockDelta.fromToolUse(ToolUseBlockDelta.builder()
                                                    .input("{\"path\":\"out.txt\"}").build())).build(),
                                    ContentBlockStopEvent.builder().contentBlockIndex(1).build(),
                                    MessageStopEvent.builder()
                                            .stopReason(software.amazon.awssdk.services.bedrockruntime.model.StopReason.TOOL_USE)
                                            .build(),
                                    ConverseStreamMetadataEvent.builder().usage(TokenUsage.builder()
                                            .inputTokens(10).outputTokens(5).cacheReadInputTokens(2)
                                            .cacheWriteInputTokens(1).totalTokens(16).build()).build());
                            handler.onEventStream(SdkPublisher.fromIterable(events));
                            new Thread(() -> {
                                try {
                                    Thread.sleep(50);
                                } catch (InterruptedException ignored) {
                                }
                                handler.complete();
                            }).start();
                            return CompletableFuture.completedFuture(null);
                        }
                        case "serviceName":
                            return "bedrock";
                        case "close":
                            return null;
                        default:
                            return null;
                    }
                });

        Model model = new Model();
        model.id = "anthropic.claude-sonnet-4-5";
        model.name = "Claude Sonnet 4.5";
        model.provider = "amazon-bedrock";
        model.api = "bedrock-converse-stream";
        model.baseUrl = "";
        model.reasoning = true;
        model.input = List.of("text", "image");
        model.contextWindow = 200000;
        model.maxTokens = 4096;

        Tool readTool = new Tool();
        readTool.name = "read";
        readTool.description = "Read a file";
        ObjectNode schema = Json.MAPPER.createObjectNode();
        schema.put("type", "object");
        schema.putObject("properties").putObject("path").put("type", "string");
        readTool.parameters = schema;
        Message.SystemMessage system = new Message.SystemMessage("You are helpful", 0);
        system.toolsAdded = List.of(readTool);
        List<Message> context = new ArrayList<>();
        context.add(system);
        context.add(new Message.UserMessage(List.of(new Content.TextContent("hi")), System.currentTimeMillis()));

        StreamOptions options = StreamOptions.defaults().withApiKey("test-key");
        options.reasoning = ThinkingLevel.HIGH;
        AssistantMessageEventStream stream = new BedrockConverseStreamApi((m, o) -> fakeClient)
                .stream(model, context, options);
        Message.AssistantMessage result = stream.awaitResult();

        assertEquals(StopReason.TOOL_USE, result.stopReason, "errorMessage=" + result.errorMessage);
        assertEquals("Hello", Content.contentText(result.content));
        assertEquals(10, result.usage.input);
        assertEquals(5, result.usage.output);
        assertEquals(2, result.usage.cacheRead);
        assertEquals(1, result.usage.cacheWrite);
        assertTrue(result.content.stream().anyMatch(c -> c instanceof Content.ToolCall call
                && "tu_1".equals(call.id) && "write".equals(call.name)
                && "out.txt".equals(call.arguments.path("path").asText())));

        ConverseStreamRequest request = captured.get();
        assertNotNull(request);
        assertEquals("anthropic.claude-sonnet-4-5", request.modelId());
        assertEquals(1, request.messages().size());
        assertEquals(ConversationRole.USER, request.messages().get(0).role());
        assertEquals("hi", request.messages().get(0).content().get(0).text());
        // Claude prompt caching adds a cache point to the system prompt.
        assertTrue(request.system().size() >= 2);
        assertEquals("You are helpful", request.system().get(0).text());
        assertNotNull(request.system().get(1).cachePoint());
        // Tool config maps the declared tool.
        assertNotNull(request.toolConfig());
        assertEquals("read", request.toolConfig().tools().get(0).toolSpec().name());
        // Thinking maps to additionalModelRequestFields for Claude.
        assertNotNull(request.additionalModelRequestFields());
        assertFalse(request.additionalModelRequestFields().asMap().isEmpty());
        // Inference config uses the model maxTokens when options.maxTokens is unset.
        assertEquals(4096, request.inferenceConfig().maxTokens());
    }
}
