package welsione.pi.sdk.core;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;
import welsione.pi.sdk.ai.Content;
import welsione.pi.sdk.ai.Model;
import welsione.pi.sdk.ai.ThinkingLevel;
import welsione.pi.sdk.session.SessionManager;
import welsione.pi.sdk.util.Json;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class ProviderHooksTest {
    @Test
    void providerRequestResponseStreamHooksAndResourcesDiscover(@TempDir Path dir) throws Exception {
        AtomicReference<String> requestBody = new AtomicReference<>();
        AtomicReference<String> injectedHeader = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            requestBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            injectedHeader.set(exchange.getRequestHeaders().getFirst("X-Inject"));
            String response = "data: {\"choices\":[{\"delta\":{\"content\":\"ok\"},\"finish_reason\":\"stop\"}]}\n\n"
                    + "data: [DONE]\n\n";
            byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/event-stream; charset=utf-8");
            exchange.getResponseHeaders().add("X-Resp", "yes");
            exchange.sendResponseHeaders(200, 0);
            try (OutputStream out = exchange.getResponseBody()) { out.write(bytes); out.flush(); }
        });
        server.start();
        Path cwd = dir.resolve("work");
        Path agentDir = dir.resolve("agent");
        java.nio.file.Files.createDirectories(cwd);
        java.nio.file.Files.createDirectories(agentDir);
        java.nio.file.Files.writeString(agentDir.resolve("models.json"), """
                {"providers":{"hook-http":{"api":"openai-completions","apiKey":"k",
                  "baseUrl":"http://127.0.0.1:%d/v1","models":[{"id":"m1","name":"M1"}]}}}
                """.formatted(server.getAddress().getPort()));
        List<String> seen = new ArrayList<>();
        Map<String, Object> responseEvent = new LinkedHashMap<>();
        List<Integer> streamEventCount = new ArrayList<>();
        ExtensionFactory factory = api -> {
            api.on("resources_discover", e -> {
                seen.add("discover:" + e.get("reason"));
                e.result = Map.of("skillPaths", List.of(), "promptPaths", List.of());
            });
            api.on("before_provider_headers", e -> {
                @SuppressWarnings("unchecked")
                Map<String, String> headers = (Map<String, String>) e.get("headers");
                headers.put("X-Inject", "1");
                headers.put("X-Ghost", null);
            });
            api.on("before_provider_request", e -> {
                Object payload = e.get("payload");
                if (payload instanceof ObjectNode node) node.put("extra_flag", true);
                seen.add("payload:" + (payload instanceof ObjectNode));
            });
            api.on("after_provider_response", e -> {
                responseEvent.put("status", e.get("status"));
                Object headers = e.get("headers");
                responseEvent.put("headers", headers);
                seen.add("response:" + e.get("status"));
            });
            api.on("provider_stream_event", e -> {
                streamEventCount.add(1);
                Object data = e.get("data");
                if (data instanceof JsonNode node && node.path("choices").isArray()) {
                    seen.add("stream:" + node.path("choices").path(0).path("delta").path("content").asText());
                }
            });
            api.on("project_trust", e -> {
                seen.add("trust:" + e.get("trusted"));
                e.result = Map.of("projectTrusted", true);
            });
            api.on("user_bash", e -> {
                seen.add("bash:" + e.get("command"));
                if ("custom command".equals(e.get("command"))) {
                    e.result = Map.of("result", Map.of("output", "fake output", "exitCode", 0,
                            "cancelled", false, "truncated", false));
                }
            });
        };
        DefaultResourceLoader loader = new DefaultResourceLoader(new DefaultResourceLoader.Options()
                .cwd(cwd).agentDir(agentDir).extensionFactory(factory));
        Model model = new Model();
        model.id = "m1";
        model.name = "M1";
        model.provider = "hook-http";
        model.api = "openai-completions";
        model.baseUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
        model.input = List.of("text");
        try (AgentSession session = new AgentSession(new AgentSession.Options()
                .cwd(cwd).agentDir(agentDir).model(model)
                .modelRuntime(ModelRuntime.forModelWithApiKey(model, "k"))
                .sessionManager(SessionManager.inMemory())
                .resourceLoader(loader)
                .thinkingLevel(ThinkingLevel.OFF))) {
            session.bindExtensions();
            session.prompt("hello");
            assertEquals("ok", session.getLastAssistantText());
            assertEquals("1", injectedHeader.get());
            assertTrue(requestBody.get().contains("\"extra_flag\":true"));
            assertFalse(requestBody.get().contains("X-Ghost"));
            assertTrue(seen.contains("discover:startup"));
            assertTrue(seen.contains("payload:true"));
            assertTrue(seen.contains("response:200"));
            assertTrue(seen.stream().anyMatch(s -> s.equals("stream:ok")));
            assertEquals(200, ((Number) responseEvent.get("status")).intValue());
            @SuppressWarnings("unchecked")
            Map<String, String> responseHeaders = (Map<String, String>) responseEvent.get("headers");
            assertTrue(responseHeaders.entrySet().stream().anyMatch(en ->
                    en.getKey().equalsIgnoreCase("x-resp") && "yes".equals(en.getValue())));
            assertFalse(streamEventCount.isEmpty());
            assertTrue(session.isProjectTrusted());
            assertTrue(seen.stream().anyMatch(v -> v.startsWith("trust:")));
            BashExecution.Result bash = session.executeBash("custom command", null, false);
            assertEquals("fake output", bash.output());
            assertEquals(0, bash.exitCode());
            assertTrue(seen.contains("bash:custom command"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void clientIdentityHeadersApplyToRequests(@TempDir Path dir) throws Exception {
        AtomicReference<String> userAgent = new AtomicReference<>();
        AtomicReference<String> referer = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            exchange.getRequestBody().readAllBytes();
            userAgent.set(exchange.getRequestHeaders().getFirst("User-Agent"));
            referer.set(exchange.getRequestHeaders().getFirst("HTTP-Referer"));
            byte[] bytes = ("data: {\"choices\":[{\"delta\":{\"content\":\"ok\"},\"finish_reason\":\"stop\"}]}\n\n"
                    + "data: [DONE]\n\n").getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, 0);
            try (OutputStream out = exchange.getResponseBody()) { out.write(bytes); out.flush(); }
        });
        server.start();
        try {
            Model model = new Model();
            model.id = "id-model";
            model.name = "Id Model";
            model.provider = "openrouter";
            model.api = "openai-completions";
            model.baseUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
            model.input = List.of("text");
            ModelRuntime runtime = ModelRuntime.forModelWithApiKey(model, "k")
                    .withClientIdentity(new welsione.pi.sdk.ai.ClientIdentity.Identity("2.0.0", "detailed",
                            welsione.pi.sdk.ai.ClientIdentity.PI_ATTRIBUTION));
            try (AgentSession session = new AgentSession(new AgentSession.Options()
                    .cwd(dir).agentDir(dir).model(model).modelRuntime(runtime)
                    .sessionManager(SessionManager.inMemory()).thinkingLevel(ThinkingLevel.OFF))) {
                session.prompt("hi");
                assertEquals("ok", session.getLastAssistantText());
                assertTrue(userAgent.get().startsWith("pi/2.0.0"), userAgent.get());
                assertEquals("https://pi.dev", referer.get());
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    void imageAndClassifierOptionsSupportPayloadAndResponseHooks(@TempDir Path dir) throws Exception {
        AtomicReference<String> bodyRef = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            bodyRef.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            String path = exchange.getRequestURI().getPath();
            String json = path.endsWith("/image")
                    ? "{\"output\":[{\"type\":\"text\",\"text\":\"img\"}]}"
                    : "{\"answers\":{\"q\":{\"type\":\"bool\",\"probability\":0.5}}}";
            byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.getResponseHeaders().add("X-Hook", "yes");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) { out.write(bytes); }
        });
        server.start();
        try {
            // Pi image
            welsione.pi.sdk.ai.Model imageModel = new welsione.pi.sdk.ai.Model();
            imageModel.id = "img";
            imageModel.provider = "p";
            imageModel.api = "pi-image";
            imageModel.baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
            imageModel.input = List.of("text");
            welsione.pi.sdk.ai.ImagesOptions io = new welsione.pi.sdk.ai.ImagesOptions();
            io.apiKey = "k";
            java.util.concurrent.atomic.AtomicReference<Integer> imageStatus = new java.util.concurrent.atomic.AtomicReference<>();
            io.onPayload = (payload, model) -> {
                if (payload instanceof ObjectNode node) node.put("hooked", true);
                return null;
            };
            io.onResponse = (response, model) -> imageStatus.set(response.status);
            welsione.pi.sdk.ai.AssistantImages images = new welsione.pi.sdk.ai.api.PiImageApi().generateImages(
                    imageModel, new welsione.pi.sdk.ai.ImagesContext(List.of(new Content.TextContent("draw"))), io);
            assertEquals("stop", images.stopReason, images.errorMessage);
            assertTrue(bodyRef.get().contains("\"hooked\":true"));
            assertEquals(200, imageStatus.get());

            // Pi decision classifier
            welsione.pi.sdk.ai.Model classifierModel = new welsione.pi.sdk.ai.Model();
            classifierModel.id = "cls";
            classifierModel.provider = "p";
            classifierModel.api = "pi-decision";
            classifierModel.baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
            classifierModel.input = List.of("text");
            welsione.pi.sdk.ai.ClassifierContext ctx = new welsione.pi.sdk.ai.ClassifierContext();
            ctx.state = "state";
            Map<String, Object> question = new LinkedHashMap<>();
            question.put("type", "bool");
            question.put("instructions", "yes?");
            question.put("criteria", Map.of("true", "yes", "false", "no"));
            ctx.questions.put("q", question);
            welsione.pi.sdk.ai.ClassifierOptions co = new welsione.pi.sdk.ai.ClassifierOptions();
            co.apiKey = "k";
            java.util.concurrent.atomic.AtomicReference<Integer> classifierStatus = new java.util.concurrent.atomic.AtomicReference<>();
            co.onPayload = (payload, model) -> {
                if (payload instanceof ObjectNode node) node.put("classifierHooked", true);
                return null;
            };
            co.onResponse = (response, model) -> classifierStatus.set(response.status);
            bodyRef.set(null);
            welsione.pi.sdk.ai.ClassifierResult classified = new welsione.pi.sdk.ai.api.PiDecisionApi()
                    .classify(classifierModel, ctx, co);
            assertEquals("stop", classified.stopReason, classified.errorMessage);
            assertTrue(bodyRef.get().contains("\"classifierHooked\":true"));
            assertEquals(200, classifierStatus.get());
        } finally {
            server.stop(0);
        }
    }
}
