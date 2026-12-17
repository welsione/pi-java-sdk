package welsione.pi.sdk.ai;

import welsione.pi.sdk.core.ProviderOAuth;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class ModelCollectionsTest {
    private Model model(String provider, String id, String api) {
        Model model = new Model();
        model.id = id;
        model.name = id;
        model.provider = provider;
        model.api = api;
        model.baseUrl = "http://127.0.0.1:1/v1";
        model.input = List.of("text");
        return model;
    }

    private AssistantMessageEventStream reply(Model model, String text) {
        AssistantMessageEventStream stream = new AssistantMessageEventStream();
        Message.AssistantMessage msg = new Message.AssistantMessage(model.api, model.provider, model.id, 1L);
        msg.content = List.of(new Content.TextContent(text));
        msg.stopReason = StopReason.STOP;
        stream.push(new AssistantMessageEvent.Done(StopReason.STOP, msg));
        stream.end(msg);
        return stream;
    }

    @Test
    void mutableModelsAndProviderDispatch() throws Exception {
        Model chat = model("test-provider", "chat-1", "test-api");
        Model classifier = model("test-provider", "cls-1", "cls-api");
        classifier.type = "classifier";
        AtomicReference<List<Message>> seenContext = new AtomicReference<>();
        AtomicReference<StreamOptions> seenOptions = new AtomicReference<>();
        AtomicInteger imageCalls = new AtomicInteger();
        Provider provider = ModelCollections.createProvider(new ProviderOptions()
                .id("test-provider").name("Test Provider").baseUrl("http://127.0.0.1:1/v1")
                .auth(new ApiKeyAuth("Test", List.of("PATH")))
                .models(List.of(chat, classifier))
                .api("test-api", new ProviderStreams((m, ctx, opts) -> {
                    seenContext.set(new ArrayList<>(ctx));
                    seenOptions.set(opts);
                    return reply(m, "collection reply");
                }))
                .images(Map.of("img-api", (m, ctx, opts) -> {
                    imageCalls.incrementAndGet();
                    AssistantImages images = new AssistantImages();
                    images.api = m.api; images.provider = m.provider; images.model = m.id;
                    images.output = List.of(new Content.TextContent("img"));
                    return images;
                }))
                .classifiers(Map.of("cls-api", (m, ctx, opts) -> {
                    ClassifierResult result = new ClassifierResult();
                    result.api = m.api; result.provider = m.provider; result.model = m.id;
                    result.answers = new java.util.LinkedHashMap<>(Map.of("q", Map.of("type", "bool", "probability", 0.5)));
                    return result;
                })));
        var models = ModelCollections.createModels(new CreateModelsOptions());
        models.setProvider(provider);
        assertEquals(1, models.getProviders().size());
        assertSame(provider, models.getProvider("test-provider"));
        assertEquals(1, models.getModels().size());
        assertEquals(chat, models.getModel("test-provider", "chat-1"));
        assertEquals(1, models.getModelsOfType("chat", "test-provider").size());
        assertEquals(classifier, models.getModelOfType("classifier", "test-provider", "cls-1"));
        assertEquals(2, models.getAllModels("test-provider").size());
        assertTrue(models.checkAuth("test-provider"));
        assertEquals(1, models.getAvailable().size());
        assertEquals(0, models.getAvailable("unknown").size());
        assertFalse(models.refresh().get().aborted);

        models.login("test-provider", Map.of("type", "api_key", "key", "stored-key"));
        assertEquals("stored-key", ((Map<?, ?>) models.getAuth("test-provider").get("auth")).get("apiKey"));
        Context context = new Context("system prompt", List.of(), List.of(
                new Message.UserMessage(List.of(new Content.TextContent("hi")), 1L)));
        Message.AssistantMessage result = models.completeSimple(chat, context, null);
        assertEquals("collection reply", ((Content.TextContent) result.content.get(0)).text);
        assertEquals("stored-key", seenOptions.get().apiKey);
        assertTrue(seenContext.get().get(0) instanceof Message.SystemMessage);
        assertEquals(2, seenContext.get().size());

        Model imageModel = model("test-provider", "img", "img-api");
        AssistantImages images = models.generateImages(imageModel, new ImagesContext(), null);
        assertEquals("img", ((Content.TextContent) images.output.get(0)).text);
        assertEquals(1, imageCalls.get());
        ClassifierResult classified = models.classify(classifier, new ClassifierContext(), null);
        assertEquals("stop", classified.stopReason);
        assertTrue(classified.answers.containsKey("q"));

        Model unknown = model("unknown-provider", "x", "x");
        Message.AssistantMessage unknownResult = models.completeSimple(unknown, context, null);
        assertEquals(StopReason.ERROR, unknownResult.stopReason);
        assertTrue(unknownResult.errorMessage.contains("Unknown provider"));
        models.logout("test-provider");
        assertNotEquals("stored-key", ((Map<?, ?>) models.getAuth("test-provider").get("auth")).get("apiKey"));
        models.deleteProvider("test-provider");
        assertTrue(models.getProviders().isEmpty());
        assertThrows(IllegalArgumentException.class, () -> ModelCollections.createProvider(new ProviderOptions().id("empty")));
    }

    @Test
    void refreshDynamicModelsFilteringAndAuthResolution() throws Exception {
        Model m1 = model("dyn-provider", "m1", "test-api");
        Model m2 = model("dyn-provider", "m2", "test-api");
        Provider provider = ModelCollections.createProvider(new ProviderOptions()
                .id("dyn-provider").models(List.of(m1, m2))
                .auth(new ApiKeyAuth("Test", List.of("PATH")))
                .api(new ProviderStreams((m, ctx, opts) -> reply(m, "ok")))
                .filterModels((models, credential) -> models.stream().filter(m -> !"m2".equals(m.id)).toList())
                .fetchModels(ctx -> {
                    Model updated = model("dyn-provider", "m1", "test-api");
                    updated.name = "Updated M1";
                    Model m3 = model("dyn-provider", "m3", "test-api");
                    return java.util.concurrent.CompletableFuture.completedFuture(List.of(updated, m3));
                }));
        Provider failing = ModelCollections.createProvider(new ProviderOptions()
                .id("fail-provider").models(List.of(model("fail-provider", "x", "test-api")))
                .auth(new ApiKeyAuth("Test", List.of("PATH")))
                .api(new ProviderStreams((m, ctx, opts) -> reply(m, "ok")))
                .fetchModels(ctx -> java.util.concurrent.CompletableFuture.failedFuture(new IllegalStateException("refresh failed"))));
        Provider unauth = ModelCollections.createProvider(new ProviderOptions()
                .id("unauth-provider").models(List.of(model("unauth-provider", "u", "test-api")))
                .auth(new ApiKeyAuth("Missing", List.of("MISSING_ENV_XYZ")))
                .api(new ProviderStreams((m, ctx, opts) -> reply(m, "ok"))));
        var models = ModelCollections.createModels();
        models.setProvider(provider);
        models.setProvider(failing);
        models.setProvider(unauth);
        assertEquals(2, models.getModels("dyn-provider").size());
        assertEquals(1, models.getAvailable("dyn-provider").size());
        assertEquals("m1", models.getAvailable("dyn-provider").get(0).id);
        assertFalse(models.checkAuth("unauth-provider"));
        assertTrue(models.getAvailable("unauth-provider").isEmpty());
        assertNull(models.getAuth("unauth-provider"));
        ModelCollections.RefreshResult result = models.refresh().get();
        assertFalse(result.aborted);
        assertTrue(result.errors.containsKey("fail-provider"));
        assertEquals("refresh failed", result.errors.get("fail-provider").getMessage());
        assertEquals(3, models.getModels("dyn-provider").size());
        assertEquals("Updated M1", models.getModel("dyn-provider", "m1").name);
        assertNotNull(models.getModel("dyn-provider", "m3"));
        assertNotNull(models.getModelsStore().readEntry("dyn-provider"));
        assertEquals(2, models.getModelsStore().readEntry("dyn-provider").models.size());
        // provider filter only applies to available listing, not complete catalog
        assertEquals(3, models.getModels("dyn-provider").size());
        assertEquals(2, models.getAvailable("dyn-provider").size());
        assertTrue(models.getAvailable("dyn-provider").stream().noneMatch(m -> "m2".equals(m.id)));
    }

    @Test
    void lazyOAuthAndEnvApiKeyAuth() throws Exception {
        AtomicInteger loads = new AtomicInteger();
        ProviderOAuth lazy = ProviderOAuth.lazy("Lazy", false, () -> {
            loads.incrementAndGet();
            ProviderOAuth real = new ProviderOAuth();
            real.name = "Lazy";
            real.login = callbacks -> {
                callbacks.onAuthUrl.accept("https://lazy");
                return new Credentials.StoredCredential("oauth", null, "r", "a", 1L);
            };
            real.getApiKey = cred -> "lazy:" + cred.access();
            return real;
        });
        assertEquals(0, loads.get());
        assertEquals("Lazy", lazy.name);
        var callbacks = new ProviderOAuth.LoginCallbacks();
        AtomicReference<String> url = new AtomicReference<>();
        callbacks.onAuthUrl = url::set;
        assertEquals("a", lazy.login.login(callbacks).access());
        assertEquals(1, loads.get());
        assertEquals("https://lazy", url.get());
        assertEquals("lazy:a", lazy.getApiKey.apply(new Credentials.StoredCredential("oauth", null, "r", "a", 1L)));
        assertEquals(1, loads.get());
        assertThrows(UnsupportedOperationException.class,
                () -> lazy.refreshToken.apply(new Credentials.StoredCredential("oauth", null, "r", "a", 1L), null));

        ApiKeyAuth auth = AuthHelpers.envApiKeyAuth("Test", List.of("PATH"));
        Map<String, Object> resolved = auth.resolve(ProviderAuthContext.defaultContext(), null);
        assertNotNull(resolved);
        assertEquals("PATH", resolved.get("source"));
        Map<String, Object> stored = auth.resolve(ProviderAuthContext.defaultContext(), Map.of("key", "stored"));
        assertEquals("stored", stored.get("apiKey"));
        assertEquals("stored credential", stored.get("source"));
        assertNull(new ApiKeyAuth("Missing", List.of("PI_TEST_ENV_MISSING_XYZ")).resolve(null, null));
    }
}
