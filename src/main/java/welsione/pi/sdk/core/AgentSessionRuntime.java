package welsione.pi.sdk.core;

import welsione.pi.sdk.ai.ThinkingLevel;
import welsione.pi.sdk.session.SessionManager;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Owns the current AgentSession plus its cwd-bound services and replaces them on
 * newSession/switchSession/fork/importFromJsonl, aligned with pi's
 * {@code AgentSessionRuntime}.
 */
public final class AgentSessionRuntime {

    /** Result of a session replacement. */
    public record RuntimeResult(boolean cancelled, String selectedText) {
    }

    private final CreateAgentSessionRuntimeFactory createRuntime;
    private AgentSession session;
    private AgentSessionServices services;
    private List<ResourceDiagnostic> diagnostics;
    private String modelFallbackMessage;
    private Consumer<AgentSession> rebindSession;
    private Runnable beforeSessionInvalidate;
    private final Set<String> reportedDiagnosticKeys = new HashSet<>();

    public AgentSessionRuntime(AgentSession session, AgentSessionServices services,
                               CreateAgentSessionRuntimeFactory createRuntime,
                               List<ResourceDiagnostic> diagnostics, String modelFallbackMessage) {
        this.session = session;
        this.services = services;
        this.createRuntime = createRuntime;
        this.diagnostics = diagnostics == null ? List.of() : new ArrayList<>(diagnostics);
        this.modelFallbackMessage = modelFallbackMessage;
        if (this.session != null) this.session.attachRuntime(this);
    }

    public AgentSession getSession() {
        return session;
    }

    public AgentSessionServices getServices() {
        return services;
    }

    public Path getCwd() {
        return services.cwd;
    }

    public List<ResourceDiagnostic> getDiagnostics() {
        return List.copyOf(diagnostics);
    }

    public String getModelFallbackMessage() {
        return modelFallbackMessage;
    }

    /** Return diagnostics not reported yet, marking them reported. */
    public List<ResourceDiagnostic> takeUnreportedDiagnostics() {
        List<ResourceDiagnostic> fresh = new ArrayList<>();
        for (ResourceDiagnostic diagnostic : diagnostics) {
            String key = diagnostic.type + "\u0000" + diagnostic.message;
            if (reportedDiagnosticKeys.add(key)) {
                fresh.add(diagnostic);
            }
        }
        return fresh;
    }

    public void setRebindSession(Consumer<AgentSession> callback) {
        this.rebindSession = callback;
    }

    public void setBeforeSessionInvalidate(Runnable callback) {
        this.beforeSessionInvalidate = callback;
    }

    private void teardownCurrent() {
        if (session != null) {
            try {
                session.dispose();
            } catch (RuntimeException ignored) {
                // Best-effort teardown.
            }
        }
        if (beforeSessionInvalidate != null) {
            try {
                beforeSessionInvalidate.run();
            } catch (RuntimeException ignored) {
                // Host teardown callback failure should not block replacement.
            }
        }
    }

    private void apply(Path cwd, Path agentDir, SessionManager sessionManager) {
        CreateAgentSessionRuntimeResult result = createRuntime.create(
                new CreateAgentSessionRuntimeFactory.Context(cwd, agentDir, sessionManager, null));
        teardownCurrent();
        this.session = result.session;
        if (this.session != null) this.session.attachRuntime(this);
        this.services = result.services;
        this.diagnostics = new ArrayList<>(result.diagnostics);
        this.modelFallbackMessage = result.modelFallbackMessage;
        if (rebindSession != null) {
            rebindSession.accept(session);
        }
    }

    /** Replace the active session with one opened from a session file. */
    public RuntimeResult switchSession(Path sessionPath, Path cwdOverride) {
        SessionManager opened = SessionManager.open(sessionPath);
        Path cwd = cwdOverride != null ? cwdOverride
                : (opened.getHeader() != null && opened.getHeader().cwd != null
                ? Path.of(opened.getHeader().cwd) : services.cwd);
        apply(cwd, services.agentDir, opened);
        return new RuntimeResult(false, null);
    }

    public RuntimeResult switchSession(Path sessionPath) {
        return switchSession(sessionPath, null);
    }

    /** Start a new session in the current cwd. */
    public RuntimeResult newSession(String parentSession, Consumer<SessionManager> setup) {
        SessionManager manager = SessionManager.create(services.cwd, services.agentDir);
        if (manager.getHeader() != null) {
            manager.getHeader().parentSession = parentSession;
        }
        if (setup != null) {
            setup.accept(manager);
        }
        apply(services.cwd, services.agentDir, manager);
        return new RuntimeResult(false, null);
    }

    public RuntimeResult newSession() {
        return newSession(null, null);
    }

    /** Fork the current session into a new session file. */
    public RuntimeResult fork(String entryId, String position) {
        SessionManager forked = session.getSessionManager().fork(services.agentDir);
        apply(services.cwd, services.agentDir, forked);
        return new RuntimeResult(false, null);
    }

    public RuntimeResult fork(String entryId) {
        return fork(entryId, null);
    }

    /** Import a session JSONL file and make it the active session. */
    public RuntimeResult importFromJsonl(Path inputPath, Path cwdOverride) throws IOException {
        if (inputPath == null || !Files.isRegularFile(inputPath)) {
            throw new SessionImportFileNotFoundError(inputPath);
        }
        SessionManager imported = SessionManager.open(inputPath);
        Path cwd = cwdOverride != null ? cwdOverride
                : (imported.getHeader() != null && imported.getHeader().cwd != null
                ? Path.of(imported.getHeader().cwd) : services.cwd);
        apply(cwd, services.agentDir, imported);
        return new RuntimeResult(false, null);
    }

    public RuntimeResult importFromJsonl(Path inputPath) throws IOException {
        return importFromJsonl(inputPath, null);
    }

    /** Dispose the current session and stop further use of this runtime. */
    public void dispose() {
        teardownCurrent();
        session = null;
        rebindSession = null;
        beforeSessionInvalidate = null;
    }
}
