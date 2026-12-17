package welsione.pi.sdk.ai;

import welsione.pi.sdk.util.CancellationToken;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Supplier;

/** Lazy async stream helper (pi-ai's {@code lazyStream}). */
public final class Lazy {
    private static final ExecutorService EXECUTOR = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "pi-lazy-stream");
        t.setDaemon(true);
        return t;
    });

    private Lazy() {
    }

    /** Run async setup and forward the resulting stream; setup failures become error events. */
    public static AssistantMessageEventStream lazyStream(Model model, Supplier<AssistantMessageEventStream> setup,
                                                         CancellationToken signal) {
        AssistantMessageEventStream outer = new AssistantMessageEventStream();
        if (signal != null && signal.isCancelled()) {
            Message.AssistantMessage aborted = errorMessage(model, "Request was aborted", StopReason.ABORTED);
            outer.push(new AssistantMessageEvent.Error(StopReason.ABORTED, aborted));
            outer.end(aborted);
            return outer;
        }
        EXECUTOR.execute(() -> {
            try {
                AssistantMessageEventStream inner = setup.get();
                if (inner == null) throw new IllegalStateException("Lazy stream setup returned no stream");
                inner.subscribe(event -> outer.push(event));
                inner.result().whenComplete((result, error) -> {
                    if (error != null) {
                        Message.AssistantMessage failure = errorMessage(model,
                                error.getMessage() == null ? error.toString() : error.getMessage(), StopReason.ERROR);
                        outer.push(new AssistantMessageEvent.Error(StopReason.ERROR, failure));
                        outer.end(failure);
                    } else {
                        outer.end(result);
                    }
                });
            } catch (Throwable error) {
                Message.AssistantMessage failure = errorMessage(model,
                        error.getMessage() == null ? error.toString() : error.getMessage(), StopReason.ERROR);
                outer.push(new AssistantMessageEvent.Error(StopReason.ERROR, failure));
                outer.end(failure);
            }
        });
        return outer;
    }

    /** Wrap a lazily loaded ProviderStreams bundle (pi-ai's {@code lazyApi}). */
    public static ProviderStreams lazyApi(Supplier<ProviderStreams> load) {
        ProviderStreams lazy = new ProviderStreams(
                (model, context, options) -> lazyStream(model, () -> {
                    ProviderStreams impl = load.get();
                    StreamFn fn = impl.streamSimple != null ? impl.streamSimple : impl.stream;
                    return fn.stream(model, context, options);
                }, options == null ? null : options.signal),
                (model, context, options) -> lazyStream(model, () -> {
                    ProviderStreams impl = load.get();
                    StreamFn fn = impl.stream != null ? impl.stream : impl.streamSimple;
                    return fn.stream(model, context, options);
                }, options == null ? null : options.signal));
        lazy.deferred = new welsione.pi.sdk.ai.api.ApiRouter.DeferredOperations() {
            @Override
            public AssistantMessageEventStream fetchDeferred(Model model, DeferredHandle handle, StreamOptions options) {
                return lazyStream(model, () -> {
                    ProviderStreams impl = load.get();
                    if (impl.deferred == null) throw new UnsupportedOperationException("API does not support deferred responses");
                    return impl.deferred.fetchDeferred(model, handle, options);
                }, options == null ? null : options.signal);
            }

            @Override
            public void cancelDeferred(Model model, DeferredHandle handle, StreamOptions options) throws Exception {
                ProviderStreams impl = load.get();
                if (impl.deferred == null) throw new UnsupportedOperationException("API cannot cancel deferred responses");
                impl.deferred.cancelDeferred(model, handle, options);
            }
        };
        return lazy;
    }

    public static AssistantMessageEventStream lazyStream(Model model, Supplier<AssistantMessageEventStream> setup) {
        return lazyStream(model, setup, null);
    }

    private static Message.AssistantMessage errorMessage(Model model, String message, StopReason reason) {
        Message.AssistantMessage output = new Message.AssistantMessage(
                model == null ? null : model.api, model == null ? null : model.provider,
                model == null ? null : model.id, System.currentTimeMillis());
        output.stopReason = reason;
        output.errorMessage = message;
        return output;
    }
}
