package welsione.pi.sdk.ai;

import welsione.pi.sdk.core.ModelRuntime;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class FauxProviderTest {
    private List<Message> context(String text) {
        return List.of(new Message.UserMessage(List.of(new Content.TextContent(text)), 1L));
    }

    @Test
    void streamsTextThinkingAndToolCalls() throws Exception {
        Faux.Options options = new Faux.Options().api("faux-stream-test").provider("faux-stream-provider")
                .tokenSize(1, 1);
        Faux.Core core = Faux.fauxProvider(options);
        List<Content> blocks = List.of(
                Faux.fauxThinking("thinking"),
                Faux.fauxText("hello world"),
                Faux.fauxToolCall("tool_a", Map.of("x", 1), "call-1"));
        core.setResponses(List.of((ctx, opts, state, model) -> Faux.fauxAssistantMessage(blocks)));

        AssistantMessageEventStream stream = core.stream(core.getModel(), context("hi"), StreamOptions.defaults());
        List<String> eventTypes = new ArrayList<>();
        CountDownLatch done = new CountDownLatch(1);
        stream.subscribe(event -> {
            eventTypes.add(event.getClass().getSimpleName());
            if (event instanceof AssistantMessageEvent.Done || event instanceof AssistantMessageEvent.Error) done.countDown();
        });
        Message.AssistantMessage message = stream.awaitResult();
        assertTrue(done.await(2, TimeUnit.SECONDS));
        assertEquals(StopReason.STOP, message.stopReason);
        assertEquals("hello world", ((Content.TextContent) message.content.get(1)).text);
        assertEquals("thinking", ((Content.ThinkingContent) message.content.get(0)).thinking);
        Content.ToolCall call = (Content.ToolCall) message.content.get(2);
        assertEquals("tool_a", call.name);
        assertEquals(1, call.arguments.get("x").asInt());
        assertTrue(eventTypes.contains("Start"));
        assertTrue(eventTypes.contains("ThinkingStart"));
        assertTrue(eventTypes.contains("TextStart"));
        assertTrue(eventTypes.contains("ToolcallStart"));
        assertTrue(eventTypes.contains("Done"));
        assertEquals(1, core.state.callCount);
        assertTrue(message.usage.output > 0);
    }

    @Test
    void usageCacheAndErrors() throws Exception {
        Faux.Core core = Faux.createFauxCore(new Faux.Options().api("faux-cache-test"));
        core.setMessages(List.of(Faux.fauxAssistantMessage("answer"), Faux.fauxAssistantMessage("second")));
        StreamOptions opts = StreamOptions.builder().sessionId("s1").build();
        Message.AssistantMessage first = core.stream(core.getModel(), context("a long prompt"), opts).awaitResult();
        assertTrue(first.usage.cacheWrite > 0);
        assertEquals(0, first.usage.input);
        Message.AssistantMessage second = core.stream(core.getModel(), context("a long prompt more"), opts).awaitResult();
        assertTrue(second.usage.cacheRead > 0);
        assertTrue(second.usage.cacheWrite > 0);
        // Same content read only
        Message.AssistantMessage third = core.stream(core.getModel(), context("a long prompt more"), opts).awaitResult();
        assertTrue(third.usage.cacheRead > 0);
        assertEquals(0, third.usage.cacheWrite);
        Message.AssistantMessage exhausted = core.stream(core.getModel(), context("x"), opts).awaitResult();
        assertEquals(StopReason.ERROR, exhausted.stopReason);
        assertTrue(exhausted.errorMessage.contains("No more faux responses queued"));
        assertEquals(4, core.state.callCount);
    }

    @Test
    void deferredResponsesFetchPendingCancelAndRuntime() throws Exception {
        Faux.Options options = new Faux.Options().api("faux-deferred-test").provider("faux-deferred-provider");
        Faux.DeferredOptions deferred = new Faux.DeferredOptions();
        deferred.pendingFetches = 1;
        deferred.pollAfterMs = 25L;
        options.deferred(deferred);
        Faux.Core core = Faux.fauxProvider(options);
        core.setMessages(List.of(Faux.fauxAssistantMessage("later")));
        StreamOptions submission = StreamOptions.builder().deferred(true).build();
        Message.AssistantMessage first = core.stream(core.getModel(), context("go"), submission).awaitResult();
        assertEquals(StopReason.DEFERRED, first.stopReason);
        assertNotNull(first.deferred);
        assertEquals(25L, first.deferred.pollAfterMs);
        DeferredHandle handle = first.deferred;
        Message.AssistantMessage pending = core.fetchDeferred(core.getModel(), handle, StreamOptions.defaults()).awaitResult();
        assertEquals(StopReason.DEFERRED, pending.stopReason);
        Message.AssistantMessage finalMessage = core.fetchDeferred(core.getModel(), handle, StreamOptions.defaults()).awaitResult();
        assertEquals(StopReason.STOP, finalMessage.stopReason);
        assertEquals("later", ((Content.TextContent) finalMessage.content.get(0)).text);
        assertEquals(1, core.state.callCount);
        assertEquals(2, core.state.deferredFetchCount);

        // Cancellation
        core.setMessages(List.of(Faux.fauxAssistantMessage("never")));
        Message.AssistantMessage cancelledSubmission = core.stream(core.getModel(), context("go2"), submission).awaitResult();
        DeferredHandle cancelledHandle = cancelledSubmission.deferred;
        core.cancelDeferred(core.getModel(), cancelledHandle, null);
        assertEquals(1, core.state.cancelledDeferred.size());
        assertEquals(cancelledHandle.id, core.state.cancelledDeferred.get(0).id);
        Message.AssistantMessage afterCancel = core.fetchDeferred(core.getModel(), cancelledHandle, null).awaitResult();
        assertEquals(StopReason.ERROR, afterCancel.stopReason);
        assertTrue(afterCancel.errorMessage.contains("cancelled"));

        // Unknown handle
        DeferredHandle unknown = new DeferredHandle();
        unknown.id = "missing";
        unknown.provider = "faux-deferred-provider";
        unknown.modelId = core.getModel().id;
        unknown.api = core.api;
        Message.AssistantMessage unknownResult = core.fetchDeferred(core.getModel(), unknown, null).awaitResult();
        assertEquals(StopReason.ERROR, unknownResult.stopReason);
        assertTrue(unknownResult.errorMessage.contains("Unknown faux deferred response"));

        // Runtime integration
        core.register();
        try {
            Model model = core.getModel();
            ModelRuntime runtime = ModelRuntime.forModelWithApiKey(model, "faux");
            runtime.unregisterProvider("unused");
            core.setMessages(List.of(Faux.fauxAssistantMessage("via runtime")));
            Message.AssistantMessage submitted = runtime.stream(model, context("hi"), submission).awaitResult();
            assertEquals(StopReason.DEFERRED, submitted.stopReason);
            runtime.cancelDeferred(model, submitted.deferred, null);
            Message.AssistantMessage runtimeResult = runtime.fetchDeferred(model, submitted.deferred, null);
            assertEquals(StopReason.ERROR, runtimeResult.stopReason);
        } finally {
            core.unregister();
        }
    }
}
