package welsione.pi.sdk.ai;

import com.fasterxml.jackson.databind.JsonNode;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Credential resolution, ported from pi's {@code env-api-keys} and {@code auth-storage}.
 *
 * <p>Resolution order for a provider:</p>
 * <ol>
 *   <li>explicit key (session option or {@link StreamOptions#apiKey})</li>
 *   <li>provider environment variables (see {@link #envVarNames})</li>
 *   <li>{@code ~/.pi/agent/auth.json} entries of shape {@code {"<provider>": {"type":"api_key","key":"..."}}}</li>
 * </ol>
 */
public final class Credentials {

    /** Default agent directory, matching pi's {@code ~/.pi/agent}. */
    public static final String DEFAULT_AGENT_DIR = ".pi/agent";

    private Credentials() {
    }

    /** Environment variable names tried for a provider, in order (pi's discovery order). */
    public static List<String> envVarNames(String provider) {
        switch (provider) {
            case "anthropic":
                return List.of("ANTHROPIC_AUTH_TOKEN", "ANTHROPIC_OAUTH_TOKEN", "ANTHROPIC_API_KEY");
            case "openai":
            case "azure":
            case "openai-codex":
                return List.of("OPENAI_API_KEY");
            case "deepseek":
                return List.of("DEEPSEEK_API_KEY");
            case "google":
            case "google-vertex":
                return List.of("GEMINI_API_KEY", "GOOGLE_API_KEY");
            case "openrouter":
                return List.of("OPENROUTER_API_KEY");
            case "groq":
                return List.of("GROQ_API_KEY");
            case "xai":
                return List.of("XAI_API_KEY");
            case "mistral":
                return List.of("MISTRAL_API_KEY");
            case "moonshotai":
                return List.of("MOONSHOT_API_KEY");
            case "github-copilot":
                return List.of("COPILOT_GITHUB_TOKEN");
            default:
                // Generic convention: <PROVIDER>_API_KEY with non-alphanumerics as underscores.
                return List.of(provider.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]", "_") + "_API_KEY");
        }
    }

    /** Resolve a credential from environment variables and the auth store. */
    public static String resolve(String provider, Path agentDir) {
        String configured = Models.providerApiKey(provider);
        if (configured != null && !configured.isBlank()) {
            return configured.trim();
        }
        for (String name : envVarNames(provider)) {
            String value = System.getenv(name);
            if (value != null && !value.isBlank()) {
                return value.trim();
            }
        }
        return readStoredCredential(provider, agentDir);
    }

    /** Read one provider's {@code api_key} credential from an auth.json file (pi-compatible). */
    public static String readStoredCredential(String provider, Path agentDir) {
        Path authPath = agentDir == null ? defaultAuthPath() : agentDir.resolve("auth.json");
        return readStoredCredential(authPath, provider);
    }

    /** Parsed stored credential: api_key or oauth (mirrors pi's auth.json credential entries). */
    public record StoredCredential(String type, String key, String refresh, String access, double expires) {
        public boolean isOAuth() {
            return "oauth".equals(type);
        }
    }

    /** Read the full stored credential entry (api_key or oauth) from an auth.json file. */
    public static StoredCredential readStoredCredentialFull(Path authPath, String provider) {
        if (authPath == null || !Files.isRegularFile(authPath)) {
            return null;
        }
        try {
            JsonNode root = welsione.pi.sdk.util.Json.MAPPER.readTree(Files.readString(authPath));
            JsonNode credential = root.path(provider);
            if (!credential.isObject()) {
                return null;
            }
            String type = credential.path("type").asText("");
            if ("api_key".equals(type) && credential.path("key").isTextual()) {
                return new StoredCredential("api_key", credential.get("key").asText(), null, null, 0);
            }
            if ("oauth".equals(type)) {
                String access = credential.path("access").asText(null);
                String refresh = credential.path("refresh").asText(null);
                double expires = credential.path("expires").asDouble(0);
                if (access == null || access.isBlank()) {
                    return null;
                }
                return new StoredCredential("oauth", null, refresh, access, expires);
            }
            return null;
        } catch (IOException e) {
            throw new IllegalStateException("Failed to read auth.json at " + authPath + ": " + e.getMessage(), e);
        }
    }

    /** Read one provider's credential directly from an auth.json file path. */
    public static String readStoredCredential(Path authPath, String provider) {
        StoredCredential credential = readStoredCredentialFull(authPath, provider);
        if (credential == null) {
            return null;
        }
        String value = credential.isOAuth() ? credential.access() : credential.key();
        return value == null || value.isBlank() ? null : value;
    }

    /** Store an api_key credential in an auth.json file (pi-compatible shape). */
    public static void writeStoredCredential(Path authPath, String provider, String apiKey) {
        if (authPath == null) {
            return;
        }
        try {
            com.fasterxml.jackson.databind.node.ObjectNode root = welsione.pi.sdk.util.Json.MAPPER.createObjectNode();
            if (Files.isRegularFile(authPath)) {
                com.fasterxml.jackson.databind.JsonNode existing = welsione.pi.sdk.util.Json.MAPPER.readTree(Files.readString(authPath));
                if (existing != null && existing.isObject()) {
                    root = (com.fasterxml.jackson.databind.node.ObjectNode) existing;
                }
            }
            com.fasterxml.jackson.databind.node.ObjectNode credential = root.putObject(provider);
            credential.put("type", "api_key");
            credential.put("key", apiKey);
            if (authPath.getParent() != null) {
                Files.createDirectories(authPath.getParent());
            }
            Files.writeString(authPath, welsione.pi.sdk.util.Json.MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(root) + "\n");
        } catch (IOException e) {
            throw new IllegalStateException("Failed to write auth.json at " + authPath + ": " + e.getMessage(), e);
        }
    }

    /** Remove a provider credential from an auth.json file. */
    public static void removeStoredCredential(Path authPath, String provider) {
        if (authPath == null || !Files.isRegularFile(authPath)) {
            return;
        }
        try {
            com.fasterxml.jackson.databind.JsonNode existing = welsione.pi.sdk.util.Json.MAPPER.readTree(Files.readString(authPath));
            if (existing instanceof com.fasterxml.jackson.databind.node.ObjectNode root) {
                root.remove(provider);
                Files.writeString(authPath, welsione.pi.sdk.util.Json.MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(root) + "\n");
            }
        } catch (IOException e) {
            throw new IllegalStateException("Failed to update auth.json at " + authPath + ": " + e.getMessage(), e);
        }
    }

    private record OAuthProvider(String tokenUrl, String clientId, boolean jsonBody, boolean subtractRefreshSkew) {
    }

    private static OAuthProvider oauthProvider(String provider) {
        if ("anthropic".equals(provider)) {
            return new OAuthProvider("https://platform.claude.com/v1/oauth/token",
                    "9d1c250a-e61b-44d9-88ed-5944d1962f5e", true, true);
        }
        if ("openai-codex".equals(provider) || "openai-codex-responses".equals(provider)) {
            return new OAuthProvider("https://auth.openai.com/oauth/token",
                    "app_EMoamEEZ73f0CkXaXp7hrann", false, false);
        }
        return null;
    }

    /** Refresh an OAuth credential in auth.json using the provider's known token endpoint. */
    public static StoredCredential refreshOAuth(Path authPath, String provider) throws IOException {
        OAuthProvider config = oauthProvider(provider);
        if (config == null) {
            return null;
        }
        return refreshOAuth(authPath, provider, config.tokenUrl(), config.clientId(), config.jsonBody(),
                config.subtractRefreshSkew());
    }

    /**
     * Refresh an OAuth credential against an explicit token endpoint (also useful for tests).
     * Updates access/refresh/expires in auth.json while preserving provider-specific fields.
     */
    public static StoredCredential refreshOAuth(Path authPath, String provider, String tokenUrl,
                                                String clientId, boolean jsonBody, boolean subtractSkew)
            throws IOException {
        StoredCredential current = readStoredCredentialFull(authPath, provider);
        if (current == null || !current.isOAuth() || current.refresh() == null || current.refresh().isBlank()) {
            return null;
        }
        String body;
        if (jsonBody) {
            var node = welsione.pi.sdk.util.Json.MAPPER.createObjectNode();
            node.put("grant_type", "refresh_token");
            node.put("client_id", clientId);
            node.put("refresh_token", current.refresh());
            body = node.toString();
        } else {
            body = "grant_type=refresh_token&client_id=" + java.net.URLEncoder.encode(clientId, StandardCharsets.UTF_8)
                    + "&refresh_token=" + java.net.URLEncoder.encode(current.refresh(), StandardCharsets.UTF_8);
        }
        java.net.http.HttpRequest request = java.net.http.HttpRequest.newBuilder(java.net.URI.create(tokenUrl))
                .header("Content-Type", jsonBody ? "application/json" : "application/x-www-form-urlencoded")
                .header("Accept", "application/json")
                .timeout(java.time.Duration.ofSeconds(30))
                .POST(java.net.http.HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                .build();
        java.net.http.HttpResponse<String> response = send(request);
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new IOException("OAuth token refresh failed (" + response.statusCode() + "): " + response.body());
        }
        JsonNode json = welsione.pi.sdk.util.Json.parse(response.body());
        String access = json.path("access_token").asText(null);
        String refresh = json.path("refresh_token").asText(null);
        if (access == null || access.isBlank()) {
            throw new IOException("OAuth token refresh response missing access_token");
        }
        long expiresIn = json.path("expires_in").asLong(3600);
        double expires = System.currentTimeMillis() + expiresIn * 1000.0 - (subtractSkew ? 5 * 60 * 1000.0 : 0);
        if (refresh == null || refresh.isBlank()) {
            refresh = current.refresh();
        }
        updateStoredOAuth(authPath, provider, access, refresh, expires);
        return new StoredCredential("oauth", null, refresh, access, expires);
    }

    private static java.net.http.HttpResponse<String> send(java.net.http.HttpRequest request) throws IOException {
        try {
            return java.net.http.HttpClient.newBuilder().connectTimeout(java.time.Duration.ofSeconds(15)).build()
                    .send(request, java.net.http.HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted during OAuth refresh", e);
        }
    }

    /** Persist an OAuth credential, preserving any extra provider-specific fields. */
    public static void writeOAuthCredential(Path authPath, String provider, String access, String refresh,
                                            double expires, Map<String, Object> extra) throws IOException {
        updateStoredOAuth(authPath, provider, access, refresh, expires, extra);
    }

    private static void updateStoredOAuth(Path authPath, String provider, String access,
                                          String refresh, double expires) throws IOException {
        updateStoredOAuth(authPath, provider, access, refresh, expires, null);
    }

    private static void updateStoredOAuth(Path authPath, String provider, String access,
                                          String refresh, double expires, Map<String, Object> extra) throws IOException {
        com.fasterxml.jackson.databind.node.ObjectNode root = com.fasterxml.jackson.databind.node.ObjectNode.class.cast(
                welsione.pi.sdk.util.Json.MAPPER.createObjectNode());
        if (Files.isRegularFile(authPath)) {
            JsonNode existing = welsione.pi.sdk.util.Json.MAPPER.readTree(Files.readString(authPath));
            if (existing instanceof com.fasterxml.jackson.databind.node.ObjectNode obj) {
                root = obj;
            }
        }
        JsonNode existingEntry = root.get(provider);
        com.fasterxml.jackson.databind.node.ObjectNode credential;
        if (existingEntry instanceof com.fasterxml.jackson.databind.node.ObjectNode obj) {
            credential = obj;
        } else {
            credential = root.putObject(provider);
        }
        credential.put("type", "oauth");
        credential.put("access", access);
        credential.put("refresh", refresh);
        credential.put("expires", expires);
        if (extra != null) {
            for (Map.Entry<String, Object> entry : extra.entrySet()) {
                credential.set(entry.getKey(), welsione.pi.sdk.util.Json.valueToNode(entry.getValue()));
            }
        }
        if (authPath.getParent() != null) {
            Files.createDirectories(authPath.getParent());
        }
        Files.writeString(authPath, welsione.pi.sdk.util.Json.MAPPER.writerWithDefaultPrettyPrinter()
                .writeValueAsString(root) + "\n", StandardCharsets.UTF_8);
    }

    /** Resolve a credential from env vars then a specific auth file. */
    public static String resolveFromAuthPath(String provider, Path authPath) {
        for (String name : envVarNames(provider)) {
            String value = System.getenv(name);
            if (value != null && !value.isBlank()) {
                return value.trim();
            }
        }
        return readStoredCredential(authPath, provider);
    }

    private static final Map<String, String> COMMAND_CACHE = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * Resolve a pi config value (API keys, header values from models.json): a literal,
     * an environment template ({@code $VAR} / {@code ${VAR}}; {@code $$} escapes a dollar),
     * or a shell command starting with {@code !}. Returns {@code null} when a referenced
     * environment variable is unset or the command fails.
     */
    public static String resolveConfigValue(String raw) {
        if (raw == null) {
            return null;
        }
        if (raw.startsWith("!")) {
            return COMMAND_CACHE.computeIfAbsent(raw, key -> {
                try {
                    String shell = System.getenv().getOrDefault("SHELL", "/bin/sh");
                    Process process = new ProcessBuilder(shell, "-c", raw.substring(1))
                            .redirectErrorStream(true).start();
                    String output = new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
                    if (!process.waitFor(30, java.util.concurrent.TimeUnit.SECONDS)) {
                        process.destroyForcibly();
                        return null;
                    }
                    return process.exitValue() == 0 ? output.trim() : null;
                } catch (IOException | InterruptedException e) {
                    if (e instanceof InterruptedException) {
                        Thread.currentThread().interrupt();
                    }
                    return null;
                }
            });
        }
        StringBuilder out = new StringBuilder();
        int i = 0;
        while (i < raw.length()) {
            char c = raw.charAt(i);
            if (c != '$') {
                out.append(c);
                i++;
                continue;
            }
            if (i + 1 >= raw.length()) {
                out.append('$');
                break;
            }
            char next = raw.charAt(i + 1);
            if (next == '$' || next == '!') {
                out.append(next);
                i += 2;
                continue;
            }
            String name = null;
            int after = i + 1;
            if (next == '{') {
                int close = raw.indexOf('}', i + 2);
                if (close > i + 2) {
                    String candidate = raw.substring(i + 2, close);
                    if (candidate.matches("[A-Za-z_][A-Za-z0-9_]*")) {
                        name = candidate;
                        after = close + 1;
                    }
                }
            } else if (Character.isLetter(next) || next == '_') {
                int end = i + 1;
                while (end < raw.length() && (Character.isLetterOrDigit(raw.charAt(end)) || raw.charAt(end) == '_')) {
                    end++;
                }
                name = raw.substring(i + 1, end);
                after = end;
            }
            if (name == null) {
                out.append('$');
                i++;
                continue;
            }
            String value = System.getenv(name);
            if (value == null || value.isEmpty()) {
                return null;
            }
            out.append(value);
            i = after;
        }
        return out.toString();
    }

    /** Default auth.json location: {@code ~/.pi/agent/auth.json}. */
    public static Path defaultAuthPath() {
        return Path.of(System.getProperty("user.home"), DEFAULT_AGENT_DIR.split("/")).resolve("auth.json");
    }

    /** Default agent directory: {@code ~/.pi/agent}. */
    public static Path defaultAgentDir() {
        return Path.of(System.getProperty("user.home"), DEFAULT_AGENT_DIR.split("/"));
    }

    /** Resolve with per-call environment overrides (provider env takes precedence over process env). */
    public static String resolve(String provider, Path agentDir, Map<String, String> envOverrides) {
        String configured = Models.providerApiKey(provider);
        if (configured != null && !configured.isBlank()) {
            return configured.trim();
        }
        for (String name : envVarNames(provider)) {
            String value = envOverrides == null ? null : envOverrides.get(name);
            if (value == null) {
                value = System.getenv(name);
            }
            if (value != null && !value.isBlank()) {
                return value.trim();
            }
        }
        return readStoredCredential(provider, agentDir);
    }

    /** Snapshot of the current environment for tests and scoped providers. */
    public static Map<String, String> currentEnv() {
        return new LinkedHashMap<>(System.getenv());
    }
}