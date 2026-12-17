package welsione.pi.sdk.agent;

import welsione.pi.sdk.ai.AssistantMessageEvent;
import welsione.pi.sdk.ai.AssistantMessageEventStream;
import welsione.pi.sdk.ai.Content;
import welsione.pi.sdk.ai.Message;
import welsione.pi.sdk.ai.Model;
import welsione.pi.sdk.ai.StopReason;
import welsione.pi.sdk.ai.StreamFn;
import welsione.pi.sdk.ai.StreamOptions;
import welsione.pi.sdk.ai.ThinkingLevel;
import welsione.pi.sdk.util.CancellationToken;
import welsione.pi.sdk.util.Json;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Agent-loop tests with scripted mock streams: plain text responses, tool-call rounds,
 * steering pickup, and abort handling.
 */
class AgentLoopTest {

    private static final Model TEST_MODEL = testModel();

    private static Model testModel() {
        Model model = new Model();
        model.id = "test-model";
        model.name = "Test Model";
        model.provider = "test";
        model.api = "test";
        return model;
    }

    /** Build a final assistant message with the given text. */
    private static Message.AssistantMessage textMessage(String text, StopReason reason) {
        Message.AssistantMessage message = new Message.AssistantMessage("test", "test", "test-model", System.currentTimeMillis());
        message.content = new ArrayList<>(List.of(new Content.TextContent(text)));
        message.stopReason = reason;
        return message;
    }

    /** Build a final assistant message with one tool call. */
    private static Message.AssistantMessage toolCallMessage(String id, String toolName, String argsJson, StopReason reason) {
        Message.AssistantMessage message = new Message.AssistantMessage("test", "test", "test-model", System.currentTimeMillis());
        var arguments = Json.parse(argsJson);
        message.content = new ArrayList<>(List.of(new Content.ToolCall(id, toolName, arguments)));
        message.stopReason = reason;
        return message;
    }

    /** A stream that emits the given finalized messages in sequence (one per call). */
    private static StreamFn scriptedStream(List<Message.AssistantMessage> responses) {
        AtomicInteger call = new AtomicInteger();
        return (model, context, options) -> {
            int index = Math.min(call.getAndIncrement(), responses.size() - 1);
            Message.AssistantMessage response = responses.get(index);
            AssistantMessageEventStream stream = new AssistantMessageEventStream();
            Message.AssistantMessage partial = new Message.AssistantMessage(response.api, response.provider, response.model, System.currentTimeMillis());
            stream.push(new AssistantMessageEvent.Start(partial));
            for (Content content : response.content) {
                if (content instanceof Content.TextContent text) {
                    stream.push(new AssistantMessageEvent.TextStart(partial.content.size(), partial));
                    partial.content.add(new Content.TextContent(""));
                    stream.push(new AssistantMessageEvent.TextDelta(partial.content.size() - 1, text.text, partial));
                    ((Content.TextContent) partial.content.get(partial.content.size() - 1)).text = text.text;
                    stream.push(new AssistantMessageEvent.TextEnd(partial.content.size() - 1, text.text, partial));
                } else if (content instanceof Content.ToolCall toolCall) {
                    stream.push(new AssistantMessageEvent.ToolcallStart(partial.content.size(), partial));
                    partial.content.add(toolCall);
                    stream.push(new AssistantMessageEvent.ToolcallEnd(partial.content.size() - 1, toolCall, partial));
                }
            }
            partial.stopReason = response.stopReason;
            partial.errorMessage = response.errorMessage;
            stream.push(new AssistantMessageEvent.Done(response.stopReason, response));
            stream.end(response);
            return stream;
        };
    }

    /** A trivial echo tool for the loop tests. */
    private static AgentTool echoTool() {
        return new AgentTool() {
            @Override
            public String name() {
                return "echo";
            }

            @Override
            public String description() {
                return "Echo the input text";
            }

            @Override
            public com.fasterxml.jackson.databind.JsonNode parameters() {
                var schema = Json.MAPPER.createObjectNode();
                schema.put("type", "object");
                return schema;
            }

            @Override
            public AgentToolResult execute(String toolCallId, com.fasterxml.jackson.databind.JsonNode args,
                                           CancellationToken signal, java.util.function.Consumer<AgentToolResult> onUpdate) {
                String text = args.path("text").asText("");
                return AgentToolResult.text("echo:" + text);
            }
        };
    }

    private static AgentLoop.Config config(StreamFn streamFn) {
        AgentLoop.Config config = new AgentLoop.Config();
        config.model = TEST_MODEL;
        config.thinkingLevel = ThinkingLevel.OFF;
        config.streamFn = streamFn;
        config.apiKey = "test-key";
        return config;
    }

    @Test
    void plainTextResponseEndsLoopWithStop() {
        StreamFn streamFn = scriptedStream(List.of(textMessage("Hello from the model", StopReason.STOP)));
        AgentContext context = new AgentContext(new ArrayList<>(), List.of(echoTool()));
        List<Message> messages = AgentLoop.runAgentLoop(
                List.of(new Message.UserMessage(List.of(new Content.TextContent("hi")), System.currentTimeMillis())),
                context, config(streamFn), CancellationToken.never(), event -> {
                });
        Message.AssistantMessage last = (Message.AssistantMessage) messages.get(messages.size() - 1);
        assertEquals(StopReason.STOP, last.stopReason);
        assertEquals("Hello from the model", ((Content.TextContent) last.content.get(0)).text);
    }

    @Test
    void toolCallRoundExecutesToolAndContinues() {
        StreamFn streamFn = scriptedStream(List.of(
                toolCallMessage("call-1", "echo", "{\"text\":\"ping\"}", StopReason.TOOL_USE),
                textMessage("done", StopReason.STOP)));
        AgentContext context = new AgentContext(new ArrayList<>(), List.of(echoTool()));
        List<AgentEvent> events = new ArrayList<>();
        List<Message> messages = AgentLoop.runAgentLoop(
                List.of(new Message.UserMessage(List.of(new Content.TextContent("use echo")), System.currentTimeMillis())),
                context, config(streamFn), CancellationToken.never(), events::add);

        // Events include the tool execution pair.
        assertTrue(events.stream().anyMatch(e -> e instanceof AgentEvent.ToolExecutionStart
                && ((AgentEvent.ToolExecutionStart) e).toolName().equals("echo")));
        assertTrue(events.stream().anyMatch(e -> e instanceof AgentEvent.ToolExecutionEnd
                && !((AgentEvent.ToolExecutionEnd) e).isError()));

        // Messages: user, assistant(tool call), tool result, assistant(final).
        List<Message> toolResults = messages.stream()
                .filter(m -> m instanceof Message.ToolResultMessage)
                .toList();
        assertEquals(1, toolResults.size());
        Message.ToolResultMessage toolResult = (Message.ToolResultMessage) toolResults.get(0);
        assertEquals("call-1", toolResult.toolCallId);
        assertEquals("echo", toolResult.toolName);
        assertTrue(welsione.pi.sdk.ai.Content.contentText(toolResult.content).contains("echo:ping"));

        Message.AssistantMessage last = (Message.AssistantMessage) messages.get(messages.size() - 1);
        assertEquals(StopReason.STOP, last.stopReason);
    }

    @Test
    void steeringMessageIsInjectedNextTurn() {
        StreamFn streamFn = scriptedStream(List.of(
                textMessage("first", StopReason.TOOL_USE),
                textMessage("second", StopReason.STOP)));
        AgentContext context = new AgentContext(new ArrayList<>(), List.of(echoTool()));
        List<Message> steering = new ArrayList<>(List.of(
                new Message.UserMessage(List.of(new Content.TextContent("steered")), System.currentTimeMillis())));
        AgentLoop.Config config = config(streamFn);
        config.getSteeringMessages = () -> {
            List<Message> drained = new ArrayList<>(steering);
            steering.clear();
            return drained;
        };
        List<Message> messages = AgentLoop.runAgentLoop(
                List.of(new Message.UserMessage(List.of(new Content.TextContent("go")), System.currentTimeMillis())),
                context, config, CancellationToken.never(), event -> {
                });
        assertTrue(messages.stream().anyMatch(m -> m instanceof Message.UserMessage
                && welsione.pi.sdk.ai.Content.contentText(((Message.UserMessage) m).content).equals("steered")));
    }

    @Test
    void abortStopsTheLoop() throws Exception {
        // The mock stream completes with ABORTED when the signal cancels, mirroring pi's
        // provider behavior (fetch aborts, stream ends with an aborted message).
        StreamFn streamFn = (model, context, options) -> {
            AssistantMessageEventStream stream = new AssistantMessageEventStream();
            Message.AssistantMessage aborted = textMessage("", StopReason.ABORTED);
            aborted.errorMessage = "aborted";
            if (options.signal != null) {
                options.signal.onCancel(() -> {
                    stream.push(new AssistantMessageEvent.Done(StopReason.ABORTED, aborted));
                    stream.end(aborted);
                });
            }
            return stream;
        };
        CancellationToken signal = CancellationToken.create();
        AgentContext context = new AgentContext(new ArrayList<>(), List.of(echoTool()));
        List<Message> messages = new ArrayList<>();
        Thread runner = new Thread(() -> messages.addAll(AgentLoop.runAgentLoop(
                List.of(new Message.UserMessage(List.of(new Content.TextContent("go")), System.currentTimeMillis())),
                context, config(streamFn), signal, event -> {
                })));
        runner.start();
        Thread.sleep(200);
        signal.cancel();
        runner.join(10_000);
        assertFalse(runner.isAlive(), "loop should finish after abort");
        assertFalse(messages.isEmpty());
        Message.AssistantMessage last = (Message.AssistantMessage) messages.get(messages.size() - 1);
        assertEquals(StopReason.ABORTED, last.stopReason);
    }

    @Test
    void errorMessageIsEncodedInStream() {
        StreamFn streamFn = (model, context, options) -> {
            AssistantMessageEventStream stream = new AssistantMessageEventStream();
            Message.AssistantMessage error = textMessage("", StopReason.ERROR);
            error.errorMessage = "provider exploded";
            stream.push(new AssistantMessageEvent.Error(StopReason.ERROR, error));
            stream.end(error);
            return stream;
        };
        AgentContext context = new AgentContext(new ArrayList<>(), List.of(echoTool()));
        List<Message> messages = AgentLoop.runAgentLoop(
                List.of(new Message.UserMessage(List.of(new Content.TextContent("go")), System.currentTimeMillis())),
                context, config(streamFn), CancellationToken.never(), event -> {
                });
        Message.AssistantMessage last = (Message.AssistantMessage) messages.get(messages.size() - 1);
        assertEquals(StopReason.ERROR, last.stopReason);
        assertNotNull(last.errorMessage);
        assertTrue(last.errorMessage.contains("provider exploded"));
    }
}