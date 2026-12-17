package welsione.pi.sdk.core;

import welsione.pi.sdk.agent.AgentToolResult;
import welsione.pi.sdk.util.CancellationToken;

import java.util.function.Consumer;

/** Options for {@link ExtensionContext#executeTool} (pi's {@code ExecuteToolOptions}). */
public final class ExecuteToolOptions {
    public CancellationToken signal;
    public Consumer<AgentToolResult> onUpdate;

    public ExecuteToolOptions signal(CancellationToken value) { signal = value; return this; }
    public ExecuteToolOptions onUpdate(Consumer<AgentToolResult> value) { onUpdate = value; return this; }
}
