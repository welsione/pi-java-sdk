package welsione.pi.sdk.core;

import welsione.pi.sdk.ai.Model;
import welsione.pi.sdk.ai.Models;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ModelRuntimeExtrasTest {
    @Test
    void extrasAuthAvailabilityNativeAndVirtual() throws Exception {
        Model model = new Model("extra-test-model", "Extra", "openai-completions", "extra-test-provider",
                "http://127.0.0.1:1/v1");
        Models.ProviderConfig config = new Models.ProviderConfig();
        config.api = "openai-completions";
        config.baseUrl = model.baseUrl;
        config.apiKey = "secret";
        config.headers = Map.of("X-Test", "1");
        ModelRuntime runtime = ModelRuntime.forModelWithApiKey(model, "k");
        runtime.registerProvider("extra-test-provider", config, List.of(model));
        try {
            assertNotNull(runtime.getPhysicalModel("extra-test-provider", "extra-test-model"));
            Map<String, Object> compatibility = runtime.getCompatibilityRequestConfig(model);
            assertEquals(Map.of("X-Test", "1"), compatibility.get("headers"));
            assertTrue(runtime.hasConfiguredAuth("extra-test-provider"));
            runtime.setRuntimeApiKey("rt-provider", "abc");
            Map<String, Object> status = runtime.getProviderAuthStatus("rt-provider");
            assertEquals(true, status.get("configured"));
            assertEquals("runtime", status.get("source"));
            assertEquals(false, runtime.getProviderAuthStatus("missing-provider").get("configured"));
            runtime.registerProvider("no-auth-provider", new Models.ProviderConfig(), List.of(
                    new Model("na", "NA", "openai-completions", "no-auth-provider", "http://127.0.0.1:1/v1")));
            assertTrue(runtime.getAvailableOfType("chat", "no-auth-provider").isEmpty());
            assertFalse(runtime.getAllAvailable().isEmpty());
            assertTrue(runtime.getAllAvailable("no-auth-provider").isEmpty());

            Object nativeProvider = new Object() {
                public final String id = "native-test";
            };
            runtime.registerNativeProvider(nativeProvider);
            assertSame(nativeProvider, runtime.getRegisteredNativeProvider("native-test"));
            runtime.registerNativeProvider("native-two", new Object());
            assertNotNull(runtime.getRegisteredNativeProvider("native-two"));

            runtime.registerVirtualModel("virtual", "router", Map.of("k", "v"));
            runtime.registerVirtualModel("virtual", "router2", Map.of());
            Map<String, Object> route = runtime.resolveModel(model, List.of(), Map.of(
                    "reason", "retry", "thinkingLevel", "high"));
            assertNotNull(route.get("model"));
            runtime.unregisterVirtualModel("virtual", "router");
            assertThrows(IllegalArgumentException.class, () -> runtime.login("unknown", "oauth", null, null));
        } finally {
            Models.unregisterProvider("extra-test-provider");
            Models.unregisterProvider("no-auth-provider");
        }
    }
}
