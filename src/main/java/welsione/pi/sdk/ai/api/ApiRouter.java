package welsione.pi.sdk.ai.api;

import welsione.pi.sdk.ai.Model;
import welsione.pi.sdk.ai.StreamFn;

import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Dispatches streaming requests to the adapter for a model's API, the Java counterpart of
 * pi's lazy API registry ({@code getDefaultStreamFn}).
 *
 * <p>Built-in APIs: {@code anthropic-messages}, {@code openai-completions} (also serves
 * OpenAI-compatible servers), {@code openai-responses} / {@code azure-openai-responses},
 * and {@code google-generative-ai}. Register additional adapters with {@link #register}
 * for custom APIs.</p>
 */
public final class ApiRouter {

    private static final Map<String, StreamFn> APIS = new ConcurrentHashMap<>();
    private static final Map<String, DeferredOperations> DEFERRED = new ConcurrentHashMap<>();

    /** Optional deferred-response hooks alongside a registered stream adapter. */
    public interface DeferredOperations {
        welsione.pi.sdk.ai.AssistantMessageEventStream fetchDeferred(welsione.pi.sdk.ai.Model model,
                welsione.pi.sdk.ai.DeferredHandle handle, welsione.pi.sdk.ai.StreamOptions options);

        void cancelDeferred(welsione.pi.sdk.ai.Model model, welsione.pi.sdk.ai.DeferredHandle handle,
                            welsione.pi.sdk.ai.StreamOptions options) throws Exception;
    }

    static {
        APIS.put("anthropic-messages", new AnthropicApi());
        APIS.put("openai-completions", new OpenAiCompletionsApi());
        APIS.put("openai-responses", new OpenAiResponsesApi());
        APIS.put("azure-openai-responses", new OpenAiResponsesApi());
        APIS.put("google-generative-ai", new GoogleGenAiApi());
        // Google Vertex uses the same request/response corpus as Gemini with a different endpoint/auth.
        APIS.put("google-vertex", new GoogleGenAiApi());
        APIS.put("pi-messages", new PiMessagesApi());
        APIS.put("google-interactions", new GoogleInteractionsApi());
        APIS.put("mistral-conversations", new MistralConversationsApi());
        APIS.put("bedrock-converse-stream", new BedrockConverseStreamApi());
        APIS.put("openai-codex-responses", new OpenAiCodexResponsesApi());
        // Legacy aliases seen in pi sessions.
        APIS.put("openai", APIS.get("openai-completions"));
    }

    private ApiRouter() {
    }

    /** The stream function for a model, or a stub that reports the unknown API. */
    public static StreamFn getStreamFn(Model model) {
        StreamFn streamFn = APIS.get(model.api == null ? "" : model.api.toLowerCase(Locale.ROOT));
        if (streamFn != null) {
            return streamFn;
        }
        return (m, context, options) -> {
            welsione.pi.sdk.ai.AssistantMessageEventStream stream = new welsione.pi.sdk.ai.AssistantMessageEventStream();
            stream.push(new welsione.pi.sdk.ai.AssistantMessageEvent.Error(
                    welsione.pi.sdk.ai.StopReason.ERROR,
                    errorModel(m, "Unknown API: " + m.api + ". Register an adapter with ApiRouter.register().")));
            stream.end();
            return stream;
        };
    }

    private static welsione.pi.sdk.ai.Message.AssistantMessage errorModel(Model model, String message) {
        welsione.pi.sdk.ai.Message.AssistantMessage output = new welsione.pi.sdk.ai.Message.AssistantMessage(
                model.api, model.provider, model.id, System.currentTimeMillis());
        output.stopReason = welsione.pi.sdk.ai.StopReason.ERROR;
        output.errorMessage = message;
        return output;
    }

    /** Whether an API adapter is registered for this API id. */
    public static boolean hasApi(String api) {
        return api != null && APIS.containsKey(api.toLowerCase(Locale.ROOT));
    }

    /** Register (or replace) the adapter for an API identifier. */
    public static void register(String api, StreamFn streamFn) {
        APIS.put(api.toLowerCase(Locale.ROOT), streamFn);
    }

    /** Register an adapter with deferred-response hooks. */
    public static void register(String api, StreamFn streamFn, DeferredOperations deferred) {
        String key = api.toLowerCase(Locale.ROOT);
        APIS.put(key, streamFn);
        if (deferred == null) DEFERRED.remove(key);
        else DEFERRED.put(key, deferred);
    }

    public static DeferredOperations getDeferredOperations(String api) {
        return api == null ? null : DEFERRED.get(api.toLowerCase(Locale.ROOT));
    }

    public static void unregister(String api) {
        if (api == null) return;
        APIS.remove(api.toLowerCase(Locale.ROOT));
        DEFERRED.remove(api.toLowerCase(Locale.ROOT));
    }
}