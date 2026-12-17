package welsione.pi.sdk.core;

import welsione.pi.sdk.session.SessionManager;
import java.nio.file.Path;

/** Factory that creates a runtime result for a target cwd and session manager. */
@FunctionalInterface
public interface CreateAgentSessionRuntimeFactory {
    record Context(Path cwd, Path agentDir, SessionManager sessionManager, Object sessionStartEvent) {
    }

    CreateAgentSessionRuntimeResult create(Context context);
}
