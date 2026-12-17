package welsione.pi.sdk.core;

import welsione.pi.sdk.ai.Content;
import welsione.pi.sdk.ai.Message;
import welsione.pi.sdk.ai.Model;
import welsione.pi.sdk.ai.ThinkingLevel;
import welsione.pi.sdk.util.CancellationToken;

import java.nio.file.Path;
import java.util.List;

/** Base context passed to extension handlers and commands (pi's {@code ExtensionContext}). */
public class ExtensionContext {
    protected final AgentSession session;
    protected final ExtensionUIContext ui;
    protected final String mode;
    protected final boolean hasUI;

    public ExtensionContext(AgentSession session, ExtensionUIContext ui, String mode, boolean hasUI) {
        this.session = session;
        this.ui = ui != null ? ui : new ExtensionUIContext(session);
        this.mode = mode == null ? "print" : mode;
        this.hasUI = hasUI;
    }

    public ExtensionContext(AgentSession session) {
        this(session, new ExtensionUIContext(session), "print", false);
    }

    public AgentSession getSession() { return session; }
    public ExtensionUIContext getUi() { return ui; }
    public ExtensionUIContext ui() { return ui; }
    public String getMode() { return mode; }
    public boolean isHasUI() { return hasUI; }
    public boolean hasUI() { return hasUI; }
    public Path getCwdPath() { return session == null ? null : session.getCwd(); }
    public String getCwd() { return session == null || session.getCwd() == null ? null : session.getCwd().toString(); }
    public welsione.pi.sdk.session.SessionManager getSessionManager() { return session == null ? null : session.getSessionManager(); }
    public ModelRegistry getModelRegistry() { return session == null ? null : new ModelRegistry(session.getModelRuntime()); }
    public Model getModel() { return session == null ? null : session.getModel(); }
    public List<ScopedModel> getScopedModels() { return session == null ? List.of() : session.getScopedModels(); }
    public ThinkingLevel getThinkingLevel() { return session == null ? ThinkingLevel.OFF : session.getThinkingLevel(); }
    public boolean isIdle() { return session == null || session.isIdle(); }
    public boolean isProjectTrusted() { return session != null && session.isProjectTrusted(); }
    public CancellationToken getSignal() { return session == null ? null : session.getSignal(); }
    public void abort() { if (session != null) session.abort(); }
    public boolean hasPendingMessages() { return session != null && session.hasPendingMessages(); }
    public void shutdown() { if (session != null) session.dispose(); }
    public ContextUsage getContextUsage() { return session == null ? null : session.getContextUsage(); }
    public void compact() { if (session != null) session.compact(); }
    public String getSystemPrompt() { return session == null ? "" : session.getSystemPrompt(); }

    private static final java.util.concurrent.atomic.AtomicInteger NESTED_CALL_COUNTER = new java.util.concurrent.atomic.AtomicInteger();

    /**
     * Run a configured/callable tool through validation and agent hooks (pi's {@code ctx.executeTool}).
     * Tool failures are reported as {@code isError=true} outcomes instead of throwing.
     */
    public AgentToolCallOutcome executeTool(String name, Object args, ExecuteToolOptions options) {
        AgentToolCallOutcome outcome = new AgentToolCallOutcome();
        Content.ToolCall toolCall = new Content.ToolCall(
                "nested/" + name + "/" + NESTED_CALL_COUNTER.incrementAndGet(), name,
                args instanceof com.fasterxml.jackson.databind.JsonNode node ? node.deepCopy()
                        : welsione.pi.sdk.util.Json.valueToNode(args == null ? java.util.Map.of() : args));
        outcome.toolCall = toolCall;
        if (session == null) {
            outcome.result = welsione.pi.sdk.agent.AgentToolResult.error("No active session");
            outcome.isError = true;
            return outcome;
        }
        welsione.pi.sdk.agent.AgentTool tool = session.findAgentTool(name);
        if (tool == null) {
            outcome.result = welsione.pi.sdk.agent.AgentToolResult.error("Unknown tool: " + name);
            outcome.isError = true;
            return outcome;
        }
        ExecuteToolOptions opts = options == null ? new ExecuteToolOptions() : options;
        CancellationToken signal = opts.signal != null ? opts.signal : CancellationToken.never();
        com.fasterxml.jackson.databind.JsonNode validated;
        try {
            validated = welsione.pi.sdk.ai.ToolArgumentValidator.validateToolArguments(name, tool.parameters(), toolCall);
        } catch (RuntimeException validationError) {
            outcome.result = welsione.pi.sdk.agent.AgentToolResult.error(validationError.getMessage() == null
                    ? validationError.toString() : validationError.getMessage());
            outcome.isError = true;
            return outcome;
        }
        Content.ToolCall validatedCall = new Content.ToolCall(toolCall.id, toolCall.name, validated);
        outcome.toolCall = validatedCall;
        welsione.pi.sdk.agent.Agent agent = session.getAgent();
        if (agent.beforeToolCall != null) {
            try {
                var before = agent.beforeToolCall.apply(new welsione.pi.sdk.agent.Hooks.BeforeToolCallContext(
                        new Message.AssistantMessage(null, null, null, System.currentTimeMillis()),
                        validatedCall, validated, new welsione.pi.sdk.agent.AgentContext(session.getMessages(), session.getTools())));
                if (before != null && Boolean.TRUE.equals(before.block())) {
                    outcome.result = welsione.pi.sdk.agent.AgentToolResult.error(
                            before.reason() == null ? "Tool execution was blocked" : before.reason());
                    outcome.isError = true;
                    return outcome;
                }
            } catch (RuntimeException hookError) {
                outcome.result = welsione.pi.sdk.agent.AgentToolResult.error(hookError.getMessage() == null
                        ? hookError.toString() : hookError.getMessage());
                outcome.isError = true;
                return outcome;
            }
        }
        long started = System.nanoTime();
        try {
            welsione.pi.sdk.agent.AgentToolResult result = tool.execute(validatedCall.id, validated, signal, opts.onUpdate);
            if (result == null) result = welsione.pi.sdk.agent.AgentToolResult.error("Tool returned no result");
            boolean isError = result.isError;
            if (agent.afterToolCall != null) {
                try {
                    var override = agent.afterToolCall.apply(new welsione.pi.sdk.agent.Hooks.AfterToolCallContext(
                            new Message.AssistantMessage(null, null, null, System.currentTimeMillis()),
                            validatedCall, validated, result, isError,
                            new welsione.pi.sdk.agent.AgentContext(session.getMessages(), session.getTools())));
                    if (override != null) {
                        if (override.content != null) result.content = override.content;
                        if (override.details != null) result.details = override.details;
                        if (override.structuredContent != null) result.structuredContent = override.structuredContent;
                        if (override.usage != null) result.usage = override.usage;
                        if (override.isError != null) isError = override.isError;
                    }
                } catch (RuntimeException hookError) {
                    result = welsione.pi.sdk.agent.AgentToolResult.error(hookError.getMessage() == null
                            ? hookError.toString() : hookError.getMessage());
                    isError = true;
                }
            }
            outcome.result = result;
            outcome.isError = isError || result.isError;
            outcome.durationMs = Math.round((System.nanoTime() - started) / 1_000_000.0);
        } catch (RuntimeException error) {
            outcome.result = welsione.pi.sdk.agent.AgentToolResult.error(error.getMessage() == null
                    ? error.toString() : error.getMessage());
            outcome.isError = true;
            outcome.durationMs = Math.round((System.nanoTime() - started) / 1_000_000.0);
        }
        return outcome;
    }
}
