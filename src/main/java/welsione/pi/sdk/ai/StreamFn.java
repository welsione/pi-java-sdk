package welsione.pi.sdk.ai;

import java.util.List;

/**
 * Stream function used by the agent loop, ported from pi's {@code StreamFn}.
 *
 * <p>Contract (from pi): must not throw for request/model/runtime failures; failures must be
 * encoded in the returned stream via an {@link AssistantMessageEvent.Error} event and a final
 * assistant message with stop reason {@code error} or {@code aborted}. The Java port relaxes
 * this slightly for setup failures: implementations may return a stream that immediately
 * emits the error event, which is what this contract asks for.</p>
 */
@FunctionalInterface
public interface StreamFn {

    /**
     * @param model   the model to call
     * @param context the normalized transcript (system messages carry prompt and tools)
     * @param options request options (API key, thinking level, signal, ...)
     * @return a stream emitting events for this response
     */
    AssistantMessageEventStream stream(Model model, List<Message> context, StreamOptions options);
}