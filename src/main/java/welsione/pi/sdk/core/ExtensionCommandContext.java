package welsione.pi.sdk.core;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/** Context passed to extension slash commands (extends {@link ExtensionContext}). */
public final class ExtensionCommandContext extends ExtensionContext {
    private final String args;
    private final List<String> argv;
    private final AgentSessionRuntime runtime;

    public ExtensionCommandContext(AgentSession session, String args, List<String> argv) {
        this(session, args, argv, session == null ? null : session.getRuntime(), null, null);
    }

    public ExtensionCommandContext(AgentSession session, String args, List<String> argv,
                                   AgentSessionRuntime runtime, ExtensionUIContext ui, String mode) {
        super(session, ui != null ? ui : (session != null && session.getBoundUiContext() != null
                ? session.getBoundUiContext() : new ExtensionUIContext(session)), mode, "tui".equals(mode) || "rpc".equals(mode));
        this.args = args == null ? "" : args;
        this.argv = argv == null ? List.of() : List.copyOf(argv);
        this.runtime = runtime != null ? runtime : session == null ? null : session.getRuntime();
    }

    public String args() { return args; }
    public List<String> argv() { return argv; }

    /** Show a notification through the session event stream. */
    public void notify(String message, String level) {
        ui.notify(message, level);
    }

    public SystemPromptBuilder.Options getSystemPromptOptions() {
        return session == null ? null : session.getSystemPromptOptions();
    }

    public CompletableFuture<Void> waitForIdle() {
        return session == null ? CompletableFuture.completedFuture(null) : session.waitForIdle();
    }

    public CompletableFuture<Void> reload() {
        if (runtime != null && runtime.getSession() != null) runtime.getSession().reload();
        else if (session != null) session.reload();
        return CompletableFuture.completedFuture(null);
    }

    public NavigateTreeResult navigateTree(String targetId, NavigateTreeOptions options) {
        if (session == null) return new NavigateTreeResult(true, null, null, "No active session");
        AgentSession.TreeNavigationResult result = session.navigateTree(targetId, options);
        return new NavigateTreeResult(result.cancelled(), result.editorText(), result.summary(), null);
    }

    /** Start a new session via the runtime; returns cancelled=true when no runtime is bound. */
    public AgentSessionRuntime.RuntimeResult newSession() {
        return newSession((String) null);
    }

    public AgentSessionRuntime.RuntimeResult newSession(String parentSession) {
        if (runtime == null) return new AgentSessionRuntime.RuntimeResult(true, null);
        return runtime.newSession(parentSession, null);
    }

    public AgentSessionRuntime.RuntimeResult fork(String entryId) {
        return fork(entryId, null);
    }

    public AgentSessionRuntime.RuntimeResult fork(String entryId, String position) {
        if (runtime == null) return new AgentSessionRuntime.RuntimeResult(true, null);
        return runtime.fork(entryId, position);
    }

    public AgentSessionRuntime.RuntimeResult switchSession(Path sessionPath) {
        if (runtime == null) return new AgentSessionRuntime.RuntimeResult(true, null);
        return runtime.switchSession(sessionPath);
    }

    public record NavigateTreeResult(boolean cancelled, String editorText, String summary, String error) {
    }

    public AgentSessionRuntime getRuntime() {
        return runtime;
    }
}
