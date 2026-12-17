package welsione.pi.sdk.ai;

import welsione.pi.sdk.ai.api.ApiRouter;

/** Provider stream capability bundle (pi-ai's {@code ProviderStreams}). */
public final class ProviderStreams {
    public StreamFn stream;
    public StreamFn streamSimple;
    public ApiRouter.DeferredOperations deferred;

    public ProviderStreams(StreamFn stream) {
        this.stream = stream;
        this.streamSimple = stream;
    }

    public ProviderStreams(StreamFn stream, StreamFn streamSimple) {
        this.stream = stream;
        this.streamSimple = streamSimple;
    }
}
