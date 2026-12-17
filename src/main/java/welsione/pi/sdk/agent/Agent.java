package welsione.pi.sdk.agent;

import welsione.pi.sdk.ai.Content;
import welsione.pi.sdk.ai.Message;
import welsione.pi.sdk.ai.Model;
import welsione.pi.sdk.ai.StreamFn;
import welsione.pi.sdk.ai.ThinkingLevel;
import welsione.pi.sdk.ai.Transcript;
import welsione.pi.sdk.ai.api.ApiRouter;
import welsione.pi.sdk.util.CancellationToken;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Stateful wrapper around the low-level agent loop, ported from pi-agent-core's {@code Agent}.
 *
 * <p>The agent owns the current transcript, emits lifecycle events, executes tools, and
 * exposes queueing APIs for steering and follow-up messages. One run is active at a time;
 * {@link #prompt} blocks until the run finishes (like the TypeScript {@code await
 * session.prompt(...)}), and {@link #promptAsync} offers the same on an executor.</p>
 */
public final class Agent {

    /** Listener receives each event plus the active run's cancellation signal. */
    @FunctionalInterface
    public interface Listener {
        void accept(AgentEvent event, CancellationToken signal);
    }

    private final List<Listener> listeners = new CopyOnWriteArrayList<>();
    private final List<Message> steeringQueue = new ArrayList<>();
    private final List<Message> followUpQueue = new ArrayList<>();
    private QueueMode steeringMode = QueueMode.ONE_AT_A_TIME;
    private QueueMode followUpMode = QueueMode.ONE_AT_A_TIME;

    // ---- public configuration (set before the first run) ----
    public welsione.pi.sdk.ai.StreamFn streamFn;
    public java.util.function.Function<String, String> getApiKey;
    public Hooks.BeforeToolCall beforeToolCall;
    public Hooks.AfterToolCall afterToolCall;
    public Hooks.FinishTurn finishTurn;
    public Hooks.PrepareRequest prepareRequest;
    public Hooks.PrepareNextTurn prepareNextTurn;
    public java.util.function.Function<List<Message>, List<Message>> transformContext;
    public String sessionId;
    public ToolExecutionMode toolExecution = ToolExecutionMode.PARALLEL;
    public Double temperature;
    public Integer maxTokens;
    public Long timeoutMs;
    public Integer maxRetries;
    public String cacheRetention;

    // ---- state ----
    private Model model;
    private ThinkingLevel thinkingLevel = ThinkingLevel.OFF;
    private List<AgentTool> tools = new ArrayList<>();
    private final List<Message> messages = new ArrayList<>();
    private boolean isStreaming;
    private Message streamingMessage;
    private final Set<String> pendingToolCalls = new LinkedHashSet<>();
    private String errorMessage;

    private Run activeRun;

    private static final class Run {
        final CompletableFuture<Void> promise = new CompletableFuture<>();
        final CancellationToken signal = CancellationToken.create();
    }

    public Agent(Model model) {
        this.model = model;
        this.streamFn = ApiRouter.getStreamFn(model);
    }

    // ---- state access ----

    public Model getModel() {
        return model;
    }

    public void setModel(Model model) {
        this.model = model;
        this.streamFn = ApiRouter.getStreamFn(model);
    }

    public ThinkingLevel getThinkingLevel() {
        return thinkingLevel;
    }

    public void setThinkingLevel(ThinkingLevel thinkingLevel) {
        this.thinkingLevel = thinkingLevel == null ? ThinkingLevel.OFF : thinkingLevel;
    }

    public List<AgentTool> getTools() {
        return tools;
    }

    public void setTools(List<AgentTool> tools) {
        this.tools = tools == null ? new ArrayList<>() : new ArrayList<>(tools);
    }

    /** The conversation transcript. System messages carry the prompt and tool declarations. */
    public List<Message> getMessages() {
        return messages;
    }

    public void setMessages(List<Message> next) {
        messages.clear();
        if (next != null) {
            messages.addAll(next);
        }
    }

    /** Current effective system prompt, replayed from the transcript's system messages. */
    public String getSystemPrompt() {
        return Transcript.getCurrentSystemPrompt(messages);
    }

    public boolean isStreaming() {
        return isStreaming;
    }

    /** Partial assistant message for the current streamed response, if any. */
    public Message getStreamingMessage() {
        return streamingMessage;
    }

    public Set<String> getPendingToolCalls() {
        return Set.copyOf(pendingToolCalls);
    }

    public String getErrorMessage() {
        return errorMessage;
    }

    // ---- queues ----

    public QueueMode getSteeringMode() {
        return steeringMode;
    }

    public void setSteeringMode(QueueMode mode) {
        this.steeringMode = mode;
    }

    public QueueMode getFollowUpMode() {
        return followUpMode;
    }

    public void setFollowUpMode(QueueMode mode) {
        this.followUpMode = mode;
    }

    /** Queue a message to be injected after the current assistant turn finishes. */
    public synchronized void steer(Message message) {
        steeringQueue.add(message);
    }

    /** Queue a message to run only after the agent would otherwise stop. */
    public synchronized void followUp(Message message) {
        followUpQueue.add(message);
    }

    /** Snapshot of the pending steering queue. */
    public synchronized List<Message> getSteeringQueueMessages() {
        return List.copyOf(steeringQueue);
    }

    /** Snapshot of the pending follow-up queue. */
    public synchronized List<Message> getFollowUpQueueMessages() {
        return List.copyOf(followUpQueue);
    }

    public synchronized void clearSteeringQueue() {
        steeringQueue.clear();
    }

    public synchronized void clearFollowUpQueue() {
        followUpQueue.clear();
    }

    public synchronized void clearAllQueues() {
        steeringQueue.clear();
        followUpQueue.clear();
    }

    public synchronized boolean hasQueuedMessages() {
        return !steeringQueue.isEmpty() || !followUpQueue.isEmpty();
    }

    /** Preview the messages selected for the next turn without consuming them. */
    public synchronized List<Message> peekQueuedMessages() {
        if (!steeringQueue.isEmpty()) {
            return drainPeek(steeringQueue, steeringMode);
        }
        return drainPeek(followUpQueue, followUpMode);
    }

    private static List<Message> drainPeek(List<Message> queue, QueueMode mode) {
        if (mode == QueueMode.ALL) {
            return List.copyOf(queue);
        }
        return queue.isEmpty() ? List.of() : List.of(queue.get(0));
    }

    private synchronized List<Message> drainSteering(boolean skipIfRequested) {
        if (skipIfRequested) {
            return new ArrayList<>();
        }
        List<Message> drained = drainPeek(steeringQueue, steeringMode);
        steeringQueue.subList(0, drained.size()).clear();
        return drained;
    }

    private synchronized List<Message> drainFollowUp() {
        List<Message> drained = drainPeek(followUpQueue, followUpMode);
        followUpQueue.subList(0, drained.size()).clear();
        return drained;
    }

    // ---- lifecycle ----

    /** Subscribe to agent lifecycle events; returns an unsubscribe function. */
    public Runnable subscribe(Listener listener) {
        listeners.add(listener);
        return () -> listeners.remove(listener);
    }

    /** Active abort signal for the current run, if any. */
    public CancellationToken getSignal() {
        Run run = activeRun;
        return run == null ? null : run.signal;
    }

    /** Abort the current run, if one is active. */
    public void abort() {
        Run run = activeRun;
        if (run != null) {
            run.signal.cancel();
        }
    }

    /** Resolve when the current run and all event listeners have finished. */
    public CompletableFuture<Void> waitForIdle() {
        Run run = activeRun;
        return run == null ? CompletableFuture.completedFuture(null) : run.promise;
    }

    /** Clear conversation state and queues while retaining the replayed prompt/tool baseline. */
    public void reset() {
        if (activeRun != null) {
            throw new IllegalStateException("Agent is already processing. Wait for completion before resetting.");
        }
        Message.SystemMessage baseline = Transcript.getCurrentSystemMessage(messages);
        messages.clear();
        if (baseline != null) {
            messages.add(baseline);
        }
        isStreaming = false;
        streamingMessage = null;
        pendingToolCalls.clear();
        errorMessage = null;
        clearAllQueues();
    }

    /** Start a new prompt from text (plus optional image attachments). Blocks until the run finishes. */
    public void prompt(String text) {
        prompt(text, null);
    }

    /** Start a new prompt from text with image attachments. Blocks until the run finishes. */
    public void prompt(String text, List<Content.ImageContent> images) {
        if (activeRun != null) {
            throw new IllegalStateException("Agent is already processing a prompt. Use steer() or followUp() to queue messages, or wait for completion.");
        }
        List<Content> content = new ArrayList<>();
        content.add(new Content.TextContent(text));
        if (images != null) {
            content.addAll(images);
        }
        Message.UserMessage userMessage = new Message.UserMessage(content, System.currentTimeMillis());
        runPromptMessages(List.of(userMessage), false);
    }

    /** Start a new prompt from explicit messages. Blocks until the run finishes. */
    public void promptMessages(List<Message> promptMessages) {
        if (activeRun != null) {
            throw new IllegalStateException("Agent is already processing a prompt. Use steer() or followUp() to queue messages, or wait for completion.");
        }
        runPromptMessages(promptMessages, false);
    }

    /** Non-blocking variant of {@link #prompt}; completes when the run finishes. */
    public CompletableFuture<Void> promptAsync(String text) {
        return promptAsync(text, null);
    }

    /** Non-blocking variant of {@link #prompt(String, List)}. */
    public CompletableFuture<Void> promptAsync(String text, List<Content.ImageContent> images) {
        CompletableFuture<Void> future = new CompletableFuture<>();
        EXECUTOR.execute(() -> {
            try {
                prompt(text, images);
                future.complete(null);
            } catch (Throwable error) {
                future.completeExceptionally(error);
            }
        });
        return future;
    }

    /** Continue from the current transcript. The last message must be a user or tool-result message. */
    public void continueRun() {
        if (activeRun != null) {
            throw new IllegalStateException("Agent is already processing. Wait for completion before continuing.");
        }
        Message lastMessage = messages.isEmpty() ? null : messages.get(messages.size() - 1);
        boolean allSystem = !messages.isEmpty() && messages.stream().allMatch(m -> m instanceof Message.SystemMessage);
        if (lastMessage == null || allSystem) {
            throw new IllegalStateException("No messages to continue from");
        }
        if (lastMessage instanceof Message.AssistantMessage) {
            List<Message> queuedSteering = drainSteering(false);
            if (!queuedSteering.isEmpty()) {
                runPromptMessages(queuedSteering, true);
                return;
            }
            List<Message> queuedFollowUps = drainFollowUp();
            if (!queuedFollowUps.isEmpty()) {
                runPromptMessages(queuedFollowUps, false);
                return;
            }
            throw new IllegalStateException("Cannot continue from message role: assistant");
        }
        runContinuation();
    }

    private void runPromptMessages(List<Message> promptMessages, boolean skipInitialSteeringPoll) {
        runWithLifecycle(signal -> AgentLoop.runAgentLoop(
                promptMessages,
                new AgentContext(messages, tools),
                createLoopConfig(skipInitialSteeringPoll),
                signal,
                event -> processEvents(event, signal)));
    }

    private void runContinuation() {
        runWithLifecycle(signal -> AgentLoop.runAgentLoopContinue(
                new AgentContext(messages, tools),
                createLoopConfig(false),
                signal,
                event -> processEvents(event, signal)));
    }

    private AgentLoop.Config createLoopConfig(boolean skipInitialSteeringPoll) {
        AgentLoop.Config config = new AgentLoop.Config();
        config.model = model;
        config.thinkingLevel = thinkingLevel;
        config.streamFn = streamFn != null ? streamFn : ApiRouter.getStreamFn(model);
        config.apiKey = null;
        config.getApiKey = getApiKey;
        config.sessionId = sessionId;
        config.toolExecution = toolExecution;
        config.temperature = temperature;
        config.maxTokens = maxTokens;
        config.timeoutMs = timeoutMs;
        config.maxRetries = maxRetries;
        config.cacheRetention = cacheRetention;
        config.transformContext = transformContext;
        config.beforeToolCall = beforeToolCall;
        config.afterToolCall = afterToolCall;
        config.finishTurn = finishTurn;
        config.prepareRequest = prepareRequest;
        config.prepareNextTurn = prepareNextTurn;
        config.getSteeringMessages = () -> drainSteering(skipInitialSteeringPoll);
        config.getFollowUpMessages = this::drainFollowUp;
        return config;
    }

    private void runWithLifecycle(java.util.function.Function<CancellationToken, List<Message>> executor) {
        if (activeRun != null) {
            throw new IllegalStateException("Agent is already processing.");
        }
        Run run = new Run();
        activeRun = run;
        isStreaming = true;
        streamingMessage = null;
        errorMessage = null;
        try {
            executor.apply(run.signal);
        } catch (RuntimeException error) {
            handleRunFailure(error, run.signal.isCancelled());
        } finally {
            finishRun(run);
        }
    }

    private void handleRunFailure(RuntimeException error, boolean aborted) {
        Message.AssistantMessage failureMessage = new Message.AssistantMessage(
                model.api, model.provider, model.id, System.currentTimeMillis());
        failureMessage.content = List.of(new Content.TextContent(""));
        failureMessage.stopReason = aborted ? welsione.pi.sdk.ai.StopReason.ABORTED : welsione.pi.sdk.ai.StopReason.ERROR;
        failureMessage.errorMessage = error.getMessage() == null ? error.toString() : error.getMessage();
        CancellationToken signal = activeRun == null ? CancellationToken.never() : activeRun.signal;
        processEvents(new AgentEvent.MessageStart(failureMessage), signal);
        processEvents(new AgentEvent.MessageEnd(failureMessage), signal);
        processEvents(new AgentEvent.TurnEnd(failureMessage, List.of()), signal);
        processEvents(new AgentEvent.AgentEnd(List.of(failureMessage)), signal);
    }

    private void finishRun(Run run) {
        isStreaming = false;
        streamingMessage = null;
        pendingToolCalls.clear();
        if (activeRun == run) {
            activeRun = null;
        }
        run.promise.complete(null);
    }

    /** Reduce internal state for a loop event, then invoke listeners in subscription order. */
    private void processEvents(AgentEvent event, CancellationToken signal) {
        if (event instanceof AgentEvent.MessageStart e) {
            streamingMessage = e.message();
        } else if (event instanceof AgentEvent.MessageUpdate e) {
            streamingMessage = e.message();
        } else if (event instanceof AgentEvent.MessageEnd e) {
            streamingMessage = null;
            messages.add(e.message());
        } else if (event instanceof AgentEvent.ToolExecutionStart e) {
            pendingToolCalls.add(e.toolCallId());
        } else if (event instanceof AgentEvent.ToolExecutionEnd e) {
            pendingToolCalls.remove(e.toolCallId());
        } else if (event instanceof AgentEvent.TurnEnd e) {
            if (e.message() instanceof Message.AssistantMessage assistant && assistant.errorMessage != null) {
                errorMessage = assistant.errorMessage;
            }
        } else if (event instanceof AgentEvent.AgentEnd) {
            streamingMessage = null;
        }
        for (Listener listener : listeners) {
            listener.accept(event, signal);
        }
    }

    private static final ExecutorService EXECUTOR = Executors.newCachedThreadPool(runnable -> {
        Thread thread = new Thread(runnable, "pi-agent-run");
        thread.setDaemon(true);
        return thread;
    });
}