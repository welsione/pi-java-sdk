package welsione.pi.sdk.ai;

import com.fasterxml.jackson.databind.JsonNode;
import welsione.pi.sdk.ai.api.ApiRouter;
import welsione.pi.sdk.util.Json;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/** Faux provider utilities for deterministic tests, ported from pi-ai's {@code providers/faux.ts}. */
public final class Faux {
    private static final String DEFAULT_API = "faux";
    private static final String DEFAULT_PROVIDER = "faux";
    private static final String DEFAULT_MODEL_ID = "faux-1";
    private static final String DEFAULT_MODEL_NAME = "Faux Model";
    private static final String DEFAULT_BASE_URL = "http://localhost:0";
    private static final int DEFAULT_MIN_TOKEN_SIZE = 3;
    private static final int DEFAULT_MAX_TOKEN_SIZE = 5;
    private static final ExecutorService EXECUTOR = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "pi-faux-provider");
        t.setDaemon(true);
        return t;
    });

    private Faux() {
    }

    public static final class ModelDefinition {
        public String id;
        public String name;
        public Boolean reasoning;
        public List<String> input;
        public Map<String, Object> inputLimits;
        public Model.ModelCost cost;
        public Integer contextWindow;
        public Integer maxTokens;
        public Integer rank;
        public String label;

        public ModelDefinition id(String value) { id = value; return this; }
        public ModelDefinition name(String value) { name = value; return this; }
        public ModelDefinition reasoning(boolean value) { reasoning = value; return this; }
        public ModelDefinition input(List<String> value) { input = value; return this; }
        public ModelDefinition contextWindow(int value) { contextWindow = value; return this; }
        public ModelDefinition maxTokens(int value) { maxTokens = value; return this; }
    }

    public static final class DeferredOptions {
        public int pendingFetches;
        public Long pollAfterMs;
    }

    public static final class Options {
        public String api;
        public String provider;
        public List<ModelDefinition> models;
        public DeferredOptions deferred;
        public Double tokensPerSecond;
        public Integer tokenMin;
        public Integer tokenMax;

        public Options api(String value) { api = value; return this; }
        public Options provider(String value) { provider = value; return this; }
        public Options models(List<ModelDefinition> value) { models = value; return this; }
        public Options deferred(DeferredOptions value) { deferred = value; return this; }
        public Options tokensPerSecond(double value) { tokensPerSecond = value; return this; }
        public Options tokenSize(int min, int max) { tokenMin = min; tokenMax = max; return this; }
    }

    public record State(int callCount, int deferredFetchCount, List<DeferredHandle> cancelledDeferred) {
        public static final class Mutable {
            public int callCount;
            public int deferredFetchCount;
            public final List<DeferredHandle> cancelledDeferred = new ArrayList<>();
        }
    }

    @FunctionalInterface
    public interface ResponseStep {
        Message.AssistantMessage produce(List<Message> context, StreamOptions options, State.Mutable state,
                                         Model model) throws Exception;
    }

    public static Content.TextContent fauxText(String text) {
        return new Content.TextContent(text);
    }

    public static Content.ThinkingContent fauxThinking(String thinking) {
        return new Content.ThinkingContent(thinking);
    }

    public static Content.ToolCall fauxToolCall(String name, Object arguments, String id) {
        JsonNode node = arguments instanceof JsonNode json ? json : Json.valueToNode(arguments);
        return new Content.ToolCall(id != null ? id : randomId("tool"), name, node);
    }

    public static Content.ToolCall fauxToolCall(String name, Object arguments) {
        return fauxToolCall(name, arguments, null);
    }

    public static final class MessageOptions {
        public StopReason stopReason;
        public DeferredHandle deferred;
        public String errorMessage;
        public String responseId;
        public Long timestamp;

        public MessageOptions stopReason(StopReason value) { stopReason = value; return this; }
        public MessageOptions deferred(DeferredHandle value) { deferred = value; return this; }
        public MessageOptions errorMessage(String value) { errorMessage = value; return this; }
        public MessageOptions responseId(String value) { responseId = value; return this; }
        public MessageOptions timestamp(long value) { timestamp = value; return this; }
    }

    public static Message.AssistantMessage fauxAssistantMessage(Object content, MessageOptions options) {
        Message.AssistantMessage message = new Message.AssistantMessage(DEFAULT_API, DEFAULT_PROVIDER,
                DEFAULT_MODEL_ID, options != null && options.timestamp != null ? options.timestamp : System.currentTimeMillis());
        List<Content> blocks = new ArrayList<>();
        if (content instanceof String text) {
            blocks.add(fauxText(text));
        } else if (content instanceof Content block) {
            blocks.add(block);
        } else if (content instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Content block) blocks.add(block);
            }
        }
        message.content = blocks;
        message.usage = Usage.empty();
        message.stopReason = options != null && options.stopReason != null ? options.stopReason : StopReason.STOP;
        if (options != null) {
            message.deferred = options.deferred;
            message.errorMessage = options.errorMessage;
            message.responseId = options.responseId;
        }
        return message;
    }

    public static Message.AssistantMessage fauxAssistantMessage(Object content) {
        return fauxAssistantMessage(content, null);
    }

    private record PendingDeferred(DeferredHandle handle, ResponseStep step, List<Message> context,
                                   StreamOptions options, Model model, int pendingFetches, boolean[] cancelled,
                                   Message.AssistantMessage finalResponse) {
    }

    /** Core implementation with scripted responses and optional deferred behavior. */
    public static final class Core implements StreamFn, ApiRouter.DeferredOperations {
        public final String api;
        public final String provider;
        public final List<Model> models;
        public final State.Mutable state = new State.Mutable();
        private final Options options;
        private final int minTokenSize;
        private final int maxTokenSize;
        private final Map<String, String> promptCache = new LinkedHashMap<>();
        private final Map<String, PendingDeferred> deferredResponses = new LinkedHashMap<>();
        private final Random random = new Random(0);
        private List<ResponseStep> pendingResponses = new ArrayList<>();

        Core(Options opts) {
            this.options = opts == null ? new Options() : opts;
            this.api = this.options.api != null ? this.options.api : DEFAULT_API;
            this.provider = this.options.provider != null ? this.options.provider : DEFAULT_PROVIDER;
            int requestedMin = this.options.tokenMin != null ? this.options.tokenMin : DEFAULT_MIN_TOKEN_SIZE;
            int requestedMax = this.options.tokenMax != null ? this.options.tokenMax : DEFAULT_MAX_TOKEN_SIZE;
            this.minTokenSize = Math.max(1, Math.min(requestedMin, requestedMax));
            this.maxTokenSize = Math.max(this.minTokenSize, requestedMax);
            List<ModelDefinition> definitions = this.options.models;
            if (definitions == null || definitions.isEmpty()) {
                ModelDefinition def = new ModelDefinition();
                def.id = DEFAULT_MODEL_ID;
                def.name = DEFAULT_MODEL_NAME;
                def.reasoning = false;
                def.input = List.of("text", "image");
                def.cost = new Model.ModelCost(0, 0, 0, 0);
                def.contextWindow = 128000;
                def.maxTokens = 16384;
                definitions = List.of(def);
            }
            List<Model> built = new ArrayList<>();
            for (ModelDefinition def : definitions) {
                Model model = new Model();
                model.id = def.id == null ? DEFAULT_MODEL_ID : def.id;
                model.name = def.name != null ? def.name : model.id;
                model.api = api;
                model.provider = provider;
                model.baseUrl = DEFAULT_BASE_URL;
                model.reasoning = def.reasoning != null && def.reasoning;
                model.input = def.input != null ? def.input : List.of("text", "image");
                model.inputLimits = def.inputLimits;
                model.cost = def.cost != null ? def.cost : new Model.ModelCost(0, 0, 0, 0);
                model.contextWindow = def.contextWindow != null ? def.contextWindow : 128000;
                model.maxTokens = def.maxTokens != null ? def.maxTokens : 16384;
                model.rank = def.rank;
                model.label = def.label;
                built.add(model);
            }
            this.models = List.copyOf(built);
        }

        public Model getModel() {
            return models.get(0);
        }

        public Model getModel(String modelId) {
            if (modelId == null) return getModel();
            for (Model model : models) if (modelId.equals(model.id)) return model;
            return null;
        }

        public void setResponses(List<ResponseStep> responses) {
            pendingResponses = new ArrayList<>(responses == null ? List.of() : responses);
        }

        public void setMessages(List<Message.AssistantMessage> messages) {
            List<ResponseStep> steps = new ArrayList<>();
            if (messages != null) {
                for (Message.AssistantMessage m : messages) steps.add((c, o, s, model) -> m);
            }
            setResponses(steps);
        }

        public void appendResponses(List<ResponseStep> responses) {
            if (responses != null) pendingResponses.addAll(responses);
        }

        public int getPendingResponseCount() {
            return pendingResponses.size();
        }

        /** Register this faux provider into Models and ApiRouter; returns this core. */
        public Core register() {
            Models.ProviderConfig config = new Models.ProviderConfig();
            config.api = api;
            config.baseUrl = DEFAULT_BASE_URL;
            config.apiKey = "faux";
            Models.registerProvider(provider, config, models);
            ApiRouter.register(api, this, this);
            return this;
        }

        public void unregister() {
            Models.unregisterProvider(provider);
            ApiRouter.unregister(api);
        }

        @Override
        public AssistantMessageEventStream stream(Model model, List<Message> context, StreamOptions streamOptions) {
            AssistantMessageEventStream outer = new AssistantMessageEventStream();
            ResponseStep step;
            synchronized (this) {
                state.callCount++;
                step = pendingResponses.isEmpty() ? null : pendingResponses.remove(0);
            }
            StreamOptions opts = streamOptions == null ? StreamOptions.defaults() : streamOptions;
            EXECUTOR.execute(() -> {
                try {
                    if (step == null) {
                        Message.AssistantMessage message = errorMessage(new IllegalStateException("No more faux responses queued"),
                                model.api, model.provider, model.id);
                        message = withUsageEstimate(message, context, opts);
                        outer.push(new AssistantMessageEvent.Error(StopReason.ERROR, message));
                        outer.end(message);
                        return;
                    }
                    if (opts.deferred != null && !Boolean.FALSE.equals(opts.deferred)) {
                        DeferredHandle handle = new DeferredHandle();
                        handle.provider = model.provider;
                        handle.modelId = model.id;
                        handle.api = model.api;
                        handle.id = randomId("deferred");
                        if (options.deferred != null && options.deferred.pollAfterMs != null) {
                            handle.pollAfterMs = options.deferred.pollAfterMs;
                        }
                        int pendingFetches = options.deferred == null ? 0 : Math.max(0, options.deferred.pendingFetches);
                        PendingDeferred entry = new PendingDeferred(handle, step, List.copyOf(context), opts, model,
                                pendingFetches, new boolean[]{false}, null);
                        synchronized (this) {
                            deferredResponses.put(handle.id, entry);
                        }
                        streamWithDeltas(outer, deferredMessage(model, handle), opts.signal);
                        return;
                    }
                    Message.AssistantMessage message = cloneMessage(step.produce(context, opts, state, model),
                            model.api, model.provider, model.id);
                    message = withUsageEstimate(message, context, opts);
                    streamWithDeltas(outer, message, opts.signal);
                } catch (Exception error) {
                    Message.AssistantMessage message = errorMessage(error, model.api, model.provider, model.id);
                    outer.push(new AssistantMessageEvent.Error(StopReason.ERROR, message));
                    outer.end(message);
                }
            });
            return outer;
        }

        @Override
        public AssistantMessageEventStream fetchDeferred(Model model, DeferredHandle handle, StreamOptions fetchOptions) {
            AssistantMessageEventStream outer = new AssistantMessageEventStream();
            synchronized (this) {
                state.deferredFetchCount++;
            }
            StreamOptions opts = fetchOptions == null ? StreamOptions.defaults() : fetchOptions;
            EXECUTOR.execute(() -> {
                try {
                    PendingDeferred entry;
                    synchronized (this) {
                        entry = deferredResponses.get(handle.id);
                    }
                    if (entry == null || !entry.handle.provider.equals(handle.provider)
                            || !entry.handle.modelId.equals(handle.modelId)
                            || !entry.handle.api.equals(handle.api)) {
                        throw new IllegalArgumentException("Unknown faux deferred response: " + handle.id);
                    }
                    if (entry.cancelled[0]) {
                        throw new IllegalStateException("Faux deferred response was cancelled: " + handle.id);
                    }
                    if (entry.pendingFetches > 0) {
                        PendingDeferred next = new PendingDeferred(entry.handle, entry.step, entry.context,
                                entry.options, entry.model, entry.pendingFetches - 1, entry.cancelled, entry.finalResponse);
                        synchronized (this) {
                            deferredResponses.put(handle.id, next);
                        }
                        streamWithDeltas(outer, deferredMessage(model, entry.handle), opts.signal);
                        return;
                    }
                    Message.AssistantMessage finalMessage = entry.finalResponse;
                    if (finalMessage == null) {
                        try {
                            finalMessage = cloneMessage(entry.step.produce(entry.context,
                                    submissionOptions(entry.options), state, entry.model),
                                    model.api, model.provider, entry.model.id);
                            finalMessage = withUsageEstimate(finalMessage, entry.context, submissionOptions(entry.options));
                        } catch (Exception error) {
                            finalMessage = errorMessage(error, model.api, model.provider, entry.model.id);
                        }
                        synchronized (this) {
                            deferredResponses.put(handle.id, new PendingDeferred(entry.handle, entry.step,
                                    entry.context, entry.options, entry.model, entry.pendingFetches,
                                    entry.cancelled, finalMessage));
                        }
                    }
                    streamWithDeltas(outer, finalMessage, opts.signal);
                } catch (Exception error) {
                    Message.AssistantMessage message = errorMessage(error, model.api, model.provider, model.id);
                    outer.push(new AssistantMessageEvent.Error(StopReason.ERROR, message));
                    outer.end(message);
                }
            });
            return outer;
        }

        @Override
        public void cancelDeferred(Model model, DeferredHandle handle, StreamOptions cancelOptions) {
            DeferredHandle copy = copyHandle(handle);
            synchronized (this) {
                state.cancelledDeferred.add(copy);
                PendingDeferred entry = deferredResponses.get(handle.id);
                if (entry != null) entry.cancelled[0] = true;
            }
        }

        private StreamOptions submissionOptions(StreamOptions original) {
            StreamOptions.Builder builder = StreamOptions.builder();
            if (original != null) {
                builder.apiKey(original.apiKey).temperature(original.temperature).maxTokens(original.maxTokens)
                        .reasoning(original.reasoning).toolChoice(original.toolChoice).sessionId(original.sessionId)
                        .timeoutMs(original.timeoutMs).maxRetries(original.maxRetries)
                        .cacheRetention(original.cacheRetention).transport(original.transport);
                if (original.headers != null) builder.headers(original.headers);
                if (original.env != null) builder.env = new LinkedHashMap<>(original.env);
                if (original.thinkingBudgets != null) builder.thinkingBudgets = new LinkedHashMap<>(original.thinkingBudgets);
                if (original.websocketConnectTimeoutMs != null) builder.websocketConnectTimeoutMs = original.websocketConnectTimeoutMs;
            }
            return builder.build();
        }

        private Message.AssistantMessage withUsageEstimate(Message.AssistantMessage message, List<Message> context,
                                                           StreamOptions streamOptions) {
            List<String> promptParts = new ArrayList<>();
            for (Message m : context) {
                String text = "system".equals(m.role())
                        ? Transcript.getSystemMessageText((Message.SystemMessage) m)
                        : m instanceof Message.UserMessage u ? Content.contentText(u.content)
                        : m instanceof Message.AssistantMessage a ? Content.contentText(a.content)
                        : m instanceof Message.ToolResultMessage t ? t.toolName + "\n" + Content.contentText(t.content)
                        : Content.contentText(m.toString());
                promptParts.add(m.role() + ":" + (text == null ? "" : text));
            }
            String fullPrompt = String.join("\n\n", promptParts);
            int promptLength = fullPrompt.length();
            int promptTokens = (int) Math.ceil(promptLength / 4.0);
            String contentText = message.content == null ? "" : message.content.stream().map(block -> {
                if (block instanceof Content.TextContent t) return t.text == null ? "" : t.text;
                if (block instanceof Content.ThinkingContent t) return t.thinking == null ? "" : t.thinking;
                if (block instanceof Content.ToolCall t) return t.name + ":" + t.arguments;
                return "";
            }).reduce("", (a, b) -> a.isEmpty() ? b : a + "\n" + b);
            long outputTokens = (long) Math.ceil(contentText.length() / 4.0);
            long input = promptTokens;
            long cacheRead = 0;
            long cacheWrite = 0;
            String sessionId = streamOptions == null ? null : streamOptions.sessionId;
            if (sessionId != null && !"none".equals(streamOptions.cacheRetention)) {
                String prompt = fullPrompt;
                String previous = promptCache.get(sessionId);
                if (previous != null) {
                    int common = 0;
                    int limit = Math.min(previous.length(), prompt.length());
                    while (common < limit && previous.charAt(common) == prompt.charAt(common)) common++;
                    cacheRead = (long) Math.ceil(common / 4.0);
                    cacheWrite = Math.max(0, promptTokens - cacheRead);
                } else {
                    cacheWrite = promptTokens;
                }
                input = 0;
                promptCache.put(sessionId, prompt);
            }
            Usage usage = new Usage(input, outputTokens, cacheRead, cacheWrite);
            usage.totalTokens = usage.input + usage.output + usage.cacheRead + usage.cacheWrite;
            message.usage = usage;
            return message;
        }

        private void streamWithDeltas(AssistantMessageEventStream stream, Message.AssistantMessage message,
                                      welsione.pi.sdk.util.CancellationToken signal) throws InterruptedException {
            Message.AssistantMessage partial = cloneMessage(message, message.api, message.provider, message.model);
            partial.content = new ArrayList<>();
            partial.stopReason = StopReason.PENDING;
            if (signal != null && signal.isCancelled()) {
                Message.AssistantMessage aborted = abortedMessage(partial);
                stream.push(new AssistantMessageEvent.Error(StopReason.ABORTED, aborted));
                stream.end(aborted);
                return;
            }
            stream.push(new AssistantMessageEvent.Start(partial));
            for (int index = 0; index < message.content.size(); index++) {
                if (signal != null && signal.isCancelled()) {
                    Message.AssistantMessage aborted = abortedMessage(partial);
                    stream.push(new AssistantMessageEvent.Error(StopReason.ABORTED, aborted));
                    stream.end(aborted);
                    return;
                }
                Content block = message.content.get(index);
                if (block instanceof Content.ThinkingContent thinking) {
                    Content.ThinkingContent live = new Content.ThinkingContent("");
                    partial.content.add(live);
                    stream.push(new AssistantMessageEvent.ThinkingStart(index, partial));
                    for (String chunk : splitStringByTokenSize(thinking.thinking == null ? "" : thinking.thinking)) {
                        scheduleChunk(chunk);
                        if (signal != null && signal.isCancelled()) {
                            Message.AssistantMessage aborted = abortedMessage(partial);
                            stream.push(new AssistantMessageEvent.Error(StopReason.ABORTED, aborted));
                            stream.end(aborted);
                            return;
                        }
                        live.thinking += chunk;
                        stream.push(new AssistantMessageEvent.ThinkingDelta(index, chunk, partial));
                    }
                    stream.push(new AssistantMessageEvent.ThinkingEnd(index, thinking.thinking == null ? "" : thinking.thinking, partial));
                    continue;
                }
                if (block instanceof Content.TextContent text) {
                    Content.TextContent live = new Content.TextContent("");
                    partial.content.add(live);
                    stream.push(new AssistantMessageEvent.TextStart(index, partial));
                    for (String chunk : splitStringByTokenSize(text.text == null ? "" : text.text)) {
                        scheduleChunk(chunk);
                        if (signal != null && signal.isCancelled()) {
                            Message.AssistantMessage aborted = abortedMessage(partial);
                            stream.push(new AssistantMessageEvent.Error(StopReason.ABORTED, aborted));
                            stream.end(aborted);
                            return;
                        }
                        live.text += chunk;
                        stream.push(new AssistantMessageEvent.TextDelta(index, chunk, partial));
                    }
                    stream.push(new AssistantMessageEvent.TextEnd(index, text.text == null ? "" : text.text, partial));
                    continue;
                }
                if (block instanceof Content.ToolCall toolCall) {
                    Content.ToolCall live = new Content.ToolCall(toolCall.id, toolCall.name, Json.MAPPER.createObjectNode());
                    partial.content.add(live);
                    stream.push(new AssistantMessageEvent.ToolcallStart(index, partial));
                    ToolCallArgumentsStream argsStream = new ToolCallArgumentsStream();
                    String rawArgs = toolCall.arguments == null ? "{}" : toolCall.arguments.toString();
                    for (String chunk : splitStringByTokenSize(rawArgs)) {
                        scheduleChunk(chunk);
                        if (signal != null && signal.isCancelled()) {
                            Message.AssistantMessage aborted = abortedMessage(partial);
                            stream.push(new AssistantMessageEvent.Error(StopReason.ABORTED, aborted));
                            stream.end(aborted);
                            return;
                        }
                        live.arguments = argsStream.append(chunk);
                        stream.push(new AssistantMessageEvent.ToolcallDelta(index, chunk, partial));
                    }
                    live.arguments = toolCall.arguments == null ? Json.MAPPER.createObjectNode() : toolCall.arguments;
                    stream.push(new AssistantMessageEvent.ToolcallEnd(index,
                            new Content.ToolCall(toolCall.id, toolCall.name, live.arguments), partial));
                }
            }
            if (message.stopReason == StopReason.PENDING) {
                throw new IllegalStateException("Faux response ended without a stop reason");
            }
            if (message.stopReason == StopReason.ERROR || message.stopReason == StopReason.ABORTED) {
                stream.push(new AssistantMessageEvent.Error(message.stopReason, message));
                stream.end(message);
                return;
            }
            stream.push(new AssistantMessageEvent.Done(message.stopReason, message));
            stream.end(message);
        }

        private List<String> splitStringByTokenSize(String text) {
            List<String> chunks = new ArrayList<>();
            int index = 0;
            while (index < text.length()) {
                int tokenSize = minTokenSize + random.nextInt(maxTokenSize - minTokenSize + 1);
                int charSize = Math.max(1, tokenSize * 4);
                chunks.add(text.substring(index, Math.min(text.length(), index + charSize)));
                index += charSize;
            }
            if (chunks.isEmpty()) chunks.add("");
            return chunks;
        }

        private void scheduleChunk(String chunk) throws InterruptedException {
            if (options.tokensPerSecond == null || options.tokensPerSecond <= 0) return;
            double delayMs = (Math.ceil(chunk.length() / 4.0) / options.tokensPerSecond) * 1000.0;
            Thread.sleep(Math.max(0, Math.round(delayMs)));
        }
    }

    public static Core createFauxCore(Options options) {
        return new Core(options);
    }

    public static Core fauxProvider(Options options) {
        return createFauxCore(options);
    }

    private static Message.AssistantMessage deferredMessage(Model model, DeferredHandle handle) {
        Message.AssistantMessage message = new Message.AssistantMessage(model.api, model.provider, model.id,
                System.currentTimeMillis());
        message.content = new ArrayList<>();
        message.usage = Usage.empty();
        message.stopReason = StopReason.DEFERRED;
        message.deferred = handle;
        return message;
    }

    private static Message.AssistantMessage errorMessage(Exception error, String api, String provider, String modelId) {
        Message.AssistantMessage message = new Message.AssistantMessage(api, provider, modelId, System.currentTimeMillis());
        message.content = new ArrayList<>();
        message.usage = Usage.empty();
        message.stopReason = StopReason.ERROR;
        message.errorMessage = error.getMessage() == null ? error.toString() : error.getMessage();
        return message;
    }

    private static Message.AssistantMessage abortedMessage(Message.AssistantMessage partial) {
        Message.AssistantMessage aborted = cloneMessage(partial, partial.api, partial.provider, partial.model);
        aborted.stopReason = StopReason.ABORTED;
        aborted.errorMessage = "Request was aborted";
        aborted.timestamp = System.currentTimeMillis();
        return aborted;
    }

    private static Message.AssistantMessage cloneMessage(Message.AssistantMessage source, String api,
                                                         String provider, String modelId) {
        Message.AssistantMessage copy = new Message.AssistantMessage(api, provider, modelId,
                source.timestamp > 0 ? source.timestamp : System.currentTimeMillis());
        copy.content = new ArrayList<>();
        if (source.content != null) {
            for (Content block : source.content) {
                if (block instanceof Content.TextContent t) copy.content.add(new Content.TextContent(t.text));
                else if (block instanceof Content.ThinkingContent t) copy.content.add(new Content.ThinkingContent(t.thinking));
                else if (block instanceof Content.ToolCall t) copy.content.add(new Content.ToolCall(t.id, t.name,
                        t.arguments == null ? Json.MAPPER.createObjectNode() : t.arguments.deepCopy()));
                else copy.content.add(block);
            }
        }
        copy.stopReason = source.stopReason;
        copy.errorMessage = source.errorMessage;
        copy.responseId = source.responseId;
        copy.deferred = source.deferred;
        copy.usage = source.usage == null ? Usage.empty() : source.usage.copy();
        return copy;
    }

    private static DeferredHandle copyHandle(DeferredHandle handle) {
        DeferredHandle copy = new DeferredHandle();
        copy.provider = handle.provider;
        copy.modelId = handle.modelId;
        copy.api = handle.api;
        copy.id = handle.id;
        copy.expiresAt = handle.expiresAt;
        copy.pollAfterMs = handle.pollAfterMs;
        copy.data = handle.data == null ? null : handle.data.deepCopy();
        return copy;
    }

    private static String randomId(String prefix) {
        return prefix + ":" + System.currentTimeMillis() + ":" + UUID.randomUUID().toString().substring(0, 8);
    }
}
