package welsione.pi.sdk.core;

import welsione.pi.sdk.agent.AgentTool;
import welsione.pi.sdk.agent.AgentTools;
import welsione.pi.sdk.ai.Credentials;
import welsione.pi.sdk.ai.Model;
import welsione.pi.sdk.ai.Models;
import welsione.pi.sdk.ai.OAuthLogin;
import welsione.pi.sdk.util.CancellationToken;
import welsione.pi.sdk.util.Json;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** SDK helpers: OAuth credential reads, EventBus, ProjectTrustStore, defineTool. */
class SdkHelpersTest {

    @Test
    void readsOAuthCredentialsAndReportsOAuthUsage(@TempDir Path tempDir) throws Exception {
        Path authFile = tempDir.resolve("auth.json");
        Files.writeString(authFile, """
                {"myprov":{"type":"oauth","access":"access-token-1","refresh":"refresh-1","expires":9999999999999}}
                """);
        Path modelsFile = tempDir.resolve("models.json");
        Files.writeString(modelsFile, """
                {"providers":{"myprov":{"api":"openai-completions","baseUrl":"http://127.0.0.1:1/v1",
                  "models":[{"id":"m"}]}}}
                """);
        Credentials.StoredCredential stored = Credentials.readStoredCredentialFull(authFile, "myprov");
        assertEquals("oauth", stored.type());
        assertEquals("access-token-1", stored.access());
        assertEquals("refresh-1", stored.refresh());
        assertEquals("access-token-1", Credentials.resolve("myprov", tempDir));

        ModelRuntime runtime = ModelRuntime.create(new ModelRuntime.CreateOptions()
                .authPath(authFile).modelsPath(modelsFile));
        assertTrue(runtime.isUsingOAuth("myprov"));
        Model model = runtime.getModel("myprov", "m");
        assertEquals("access-token-1", runtime.resolveApiKey(model));
        ModelRuntime.AuthCheck check = runtime.checkAuth("myprov");
        assertTrue(check.authenticated());
    }

    @Test
    void refreshesOAuthCredentialAgainstMockServer(@TempDir Path tempDir) throws Exception {
        com.sun.net.httpserver.HttpServer server = com.sun.net.httpserver.HttpServer.create(
                new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        java.util.concurrent.atomic.AtomicReference<String> lastBody = new java.util.concurrent.atomic.AtomicReference<>();
        server.createContext("/token", exchange -> {
            lastBody.set(new String(exchange.getRequestBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
            byte[] response = ("{\"access_token\":\"new-access\",\"refresh_token\":\"new-refresh\","
                    + "\"expires_in\":3600}").getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, response.length);
            try (var out = exchange.getResponseBody()) {
                out.write(response);
            }
        });
        server.start();
        try {
            Path authFile = tempDir.resolve("auth.json");
            Files.writeString(authFile, """
                    {"anthropic":{"type":"oauth","access":"old-access","refresh":"old-refresh","expires":1,"accountId":"acct-keep"}}
                    """);
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/token";
            Credentials.StoredCredential refreshed = Credentials.refreshOAuth(
                    authFile, "anthropic", url, "client-1", true, true);
            assertEquals("new-access", refreshed.access());
            assertEquals("new-refresh", refreshed.refresh());
            assertTrue(refreshed.expires() > System.currentTimeMillis());
            assertTrue(lastBody.get().contains("\"grant_type\":\"refresh_token\""));
            assertTrue(lastBody.get().contains("\"refresh_token\":\"old-refresh\""));
            String raw = Files.readString(authFile);
            assertTrue(raw.contains("acct-keep"));
            assertEquals("new-access", Credentials.resolve("anthropic", tempDir).equals("new-access") ? "new-access" : Credentials.resolve("anthropic", tempDir));
            // Form-encoded style (Codex) also works.
            Path codexFile = tempDir.resolve("codex-auth.json");
            Files.writeString(codexFile, """
                    {"openai-codex":{"type":"oauth","access":"old","refresh":"old-r","expires":1}}
                    """);
            Credentials.StoredCredential codex = Credentials.refreshOAuth(
                    codexFile, "openai-codex", url, "client-x", false, false);
            assertEquals("new-access", codex.access());
            assertTrue(lastBody.get().contains("grant_type=refresh_token"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void interactiveOAuthCopyCodeAndDeviceCodeFlows(@TempDir Path tempDir) throws Exception {
        com.sun.net.httpserver.HttpServer server = com.sun.net.httpserver.HttpServer.create(
                new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        java.util.concurrent.atomic.AtomicReference<String> lastTokenBody = new java.util.concurrent.atomic.AtomicReference<>();
        java.util.concurrent.atomic.AtomicInteger devicePolls = new java.util.concurrent.atomic.AtomicInteger();
        server.createContext("/token", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            lastTokenBody.set(body);
            byte[] response = ("{\"access_token\":\"tok-access\",\"refresh_token\":\"tok-refresh\","
                    + "\"expires_in\":3600}").getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, response.length);
            try (var out = exchange.getResponseBody()) { out.write(response); }
        });
        server.createContext("/usercode", exchange -> {
            exchange.getRequestBody().readAllBytes();
            byte[] response = ("{\"device_auth_id\":\"dev1\",\"user_code\":\"ABCD\",\"interval\":0}")
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, response.length);
            try (var out = exchange.getResponseBody()) { out.write(response); }
        });
        server.createContext("/devicetoken", exchange -> {
            exchange.getRequestBody().readAllBytes();
            int poll = devicePolls.incrementAndGet();
            if (poll == 1) {
                byte[] response = "{\"error\":\"deviceauth_authorization_pending\"}"
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(403, response.length);
                try (var out = exchange.getResponseBody()) { out.write(response); }
            } else {
                byte[] response = "{\"authorization_code\":\"authcode\",\"code_verifier\":\"verifier1\"}"
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, response.length);
                try (var out = exchange.getResponseBody()) { out.write(response); }
            }
        });
        server.start();
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            // Anthropic copy-code flow.
            Path anthropicAuth = tempDir.resolve("anthropic-auth.json");
            OAuthLogin.Pkce pkce = OAuthLogin.generatePkce();
            String input = "code-123#" + pkce.verifier();
            OAuthLogin.ParsedAuthorization parsed = OAuthLogin.parseAuthorizationInput(input);
            assertEquals("code-123", parsed.code());
            assertEquals(pkce.verifier(), parsed.state());
            Credentials.StoredCredential anthropic = OAuthLogin.anthropicCopyCodeExchange(
                    input, pkce, anthropicAuth, base + "/token", "client-a");
            assertEquals("tok-access", anthropic.access());
            assertTrue(lastTokenBody.get().contains("\"grant_type\":\"authorization_code\""));
            assertTrue(lastTokenBody.get().contains("\"code_verifier\":\"" + pkce.verifier() + "\""));
            assertTrue(OAuthLogin.anthropicCopyCodeAuthorizeUrl(pkce).contains("code_challenge_method=S256"));
            assertEquals("tok-access", Credentials.readStoredCredential(anthropicAuth, "anthropic"));

            // OpenAI Codex device-code flow.
            Path codexAuth = tempDir.resolve("codex-auth.json");
            java.util.concurrent.atomic.AtomicReference<String> shownCode = new java.util.concurrent.atomic.AtomicReference<>();
            Credentials.StoredCredential codex = OAuthLogin.codexDeviceCodeLogin(codexAuth, shownCode::set,
                    base + "/usercode", base + "/devicetoken", base + "/token", "client-c",
                    "http://localhost/callback", 5);
            assertEquals("ABCD", shownCode.get());
            assertEquals(2, devicePolls.get());
            assertEquals("tok-access", codex.access());
            assertEquals("tok-refresh", codex.refresh());
            assertTrue(lastTokenBody.get().contains("grant_type=authorization_code"));
            assertTrue(lastTokenBody.get().contains("code=authcode"));
            assertEquals("tok-access", Credentials.readStoredCredential(codexAuth, "openai-codex"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void browserOAuthFlowsUseLoopbackCallback(@TempDir Path tempDir) throws Exception {
        com.sun.net.httpserver.HttpServer tokenServer = com.sun.net.httpserver.HttpServer.create(
                new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        java.util.concurrent.atomic.AtomicReference<String> tokenRequestBody = new java.util.concurrent.atomic.AtomicReference<>();
        tokenServer.createContext("/token", exchange -> {
            tokenRequestBody.set(new String(exchange.getRequestBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
            byte[] response = ("{\"access_token\":\"browser-access\",\"refresh_token\":\"browser-refresh\","
                    + "\"expires_in\":3600}").getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, response.length);
            try (var out = exchange.getResponseBody()) { out.write(response); }
        });
        tokenServer.start();
        try {
            String tokenUrl = "http://127.0.0.1:" + tokenServer.getAddress().getPort() + "/token";
            java.net.http.HttpClient client = java.net.http.HttpClient.newHttpClient();

            // Anthropic browser flow: callback thread hits the loopback redirect URI.
            Path anthropicAuth = tempDir.resolve("anthropic-browser-auth.json");
            Credentials.StoredCredential anthropic = OAuthLogin.anthropicBrowserLogin(
                    anthropicAuth, tokenUrl, "client-a", "http://127.0.0.1:1/authorize",
                    0, 5000, url -> {
                        try {
                            java.net.URI uri = java.net.URI.create(url);
                            java.util.Map<String, String> params = new java.util.HashMap<>();
                            for (String pair : uri.getQuery().split("&")) {
                                String[] kv = pair.split("=", 2);
                                params.put(kv[0], java.net.URLDecoder.decode(kv[1], java.nio.charset.StandardCharsets.UTF_8));
                            }
                            String redirect = params.get("redirect_uri");
                            String callback = redirect.replace("http://localhost", "http://127.0.0.1")
                                    + "?code=browser-code&state=" + params.get("state");
                            new Thread(() -> {
                                try {
                                    client.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create(callback)).GET().build(),
                                            java.net.http.HttpResponse.BodyHandlers.ofString());
                                } catch (Exception ignored) {
                                }
                            }).start();
                        } catch (Exception e) {
                            throw new RuntimeException(e);
                        }
                    }, null);
            assertEquals("browser-access", anthropic.access());
            assertTrue(tokenRequestBody.get().contains("\"code\":\"browser-code\""));
            assertEquals("browser-access", Credentials.readStoredCredential(anthropicAuth, "anthropic"));

            // Codex browser flow.
            Path codexAuth = tempDir.resolve("codex-browser-auth.json");
            Credentials.StoredCredential codex = OAuthLogin.codexBrowserLogin(
                    codexAuth, "http://127.0.0.1:1/authorize", tokenUrl, "client-c",
                    0, 5000, url -> {
                        try {
                            java.net.URI uri = java.net.URI.create(url);
                            java.util.Map<String, String> params = new java.util.HashMap<>();
                            for (String pair : uri.getQuery().split("&")) {
                                String[] kv = pair.split("=", 2);
                                params.put(kv[0], java.net.URLDecoder.decode(kv[1], java.nio.charset.StandardCharsets.UTF_8));
                            }
                            String redirect = params.get("redirect_uri");
                            String callback = redirect.replace("http://localhost", "http://127.0.0.1")
                                    + "?code=codex-code&state=" + params.get("state");
                            new Thread(() -> {
                                try {
                                    client.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create(callback)).GET().build(),
                                            java.net.http.HttpResponse.BodyHandlers.ofString());
                                } catch (Exception ignored) {
                                }
                            }).start();
                        } catch (Exception e) {
                            throw new RuntimeException(e);
                        }
                    }, null);
            assertEquals("browser-access", codex.access());
            assertTrue(tokenRequestBody.get().contains("code=codex-code"));
            assertEquals("browser-access", Credentials.readStoredCredential(codexAuth, "openai-codex"));
        } finally {
            tokenServer.stop(0);
        }
    }

    @Test
    void refreshesRemoteModelCatalog(@TempDir Path tempDir) throws Exception {
        com.sun.net.httpserver.HttpServer server = com.sun.net.httpserver.HttpServer.create(
                new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/models/providers/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            String provider = path.substring(path.lastIndexOf('/') + 1);
            if ("openai".equals(provider)) {
                byte[] response = ("[{\"id\":\"remote-test-model\",\"name\":\"Remote Test Model\","
                        + "\"api\":\"openai-completions\",\"baseUrl\":\"http://127.0.0.1:1/v1\","
                        + "\"reasoning\":false,\"input\":[\"text\"],"
                        + "\"cost\":{\"input\":0,\"output\":0,\"cacheRead\":0,\"cacheWrite\":0},"
                        + "\"contextWindow\":1000,\"maxTokens\":1000}]")
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, response.length);
                try (var out = exchange.getResponseBody()) { out.write(response); }
            } else {
                exchange.sendResponseHeaders(404, -1);
                exchange.close();
            }
        });
        server.start();
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            ModelRuntime runtime = ModelRuntime.create(new ModelRuntime.CreateOptions()
                    .authPath(tempDir.resolve("auth.json"))
                    .modelsPath(tempDir.resolve("models.json"))
                    .catalogBaseUrl(base)
                    .allowModelNetwork(false)
                    .modelRefreshTimeoutMs(2000));
            assertTrue(runtime.refresh());
            Model remote = runtime.getModel("openai", "remote-test-model");
            assertTrue(remote != null);
            assertEquals("Remote Test Model", remote.name);
            assertTrue(Files.isRegularFile(tempDir.resolve("models-store.json")));
            Models.unregister("openai", "remote-test-model");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void projectSettingsOverrideGlobalSettings(@TempDir Path tempDir) throws Exception {
        Path agentDir = tempDir.resolve("agent");
        Path project = tempDir.resolve("project");
        Files.createDirectories(agentDir);
        Files.createDirectories(project.resolve(".pi"));
        Files.writeString(agentDir.resolve("settings.json"), """
                {"defaultModel":"global-model","steeringMode":"all","packages":["npm:g"],"shellPath":"/bin/zsh"}
                """);
        Files.writeString(project.resolve(".pi/settings.json"), """
                {"defaultModel":"project-model","packages":["npm:p"]}
                """);
        SettingsManager settings = SettingsManager.create(project, agentDir);
        assertEquals("project-model", settings.getDefaultModel());
        assertEquals(List.of("npm:p"), settings.getPackages());
        assertEquals("all", settings.getSteeringMode());
        assertEquals("/bin/zsh", settings.getShellPath());
        settings.setProjectExtensionPaths(List.of("./ext.ts"));
        SettingsManager reloaded = SettingsManager.create(project, agentDir);
        assertEquals(List.of("./ext.ts"), reloaded.getExtensionPaths());
        assertTrue(Files.readString(project.resolve(".pi/settings.json")).contains("./ext.ts"));
    }

    @Test
    void modelTypeAndDeferredApis(@TempDir Path tempDir) {
        ModelRuntime runtime = ModelRuntime.create();
        assertTrue(runtime.getModelsOfType("chat", "openai").size() > 0);
        assertTrue(runtime.getModelsOfType("image", "openai").isEmpty());
        Model model = runtime.getModel("openai", "gpt-4.1");
        welsione.pi.sdk.ai.DeferredHandle handle = new welsione.pi.sdk.ai.DeferredHandle();
        handle.provider = "openai";
        handle.modelId = "gpt-4.1";
        handle.id = "resp_1";
        welsione.pi.sdk.ai.Message.AssistantMessage result = runtime.fetchDeferred(model, handle, null);
        assertEquals(welsione.pi.sdk.ai.StopReason.ERROR, result.stopReason);
        assertTrue(result.errorMessage.contains("does not support deferred responses"));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class, () -> runtime.cancelDeferred(model, handle, null));
    }

    @Test
    void eventBusPubSubAndUnsubscribe() {
        EventBus bus = EventBus.create();
        List<Object> received = new ArrayList<>();
        Runnable off = bus.on("channel", received::add);
        bus.emit("channel", "one");
        bus.emit("other", "ignored");
        assertEquals(List.of("one"), received);
        off.run();
        bus.emit("channel", "two");
        assertEquals(List.of("one"), received);
        bus.clear();
    }

    @Test
    void projectTrustStorePersistsDecisions(@TempDir Path tempDir) throws Exception {
        Path project = tempDir.resolve("project");
        Files.createDirectories(project.resolve(".pi"));
        Files.writeString(project.resolve(".pi").resolve("config"), "x");
        assertTrue(ProjectTrustStore.hasTrustRequiringProjectResources(project));

        ProjectTrustStore store = new ProjectTrustStore(tempDir.resolve("agent"));
        assertNull(store.get(project));
        store.set(project, true);
        assertTrue(store.get(project));
        ProjectTrustStore reloaded = new ProjectTrustStore(tempDir.resolve("agent"));
        assertEquals(true, reloaded.get(project));
        assertEquals(project.toAbsolutePath().normalize().toString(), reloaded.getEntry(project).path());
        reloaded.set(project, null);
        assertNull(new ProjectTrustStore(tempDir.resolve("agent")).get(project));
        assertFalse(ProjectTrustStore.hasTrustRequiringProjectResources(tempDir.resolve("empty")));
    }

    @Test
    void defineToolHelperCreatesExecutableTool() {
        AgentTool tool = AgentTools.defineTool("hello", "Say hello",
                Json.parse("{\"type\":\"object\"}"), args -> {
                    return welsione.pi.sdk.agent.AgentToolResult.text("hello:" + args.path("name").asText(""));
                });
        assertEquals("hello", tool.name());
        assertEquals("Say hello", tool.description());
        var result = tool.execute("c1", Json.parse("{\"name\":\"world\"}"), CancellationToken.never(), null);
        assertEquals("hello:world", welsione.pi.sdk.ai.Content.contentText(result.content));
        AtomicInteger calls = new AtomicInteger();
        AgentTool other = AgentTools.defineTool("count", "Count", Json.parse("{}"),
                (id, args, signal, update) -> {
                    calls.incrementAndGet();
                    return welsione.pi.sdk.agent.AgentToolResult.text("ok");
                });
        other.execute("c2", Json.parse("{}"), CancellationToken.never(), null);
        assertEquals(1, calls.get());
    }
}
