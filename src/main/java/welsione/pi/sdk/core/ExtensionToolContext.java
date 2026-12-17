package welsione.pi.sdk.core;

import welsione.pi.sdk.agent.AgentTool;

import java.util.List;

/** Context passed to tool executions that may call other tools (pi's {@code ExtensionToolContext}). */
public final class ExtensionToolContext extends ExtensionContext {
    public ExtensionToolContext(AgentSession session, ExtensionUIContext ui, String mode) {
        super(session, ui, mode, "tui".equals(mode) || "rpc".equals(mode));
    }

    public ExtensionToolContext(AgentSession session) {
        this(session, null, session != null ? session.getExtensionMode() : null);
    }

    /** Tools that {@link #executeTool} can call. */
    public List<AgentTool> getTools() {
        return session == null ? List.of() : session.getTools();
    }
}
