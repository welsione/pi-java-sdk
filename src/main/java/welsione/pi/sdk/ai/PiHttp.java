package welsione.pi.sdk.ai;

import welsione.pi.sdk.util.CancellationToken;
import welsione.pi.sdk.util.Json;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.sse.EventSource;
import okhttp3.sse.EventSourceListener;
import okhttp3.sse.EventSources;

import java.io.IOException;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Provider HTTP transport built on OkHttp and its maintained SSE parser ({@code okhttp-sse}).
 *
 * <p>Replaces the hand-written HTTP/SSE plumbing: OkHttp handles connection pooling,
 * timeouts, cancellation, and HTTP errors; {@code okhttp-sse} implements the
 * server-sent-events framing (multi-line data, comments, CRLF, chunk boundaries). This
 * class only bridges the async {@link EventSource} callbacks into a blocking call with
 * {@link CancellationToken} support, which is what the provider adapters consume.</p>
 */
public final class PiHttp {

    /** One decoded SSE event: the optional {@code event:} type and the joined {@code data:}. */
    public record SseEvent(String event, String data) {
    }

    /** Consumer of SSE events; throwing aborts the stream and fails the call. */
    @FunctionalInterface
    public interface SseHandler {
        void onEvent(SseEvent event) throws Exception;
    }

    private static final long DEFAULT_TIMEOUT_MS = 600_000L;

    private static final OkHttpClient BASE_CLIENT = new OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            // Stream reads are bounded by callTimeout, not by an idle read timeout: thinking
            // models often pause between tokens longer than any reasonable read timeout.
            .readTimeout(0, TimeUnit.SECONDS)
            .build();

    private PiHttp() {
    }

    /** The shared OkHttp client used for provider requests. */
    public static OkHttpClient client() {
        return BASE_CLIENT;
    }

    /**
     * POST a JSON body to an SSE endpoint and consume events until the stream closes,
     * blocking the caller. Cancelling {@code signal} cancels the in-flight call.
     *
     * @throws IOException           transport failure, cancellation, or non-2xx response
     *                               ({@link ProviderHttpError})
     * @throws IllegalStateException when the event handler throws a runtime error
     */
    public static void sse(String url, Object payload, Map<String, String> headers,
                           CancellationToken signal, Long timeoutMs, SseHandler handler) throws IOException {
        sse(url, payload, headers, signal, timeoutMs, handler, null);
    }

    @FunctionalInterface
    public interface ResponseHandler {
        void onResponse(int status, Map<String, String> headers) throws Exception;
    }

    public static void sse(String url, Object payload, Map<String, String> headers,
                           CancellationToken signal, Long timeoutMs, SseHandler handler,
                           ResponseHandler responseHandler) throws IOException {
        if (signal != null && signal.isCancelled()) {
            throw new IOException("Request was aborted");
        }
        String body = payload == null ? "{}" : Json.stringify(payload);
        Request.Builder requestBuilder = new Request.Builder()
                .url(url)
                .post(RequestBody.create(body, MediaType.parse("application/json; charset=utf-8")))
                .header("Content-Type", "application/json")
                .header("Accept", "text/event-stream");
        if (headers != null) {
            for (Map.Entry<String, String> header : headers.entrySet()) {
                if (header.getKey() != null && header.getValue() != null) {
                    requestBuilder.header(header.getKey(), header.getValue());
                }
            }
        }
        Request request = requestBuilder.build();

        long timeout = timeoutMs == null ? DEFAULT_TIMEOUT_MS : timeoutMs;
        OkHttpClient client = BASE_CLIENT.newBuilder()
                .callTimeout(Duration.ofMillis(timeout))
                .readTimeout(timeout, TimeUnit.MILLISECONDS)
                .build();

        CompletableFuture<Void> done = new CompletableFuture<>();
        AtomicReference<EventSource> eventSourceRef = new AtomicReference<>();

        EventSourceListener listener = new EventSourceListener() {
            @Override
            public void onOpen(EventSource eventSource, Response response) {
                if (responseHandler != null && response != null) {
                    try {
                        Map<String, String> responseHeaders = new java.util.LinkedHashMap<>();
                        for (String name : response.headers().names()) {
                            responseHeaders.put(name, response.header(name));
                        }
                        responseHandler.onResponse(response.code(), responseHeaders);
                    } catch (Exception error) {
                        eventSource.cancel();
                        done.completeExceptionally(error);
                    }
                }
            }

            @Override
            public void onEvent(EventSource eventSource, String id, String type, String data) {
                if (done.isDone()) {
                    return;
                }
                try {
                    handler.onEvent(new SseEvent(type, data));
                } catch (Throwable error) {
                    eventSource.cancel();
                    done.completeExceptionally(error);
                }
            }

            @Override
            public void onClosed(EventSource eventSource) {
                done.complete(null);
            }

            @Override
            public void onFailure(EventSource eventSource, Throwable t, Response response) {
                if (done.isDone()) {
                    return;
                }
                if (response != null) {
                    try (Response ignored = response) {
                        if (responseHandler != null) {
                            try {
                                Map<String, String> responseHeaders = new java.util.LinkedHashMap<>();
                                for (String name : response.headers().names()) {
                                    responseHeaders.put(name, response.header(name));
                                }
                                responseHandler.onResponse(response.code(), responseHeaders);
                            } catch (Exception hookError) {
                                done.completeExceptionally(hookError);
                                return;
                            }
                        }
                        String errorBody = response.body() == null ? "" : response.body().string();
                        if (errorBody.length() > 4000) {
                            errorBody = errorBody.substring(0, 4000) + "...";
                        }
                        done.completeExceptionally(new ProviderHttpError(response.code(), errorBody, url));
                        return;
                    } catch (IOException e) {
                        done.completeExceptionally(new IOException(
                                "Provider returned HTTP " + response.code() + " for " + url, e));
                        return;
                    }
                }
                done.completeExceptionally(t != null ? t : new IOException("SSE stream failed for " + url));
            }
        };

        EventSource eventSource = EventSources.createFactory(client).newEventSource(request, listener);
        eventSourceRef.set(eventSource);
        if (signal != null) {
            signal.onCancel(eventSource::cancel);
            if (signal.isCancelled()) {
                eventSource.cancel();
            }
        }

        try {
            done.join();
        } catch (CompletionException e) {
            Throwable cause = e.getCause() == null ? e : e.getCause();
            if (signal != null && signal.isCancelled()) {
                throw new IOException("Request was aborted", cause);
            }
            if (cause instanceof IOException io) {
                throw io;
            }
            if (cause instanceof RuntimeException runtime) {
                throw runtime;
            }
            throw new IOException("Provider stream failed: " + cause.getMessage(), cause);
        }
    }

    /** Non-2xx provider response with the (trimmed) error body. */
    public static class ProviderHttpError extends IOException {
        public final int status;
        public final String body;

        public ProviderHttpError(int status, String body, String url) {
            super("Provider returned HTTP " + status + " for " + url + ": " + body);
            this.status = status;
            this.body = body;
        }
    }
}
