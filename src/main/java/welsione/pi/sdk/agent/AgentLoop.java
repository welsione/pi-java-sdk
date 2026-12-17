package welsione.pi.sdk.agent;

import com.fasterxml.jackson.databind.JsonNode;
import welsione.pi.sdk.ai.AssistantMessageEvent;
import welsione.pi.sdk.ai.Content;
import welsione.pi.sdk.ai.Message;
import welsione.pi.sdk.ai.Model;
import welsione.pi.sdk.ai.StopReason;
import welsione.pi.sdk.ai.StreamFn;
import welsione.pi.sdk.ai.StreamOptions;
import welsione.pi.sdk.ai.ThinkingLevel;
import welsione.pi.sdk.ai.Tool;
import welsione.pi.sdk.ai.ToolArgumentValidator;
import welsione.pi.sdk.ai.Transcript;
import welsione.pi.sdk.util.CancellationToken;
import welsione.pi.sdk.util.Json;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Consumer;

/**
 * The low-level agent loop, ported from pi-agent-core's {@code agent-loop.js}.
 *
 * <p>One loop invocation processes prompts, streams assistant responses, executes tool calls,
 * and drains steering/follow-up queues until the agent would stop. All events are delivered
 * through the {@code emit} callback on the loop's thread (or tool worker threads in parallel
 * mode, serialized by the loop).</p>
 */
public final class AgentLoop {

    /** Everything the loop needs for one run, the Java shape of pi's {@code AgentLoopConfig}. */
    public static final class Config {
        public Model model;
        public ThinkingLevel thinkingLevel = ThinkingLevel.OFF;
        public StreamFn streamFn;
        public String apiKey;
        public String sessionId;
        public ToolExecutionMode toolExecution = ToolExecutionMode.PARALLEL;
        public Double temperature;
        public Integer maxTokens;
        public Long timeoutMs;
        public Integer maxRetries;
        public String cacheRetention;
        public Map<ThinkingLevel, Integer> thinkingBudgets;
        public Map<String, String> extraHeaders;

        /** Transforms the context before conversion; must not throw (pi contract). */
        public java.util.function.Function<List<Message>, List<Message>> transformContext;
        /** Resolves an API key dynamically for each LLM call (expiring tokens). */
        public java.util.function.Function<String, String> getApiKey;

        public Hooks.BeforeToolCall beforeToolCall;
        public Hooks.AfterToolCall afterToolCall;
        public Hooks.FinishTurn finishTurn;
        public Hooks.PrepareRequest prepareRequest;
        public Hooks.PrepareNextTurn prepareNextTurn;

        /** Returns steering messages to inject mid-run; empty when none. */
        public java.util.function.Supplier<List<Message>> getSteeringMessages = List::of;
        /** Returns follow-up messages to process after the agent would stop. */
        public java.util.function.Supplier<List<Message>> getFollowUpMessages = List::of;
    }

    /** Serialized emit wrapper so parallel tool execution cannot interleave event delivery. */
    private static Consumer<AgentEvent> serializing(Consumer<AgentEvent> emit) {
        return event -> {
            synchronized (emit) {
                emit.accept(event);
            }
        };
    }

    /** Start a loop with new prompt messages. Returns the messages the loop produced. */
    public static List<Message> runAgentLoop(List<Message> prompts, AgentContext context, Config config,
                                             CancellationToken signal, Consumer<AgentEvent> emit) {
        Consumer<AgentEvent> safeEmit = serializing(emit);
        List<Message> initialMessages = declareToolChanges(context, prompts);
        List<Message> newMessages = new ArrayList<>(initialMessages);
        List<Message> contextMessages = new ArrayList<>(context.messages);
        contextMessages.addAll(initialMessages);
        AgentContext currentContext = new AgentContext(contextMessages, context.tools);

        safeEmit.accept(new AgentEvent.AgentStart());
        safeEmit.accept(new AgentEvent.TurnStart());
        for (Message message : initialMessages) {
            safeEmit.accept(new AgentEvent.MessageStart(message));
            safeEmit.accept(new AgentEvent.MessageEnd(message));
        }
        runLoop(currentContext, newMessages, config, signal, safeEmit);
        return newMessages;
    }

    /**
     * Continue a loop from the current context without adding a new message. The last message
     * must not be an assistant message (pi's contract).
     */
    public static List<Message> runAgentLoopContinue(AgentContext context, Config config,
                                                     CancellationToken signal, Consumer<AgentEvent> emit) {
        if (context.messages.isEmpty()) {
            throw new IllegalStateException("Cannot continue: no messages in context");
        }
        Message last = context.messages.get(context.messages.size() - 1);
        if (last instanceof Message.AssistantMessage) {
            throw new IllegalStateException("Cannot continue from message role: assistant");
        }
        Consumer<AgentEvent> safeEmit = serializing(emit);
        List<Message> newMessages = new ArrayList<>();
        AgentContext currentContext = new AgentContext(context.messages, context.tools);
        safeEmit.accept(new AgentEvent.AgentStart());
        safeEmit.accept(new AgentEvent.TurnStart());
        runLoop(currentContext, newMessages, config, signal, safeEmit);
        return newMessages;
    }

    /** Main loop logic shared by both entry points. */
    private static void runLoop(AgentContext currentContext, List<Message> newMessages, Config initialConfig,
                                CancellationToken signal, Consumer<AgentEvent> emit) {
        Config config = initialConfig;
        Hooks.TurnContext lastCompletedTurn = null;
        boolean explicitContinuation = false;

        List<Message> pendingMessages = safeGet(config.getSteeringMessages);
        outer:
        while (true) {
            boolean hasMoreToolCalls = true;
            inner:
            while (hasMoreToolCalls || !pendingMessages.isEmpty()) {
                List<Message> preparedMessages = new ArrayList<>();
                if (lastCompletedTurn != null) {
                    Hooks.TurnUpdate nextTurnSnapshot = config.prepareNextTurn == null ? null : config.prepareNextTurn.apply(lastCompletedTurn);
                    if (nextTurnSnapshot != null) {
                        if (nextTurnSnapshot.context != null) {
                            currentContext = new AgentContext(nextTurnSnapshot.context.messages, currentContext.tools);
                        }
                        preparedMessages.addAll(nextTurnSnapshot.messages == null ? List.of() : nextTurnSnapshot.messages);
                        if (nextTurnSnapshot.model != null) {
                            config.model = nextTurnSnapshot.model;
                        }
                        if (nextTurnSnapshot.thinkingLevel != null) {
                            config.thinkingLevel = nextTurnSnapshot.thinkingLevel;
                        }
                    }
                    if (pendingMessages.isEmpty()) {
                        pendingMessages = safeGet(config.getSteeringMessages);
                    }
                    emit.accept(new AgentEvent.TurnStart());
                }
                for (Message message : declareToolChanges(currentContext, concat(preparedMessages, pendingMessages))) {
                    emit.accept(new AgentEvent.MessageStart(message));
                    emit.accept(new AgentEvent.MessageEnd(message));
                    currentContext.messages.add(message);
                    newMessages.add(message);
                }
                pendingMessages = new ArrayList<>();
                signal.throwIfCancelled();

                if (config.prepareRequest != null) {
                    Hooks.RequestUpdate requestUpdate = config.prepareRequest.apply(
                            currentContext, config.model, config.thinkingLevel == null ? ThinkingLevel.OFF : config.thinkingLevel);
                    if (requestUpdate != null) {
                        if (requestUpdate.context != null) {
                            currentContext = new AgentContext(requestUpdate.context.messages, currentContext.tools);
                        }
                        if (requestUpdate.model != null) {
                            config.model = requestUpdate.model;
                        }
                        if (requestUpdate.thinkingLevel != null) {
                            config.thinkingLevel = requestUpdate.thinkingLevel;
                        }
                    }
                }

                Message.AssistantMessage message = streamAssistantResponse(currentContext, config, signal, emit);
                newMessages.add(message);
                if (message.stopReason == StopReason.ERROR || message.stopReason == StopReason.ABORTED) {
                    lastCompletedTurn = new Hooks.TurnContext(message, List.of(), currentContext, newMessages);
                    if (config.finishTurn != null) {
                        config.finishTurn.apply(lastCompletedTurn);
                    }
                    emit.accept(new AgentEvent.TurnEnd(message, List.of()));
                    emit.accept(new AgentEvent.AgentEnd(new ArrayList<>(newMessages)));
                    return;
                }

                List<Content.ToolCall> toolCalls = message.toolCalls();
                List<Message> toolResults = new ArrayList<>();
                hasMoreToolCalls = false;
                if (!toolCalls.isEmpty()) {
                    ToolBatch batch = message.stopReason == StopReason.LENGTH
                            ? failToolCallsFromTruncatedMessage(toolCalls, emit)
                            : executeToolCalls(currentContext, message, toolCalls, config, signal, emit);
                    toolResults.addAll(batch.messages);
                    hasMoreToolCalls = !batch.terminate;
                    for (Message result : toolResults) {
                        currentContext.messages.add(result);
                        newMessages.add(result);
                    }
                }

                lastCompletedTurn = new Hooks.TurnContext(message, toolResults, currentContext, newMessages);
                Hooks.TurnDecision decision = config.finishTurn == null ? null : config.finishTurn.apply(lastCompletedTurn);
                emit.accept(new AgentEvent.TurnEnd(message, toolResults));
                if (decision != null && "end".equals(decision.action())) {
                    emit.accept(new AgentEvent.AgentEnd(new ArrayList<>(newMessages)));
                    return;
                }
                explicitContinuation = decision != null && "continue".equals(decision.action());
                pendingMessages = safeGet(config.getSteeringMessages);
                if (hasMoreToolCalls || !pendingMessages.isEmpty()) {
                    explicitContinuation = false;
                }
            }
            // The agent would stop here. Check for follow-up messages.
            List<Message> followUpMessages = safeGet(config.getFollowUpMessages);
            if (!followUpMessages.isEmpty()) {
                explicitContinuation = false;
                pendingMessages = followUpMessages;
                continue;
            }
            if (explicitContinuation) {
                explicitContinuation = false;
                continue;
            }
            break;
        }
        emit.accept(new AgentEvent.AgentEnd(new ArrayList<>(newMessages)));
    }

    /**
     * Declare tool loadout changes to the model: the difference between the transcript's
     * declared tools and the executable set becomes a system message with
     * {@code toolsAdded}/{@code toolsRemoved} before the first non-system pending message.
     */
    static List<Message> declareToolChanges(AgentContext context, List<Message> pendingMessages) {
        int systemIndex = -1;
        for (int i = pendingMessages.size() - 1; i >= 0; i--) {
            if (pendingMessages.get(i) instanceof Message.SystemMessage) {
                systemIndex = i;
                break;
            }
        }
        Message.SystemMessage pending = systemIndex >= 0 ? (Message.SystemMessage) pendingMessages.get(systemIndex) : null;
        List<Message> baseline = new ArrayList<>(pendingMessages);
        if (pending != null) {
            Message.SystemMessage stripped = stripToolChanges(pending);
            baseline.set(systemIndex, stripped);
        }
        List<Message> allMessages = new ArrayList<>(context.messages);
        allMessages.addAll(baseline);
        List<Tool> declared = Transcript.getCurrentTools(allMessages);
        List<Tool> executable = context.tools.stream().map(AgentTool::toTool).toList();
        Transcript.ToolChanges changes = Transcript.getToolStateChanges(declared, executable);

        if (pending != null) {
            if (changes.isEmpty() && (pending.toolsAdded == null || pending.toolsAdded.isEmpty())
                    && (pending.toolsRemoved == null || pending.toolsRemoved.isEmpty())) {
                return pendingMessages;
            }
            Message.SystemMessage updated = stripToolChanges(pending);
            updated.toolsAdded = changes.toolsAdded().isEmpty() ? null : changes.toolsAdded();
            updated.toolsRemoved = changes.toolsRemoved().isEmpty() ? null : changes.toolsRemoved();
            List<Message> result = new ArrayList<>(baseline);
            result.set(systemIndex, updated);
            return result;
        }
        if (changes.isEmpty()) {
            return pendingMessages;
        }
        Message.SystemMessage update = new Message.SystemMessage("", System.currentTimeMillis());
        update.toolsAdded = changes.toolsAdded().isEmpty() ? null : changes.toolsAdded();
        update.toolsRemoved = changes.toolsRemoved().isEmpty() ? null : changes.toolsRemoved();
        int insertIndex = -1;
        for (int i = 0; i < pendingMessages.size(); i++) {
            if (!(pendingMessages.get(i) instanceof Message.SystemMessage)) {
                insertIndex = i;
                break;
            }
        }
        if (insertIndex == -1) {
            insertIndex = pendingMessages.size();
        }
        List<Message> result = new ArrayList<>(pendingMessages);
        result.add(insertIndex, update);
        return result;
    }

    private static Message.SystemMessage stripToolChanges(Message.SystemMessage message) {
        Message.SystemMessage copy = new Message.SystemMessage(
                message.content instanceof String s ? s : "", message.timestamp);
        copy.sections = message.sections == null ? null : new LinkedHashMap<>(message.sections);
        return copy;
    }

    /** Stream one assistant response; returns the finalized message. */
    private static Message.AssistantMessage streamAssistantResponse(AgentContext context, Config config,
                                                                    CancellationToken signal, Consumer<AgentEvent> emit) {
        List<Message> messages = context.messages;
        if (config.transformContext != null) {
            messages = config.transformContext.apply(messages);
        }
        String apiKey = config.apiKey;
        if (config.getApiKey != null) {
            String resolved = config.getApiKey.apply(config.model.provider);
            if (resolved != null && !resolved.isBlank()) {
                apiKey = resolved;
            }
        }

        StreamOptions options = StreamOptions.builder()
                .apiKey(apiKey)
                .reasoning(config.thinkingLevel)
                .temperature(config.temperature)
                .maxTokens(config.maxTokens)
                .sessionId(config.sessionId)
                .signal(signal)
                .timeoutMs(config.timeoutMs)
                .maxRetries(config.maxRetries)
                .cacheRetention(config.cacheRetention)
                .headers(config.extraHeaders)
                .build();
        if (config.thinkingBudgets != null) {
            for (Map.Entry<ThinkingLevel, Integer> entry : config.thinkingBudgets.entrySet()) {
                options.thinkingBudgets.put(entry.getKey(), entry.getValue());
            }
        }

        var response = config.streamFn.stream(config.model, messages, options);
        ThinkingLevel requestedLevel = config.thinkingLevel == null ? ThinkingLevel.OFF : config.thinkingLevel;

        final Message.AssistantMessage[] partialHolder = new Message.AssistantMessage[1];
        final boolean[] addedPartial = {false};
        Runnable unsubscribe = response.subscribe(event -> {
            if (event instanceof AssistantMessageEvent.Start start) {
                partialHolder[0] = start.partial();
                context.messages.add(start.partial());
                addedPartial[0] = true;
                emit.accept(new AgentEvent.MessageStart(start.partial()));
            } else if (event instanceof AssistantMessageEvent.TextStart e) {
                updatePartial(context, e, emit);
            } else if (event instanceof AssistantMessageEvent.TextDelta e) {
                updatePartial(context, e, emit);
            } else if (event instanceof AssistantMessageEvent.TextEnd e) {
                updatePartial(context, e, emit);
            } else if (event instanceof AssistantMessageEvent.ThinkingStart e) {
                updatePartial(context, e, emit);
            } else if (event instanceof AssistantMessageEvent.ThinkingDelta e) {
                updatePartial(context, e, emit);
            } else if (event instanceof AssistantMessageEvent.ThinkingEnd e) {
                updatePartial(context, e, emit);
            } else if (event instanceof AssistantMessageEvent.ToolcallStart e) {
                updatePartial(context, e, emit);
            } else if (event instanceof AssistantMessageEvent.ToolcallDelta e) {
                updatePartial(context, e, emit);
            } else if (event instanceof AssistantMessageEvent.ToolcallEnd e) {
                updatePartial(context, e, emit);
            }
            // Done/Error complete the result future; the loop reads it after awaitResult().
        });

        Message.AssistantMessage finalMessage;
        try {
            finalMessage = response.awaitResult();
        } finally {
            unsubscribe.run();
        }
        if (finalMessage == null) {
            finalMessage = partialHolder[0];
        }
        if (finalMessage == null) {
            throw new IllegalStateException("Stream ended without a final assistant message");
        }
        finalMessage.thinkingLevel = requestedLevel.wire();
        if (addedPartial[0] && !context.messages.isEmpty()) {
            context.messages.set(context.messages.size() - 1, finalMessage);
        } else {
            context.messages.add(finalMessage);
            emit.accept(new AgentEvent.MessageStart(finalMessage));
        }
        emit.accept(new AgentEvent.MessageEnd(finalMessage));
        return finalMessage;
    }

    private static void updatePartial(AgentContext context, AssistantMessageEvent event, Consumer<AgentEvent> emit) {
        Message.AssistantMessage partial = event.partial();
        if (!context.messages.isEmpty() && context.messages.get(context.messages.size() - 1) instanceof Message.AssistantMessage) {
            context.messages.set(context.messages.size() - 1, partial);
        }
        emit.accept(new AgentEvent.MessageUpdate(partial, event));
    }

    private static List<Message> safeGet(java.util.function.Supplier<List<Message>> supplier) {
        if (supplier == null) {
            return new ArrayList<>();
        }
        List<Message> messages = supplier.get();
        return messages == null ? new ArrayList<>() : new ArrayList<>(messages);
    }

    private static List<Message> concat(List<Message> a, List<Message> b) {
        List<Message> result = new ArrayList<>(a);
        result.addAll(b);
        return result;
    }

    /** One assistant message's tool batch outcome. */
    private record ToolBatch(List<Message> messages, boolean terminate) {
    }

    /** Fail all tool calls from a message truncated by the output token limit. */
    private static ToolBatch failToolCallsFromTruncatedMessage(List<Content.ToolCall> toolCalls, Consumer<AgentEvent> emit) {
        List<Message> messages = new ArrayList<>();
        for (Content.ToolCall toolCall : toolCalls) {
            emit.accept(new AgentEvent.ToolExecutionStart(toolCall.id, toolCall.name, toolCall.arguments));
            AgentToolResult result = AgentToolResult.error(
                    "Tool call \"" + toolCall.name + "\" was not executed: the response hit the output token limit, "
                            + "so its arguments may be truncated. Re-issue the tool call with complete arguments.");
            emit.accept(new AgentEvent.ToolExecutionEnd(toolCall.id, toolCall.name, result, true, null));
            Message.ToolResultMessage toolResultMessage = createToolResultMessage(toolCall, result, true, null);
            emitMessagePair(toolResultMessage, emit);
            messages.add(toolResultMessage);
        }
        return new ToolBatch(messages, false);
    }

    /** Execute one assistant message's tool calls according to the configured mode. */
    private static ToolBatch executeToolCalls(AgentContext context, Message.AssistantMessage assistantMessage,
                                              List<Content.ToolCall> toolCalls, Config config,
                                              CancellationToken signal, Consumer<AgentEvent> emit) {
        boolean hasSequentialTool = toolCalls.stream().anyMatch(toolCall -> {
            AgentTool tool = findTool(context, toolCall.name);
            return tool != null && tool.executionMode() == ToolExecutionMode.SEQUENTIAL;
        });
        if (config.toolExecution == ToolExecutionMode.SEQUENTIAL || hasSequentialTool) {
            return executeToolCallsSequential(context, assistantMessage, toolCalls, config, signal, emit);
        }
        return executeToolCallsParallel(context, assistantMessage, toolCalls, config, signal, emit);
    }

    private static ToolBatch executeToolCallsSequential(AgentContext context, Message.AssistantMessage assistantMessage,
                                                        List<Content.ToolCall> toolCalls, Config config,
                                                        CancellationToken signal, Consumer<AgentEvent> emit) {
        List<FinalizedCall> finalizedCalls = new ArrayList<>();
        List<Message> messages = new ArrayList<>();
        for (Content.ToolCall toolCall : toolCalls) {
            emit.accept(new AgentEvent.ToolExecutionStart(toolCall.id, toolCall.name, toolCall.arguments));
            PreparedCall preparation = prepareToolCall(context, assistantMessage, toolCall, config, signal);
            FinalizedCall finalized;
            if (preparation.immediate != null) {
                finalized = new FinalizedCall(toolCall, preparation.immediate, preparation.immediateError, null);
            } else {
                FinalizedCall executed = executePreparedToolCall(preparation, signal, partial ->
                        emit.accept(new AgentEvent.ToolExecutionUpdate(toolCall.id, toolCall.name, toolCall.arguments, partial)));
                finalized = finalizeExecutedToolCall(context, assistantMessage, preparation, executed, config, signal);
            }
            emit.accept(new AgentEvent.ToolExecutionEnd(finalized.toolCall.id, finalized.toolCall.name,
                    finalized.result, finalized.isError, finalized.durationMs()));
            Message.ToolResultMessage toolResultMessage = createToolResultMessage(finalized.toolCall, finalized.result,
                    finalized.isError, finalized.durationMs());
            emitMessagePair(toolResultMessage, emit);
            finalizedCalls.add(finalized);
            messages.add(toolResultMessage);
        }
        return new ToolBatch(messages, shouldTerminateToolBatch(finalizedCalls));
    }

    private static final ExecutorService TOOL_EXECUTOR = Executors.newCachedThreadPool(runnable -> {
        Thread thread = new Thread(runnable, "pi-tool-exec");
        thread.setDaemon(true);
        return thread;
    });

    private static ToolBatch executeToolCallsParallel(AgentContext context, Message.AssistantMessage assistantMessage,
                                                      List<Content.ToolCall> toolCalls, Config config,
                                                      CancellationToken signal, Consumer<AgentEvent> emit) {
        List<FinalizedCall> immediate = new ArrayList<>();
        List<Future<FinalizedCall>> futures = new ArrayList<>();
        List<Content.ToolCall> deferredCalls = new ArrayList<>();
        for (Content.ToolCall toolCall : toolCalls) {
            emit.accept(new AgentEvent.ToolExecutionStart(toolCall.id, toolCall.name, toolCall.arguments));
            PreparedCall preparation = prepareToolCall(context, assistantMessage, toolCall, config, signal);
            if (preparation.immediate != null) {
                FinalizedCall finalized = new FinalizedCall(toolCall, preparation.immediate, preparation.immediateError, null);
                emit.accept(new AgentEvent.ToolExecutionEnd(finalized.toolCall.id, finalized.toolCall.name,
                        finalized.result, finalized.isError, finalized.durationMs()));
                immediate.add(finalized);
                continue;
            }
            deferredCalls.add(toolCall);
            futures.add(TOOL_EXECUTOR.submit(() -> {
                if (signal.isCancelled()) {
                    FinalizedCall finalized = new FinalizedCall(toolCall, AgentToolResult.error("Operation aborted"), true, null);
                    emit.accept(new AgentEvent.ToolExecutionEnd(finalized.toolCall.id, finalized.toolCall.name,
                            finalized.result, finalized.isError, finalized.durationMs()));
                    return finalized;
                }
                FinalizedCall executed = executePreparedToolCall(preparation, signal, partial ->
                        emit.accept(new AgentEvent.ToolExecutionUpdate(toolCall.id, toolCall.name, toolCall.arguments, partial)));
                FinalizedCall finalized = finalizeExecutedToolCall(context, assistantMessage, preparation, executed, config, signal);
                emit.accept(new AgentEvent.ToolExecutionEnd(finalized.toolCall.id, finalized.toolCall.name,
                        finalized.result, finalized.isError, finalized.durationMs()));
                return finalized;
            }));
        }
        List<FinalizedCall> ordered = new ArrayList<>(immediate);
        for (Future<FinalizedCall> future : futures) {
            try {
                ordered.add(future.get());
            } catch (Exception e) {
                throw new RuntimeException("Tool execution failed", e);
            }
        }
        // Tool-result messages are emitted later in assistant source order.
        List<Message> messages = new ArrayList<>();
        int immediateIndex = 0;
        int deferredIndex = 0;
        for (Content.ToolCall toolCall : toolCalls) {
            FinalizedCall finalized;
            boolean isImmediateCall = immediate.stream().anyMatch(call -> call.toolCall == toolCall);
            if (isImmediateCall) {
                finalized = immediate.get(immediateIndex++);
            } else {
                finalized = ordered.get(immediate.size() + deferredIndex++);
            }
            Message.ToolResultMessage toolResultMessage = createToolResultMessage(finalized.toolCall, finalized.result,
                    finalized.isError, finalized.durationMs());
            emitMessagePair(toolResultMessage, emit);
            messages.add(toolResultMessage);
        }
        return new ToolBatch(messages, shouldTerminateToolBatch(ordered));
    }

    private static boolean shouldTerminateToolBatch(List<FinalizedCall> finalizedCalls) {
        return !finalizedCalls.isEmpty() && finalizedCalls.stream().allMatch(call -> call.result.terminate);
    }

    /** Prepared or immediately-resolved tool call. */
    private static final class PreparedCall {
        Content.ToolCall toolCall;
        AgentTool tool;
        JsonNode args;
        AgentToolResult immediate;
        boolean immediateError;
    }

    private static PreparedCall prepareToolCall(AgentContext context, Message.AssistantMessage assistantMessage,
                                                Content.ToolCall toolCall, Config config, CancellationToken signal) {
        PreparedCall prepared = new PreparedCall();
        prepared.toolCall = toolCall;
        if (signal.isCancelled()) {
            prepared.immediate = AgentToolResult.error("Operation aborted");
            prepared.immediateError = true;
            return prepared;
        }
        AgentTool tool = findTool(context, toolCall.name);
        if (tool == null) {
            prepared.immediate = AgentToolResult.error("Tool " + toolCall.name + " not found");
            prepared.immediateError = true;
            return prepared;
        }
        prepared.tool = tool;
        try {
            JsonNode preparedArgs = tool.prepareArguments(toolCall.arguments);
            JsonNode validatedArgs = ToolArgumentValidator.validateToolArguments(tool.name(), tool.parameters(), withArguments(toolCall, preparedArgs));
            prepared.args = validatedArgs;
            if (config.beforeToolCall != null) {
                Hooks.BeforeToolCallResult beforeResult = config.beforeToolCall.apply(
                        new Hooks.BeforeToolCallContext(assistantMessage, toolCall, validatedArgs, context));
                if (signal.isCancelled()) {
                    prepared.immediate = AgentToolResult.error("Operation aborted");
                    prepared.immediateError = true;
                    return prepared;
                }
                if (beforeResult != null && Boolean.TRUE.equals(beforeResult.block())) {
                    AgentToolResult result = AgentToolResult.error(
                            beforeResult.reason() == null ? "Tool execution was blocked" : beforeResult.reason());
                    if (Boolean.TRUE.equals(beforeResult.terminate())) {
                        result.terminate = true;
                    }
                    prepared.immediate = result;
                    prepared.immediateError = true;
                    return prepared;
                }
            }
            return prepared;
        } catch (RuntimeException error) {
            prepared.immediate = AgentToolResult.error(error.getMessage() == null ? error.toString() : error.getMessage());
            prepared.immediateError = true;
            return prepared;
        }
    }

    private static Content.ToolCall withArguments(Content.ToolCall original, JsonNode args) {
        Content.ToolCall copy = new Content.ToolCall(original.id, original.name, args);
        copy.argumentsError = original.argumentsError;
        return copy;
    }

    /** One executed tool call before {@code afterToolCall} overrides. */
    private record ExecutedCall(AgentToolResult result, boolean isError, Long durationMs) {
    }

    private static FinalizedCall executePreparedToolCall(PreparedCall prepared, CancellationToken signal,
                                                         java.util.function.Consumer<AgentToolResult> onUpdate) {
        long startedAt = System.nanoTime();
        try {
            AgentToolResult result = prepared.tool.execute(prepared.toolCall.id, prepared.args, signal, onUpdate);
            long durationMs = Math.round((System.nanoTime() - startedAt) / 1_000_000.0);
            return new FinalizedCall(prepared.toolCall, result, result.isError, durationMs);
        } catch (RuntimeException error) {
            long durationMs = Math.round((System.nanoTime() - startedAt) / 1_000_000.0);
            return new FinalizedCall(prepared.toolCall,
                    AgentToolResult.error(error.getMessage() == null ? error.toString() : error.getMessage()),
                    true, durationMs);
        }
    }

    /** A tool call fully processed through hooks. */
    private record FinalizedCall(Content.ToolCall toolCall, AgentToolResult result, boolean isError, Long durationMs) {
    }

    private static FinalizedCall finalizeExecutedToolCall(AgentContext context, Message.AssistantMessage assistantMessage,
                                                          PreparedCall prepared, FinalizedCall executed, Config config,
                                                          CancellationToken signal) {
        AgentToolResult result = executed.result();
        boolean isError = executed.isError();
        if (config.afterToolCall != null) {
            try {
                Hooks.AfterToolCallResult afterResult = config.afterToolCall.apply(new Hooks.AfterToolCallContext(
                        assistantMessage, prepared.toolCall, prepared.args, result, isError, context));
                if (afterResult != null) {
                    if (afterResult.content != null) {
                        result.content = afterResult.content;
                    }
                    if (afterResult.details != null) {
                        result.details = afterResult.details;
                    }
                    if (afterResult.usage != null) {
                        result.usage = afterResult.usage;
                    }
                    if (afterResult.terminate != null) {
                        result.terminate = afterResult.terminate;
                    }
                    if (afterResult.structuredContent != null) {
                        result.structuredContent = afterResult.structuredContent;
                    } else if (afterResult.content != null) {
                        result.structuredContent = null;
                    }
                    if (afterResult.isError != null) {
                        isError = afterResult.isError;
                    }
                }
            } catch (RuntimeException error) {
                result = AgentToolResult.error(error.getMessage() == null ? error.toString() : error.getMessage());
                isError = true;
            }
        }
        return new FinalizedCall(prepared.toolCall, result, isError, executed.durationMs());
    }

    private static AgentTool findTool(AgentContext context, String name) {
        for (AgentTool tool : context.tools) {
            if (tool.name().equals(name)) {
                return tool;
            }
        }
        return null;
    }

    private static Message.ToolResultMessage createToolResultMessage(Content.ToolCall toolCall, AgentToolResult result,
                                                                     boolean isError, Long durationMs) {
        Message.ToolResultMessage message = new Message.ToolResultMessage();
        message.toolCallId = toolCall.id;
        message.toolName = toolCall.name;
        message.content = result.content == null ? List.of() : result.content;
        message.details = result.details;
        message.usage = result.usage;
        message.isError = isError;
        message.durationMs = durationMs;
        message.timestamp = System.currentTimeMillis();
        return message;
    }

    private static void emitMessagePair(Message message, Consumer<AgentEvent> emit) {
        emit.accept(new AgentEvent.MessageStart(message));
        emit.accept(new AgentEvent.MessageEnd(message));
    }
}