package welsione.pi.sdk.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Session-scoped resource cleanup registry (pi-ai's {@code registerSessionResourceCleanup}). */
public final class SessionCleanup {
    private static final Map<String, List<Runnable>> CLEANUPS = new ConcurrentHashMap<>();

    private SessionCleanup() {
    }

    public static Runnable registerSessionResourceCleanup(String sessionId, Runnable cleanup) {
        if (sessionId == null || cleanup == null) return () -> { };
        List<Runnable> list = CLEANUPS.computeIfAbsent(sessionId, k -> new java.util.concurrent.CopyOnWriteArrayList<>());
        list.add(cleanup);
        return () -> {
            List<Runnable> current = CLEANUPS.get(sessionId);
            if (current != null) current.remove(cleanup);
        };
    }

    public static void cleanupSessionResources(String sessionId) {
        if (sessionId == null) return;
        List<Runnable> list = CLEANUPS.remove(sessionId);
        if (list == null) return;
        for (Runnable cleanup : new ArrayList<>(list)) {
            try {
                cleanup.run();
            } catch (RuntimeException ignored) {
                // Cleanup failures must not block session disposal.
            }
        }
    }
}
