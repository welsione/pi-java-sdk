package welsione.pi.sdk.core;

import welsione.pi.sdk.ai.Model;
import welsione.pi.sdk.ai.Models;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ModelResolverTest {
    private Model model(String provider, String id) {
        Model m = new Model();
        m.provider = provider;
        m.id = id;
        m.name = id;
        m.api = "openai-completions";
        m.baseUrl = "http://127.0.0.1:1/v1";
        return m;
    }

    @Test
    void referenceResolutionProviderThinkingAmbiguityAndFuzzy() {
        List<Model> models = List.of(
                model("anthropic", "claude-opus-5-5"),
                model("openai", "gpt-6.2-sol"),
                model("openrouter", "moonshotai/kimi-k2.7-code"),
                model("openrouter", "zai/glm-5.3"),
                model("vercel-ai-gateway", "zai/glm-5.3"),
                model("opencode", "gpt-6.2-sol"),
                model("anthropic", "claude-sonnet-4-5"),
                model("anthropic", "claude-sonnet-4-5-20250929"));
        var exact = ModelResolver.resolveModelReference(
                new ModelResolver.Request("anthropic/claude-opus-5-5:high").thinkingSuffix("lenient").fuzzy(true),
                models, p -> true);
        assertEquals("resolved", exact.status);
        assertEquals("claude-opus-5-5", exact.model.id);
        assertEquals("high", exact.thinkingLevel);
        assertEquals("anthropic", exact.model.provider);

        // provider ids containing slash: openrouter id zai/glm-5.3
        var slash = ModelResolver.resolveModelReference(
                new ModelResolver.Request("openrouter/zai/glm-5.3"), models, p -> true);
        assertEquals("resolved", slash.status);
        assertEquals("openrouter", slash.model.provider);
        assertEquals("zai/glm-5.3", slash.model.id);

        // ambiguous bare id across providers
        var ambiguous = ModelResolver.resolveModelReference(
                new ModelResolver.Request("gpt-6.2-sol"), models, p -> false);
        assertEquals("ambiguous", ambiguous.status);
        assertEquals(2, ambiguous.candidates.size());
        assertEquals(0, ambiguous.usableCount);
        // usable tie-break picks single authenticated provider
        var usable = ModelResolver.resolveModelReference(
                new ModelResolver.Request("gpt-6.2-sol"), models, p -> p.equals("opencode"));
        assertEquals("resolved", usable.status);
        assertEquals("opencode", usable.model.provider);
        var usableAmbiguous = ModelResolver.resolveModelReference(
                new ModelResolver.Request("gpt-6.2-sol"), models, p -> true);
        assertEquals("ambiguous", usableAmbiguous.status);
        assertEquals(2, usableAmbiguous.usableCount);

        // alias preference over dated id
        var fuzzy = ModelResolver.resolveModelReference(
                new ModelResolver.Request("claude-sonnet-4-5"), models, p -> true);
        assertEquals("resolved", fuzzy.status);
        assertEquals("claude-sonnet-4-5", fuzzy.model.id);
        assertNull(ModelResolver.findExactModelReferenceMatch("sonnet", models));
        assertNotNull(ModelResolver.findExactModelReferenceMatch("openrouter/zai/glm-5.3", models));

        // invalid thinking suffix warning; strict suffix not found leaves target fallback
        var invalid = ModelResolver.resolveModelReference(
                new ModelResolver.Request("claude-opus-5-5:ultra"), models, p -> true);
        assertEquals("resolved", invalid.status);
        assertTrue(invalid.warning.contains("Invalid thinking level \"ultra\""));
        var fallback = ModelResolver.resolveModelReference(
                new ModelResolver.Request("anthropic/custom-model:high").thinkingSuffix("strict"), models, p -> true);
        assertEquals("not-found", fallback.status);
        assertNotNull(fallback.target);
        assertEquals("custom-model", fallback.target.modelId);
        assertEquals("high", fallback.target.thinkingLevel);
    }

    @Test
    void modelScopeGlobsAndDiagnostics() {
        List<Model> models = List.of(
                model("anthropic", "claude-sonnet-4-5"),
                model("anthropic", "claude-opus-5-5"),
                model("openai", "gpt-6.2-sol"),
                model("openrouter", "moonshotai/kimi-k2.7-code"),
                model("radius", "deepseek-v4.1-flash"));
        var result = ModelResolver.resolveModelScopeFromModels(
                List.of("anthropic/*:high", "*sonnet*", "openrouter/*", "no-such-model",
                        "gpt-6.2-sol", "claude-opus-5-5:ultra", "zai/*"), models);
        assertTrue(result.scopedModels().size() >= 4);
        assertEquals(2, result.scopedModels().stream().filter(s -> s.model().provider.equals("anthropic")).count());
        assertTrue(result.scopedModels().stream().anyMatch(s -> s.model().id.equals("moonshotai/kimi-k2.7-code")));
        assertTrue(result.scopedModels().stream().anyMatch(s -> s.model().id.equals("gpt-6.2-sol")));
        assertEquals(2, result.diagnostics().stream().filter(d -> d.code.equals("no-match")).count());
        assertEquals(1, result.diagnostics().stream().filter(d -> d.code.equals("queue") == false
                && d.code.equals("invalid-thinking-level")).count());
    }

    @Test
    void cliModelResolutionAndFallback() {
        Model promptModel = model("resolver-test", "gpt-6.2-sol");
        Models.ProviderConfig config = new Models.ProviderConfig();
        config.api = "openai-completions";
        config.baseUrl = "http://127.0.0.1:1/v1";
        config.apiKey = "k";
        ModelRuntime runtime = ModelRuntime.forModelWithApiKey(promptModel, "k");
        runtime.registerProvider("resolver-test", config, List.of(promptModel));

        ModelResolver.CliModelOptions options = new ModelResolver.CliModelOptions();
        options.modelRuntime = runtime;
        options.cliModel = "resolver-test/gpt-6.2-sol:high";
        var resolved = ModelResolver.resolveCliModel(options);
        assertNull(resolved.error);
        assertEquals("gpt-6.2-sol", resolved.model.id);
        assertEquals("high", resolved.thinkingLevel);

        options.cliProvider = "unknown";
        var unknown = ModelResolver.resolveCliModel(options);
        assertTrue(unknown.error.contains("Unknown provider \"unknown\""));
        options.cliProvider = "resolver-test";
        options.cliModel = "resolver-test/not-there:high";
        var custom = ModelResolver.resolveCliModel(options);
        assertNull(custom.error);
        assertEquals("not-there", custom.model.id);
        assertEquals("high", custom.thinkingLevel);
        assertTrue(custom.warning.contains("Using custom model id"));
        options.cliModel = null;
        var empty = ModelResolver.resolveCliModel(options);
        assertNull(empty.model);
        assertNull(empty.error);

        ModelResolver.InitialModelOptions initial = new ModelResolver.InitialModelOptions();
        initial.modelRuntime = runtime;
        ScopedModel scoped = new ScopedModel(promptModel, welsione.pi.sdk.ai.ThinkingLevel.HIGH);
        initial.scopedModels = List.of(scoped);
        var initialResult = ModelResolver.findInitialModel(initial);
        assertEquals(promptModel, initialResult.model);
        assertEquals(welsione.pi.sdk.ai.ThinkingLevel.HIGH, initialResult.thinkingLevel);
        initial.isContinuing = true;
        initial.defaultProvider = "resolver-test";
        initial.defaultModelId = "gpt-6.2-sol";
        initial.defaultThinkingLevel = "low";
        var continued = ModelResolver.findInitialModel(initial);
        assertEquals(promptModel, continued.model);
        assertEquals(welsione.pi.sdk.ai.ThinkingLevel.LOW, continued.thinkingLevel);

        ModelRegistry registry = new ModelRegistry(runtime);
        assertEquals(promptModel, registry.findOfType("chat", "resolver-test", "gpt-6.2-sol"));
        assertTrue(registry.getAll().stream().anyMatch(m -> m.id.equals("gpt-6.2-sol")));
        assertEquals("resolver-test", registry.getProviderDisplayName("resolver-test"));
        assertEquals(promptModel, registry.getAvailable().stream()
                .filter(m -> m.provider.equals("resolver-test")).findFirst().orElse(null));
        assertTrue(registry.getModelsOfType("image", "openrouter").size() > 0);
    }
}
