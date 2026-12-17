package welsione.pi.sdk.ai;

import java.nio.file.Files;
import java.nio.file.Path;

/** Default provider auth context backed by process env and filesystem (pi-ai's {@code defaultProviderAuthContext}). */
public final class ProviderAuthContext {
    public String env(String name) {
        String value = System.getenv(name);
        return value != null && !value.trim().isEmpty() ? value : null;
    }

    public boolean fileExists(String path) {
        if (path == null) return false;
        String resolved = path;
        if (resolved.startsWith("~")) {
            resolved = System.getProperty("user.home", "") + resolved.substring(1);
        }
        return Files.exists(Path.of(resolved));
    }

    public static ProviderAuthContext defaultContext() {
        return new ProviderAuthContext();
    }
}
