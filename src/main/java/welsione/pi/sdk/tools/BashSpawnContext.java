package welsione.pi.sdk.tools;

import java.util.LinkedHashMap;
import java.util.Map;

/** Spawn hook context for the bash tool (pi's {@code BashSpawnContext}). */
public final class BashSpawnContext {
    public String command;
    public String cwd;
    public Map<String, String> env = new LinkedHashMap<>(System.getenv());

    public BashSpawnContext() {
    }

    public BashSpawnContext(String command, String cwd, Map<String, String> env) {
        this.command = command;
        this.cwd = cwd;
        if (env != null) this.env = new LinkedHashMap<>(env);
    }
}
