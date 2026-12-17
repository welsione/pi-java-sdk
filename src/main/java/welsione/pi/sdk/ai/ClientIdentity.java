package welsione.pi.sdk.ai;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.Map;

/** Client identity/User-Agent helpers matching pi-ai's {@code utils/identity.js}. */
public final class ClientIdentity {
    public static final String PI_AI_VERSION = "1.10.0";
    public record Attribution(String name, String url, java.util.List<String> categories) {
    }
    public static final Attribution PI_ATTRIBUTION = new Attribution("pi", "https://pi.dev", java.util.List.of("cli-agent"));

    public static final class Identity {
        /** "short", "detailed", or a map with key {@code custom} (matching pi's object form). */
        public String userAgent;
        public Attribution attribution;
        public String version;

        public Identity() {
        }

        public Identity(String version, String userAgent, Attribution attribution) {
            this.version = version;
            this.userAgent = userAgent;
            this.attribution = attribution;
        }
    }

    private ClientIdentity() {
    }

    public static Identity mergeClientIdentity(Identity... sources) {
        Identity merged = new Identity();
        for (Identity source : sources) {
            if (source == null) continue;
            if (source.userAgent != null) merged.userAgent = source.userAgent;
            if (source.attribution != null) merged.attribution = source.attribution;
            if (source.version != null) merged.version = source.version;
        }
        return merged;
    }

    public static String getClientVersion(Identity identity) {
        return identity != null && identity.version != null ? identity.version : PI_AI_VERSION;
    }

    public static String formatUserAgent(Identity identity) {
        String mode = identity == null || identity.userAgent == null ? "detailed" : identity.userAgent;
        if ("short".equals(mode)) return "pi";
        String product = "pi/" + getClientVersion(identity);
        String runtime = System.getProperty("java.vm.name") + "/" + System.getProperty("java.version");
        return product + " (" + System.getProperty("os.name").toLowerCase() + "; " + runtime + "; "
                + System.getProperty("os.arch") + ")";
    }

    public static Map<String, String> getAttributionHeaders(Map<String, String> target, Identity identity) {
        Map<String, String> headers = new LinkedHashMap<>();
        if (identity == null || identity.attribution == null) return headers;
        Attribution a = identity.attribution;
        String provider = target == null ? null : target.get("provider");
        String baseUrl = target == null ? null : target.get("baseUrl");
        if ("openrouter".equals(provider) || (baseUrl != null && baseUrl.contains("openrouter.ai"))) {
            headers.put("HTTP-Referer", a.url());
            headers.put("X-OpenRouter-Title", a.name());
            if (a.categories() != null && !a.categories().isEmpty()) {
                headers.put("X-OpenRouter-Categories", String.join(",", a.categories()));
            }
            return headers;
        }
        if ("nvidia".equals(provider) || hostMatches(baseUrl, "integrate.api.nvidia.com")) {
            String name = a.name() == null ? "" : a.name();
            headers.put("X-BILLING-INVOKE-ORIGIN", name.isEmpty() ? name
                    : Character.toUpperCase(name.charAt(0)) + name.substring(1));
            return headers;
        }
        if ("opencode".equals(provider) || "opencode-go".equals(provider) || hostMatches(baseUrl, "opencode.ai")) {
            headers.put("x-opencode-client", a.name());
        }
        return headers;
    }

    public static Map<String, String> getOpenCodeSessionHeaders(Map<String, String> target, String sessionId) {
        if (sessionId == null || sessionId.isEmpty()) return null;
        String provider = target == null ? null : target.get("provider");
        String baseUrl = target == null ? null : target.get("baseUrl");
        if ("opencode".equals(provider) || "opencode-go".equals(provider) || hostMatches(baseUrl, "opencode.ai")) {
            return Map.of("x-opencode-session", sessionId);
        }
        return null;
    }

    public static Map<String, String> getIdentityHeaders(Map<String, String> target, Identity identity) {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("User-Agent", formatUserAgent(identity));
        headers.putAll(getAttributionHeaders(target, identity));
        return headers;
    }

    private static boolean hostMatches(String baseUrl, String expectedHost) {
        if (baseUrl == null) return false;
        try {
            return expectedHost.equals(URI.create(baseUrl).getHost());
        } catch (Exception e) {
            return false;
        }
    }
}
