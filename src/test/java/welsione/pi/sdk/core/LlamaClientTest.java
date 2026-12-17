package welsione.pi.sdk.core;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpServer;
import welsione.pi.sdk.ai.Model;
import welsione.pi.sdk.ai.Models;
import welsione.pi.sdk.ai.ThinkingLevel;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import welsione.pi.sdk.session.SessionManager;

import static org.junit.jupiter.api.Assertions.*;

class LlamaClientTest {
    private HttpServer server;
    private String baseUrl;
    private final AtomicReference<String> lastPath = new AtomicReference<>();
    private final AtomicReference<String> lastBody = new AtomicReference<>();

    @BeforeEach
    void setUp() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            lastPath.set(path + (exchange.getRequestURI().getQuery() != null ? "?" + exchange.getRequestURI().getQuery() : ""));
            lastBody.set(body);
            String response;
            if (path.equals("/models/load") || path.equals("/models/unload")
                    || (path.equals("/models") && !"GET".equals(exchange.getRequestMethod()))) {
                response = "{\"success\":true}";
            } else if (path.equals("/props")) {
                response = "{\"models_autoload\":true,\"chat_template\":\"{{ enable_thinking }}\","
                        + "\"chat_template_caps\":{\"reasoning_effort_levels\":[\"low\",\"medium\",\"high\"]}}";
            } else {
                response = "{\"data\":[{"
                        + "\"id\":\"qwen-local\",\"status\":{\"value\":\"loaded\"},"
                        + "\"architecture\":{\"output_modalities\":[\"text\"],\"input_modalities\":[\"text\",\"image\"]},"
                        + "\"meta\":{\"n_ctx\":8192}},"
                        + "{\"id\":\"other-local\",\"status\":{\"value\":\"unloaded\"},"
                        + "\"architecture\":{\"output_modalities\":[\"text\"],\"input_modalities\":[\"text\"]},"
                        + "\"context_length\":32768}]}";
            }
            byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
        Models.unregisterProvider("llama.cpp");
    }

    @Test
    void extensionCommandHandlesSubcommands(@TempDir Path dir) throws Exception {
        Model model = new Model("x", "X", "openai-completions", "x", "http://127.0.0.1:1/v1");
        List<String> notifications = new ArrayList<>();
        try (AgentSession session = new AgentSession(new AgentSession.Options()
                .cwd(dir).agentDir(dir).model(model)
                .modelRuntime(ModelRuntime.forModelWithApiKey(model, "k"))
                .sessionManager(SessionManager.inMemory()).thinkingLevel(ThinkingLevel.OFF))) {
            session.subscribe(event -> {
                if (event.type == AgentSessionEvent.Type.NOTIFICATION) notifications.add(event.message);
            });
            LlamaExtension.handleCommand(new ExtensionCommandContext(session, "list", List.of("list")), baseUrl, "secret");
            assertTrue(notifications.get(notifications.size() - 1).contains("qwen-local"));
            assertTrue(notifications.get(notifications.size() - 1).contains("loaded"));
            LlamaExtension.handleCommand(new ExtensionCommandContext(session, "props qwen-local", List.of()), baseUrl, "secret");
            assertTrue(notifications.get(notifications.size() - 1).contains("models_autoload"));
            LlamaExtension.handleCommand(new ExtensionCommandContext(session, "load qwen-local", List.of()), baseUrl, "secret");
            assertTrue(notifications.get(notifications.size() - 1).contains("Load requested for qwen-local"));
            LlamaExtension.handleCommand(new ExtensionCommandContext(session, "unload other-local", List.of()), baseUrl, "secret");
            assertTrue(notifications.get(notifications.size() - 1).contains("Unloaded other-local"));
            LlamaExtension.handleCommand(new ExtensionCommandContext(session, "download qwen-local", List.of()), baseUrl, "secret");
            assertTrue(notifications.get(notifications.size() - 1).contains("Download requested"));
            LlamaExtension.handleCommand(new ExtensionCommandContext(session, "refresh", List.of()), baseUrl, "secret");
            assertTrue(notifications.get(notifications.size() - 1).contains("Loaded 2 llama.cpp model(s)"));
            LlamaExtension.handleCommand(new ExtensionCommandContext(session, "load", List.of()), baseUrl, "secret");
            assertTrue(notifications.get(notifications.size() - 1).contains("Usage: /llama load"));
            LlamaExtension.handleCommand(new ExtensionCommandContext(session, "bogus", List.of()), baseUrl, "secret");
            assertTrue(notifications.get(notifications.size() - 1).contains("Usage: /llama"));
            LlamaExtension.handleCommand(new ExtensionCommandContext(session, "list", List.of()), "http://127.0.0.1:1", "secret");
            assertTrue(notifications.get(notifications.size() - 1).startsWith("llama.cpp:"));
        }
    }

    @Test
    void normalizeUrlsAndFormatBytes() {
        assertEquals("http://127.0.0.1:9931", LlamaClient.normalizeLlamaServerUrl("http://127.0.0.1:9931/v1/"));
        assertEquals("http://127.0.0.1:9931", LlamaClient.normalizeLlamaServerUrl("http://127.0.0.1:9931/"));
        assertEquals("http://127.0.0.1:9931/v1", LlamaClient.llamaInferenceUrl("http://127.0.0.1:9931/v1"));
        assertThrows(IllegalArgumentException.class, () -> LlamaClient.normalizeLlamaServerUrl("ftp://x"));
        assertEquals("512 B", LlamaClient.formatBytes(512));
        assertEquals("1.00 KiB", LlamaClient.formatBytes(1024));
        assertEquals("1.50 MiB", LlamaClient.formatBytes(1024 * 1024 + 512 * 1024));
    }

    @Test
    void clientCatalogPropsLoadUnloadDownload() throws Exception {
        LlamaClient client = new LlamaClient(baseUrl + "/v1/", "secret");
        List<JsonNode> models = client.list(null);
        assertEquals(2, models.size());
        assertEquals("qwen-local", models.get(0).path("id").asText());
        assertEquals("/models", lastPath.get());

        Map<String, Object> props = client.props("qwen-local", null);
        assertEquals(true, props.get("models_autoload"));
        assertTrue(lastPath.get().contains("/props?model=qwen-local"));
        assertTrue(String.valueOf(props.get("chat_template")).contains("enable_thinking"));
        assertNotNull(props.get("chat_template_caps"));

        client.load("qwen-local", null);
        assertTrue(lastPath.get().endsWith("/models/load"));
        assertTrue(lastBody.get().contains("\"model\":\"qwen-local\""));
        client.unload("qwen-local", null);
        assertTrue(lastPath.get().endsWith("/models/unload"));
        client.download("qwen-local", null);
        assertTrue(lastPath.get().endsWith("/models"));

        List<Model> chatModels = LlamaExtension.toChatModels(models, baseUrl);
        assertEquals(2, chatModels.size());
        Model qwen = chatModels.get(0);
        assertEquals("qwen-local", qwen.id);
        assertEquals("llama.cpp", qwen.provider);
        assertEquals("openai-completions", qwen.api);
        assertEquals(baseUrl + "/v1", qwen.baseUrl);
        assertEquals(List.of("text", "image"), qwen.input);
        assertEquals(8192, qwen.contextWindow);
        assertEquals(8192, qwen.maxTokens);
        assertEquals(false, qwen.compat.get("supportsStore"));
        Model other = chatModels.get(1);
        assertEquals(List.of("text"), other.input);
        assertEquals(32768, other.contextWindow);

        ModelRuntime runtime = ModelRuntime.forModelWithApiKey(new Model("x", "X", "openai-completions", "x", baseUrl), "k");
        List<Model> registered = LlamaExtension.registerProvider(runtime, baseUrl, null);
        assertEquals(2, registered.size());
        assertNotNull(Models.getModel("llama.cpp", "qwen-local"));
        assertEquals("openai-completions", Models.providerConfig("llama.cpp").api);
    }
}
