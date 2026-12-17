package welsione.pi.sdk.ai;

import welsione.pi.sdk.core.SettingsManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * models.json custom provider loading and settings default-model resolution.
 */
class ModelsJsonTest {

    @Test
    void loadsCustomProviderWithSlashIdsAndApiKey(@TempDir Path tempDir) throws Exception {
        Path modelsJson = tempDir.resolve("models.json");
        Files.writeString(modelsJson, """
                {
                  "providers": {
                    "testprov": {
                      "api": "openai-completions",
                      "apiKey": "secret-literal",
                      "baseUrl": "http://127.0.0.1:9999/v1",
                      "models": [
                        {
                          "id": "team/sub/model-x",
                          "name": "Model X",
                          "reasoning": true,
                          "contextWindow": 200000,
                          "maxTokens": 32000,
                          "input": ["text", "image"],
                          "cost": {"input": 1.0, "output": 2.0, "cacheRead": 0.1, "cacheWrite": 0.2},
                          "thinkingLevelMap": {"high": "high", "medium": null}
                        }
                      ]
                    }
                  }
                }
                """);
        Models.loadCustomModels(modelsJson);

        Model model = Models.getModel("testprov", "team/sub/model-x");
        assertEquals("openai-completions", model.api);
        assertEquals("http://127.0.0.1:9999/v1", model.baseUrl);
        assertEquals(200000, model.contextWindow);
        assertEquals(32000, model.maxTokens);
        assertTrue(model.reasoning);
        assertTrue(model.supportsImages());
        assertEquals(1.0, model.cost.input);
        assertEquals("high", model.providerThinkingValue(ThinkingLevel.HIGH));
        assertNull(model.providerThinkingValue(ThinkingLevel.MEDIUM));

        // Slash inside the model id: provider/id parsing must find the longest provider prefix.
        Model found = Models.find("testprov/team/sub/model-x").orElseThrow();
        assertEquals("team/sub/model-x", found.id);
        assertEquals("secret-literal", Models.providerApiKey("testprov"));
        assertEquals("secret-literal", Credentials.resolve("testprov", tempDir));
    }

    @Test
    void resolvesDefaultProviderAndModelFromSettings(@TempDir Path tempDir) throws Exception {
        Path modelsJson = tempDir.resolve("models.json");
        Files.writeString(modelsJson, """
                {
                  "providers": {
                    "testprov2": {
                      "api": "openai-completions",
                      "apiKey": "k",
                      "baseUrl": "http://127.0.0.1:9998/v1",
                      "models": [{"id": "org/model-y"}]
                    }
                  }
                }
                """);
        Path settingsFile = tempDir.resolve("settings.json");
        Files.writeString(settingsFile, """
                {"defaultProvider": "testprov2", "defaultModel": "org/model-y", "defaultThinkingLevel": "high"}
                """);
        Models.loadCustomModels(modelsJson);
        SettingsManager settings = new SettingsManager(settingsFile);

        Model resolved = settings.resolveDefaultModel();
        assertEquals("testprov2", resolved.provider);
        assertEquals("org/model-y", resolved.id);
        assertEquals("high", settings.defaultThinkingLevel());
    }

    @Test
    void builtinCatalogHasFullPiModels() {
        assertTrue(Models.getAllModels().size() > 1000, "expected full pi catalog, got " + Models.getAllModels().size());
        assertNotNull(Models.getModel("anthropic", "claude-fable-5"));
        assertNotNull(Models.getModel("openai", "gpt-4.1"));
        Model responsesModel = Models.getModel("openai", "gpt-5");
        assertNotNull(responsesModel);
        assertEquals("openai-responses", responsesModel.api);
        // Curated fallback model continues to resolve as the default.
        assertEquals("claude-sonnet-4-5", Models.getDefaultModel().id);
    }

    @Test
    void envTemplateApiKeyResolves(@TempDir Path tempDir) throws Exception {
        Path modelsJson = tempDir.resolve("models.json");
        Files.writeString(modelsJson, """
                {
                  "providers": {
                    "testprov3": {
                      "api": "openai-completions",
                      "apiKey": "literal-$HOME",
                      "baseUrl": "http://127.0.0.1:9997/v1",
                      "models": [{"id": "m"}]
                    }
                  }
                }
                """);
        Models.loadCustomModels(modelsJson);
        String home = System.getenv("HOME");
        String expected = home == null ? null : "literal-" + home;
        assertEquals(expected, Models.providerApiKey("testprov3"));
    }
}
