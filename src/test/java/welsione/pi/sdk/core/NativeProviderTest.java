package welsione.pi.sdk.core;

import welsione.pi.sdk.ai.*;
import welsione.pi.sdk.agent.AgentEvent;
import welsione.pi.sdk.ai.api.ApiRouter;
import welsione.pi.sdk.session.SessionManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

class NativeProviderTest {
    private AssistantMessageEventStream doneStream(Model model, String text) {
        AssistantMessageEventStream stream = new AssistantMessageEventStream();
        Message.AssistantMessage partial = new Message.AssistantMessage(model.api, model.provider, model.id, System.currentTimeMillis());
        stream.push(new AssistantMessageEvent.Start(partial));
        Message.AssistantMessage finalMessage = new Message.AssistantMessage(model.api, model.provider, model.id, System.currentTimeMillis());
        finalMessage.content = List.of(new Content.TextContent(text));
        finalMessage.stopReason = StopReason.STOP;
        stream.push(new AssistantMessageEvent.Done(StopReason.STOP, finalMessage));
        stream.end(finalMessage);
        return stream;
    }

    private Model baseModel(String provider, String id, String api) {
        Model m = new Model();
        m.id = id;
        m.name = id;
        m.provider = provider;
        m.api = api;
        m.baseUrl = "http://127.0.0.1:1/v1";
        m.input = List.of("text");
        return m;
    }

    @Test
    void extensionProviderConfigSupportsCustomStreamImagesAndClassifiers(@TempDir Path dir) throws Exception {
        Path cwd = dir.resolve("work");
        Path agentDir = dir.resolve("agent");
        java.nio.file.Files.createDirectories(cwd);
        java.nio.file.Files.createDirectories(agentDir);
        Model customModel = baseModel("ext-custom-provider", "m1", "ext-custom-api");
        ExtensionFactory factory = api -> {
            ProviderConfig config = new ProviderConfig()
                    .name("Custom Provider")
                    .api("ext-custom-api")
                    .baseUrl("http://127.0.0.1:1/v1")
                    .apiKey("custom-key")
                    .models(List.of(customModel))
                    .streamSimple((model, context, options) -> doneStream(model, "custom stream"))
                    .images(Map.of("ext-img-api", (model, context, options) -> {
                        AssistantImages images = new AssistantImages();
                        images.api = model.api;
                        images.provider = model.provider;
                        images.model = model.id;
                        images.output = List.of(new Content.TextContent("custom image"));
                        return images;
                    }))
                    .classifiers(Map.of("ext-cls-api", (model, context, options) -> {
                        ClassifierResult result = new ClassifierResult();
                        result.api = model.api;
                        result.provider = model.provider;
                        result.model = model.id;
                        result.answers = new java.util.LinkedHashMap<>(Map.of("q", Map.of("type", "bool", "probability", 0.5)));
                        return result;
                    }));
            api.registerProvider("ext-custom-provider", config);
        };
        DefaultResourceLoader loader = new DefaultResourceLoader(new DefaultResourceLoader.Options()
                .cwd(cwd).agentDir(agentDir).extensionFactory(factory));
        Model dummy = baseModel("dummy", "d", "dummy");
        ApiRouter.register("dummy", (model, context, options) -> doneStream(model, "dummy reply"));
        try (AgentSession session = new AgentSession(new AgentSession.Options()
                .cwd(cwd).agentDir(agentDir).model(dummy)
                .modelRuntime(ModelRuntime.forModelWithApiKey(dummy, "k"))
                .sessionManager(SessionManager.inMemory()).resourceLoader(loader)
                .thinkingLevel(ThinkingLevel.OFF))) {
            session.bindExtensions();
            Model registered = Models.getModel("ext-custom-provider", "m1");
            assertNotNull(registered);
            assertSame(customModel, registered);
            session.setModel(registered);
            session.prompt("hello");
            assertEquals("custom stream", session.getLastAssistantText());
            ModelRuntime runtime = session.getModelRuntime();
            Model imageModel = baseModel("ext-custom-provider", "img", "ext-img-api");
            AssistantImages images = runtime.generateImages(imageModel,
                    new ImagesContext(List.of(new Content.TextContent("draw"))), null);
            assertEquals("stop", images.stopReason);
            assertEquals("custom image", ((Content.TextContent) images.output.get(0)).text);
            Model classifierModel = baseModel("ext-custom-provider", "cls", "ext-cls-api");
            ClassifierContext ctx = new ClassifierContext();
            ctx.state = "s";
            ClassifierResult classified = runtime.classify(classifierModel, ctx, null);
            assertEquals("stop", classified.stopReason);
            assertTrue(classified.answers.containsKey("q"));
        } finally {
            Models.unregisterProvider("ext-custom-provider");
            Models.unregisterProvider("dummy");
        }
    }

    @Test
    void customProviderOAuthLoginRefreshAndKeyMapping(@TempDir Path dir) throws Exception {
        Path agentDir = dir.resolve("agent");
        java.nio.file.Files.createDirectories(agentDir);
        java.nio.file.Path authFile = agentDir.resolve("auth.json");
        java.util.concurrent.atomic.AtomicReference<String> loginUrl = new java.util.concurrent.atomic.AtomicReference<>();
        java.util.concurrent.atomic.AtomicInteger refreshes = new java.util.concurrent.atomic.AtomicInteger();
        ProviderOAuth oauth = new ProviderOAuth()
                .name("Custom OAuth").isSubscription(true)
                .login(callbacks -> {
                    callbacks.onAuthUrl.accept("https://example.test/authorize");
                    return new Credentials.StoredCredential("oauth", null, "refresh1", "access1",
                            System.currentTimeMillis() + 3_600_000L);
                })
                .refreshToken((credential, signal) -> {
                    refreshes.incrementAndGet();
                    assertEquals("refresh1", credential.refresh());
                    return new Credentials.StoredCredential("oauth", null, "refresh2", "access2",
                            System.currentTimeMillis() + 3_600_000L);
                })
                .getApiKey(credential -> "key:" + credential.access());
        Model model = baseModel("ext-oauth-provider", "om", "openai-completions");
        Models.ProviderConfig config = new Models.ProviderConfig();
        config.api = "openai-completions";
        config.baseUrl = model.baseUrl;
        config.oauth = oauth;
        Models.registerProvider("ext-oauth-provider", config, List.of(model));
        ModelRuntime runtime = ModelRuntime.forModel(model).withAgentDir(agentDir);
        try {
            assertFalse(runtime.isUsingOAuth("ext-oauth-provider"));
            Credentials.StoredCredential credential = runtime.login("ext-oauth-provider", "oauth", authFile, loginUrl::set);
            assertEquals("access1", credential.access());
            assertEquals("https://example.test/authorize", loginUrl.get());
            Credentials.StoredCredential stored = Credentials.readStoredCredentialFull(authFile, "ext-oauth-provider");
            assertNotNull(stored);
            assertTrue(stored.isOAuth());
            assertEquals("access1", stored.access());
            assertEquals("key:access1", runtime.resolveApiKey(model));
            assertEquals(0, refreshes.get());

            // Expired credential triggers provider refreshToken and getApiKey mapping.
            Credentials.writeOAuthCredential(authFile, "ext-oauth-provider", "access1", "refresh1",
                    System.currentTimeMillis() - 1000, null);
            assertEquals("key:access2", runtime.resolveApiKey(model));
            assertEquals(1, refreshes.get());
            Credentials.StoredCredential refreshed = Credentials.readStoredCredentialFull(authFile, "ext-oauth-provider");
            assertEquals("access2", refreshed.access());
            assertEquals("refresh2", refreshed.refresh());
            assertEquals("key:access2", runtime.resolveApiKey(model));
            assertEquals(1, refreshes.get());
            assertTrue(runtime.isUsingOAuth("ext-oauth-provider"));
        } finally {
            Models.unregisterProvider("ext-oauth-provider");
        }
    }

    @Test
    void mapFormOAuthExecutesGetApiKey(@TempDir Path dir) throws Exception {
        Path agentDir = dir.resolve("agent");
        java.nio.file.Files.createDirectories(agentDir);
        java.nio.file.Path authFile = agentDir.resolve("auth.json");
        Credentials.writeOAuthCredential(authFile, "map-oauth-provider", "access-map", "refresh-map",
                System.currentTimeMillis() + 3_600_000L, null);
        Model model = baseModel("map-oauth-provider", "om", "openai-completions");
        java.util.Map<String, Object> oauth = new java.util.HashMap<>();
        oauth.put("name", "Map OAuth");
        oauth.put("getApiKey", (java.util.function.Function<Credentials.StoredCredential, String>)
                credential -> "mapped:" + credential.access());
        Models.ProviderConfig config = new Models.ProviderConfig();
        config.api = "openai-completions";
        config.baseUrl = model.baseUrl;
        config.oauth = oauth;
        Models.registerProvider("map-oauth-provider", config, List.of(model));
        try {
            ModelRuntime runtime = ModelRuntime.forModel(model).withAgentDir(agentDir);
            assertEquals("mapped:access-map", runtime.resolveApiKey(model));
            assertTrue(runtime.isUsingOAuth("map-oauth-provider"));
        } finally {
            Models.unregisterProvider("map-oauth-provider");
        }
    }

    @Test
    void nativeProviderHandlesStreamDeferredImagesAndClassifiers() throws Exception {
        Model model = baseModel("native-provider-test", "nm", "native-api");
        AtomicBoolean cancelled = new AtomicBoolean();
        Provider provider = new Provider() {
            @Override public String id() { return "native-provider-test"; }
            @Override public String name() { return "Native Test"; }
            @Override public List<Model> getAllModels() { return List.of(model); }
            @Override public AssistantMessageEventStream streamSimple(Model m, List<Message> context, StreamOptions options) {
                return doneStream(m, "native reply");
            }
            @Override public AssistantMessageEventStream fetchDeferred(Model m, DeferredHandle handle, StreamOptions options) {
                return doneStream(m, "native deferred");
            }
            @Override public void cancelDeferred(Model m, DeferredHandle handle, StreamOptions options) {
                cancelled.set(true);
            }
            @Override public AssistantImages generateImages(Model m, ImagesContext context, ImagesOptions options) {
                AssistantImages images = new AssistantImages();
                images.api = m.api; images.provider = m.provider; images.model = m.id;
                images.output = List.of(new Content.TextContent("native image"));
                return images;
            }
            @Override public ClassifierResult classify(Model m, ClassifierContext context, ClassifierOptions options) {
                ClassifierResult result = new ClassifierResult();
                result.api = m.api; result.provider = m.provider; result.model = m.id;
                result.answers = new java.util.LinkedHashMap<>(Map.of("q", Map.of("type", "bool", "probability", 0.4)));
                return result;
            }
        };
        ModelRuntime runtime = ModelRuntime.forModel(model);
        try {
            runtime.registerNativeProvider(provider);
            assertSame(provider, runtime.getRegisteredNativeProvider("native-provider-test"));
            assertNotNull(Models.getModel("native-provider-test", "nm"));
            assertTrue(runtime.hasConfiguredAuth("native-provider-test"));
            List<Message> context = List.of(new Message.UserMessage(List.of(new Content.TextContent("hi")), 1L));
            Message.AssistantMessage reply = runtime.streamSimple(model, context, StreamOptions.defaults()).awaitResult();
            assertEquals(StopReason.STOP, reply.stopReason);
            assertEquals("native reply", ((Content.TextContent) reply.content.get(0)).text);
            DeferredHandle handle = new DeferredHandle();
            handle.id = "h1"; handle.provider = "native-provider-test"; handle.modelId = "nm"; handle.api = "native-api";
            Message.AssistantMessage deferred = runtime.fetchDeferred(model, handle, null);
            assertEquals("native deferred", ((Content.TextContent) deferred.content.get(0)).text);
            runtime.cancelDeferred(model, handle, null);
            assertTrue(cancelled.get());
            Model imageModel = baseModel("native-provider-test", "img", "native-api");
            assertEquals("native image", ((Content.TextContent) runtime.generateImages(imageModel,
                    new ImagesContext(List.of(new Content.TextContent("draw"))), null).output.get(0)).text);
            ClassifierResult cls = runtime.classify(model, new ClassifierContext(), null);
            assertEquals("stop", cls.stopReason);
            assertTrue(cls.answers.containsKey("q"));
        } finally {
            runtime.unregisterNativeProvider("native-provider-test");
        }
    }
}
