package welsione.pi.sdk.core;

import welsione.pi.sdk.ai.AssistantMessageEvent;
import welsione.pi.sdk.ai.AssistantMessageEventStream;
import welsione.pi.sdk.ai.Content;
import welsione.pi.sdk.ai.Message;
import welsione.pi.sdk.ai.Model;
import welsione.pi.sdk.ai.StopReason;
import welsione.pi.sdk.ai.StreamFn;
import welsione.pi.sdk.session.SessionManager;
import welsione.pi.sdk.util.CancellationToken;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end session tests with a fake API adapter registered on the router: prompts
 * persist to the session store, events flow to subscribers, and stats aggregate.
 */
class AgentSessionTest {

    private static Model testModel() {
        Model model = new Model();
        model.id = "session-test-model";
        model.name = "Session Test Model";
        model.provider = "session-test";
        model.api = "session-test";
        return model;
    }

    /** Register a fake stream fn that replies with the given texts, one per call. */
    private static void registerFakeApi(List<String> replies) {
        AtomicInteger call = new AtomicInteger();
        StreamFn streamFn = (model, context, options) -> {
            int index = Math.min(call.getAndIncrement(), replies.size() - 1);
            String text = replies.get(index);
            AssistantMessageEventStream stream = new AssistantMessageEventStream();
            Message.AssistantMessage finalMessage = new Message.AssistantMessage(
                    model.api, model.provider, model.id, System.currentTimeMillis());
            finalMessage.content = List.of(new Content.TextContent(text));
            finalMessage.stopReason = StopReason.STOP;
            Message.AssistantMessage partial = new Message.AssistantMessage(
                    model.api, model.provider, model.id, System.currentTimeMillis());
            stream.push(new AssistantMessageEvent.Start(partial));
            partial.content = new ArrayList<>(List.of(new Content.TextContent("")));
            stream.push(new AssistantMessageEvent.TextDelta(0, text, partial));
            ((Content.TextContent) partial.content.get(0)).text = text;
            stream.push(new AssistantMessageEvent.Done(StopReason.STOP, finalMessage));
            stream.end(finalMessage);
            return stream;
        };
        welsione.pi.sdk.ai.api.ApiRouter.register("session-test", streamFn);
    }

    @Test
    void promptPersistsMessagesAndEmitsEvents(@TempDir Path tempDir) {
        registerFakeApi(List.of("Hello! How can I help?"));
        Model model = testModel();
        SessionManager sessionManager = SessionManager.inMemory();
        AgentSession session = new AgentSession(new AgentSession.Options()
                .cwd(tempDir)
                .model(model)
                .modelRuntime(ModelRuntime.forModelWithApiKey(model, "test-key"))
                .sessionManager(sessionManager)
                .thinkingLevel(welsione.pi.sdk.ai.ThinkingLevel.OFF));

        List<AgentSessionEvent> events = new ArrayList<>();
        session.subscribe(events::add);

        session.prompt("hi");

        // The user message and the assistant reply are both persisted.
        SessionManager.Projection projection = sessionManager.buildSessionProjection();
        List<Message> messages = projection.messages();
        assertEquals(2, messages.size());
        assertTrue(messages.get(0) instanceof Message.UserMessage);
        assertTrue(messages.get(1) instanceof Message.AssistantMessage);
        assertEquals("Hello! How can I help?",
                Content.contentText(((Message.AssistantMessage) messages.get(1)).content));

        // Events: message start/end pairs, entry appends, and the settled marker.
        assertTrue(events.stream().anyMatch(e -> e.type == AgentSessionEvent.Type.MESSAGE_END));
        assertTrue(events.stream().anyMatch(e -> e.type == AgentSessionEvent.Type.ENTRY_APPENDED));
        assertTrue(events.stream().anyMatch(e -> e.type == AgentSessionEvent.Type.AGENT_SETTLED && !e.aborted));

        // Stats aggregate the conversation.
        AgentSession.SessionStats stats = session.getSessionStats();
        assertEquals(1, stats.userMessages);
        assertEquals(1, stats.assistantMessages);
        assertEquals(2, stats.totalMessages);

        session.close();
    }

    @Test
    void autoRetryRetriesRetryableAssistantErrors(@TempDir Path tempDir) {
        AtomicInteger calls = new AtomicInteger();
        StreamFn streamFn = (model, context, options) -> {
            int call = calls.incrementAndGet();
            AssistantMessageEventStream stream = new AssistantMessageEventStream();
            Message.AssistantMessage message = new Message.AssistantMessage(
                    model.api, model.provider, model.id, System.currentTimeMillis());
            if (call == 1) {
                message.content = List.of(new Content.TextContent(""));
                message.stopReason = StopReason.ERROR;
                message.errorMessage = "HTTP 429 rate limit exceeded";
                stream.push(new AssistantMessageEvent.Start(message));
                stream.push(new AssistantMessageEvent.Error(StopReason.ERROR, message));
                stream.end(message);
                return stream;
            }
            message.content = List.of(new Content.TextContent("recovered"));
            message.stopReason = StopReason.STOP;
            stream.push(new AssistantMessageEvent.Start(message));
            stream.push(new AssistantMessageEvent.TextDelta(0, "recovered", message));
            stream.push(new AssistantMessageEvent.Done(StopReason.STOP, message));
            stream.end(message);
            return stream;
        };
        welsione.pi.sdk.ai.api.ApiRouter.register("session-test", streamFn);
        Model model = testModel();
        AgentSession session = new AgentSession(new AgentSession.Options()
                .cwd(tempDir)
                .model(model)
                .modelRuntime(ModelRuntime.forModelWithApiKey(model, "test-key"))
                .sessionManager(SessionManager.inMemory())
                .thinkingLevel(welsione.pi.sdk.ai.ThinkingLevel.OFF));
        session.getSettings().set("retry", java.util.Map.of("enabled", true, "maxRetries", 2, "baseDelayMs", 1));
        List<AgentSessionEvent> events = new ArrayList<>();
        session.subscribe(events::add);
        session.prompt("hello");
        assertEquals(2, calls.get());
        assertEquals("recovered", session.getLastAssistantText());
        assertTrue(events.stream().anyMatch(e -> e.type == AgentSessionEvent.Type.AUTO_RETRY_START
                && e.attempt == 1 && e.maxAttempts == 2 && e.delayMs == 1
                && "HTTP 429 rate limit exceeded".equals(e.errorMessage)));
        assertTrue(events.stream().anyMatch(e -> e.type == AgentSessionEvent.Type.AUTO_RETRY_END
                && Boolean.TRUE.equals(e.success) && e.attempt == 1));
        assertEquals(0, session.getRetryAttempt());
        session.close();
    }

    @Test
    void systemPromptIsPresentAndPersistedOnFirstPrompt(@TempDir Path tempDir) {
        registerFakeApi(List.of("ok"));
        Model model = testModel();
        SessionManager sessionManager = SessionManager.inMemory();
        AgentSession session = new AgentSession(new AgentSession.Options()
                .cwd(tempDir)
                .model(model)
                .modelRuntime(ModelRuntime.forModelWithApiKey(model, "test-key"))
                .sessionManager(sessionManager)
                .thinkingLevel(welsione.pi.sdk.ai.ThinkingLevel.OFF));

        String systemPrompt = session.getSystemPrompt();
        assertFalse(systemPrompt.isBlank(), "system prompt should be built");
        assertTrue(systemPrompt.contains("pi-java-sdk"), "prompt should identify the SDK");

        session.prompt("go");
        // The system message is part of the agent transcript.
        assertTrue(session.getAgent().getMessages().stream()
                .anyMatch(m -> m instanceof Message.SystemMessage));
        session.close();
    }

    @Test
    void steeringQueuesMessageDuringRun(@TempDir Path tempDir) {
        registerFakeApi(List.of("first", "second"));
        Model model = testModel();
        SessionManager sessionManager = SessionManager.inMemory();
        AgentSession session = new AgentSession(new AgentSession.Options()
                .cwd(tempDir)
                .model(model)
                .modelRuntime(ModelRuntime.forModelWithApiKey(model, "test-key"))
                .sessionManager(sessionManager)
                .thinkingLevel(welsione.pi.sdk.ai.ThinkingLevel.OFF));

        session.steer("steered message");
        List<Message> queued = session.getAgent().peekQueuedMessages();
        assertEquals(1, queued.size());
        assertEquals("steered message", Content.contentText(((Message.UserMessage) queued.get(0)).content));
        session.close();
    }
}