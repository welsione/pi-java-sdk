package welsione.pi.sdk.core;

import welsione.pi.sdk.ai.Content;
import welsione.pi.sdk.ai.Faux;
import welsione.pi.sdk.ai.Message;
import welsione.pi.sdk.ai.Model;
import welsione.pi.sdk.ai.Models;
import welsione.pi.sdk.ai.StopReason;
import welsione.pi.sdk.ai.StreamOptions;
import welsione.pi.sdk.ai.ThinkingLevel;
import welsione.pi.sdk.ai.VirtualModels;
import welsione.pi.sdk.session.SessionEntry;
import welsione.pi.sdk.util.Json;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class VirtualModelsTest {
    private Faux.Core faux;
    private Faux.ModelDefinition fauxDef;

    @AfterEach
    void cleanup() {
        if (faux != null) faux.unregister();
        Models.unregisterProvider("virt-test");
        Models.unregisterProvider("virt-conflict");
        Models.unregisterProvider("virt-bad-target");
        Models.unregisterProvider("virt-noauth-target");
        Models.unregisterProvider("physical-target-provider");
    }

    private Model createFaux(String provider, String id, boolean reasoning) {
        fauxDef = new Faux.ModelDefinition().id(id).name("Faux " + id).reasoning(reasoning);
        Faux.Options options = new Faux.Options().api("faux-virt-api").provider(provider)
                .models(List.of(fauxDef));
        faux = Faux.fauxProvider(options).register();
        return faux.getModel();
    }

    @Test
    void registrationCatalogAndBranchHelpers() throws Exception {
        Model physical = createFaux("physical-target-provider", "faux-1", true);
        ModelRuntime runtime = ModelRuntime.forModel(physical);
        AtomicInteger routeCalls = new AtomicInteger();
        VirtualModels.VirtualModelDefinition def = new VirtualModels.VirtualModelDefinition()
                .provider("virt-test").id("auto").name("Auto")
                .thinkingLevels(List.of("off", "high")).contextWindow(100000).maxTokens(4096)
                .input(List.of("text"));
        def.route = req -> {
            routeCalls.incrementAndGet();
            if ("fail".equals(req.state)) throw new IllegalStateException("router boom");
            if ("bad".equals(req.state)) {
                Model bad = new Model("ghost", "Ghost", "openai-completions", "virt-bad-target", "http://x");
                return VirtualModels.RouteResult.of(bad, "high");
            }
            if ("noauth".equals(req.state)) {
                Model noauth = new Model("nope", "Noauth", "openai-completions",
                        "virt-noauth-target", "http://x");
                Models.registerProvider("virt-noauth-target", new Models.ProviderConfig(), List.of(noauth));
                return VirtualModels.RouteResult.of(noauth, "high");
            }
            VirtualModels.RouteResult result = VirtualModels.RouteResult.of(physical, "high");
            result.state = Map.of("lastReason", req.reason);
            return result;
        };
        runtime.registerVirtualModel(def);
        Model virtual = Models.getModel("virt-test", "auto");
        assertNotNull(virtual);
        assertTrue(VirtualModels.isVirtualModel(virtual));
        assertNull(Models.getPhysicalModel("virt-test", "auto"));
        assertTrue(Models.getVirtualModels("virt-test").contains(virtual));
        assertTrue(Models.getProviders().contains("virt-test"));
        assertNull(Models.getPhysicalModels("virt-test").stream().findFirst().orElse(null));
        assertTrue(runtime.hasConfiguredAuth("virt-test"));

        List<Message> messages = List.of(
                new Message.AssistantMessage("faux-virt-api", physical.provider, physical.id, 1L),
                new Message.UserMessage(List.of(new Content.TextContent("go")), 2L));
        VirtualModels.RouteRequest request = new VirtualModels.RouteRequest();
        request.reason = "user";
        request.thinkingLevel = "off";
        request.state = "state1";
        VirtualModels.RouteResult resolved = runtime.resolveModel(virtual, messages, request);
        assertEquals(physical.id, resolved.model.id);
        assertEquals(physical.provider, resolved.model.provider);
        assertEquals("high", resolved.thinkingLevel);
        assertEquals("user", ((Map<?, ?>) resolved.state).get("lastReason"));
        assertNotNull(request.previous);
        assertEquals(physical.id, request.previous.model().id);
        assertEquals(1, routeCalls.get());
        // map overload
        Map<String, Object> mapRoute = runtime.resolveModel(virtual, messages, Map.of("reason", "continuation"));
        assertEquals(physical, mapRoute.get("model"));
        assertEquals("high", mapRoute.get("thinkingLevel"));

        // errors and validation
        request.state = "fail";
        IllegalStateException routerFail = assertThrows(IllegalStateException.class,
                () -> runtime.resolveModel(virtual, messages, request));
        assertTrue(routerFail.getMessage().contains("router boom"));
        request.state = "bad";
        IllegalStateException badRoute = assertThrows(IllegalStateException.class,
                () -> runtime.resolveModel(virtual, messages, request));
        assertTrue(badRoute.getMessage().contains("not a physical model"));
        request.state = "noauth";
        IllegalStateException noAuth = assertThrows(IllegalStateException.class,
                () -> runtime.resolveModel(virtual, messages, request));
        assertTrue(noAuth.getMessage().contains("no credentials"));
        Models.registerProvider("virt-conflict", new Models.ProviderConfig(), List.of(
                new Model("faux-1", "Faux", "openai-completions", "virt-conflict", "http://x")));
        assertThrows(IllegalArgumentException.class, () -> runtime.registerVirtualModel(
                new VirtualModels.VirtualModelDefinition().provider("virt-conflict").id("faux-1")));
        assertThrows(IllegalArgumentException.class, () -> runtime.registerVirtualModel(
                new VirtualModels.VirtualModelDefinition().provider("").id("auto")));

        // branch selection and state
        SessionEntry.ModelChangeEntry change = new SessionEntry.ModelChangeEntry();
        change.provider = "virt-test";
        change.modelId = "auto";
        SessionEntry.MessageEntry response = new SessionEntry.MessageEntry();
        response.message = new Message.AssistantMessage("faux-virt-api", physical.provider, physical.id, 3L);
        SessionEntry.CustomEntry stateEntry = new SessionEntry.CustomEntry();
        stateEntry.customType = VirtualModels.VIRTUAL_MODEL_STATE_ENTRY;
        stateEntry.data = Json.parse("{\"provider\":\"virt-test\",\"modelId\":\"auto\",\"state\":{\"k\":1}}");
        List<SessionEntry> branch = List.of(change, stateEntry, response);
        VirtualModels.Selection selection = VirtualModels.getBranchSelection(branch, Models::getModel);
        assertEquals("virt-test", selection.provider());
        assertEquals("auto", selection.modelId());
        @SuppressWarnings("unchecked")
        Map<String, Object> state = (Map<String, Object>) VirtualModels.getVirtualModelState(branch, "virt-test", "auto");
        assertEquals(1, ((Number) state.get("k")).intValue());
        runtime.unregisterVirtualModel("virt-test", "auto");
        assertNull(Models.getModel("virt-test", "auto"));
        assertTrue(Models.getVirtualModels("virt-test").isEmpty());
        VirtualModels.Selection fallback = VirtualModels.getBranchSelection(branch, Models::getModel);
        assertEquals(physical.provider, fallback.provider());
        assertEquals(physical.id, fallback.modelId());

        // findLatestResponse skips error/aborted
        Message.AssistantMessage ok = new Message.AssistantMessage("a", "p", "m", 1L);
        ok.stopReason = StopReason.STOP;
        Message.AssistantMessage error = new Message.AssistantMessage("a", "p", "m", 2L);
        error.stopReason = StopReason.ERROR;
        assertEquals(ok, VirtualModels.findLatestResponse(List.of(ok, error)));
    }

    @Test
    void agentSessionRoutesAndPersistsVirtualState(@TempDir java.nio.file.Path dir) throws Exception {
        Model physical = createFaux("physical-target-provider", "faux-1", true);
        faux.setMessages(List.of(Faux.fauxAssistantMessage("first reply"), Faux.fauxAssistantMessage("second reply")));
        ModelRuntime runtime = ModelRuntime.forModel(physical);
        runtime.setRuntimeApiKey("physical-target-provider", "faux-key");
        List<String> reasons = new java.util.ArrayList<>();
        runtime.registerVirtualModel(new VirtualModels.VirtualModelDefinition()
                .provider("virt-test").id("session-router").name("Session Router")
                .thinkingLevels(List.of("off", "medium")).maxTokens(100)
                .route(req -> {
                    reasons.add(req.reason);
                    int n = 0;
                    if (req.state instanceof Map<?, ?> map && map.get("n") instanceof Number number) {
                        n = number.intValue();
                    }
                    VirtualModels.RouteResult result = VirtualModels.RouteResult.of(physical, "medium");
                    result.state = Map.of("n", n + 1);
                    return result;
                }));
        Model virtual = Models.getModel("virt-test", "session-router");
        welsione.pi.sdk.session.SessionManager sessions = welsione.pi.sdk.session.SessionManager.inMemory();
        try (AgentSession session = new AgentSession(new AgentSession.Options()
                .cwd(dir).model(virtual).modelRuntime(runtime).sessionManager(sessions)
                .thinkingLevel(ThinkingLevel.MEDIUM))) {
            session.prompt("first");
            assertEquals("first reply", session.getLastAssistantText());
            session.prompt("second");
            assertEquals("second reply", session.getLastAssistantText());
            assertEquals(List.of("user", "user"), reasons);
            List<SessionEntry.CustomEntry> stateEntries = sessions.getEntries().stream()
                    .filter(e -> e instanceof SessionEntry.CustomEntry c
                            && VirtualModels.VIRTUAL_MODEL_STATE_ENTRY.equals(c.customType))
                    .map(e -> (SessionEntry.CustomEntry) e).toList();
            assertEquals(2, stateEntries.size());
            assertEquals(2, stateEntries.get(1).data.path("state").path("n").asInt());
            assertEquals("virt-test", stateEntries.get(0).data.path("provider").asText());
            List<Message.AssistantMessage> assistantMessages = sessions.getEntries().stream()
                    .filter(e -> e instanceof SessionEntry.MessageEntry m
                            && m.message instanceof Message.AssistantMessage)
                    .map(e -> (Message.AssistantMessage) ((SessionEntry.MessageEntry) e).message).toList();
            assertEquals(2, assistantMessages.size());
            for (Message.AssistantMessage message : assistantMessages) {
                assertEquals(physical.provider, message.provider);
                assertEquals(physical.id, message.model);
                assertEquals("medium", message.thinkingLevel);
            }
            AgentSession.RoutedModel routed = session.getRoutedModel();
            assertNotNull(routed);
            assertEquals(physical.id, routed.model().id);
            assertEquals(ThinkingLevel.MEDIUM, routed.thinkingLevel());
        }
    }

    @Test
    void streamingRoutesVirtualModelToPhysicalProvider() throws Exception {
        Model physical = createFaux("physical-target-provider", "faux-1", true);
        faux.setMessages(List.of(Faux.fauxAssistantMessage("routed reply")));
        ModelRuntime runtime = ModelRuntime.forModel(physical);
        runtime.setRuntimeApiKey("physical-target-provider", "faux-key");
        AtomicReference<String> seenReason = new AtomicReference<>();
        runtime.registerVirtualModel(new VirtualModels.VirtualModelDefinition()
                .provider("virt-test").id("router-model").name("Router")
                .thinkingLevels(List.of("off", "high")).maxTokens(100)
                .route(req -> {
                    seenReason.set(req.reason);
                    VirtualModels.RouteResult result = VirtualModels.RouteResult.of(physical, "high");
                    result.state = Map.of("r", req.reason);
                    return result;
                }));
        Model virtual = Models.getModel("virt-test", "router-model");
        assertNotNull(virtual);
        List<Message> context = List.of(new Message.UserMessage(List.of(new Content.TextContent("hello")), 1L));
        StreamOptions opts = StreamOptions.builder().reasoning(ThinkingLevel.HIGH).maxTokens(500).build();
        Message.AssistantMessage response = runtime.streamSimple(virtual, context, opts).awaitResult();
        assertEquals(StopReason.STOP, response.stopReason, response.errorMessage);
        assertEquals("routed reply", ((Content.TextContent) response.content.get(0)).text);
        // Message records the physical model, never the virtual model.
        assertEquals(physical.provider, response.provider);
        assertEquals(physical.id, response.model);
        assertEquals("user", seenReason.get());
        assertTrue(faux.state.callCount >= 1);
        // Persisted virtual selection holds via getBranchSelection.
        SessionEntry.ModelChangeEntry change = new SessionEntry.ModelChangeEntry();
        change.provider = "virt-test";
        change.modelId = "router-model";
        assertEquals("virt-test", VirtualModels.getBranchSelection(List.of(change), Models::getModel).provider());
    }
}
