package welsione.pi.sdk.ai;

import com.fasterxml.jackson.databind.JsonNode;
import welsione.pi.sdk.util.Json;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Interactive OAuth login helpers ported from pi-ai's auth/oauth flows:
 * Anthropic copy-code flow (PKCE) and OpenAI Codex device-code flow.
 */
public final class OAuthLogin {

    private static final String ANTHROPIC_AUTHORIZE_URL = "https://claude.ai/oauth/authorize";
    private static final String ANTHROPIC_TOKEN_URL = "https://platform.claude.com/v1/oauth/token";
    private static final String ANTHROPIC_CLIENT_ID = "9d1c250a-e61b-44d9-88ed-5944d1962f5e";
    private static final String ANTHROPIC_COPY_CODE_REDIRECT_URI = "https://platform.claude.com/oauth/code/callback";
    private static final String ANTHROPIC_SCOPES =
            "org:create_api_key user:profile user:inference user:sessions:claude_code user:mcp_servers user:file_upload";

    private static final String CODEX_AUTH_BASE_URL = "https://auth.openai.com";
    private static final String CODEX_CLIENT_ID = "app_EMoamEEZ73f0CkXaXp7hrann";
    private static final String CODEX_TOKEN_URL = CODEX_AUTH_BASE_URL + "/oauth/token";
    private static final String CODEX_DEVICE_USER_CODE_URL = CODEX_AUTH_BASE_URL + "/api/accounts/deviceauth/usercode";
    private static final String CODEX_DEVICE_TOKEN_URL = CODEX_AUTH_BASE_URL + "/api/accounts/deviceauth/token";
    private static final String CODEX_DEVICE_REDIRECT_URI = CODEX_AUTH_BASE_URL + "/deviceauth/callback";

    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(15))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    private OAuthLogin() {
    }

    public record Pkce(String verifier, String challenge) {
    }

    public record ParsedAuthorization(String code, String state) {
    }

    public record DeviceCode(String deviceAuthId, String userCode, int intervalSeconds) {
    }

    /** Generate PKCE verifier and S256 challenge (pi's generatePKCE). */
    public static Pkce generatePkce() {
        byte[] bytes = new byte[32];
        new java.security.SecureRandom().nextBytes(bytes);
        String verifier = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            String challenge = Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(digest.digest(verifier.getBytes(StandardCharsets.US_ASCII)));
            return new Pkce(verifier, challenge);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Build the Anthropic copy-code authorization URL (state is the PKCE verifier). */
    public static String anthropicCopyCodeAuthorizeUrl(Pkce pkce) {
        return ANTHROPIC_AUTHORIZE_URL + "?code=true"
                + "&client_id=" + encode(ANTHROPIC_CLIENT_ID)
                + "&response_type=code"
                + "&redirect_uri=" + encode(ANTHROPIC_COPY_CODE_REDIRECT_URI)
                + "&scope=" + encode(ANTHROPIC_SCOPES)
                + "&code_challenge=" + encode(pkce.challenge())
                + "&code_challenge_method=S256"
                + "&state=" + encode(pkce.verifier());
    }

    /** Parse pasted authorization code / redirect URL (pi's parseAuthorizationInput). */
    public static ParsedAuthorization parseAuthorizationInput(String input) {
        String value = input == null ? "" : input.trim();
        if (value.isEmpty()) {
            return new ParsedAuthorization(null, null);
        }
        try {
            URI uri = URI.create(value);
            if (uri.getScheme() != null && uri.getQuery() != null) {
                String code = null;
                String state = null;
                for (String pair : uri.getQuery().split("&")) {
                    String[] parts = pair.split("=", 2);
                    if (parts.length == 2) {
                        if ("code".equals(parts[0])) code = java.net.URLDecoder.decode(parts[1], StandardCharsets.UTF_8);
                        if ("state".equals(parts[0])) state = java.net.URLDecoder.decode(parts[1], StandardCharsets.UTF_8);
                    }
                }
                if (code != null || state != null) {
                    return new ParsedAuthorization(code, state);
                }
            }
        } catch (RuntimeException ignored) {
            // Not a URL.
        }
        if (value.contains("#")) {
            String[] parts = value.split("#", 2);
            return new ParsedAuthorization(parts[0], parts.length > 1 ? parts[1] : null);
        }
        if (value.contains("code=")) {
            String code = null;
            String state = null;
            for (String pair : value.split("[&?]")) {
                String[] parts = pair.split("=", 2);
                if (parts.length == 2) {
                    if ("code".equals(parts[0])) code = parts[1];
                    if ("state".equals(parts[0])) state = parts[1];
                }
            }
            return new ParsedAuthorization(code, state);
        }
        return new ParsedAuthorization(value, null);
    }

    /** Exchange an Anthropic copy-code login result for tokens and persist them to auth.json. */
    public static Credentials.StoredCredential completeAnthropicCopyCode(String pastedInput, Pkce pkce,
                                                                          Path authPath) throws IOException {
        return anthropicCopyCodeExchange(pastedInput, pkce, authPath, ANTHROPIC_TOKEN_URL, ANTHROPIC_CLIENT_ID);
    }

    /** Testable variant with explicit token endpoint and client id. */
    public static Credentials.StoredCredential anthropicCopyCodeExchange(String pastedInput, Pkce pkce, Path authPath,
                                                                          String tokenUrl, String clientId) throws IOException {
        ParsedAuthorization parsed = parseAuthorizationInput(pastedInput);
        if (parsed.state() != null && !parsed.state().equals(pkce.verifier())) {
            throw new IllegalArgumentException("OAuth state mismatch");
        }
        if (parsed.code() == null || parsed.code().isBlank()) {
            throw new IllegalArgumentException("Missing authorization code");
        }
        return anthropicExchange(parsed.code(), parsed.state() == null ? pkce.verifier() : parsed.state(),
                pkce.verifier(), ANTHROPIC_COPY_CODE_REDIRECT_URI, tokenUrl, clientId, authPath);
    }

    private static Credentials.StoredCredential anthropicExchange(String code, String state, String verifier,
                                                                  String redirectUri, String tokenUrl,
                                                                  String clientId, Path authPath) throws IOException {
        var body = Json.MAPPER.createObjectNode();
        body.put("grant_type", "authorization_code");
        body.put("client_id", clientId);
        body.put("code", code);
        body.put("code_verifier", verifier);
        body.put("state", state == null ? verifier : state);
        body.put("redirect_uri", redirectUri);
        HttpRequest request = HttpRequest.newBuilder(URI.create(tokenUrl))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .timeout(Duration.ofSeconds(30))
                .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8))
                .build();
        JsonNode json = sendJson(request, "Anthropic token exchange");
        String access = json.path("access_token").asText(null);
        String refresh = json.path("refresh_token").asText(null);
        if (access == null || access.isBlank()) {
            throw new IOException("Anthropic token exchange response missing access_token");
        }
        long expiresIn = json.path("expires_in").asLong(3600);
        double expires = System.currentTimeMillis() + expiresIn * 1000.0 - 5 * 60 * 1000.0;
        Credentials.writeOAuthCredential(authPath, "anthropic", access, refresh, expires, null);
        return new Credentials.StoredCredential("oauth", null, refresh, access, expires);
    }

    /** Best-effort browser launch (Desktop.browse or OS opener); returns whether launch was attempted. */
    public static boolean openBrowser(String url) {
        try {
            if (java.awt.Desktop.isDesktopSupported()
                    && java.awt.Desktop.getDesktop().isSupported(java.awt.Desktop.Action.BROWSE)) {
                java.awt.Desktop.getDesktop().browse(URI.create(url));
                return true;
            }
        } catch (Exception ignored) {
            // Fall back to OS commands or let the caller print the URL.
        }
        try {
            String os = System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT);
            if (os.contains("mac")) {
                new ProcessBuilder("open", url).start();
            } else if (os.contains("win")) {
                new ProcessBuilder("rundll32", "url.dll,FileProtocolHandler", url).start();
            } else {
                new ProcessBuilder("xdg-open", url).start();
            }
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    /** Interactive Anthropic browser login that opens the authorization URL automatically. */
    public static Credentials.StoredCredential loginAnthropicBrowser(Path authPath) throws IOException {
        return loginAnthropicBrowser(authPath, OAuthLogin::openBrowser);
    }

    /** Interactive OpenAI Codex browser login that opens the authorization URL automatically. */
    public static Credentials.StoredCredential loginCodexBrowser(Path authPath) throws IOException {
        return loginCodexBrowser(authPath, OAuthLogin::openBrowser);
    }

    /** Interactive Anthropic browser login using a local loopback callback server. */
    public static Credentials.StoredCredential loginAnthropicBrowser(Path authPath, Consumer<String> onAuthUrl)
            throws IOException {
        return anthropicBrowserLogin(authPath, ANTHROPIC_TOKEN_URL, ANTHROPIC_CLIENT_ID,
                ANTHROPIC_AUTHORIZE_URL, 53692, 300_000, onAuthUrl, null);
    }

    /**
     * Testable browser login flow. {@code manualCodeSupplier} may return a pasted code/URL instead of a
     * browser callback (a separate thread or HTTP client can also hit the callback URL).
     */
    public static Credentials.StoredCredential anthropicBrowserLogin(Path authPath, String tokenUrl,
                                                                      String clientId, String authorizeUrl,
                                                                      int preferredPort, long timeoutMs,
                                                                      Consumer<String> onAuthUrl,
                                                                      Supplier<String> manualCodeSupplier)
            throws IOException {
        OAuthCallbackServer server = OAuthCallbackServer.start("127.0.0.1", preferredPort, "/callback");
        try {
            Pkce pkce = generatePkce();
            String redirectUri = server.callbackUrl();
            String url = authorizeUrl + "?code=true"
                    + "&client_id=" + encode(clientId)
                    + "&response_type=code"
                    + "&redirect_uri=" + encode(redirectUri)
                    + "&scope=" + encode(ANTHROPIC_SCOPES)
                    + "&code_challenge=" + encode(pkce.challenge())
                    + "&code_challenge_method=S256"
                    + "&state=" + encode(pkce.verifier());
            if (onAuthUrl != null) {
                onAuthUrl.accept(url);
            }
            String code;
            String state = pkce.verifier();
            if (manualCodeSupplier != null) {
                String input = manualCodeSupplier.get();
                if (input != null) {
                    ParsedAuthorization parsed = parseAuthorizationInput(input);
                    if (parsed.state() != null && !parsed.state().equals(pkce.verifier())) {
                        throw new IllegalArgumentException("OAuth state mismatch");
                    }
                    code = parsed.code();
                    if (parsed.state() != null) {
                        state = parsed.state();
                    }
                } else {
                    var query = server.await(timeoutMs);
                    code = query.get("code");
                    String callbackState = query.get("state");
                    if (callbackState != null && !callbackState.equals(pkce.verifier())) {
                        throw new IllegalArgumentException("OAuth state mismatch");
                    }
                }
            } else {
                var query = server.await(timeoutMs);
                code = query.get("code");
                String callbackState = query.get("state");
                if (callbackState != null && !callbackState.equals(pkce.verifier())) {
                    throw new IllegalArgumentException("OAuth state mismatch");
                }
            }
            if (code == null || code.isBlank()) {
                throw new IOException("Missing authorization code");
            }
            return anthropicExchange(code, state, pkce.verifier(), redirectUri, tokenUrl, clientId, authPath);
        } finally {
            server.close();
        }
    }

    /** Interactive OpenAI Codex browser login using a local loopback callback server. */
    public static Credentials.StoredCredential loginCodexBrowser(Path authPath, Consumer<String> onAuthUrl)
            throws IOException {
        return codexBrowserLogin(authPath, CODEX_AUTH_BASE_URL + "/oauth/authorize", CODEX_TOKEN_URL,
                CODEX_CLIENT_ID, 1455, 300_000, onAuthUrl, null);
    }

    /** Testable Codex browser login flow. */
    public static Credentials.StoredCredential codexBrowserLogin(Path authPath, String authorizeUrl,
                                                                  String tokenUrl, String clientId,
                                                                  int preferredPort, long timeoutMs,
                                                                  Consumer<String> onAuthUrl,
                                                                  Supplier<String> manualCodeSupplier)
            throws IOException {
        OAuthCallbackServer server = OAuthCallbackServer.start("127.0.0.1", preferredPort, "/auth/callback");
        try {
            Pkce pkce = generatePkce();
            String state = Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(java.security.SecureRandom.getInstanceStrong().generateSeed(16));
            String redirectUri = server.callbackUrl();
            String url = authorizeUrl
                    + "?response_type=code"
                    + "&client_id=" + encode(clientId)
                    + "&redirect_uri=" + encode(redirectUri)
                    + "&scope=" + encode("openid profile email offline_access")
                    + "&code_challenge=" + encode(pkce.challenge())
                    + "&code_challenge_method=S256"
                    + "&state=" + encode(state)
                    + "&id_token_add_organizations=true"
                    + "&codex_cli_simplified_flow=true"
                    + "&originator=pi";
            if (onAuthUrl != null) {
                onAuthUrl.accept(url);
            }
            String code;
            if (manualCodeSupplier != null) {
                String input = manualCodeSupplier.get();
                if (input != null) {
                    ParsedAuthorization parsed = parseAuthorizationInput(input);
                    if (parsed.state() != null && !parsed.state().equals(state)) {
                        throw new IllegalArgumentException("State mismatch");
                    }
                    code = parsed.code();
                } else {
                    var query = server.await(timeoutMs);
                    if (query.get("state") != null && !query.get("state").equals(state)) {
                        throw new IllegalArgumentException("State mismatch");
                    }
                    code = query.get("code");
                }
            } else {
                var query = server.await(timeoutMs);
                if (query.get("state") != null && !query.get("state").equals(state)) {
                    throw new IllegalArgumentException("State mismatch");
                }
                code = query.get("code");
            }
            if (code == null || code.isBlank()) {
                throw new IOException("Missing authorization code");
            }
            return exchangeCodexCode(code, pkce.verifier(), redirectUri, authPath, tokenUrl, clientId);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        } finally {
            server.close();
        }
    }

    /** Request an OpenAI Codex device code and poll until authorized, then exchange and persist. */
    public static Credentials.StoredCredential loginCodexDeviceCode(Path authPath, Consumer<String> onUserCode)
            throws IOException {
        return codexDeviceCodeLogin(authPath, onUserCode, CODEX_DEVICE_USER_CODE_URL, CODEX_DEVICE_TOKEN_URL,
                CODEX_TOKEN_URL, CODEX_CLIENT_ID, CODEX_DEVICE_REDIRECT_URI, 15 * 60);
    }

    /** Testable device-code flow with explicit endpoints. */
    public static Credentials.StoredCredential codexDeviceCodeLogin(Path authPath, Consumer<String> onUserCode,
                                                                     String userCodeUrl, String deviceTokenUrl,
                                                                     String tokenUrl, String clientId,
                                                                     String redirectUri, int timeoutSeconds)
            throws IOException {
        State state = requestDeviceCode(userCodeUrl, clientId);
        if (state.deviceCode == null) {
            throw new IOException(state.error == null ? "Device code request failed" : state.error);
        }
        if (onUserCode != null) {
            onUserCode.accept(state.deviceCode.userCode());
        }
        String[] codeAndVerifier = pollDeviceCode(deviceTokenUrl, state.deviceCode,
                state.deviceCode.intervalSeconds() * 1000L, timeoutSeconds * 1000L);
        return exchangeCodexCode(codeAndVerifier[0], codeAndVerifier[1], redirectUri, authPath, tokenUrl, clientId);
    }

    public static String requestCodexUserCode(String userCodeUrl, String clientId) throws IOException {
        State state = requestDeviceCode(userCodeUrl, clientId);
        if (state.deviceCode == null) {
            throw new IOException(state.error == null ? "Device code request failed" : state.error);
        }
        return state.deviceCode.userCode();
    }

    private record State(DeviceCode deviceCode, String error) {
    }

    private static State requestDeviceCode(String url, String clientId) throws IOException {
        var body = Json.MAPPER.createObjectNode();
        body.put("client_id", clientId);
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .timeout(Duration.ofSeconds(30))
                .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8))
                .build();
        HttpResponse<String> response = sendRaw(request);
        if (response.statusCode() == 404) {
            return new State(null, "OpenAI Codex device code login is not enabled for this server.");
        }
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            return new State(null, "OpenAI Codex device code request failed (" + response.statusCode()
                    + "): " + response.body());
        }
        JsonNode json = Json.parse(response.body());
        String deviceAuthId = json.path("device_auth_id").asText(null);
        String userCode = json.path("user_code").asText(null);
        int interval = json.path("interval").isNumber() ? json.path("interval").asInt(5)
                : json.path("interval").asText("5").matches("\\d+") ? Integer.parseInt(json.path("interval").asText("5")) : 5;
        if (deviceAuthId == null || userCode == null) {
            return new State(null, "Invalid OpenAI Codex device code response: " + response.body());
        }
        return new State(new DeviceCode(deviceAuthId, userCode, Math.max(0, interval)), null);
    }

    private static String[] pollDeviceCode(String url, DeviceCode device, long intervalMs, long timeoutMs)
            throws IOException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        long sleepMs = Math.max(50, Math.min(intervalMs, 60_000));
        // Cap test/poll sleep so fast local servers do not stall for the full provider interval.
        while (System.currentTimeMillis() < deadline) {
            var body = Json.MAPPER.createObjectNode();
            body.put("device_auth_id", device.deviceAuthId());
            body.put("user_code", device.userCode());
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json")
                    .timeout(Duration.ofSeconds(30))
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> response = sendRaw(request);
            if (response.statusCode() == 200) {
                JsonNode json = Json.parse(response.body());
                String code = json.path("authorization_code").asText(null);
                String verifier = json.path("code_verifier").asText(null);
                if (code != null && verifier != null) {
                    return new String[]{code, verifier};
                }
                throw new IOException("Invalid OpenAI Codex device auth token response: " + response.body());
            }
            if (response.statusCode() == 403 || response.statusCode() == 404) {
                sleepQuiet(sleepMs);
                continue;
            }
            String errorCode = null;
            try {
                JsonNode json = Json.parse(response.body());
                JsonNode error = json.path("error");
                errorCode = error.isObject() ? error.path("code").asText(null) : error.asText(null);
            } catch (RuntimeException ignored) {
                // Non-JSON error body.
            }
            if ("deviceauth_authorization_pending".equals(errorCode)) {
                sleepQuiet(sleepMs);
                continue;
            }
            if ("slow_down".equals(errorCode)) {
                sleepMs = Math.min(60_000, sleepMs * 2);
                sleepQuiet(sleepMs);
                continue;
            }
            throw new IOException("OpenAI Codex device auth failed (" + response.statusCode()
                    + "): " + response.body());
        }
        throw new IOException("OpenAI Codex device auth timed out");
    }

    private static void sleepQuiet(long millis) throws IOException {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted during device auth polling", e);
        }
    }

    /** Exchange the Codex authorization code for tokens and persist them to auth.json. */
    public static Credentials.StoredCredential exchangeCodexCode(String authorizationCode, String codeVerifier,
                                                                 String redirectUri, Path authPath,
                                                                 String tokenUrl, String clientId) throws IOException {
        String body = "grant_type=authorization_code"
                + "&client_id=" + encode(clientId)
                + "&code=" + encode(authorizationCode)
                + "&code_verifier=" + encode(codeVerifier)
                + "&redirect_uri=" + encode(redirectUri);
        HttpRequest request = HttpRequest.newBuilder(URI.create(tokenUrl))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .header("Accept", "application/json")
                .timeout(Duration.ofSeconds(30))
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                .build();
        JsonNode json = sendJson(request, "OpenAI Codex token exchange");
        String access = json.path("access_token").asText(null);
        String refresh = json.path("refresh_token").asText(null);
        if (access == null || access.isBlank() || refresh == null || refresh.isBlank()) {
            throw new IOException("OpenAI Codex token exchange response missing fields");
        }
        long expiresIn = json.path("expires_in").asLong(3600);
        double expires = System.currentTimeMillis() + expiresIn * 1000.0;
        Map<String, Object> extra = new LinkedHashMap<>();
        String accountId = extractAccountId(access);
        if (accountId != null) {
            extra.put("accountId", accountId);
        }
        Credentials.writeOAuthCredential(authPath, "openai-codex", access, refresh, expires, extra.isEmpty() ? null : extra);
        return new Credentials.StoredCredential("oauth", null, refresh, access, expires);
    }

    private static String extractAccountId(String token) {
        try {
            String[] parts = token.split("\\.");
            if (parts.length != 3) return null;
            byte[] payload = Base64.getUrlDecoder().decode(parts[1]);
            JsonNode json = Json.parse(new String(payload, StandardCharsets.UTF_8));
            String accountId = json.path("https://api.openai.com/auth").path("chatgpt_account_id").asText(null);
            return accountId == null || accountId.isBlank() ? null : accountId;
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static JsonNode sendJson(HttpRequest request, String operation) throws IOException {
        HttpResponse<String> response = sendRaw(request);
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new IOException(operation + " failed (" + response.statusCode() + "): " + response.body());
        }
        return Json.parse(response.body());
    }

    private static HttpResponse<String> sendRaw(HttpRequest request) throws IOException {
        try {
            return HTTP.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted during OAuth request", e);
        }
    }

    private static String encode(String value) {
        return URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8);
    }
}
