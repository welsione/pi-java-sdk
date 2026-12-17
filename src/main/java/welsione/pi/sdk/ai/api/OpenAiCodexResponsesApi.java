package welsione.pi.sdk.ai.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import welsione.pi.sdk.ai.AssistantMessageEvent;
import welsione.pi.sdk.ai.AssistantMessageEventStream;
import welsione.pi.sdk.ai.Message;
import welsione.pi.sdk.ai.Model;
import welsione.pi.sdk.ai.PiHttp;
import welsione.pi.sdk.ai.StopReason;
import welsione.pi.sdk.ai.StreamFn;
import welsione.pi.sdk.ai.StreamOptions;
import welsione.pi.sdk.util.CancellationToken;
import welsione.pi.sdk.util.Json;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * OpenAI Codex (ChatGPT backend) Responses adapter, ported from pi-ai's
 * {@code api/openai-codex-responses.js}. This port implements the Codex SSE transport
 * (the WebSocket transport falls back to the same endpoint/format in pi).
 */
public final class OpenAiCodexResponsesApi implements StreamFn {

    private static final String DEFAULT_CODEX_BASE_URL = "https://chatgpt.com/backend-api";
    private static final String JWT_CLAIM_PATH = "https://api.openai.com/auth";

    private static final ExecutorService EXECUTOR = Executors.newCachedThreadPool(runnable -> {
        Thread thread = new Thread(runnable, "pi-openai-codex-stream");
        thread.setDaemon(true);
        return thread;
    });

    @Override
    public AssistantMessageEventStream stream(Model model, List<Message> context, StreamOptions options) {
        AssistantMessageEventStream stream = new AssistantMessageEventStream();
        StreamOptions effective = options == null ? StreamOptions.defaults() : options;
        EXECUTOR.execute(() -> run(model, context, effective, stream));
        return stream;
    }

    private void run(Model model, List<Message> context, StreamOptions options, AssistantMessageEventStream stream) {
        Message.AssistantMessage output = new Message.AssistantMessage(
                model.api, model.provider, model.id, System.currentTimeMillis());
        try {
            String token = options.apiKey;
            if (token == null || token.isBlank()) {
                token = welsione.pi.sdk.ai.Credentials.resolve(model.provider, null, options.env);
            }
            if (token == null || token.isBlank()) {
                throw new IllegalStateException("No API key for provider " + model.provider);
            }
            Map<String, String> headers = new LinkedHashMap<>();
            headers.put("originator", "pi");
            if (model.headers != null) headers.putAll(model.headers);
            if (options.headers != null) headers.putAll(options.headers);
            String accountId = headerIgnoreCase(headers, "chatgpt-account-id");
            if (accountId == null || accountId.isBlank()) {
                accountId = extractAccountId(token);
            }
            headers.put("Authorization", "Bearer " + token);
            headers.put("chatgpt-account-id", accountId);
            headers.put("OpenAI-Beta", "responses=experimental");
            headers.put("accept", "text/event-stream");
            headers.put("content-type", "application/json");
            String sessionId = options.sessionId == null || options.sessionId.isBlank() ? null
                    : clampKey(options.sessionId);
            if (sessionId != null && !"none".equals(options.cacheRetention)) {
                headers.put("session-id", sessionId);
                headers.put("x-client-request-id", sessionId);
            }

            ObjectNode body = buildRequestBody(model, context, options, sessionId);
            Object overriddenPayload = welsione.pi.sdk.ai.ProviderHooks.payload(options, model, body);
            if (overriddenPayload instanceof JsonNode node && node.isObject()) body = (ObjectNode) node;
            headers = welsione.pi.sdk.ai.ProviderHooks.headers(options, model, headers);
            String url = resolveCodexUrl(model.baseUrl);
            String transport = options.transport == null || options.transport.isBlank() ? "auto" : options.transport;

            boolean usedWebSocket = false;
            if (!"sse".equalsIgnoreCase(transport)) {
                AtomicBoolean wsStarted = new AtomicBoolean(false);
                try {
                    runWebSocket(model, url, body, headers, output, stream, options, sessionId, wsStarted);
                    usedWebSocket = true;
                } catch (Exception wsError) {
                    if (options.signal != null && options.signal.isCancelled()) {
                        throw wsError;
                    }
                    if ("websocket".equalsIgnoreCase(transport) || wsStarted.get()) {
                        throw wsError;
                    }
                    // Transport failed before any event was emitted: reset output and fall back to SSE.
                    output.content.clear();
                    output.stopReason = StopReason.PENDING;
                    output.errorMessage = null;
                    output.responseId = null;
                    output.rawStopReason = null;
                    output.usage = new welsione.pi.sdk.ai.Usage();
                }
            }

            if (!usedWebSocket) {
                stream.push(new AssistantMessageEvent.Start(output));
                OpenAiResponsesApi.ResponsesState state = new OpenAiResponsesApi.ResponsesState(model, output, stream);
                PiHttp.sse(url, body, headers, options.signal, options.timeoutMs, sse -> {
                    if (sse.data() == null) {
                        return;
                    }
                    String data = sse.data().trim();
                    if (data.isEmpty() || "[DONE]".equals(data)) {
                        return;
                    }
                    JsonNode event = Json.parse(data);
                    welsione.pi.sdk.ai.ProviderHooks.streamEvent(options, model, event);
                    state.handle(mapCodexEvent(event));
                }, (status, responseHeaders) -> welsione.pi.sdk.ai.ProviderHooks.response(options, model, status, responseHeaders));
                state.finish();
            }

            if (options.signal != null && options.signal.isCancelled()) {
                throw new CancellationToken.CancelledException("Request was aborted");
            }
            if (output.stopReason == StopReason.PENDING) {
                throw new IllegalStateException("Codex stream ended without a stop reason");
            }
            if (output.stopReason == StopReason.ERROR || output.stopReason == StopReason.ABORTED) {
                throw new IllegalStateException(output.errorMessage == null ? "An unknown error occurred" : output.errorMessage);
            }
            stream.push(new AssistantMessageEvent.Done(output.stopReason, output));
            stream.end(output);
        } catch (Exception error) {
            output.stopReason = options.signal != null && options.signal.isCancelled()
                    ? StopReason.ABORTED : StopReason.ERROR;
            output.errorMessage = error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
            stream.push(new AssistantMessageEvent.Error(output.stopReason, output));
            stream.end(output);
        }
    }

    private void runWebSocket(Model model, String sseUrl, ObjectNode body, Map<String, String> sseHeaders,
                              Message.AssistantMessage output, AssistantMessageEventStream stream,
                              StreamOptions options, String sessionId, AtomicBoolean started) throws Exception {
        String wsUrl = toWebSocketUrl(sseUrl);
        Map<String, String> headers = new LinkedHashMap<>(sseHeaders);
        String authorization = headers.remove("Authorization");
        if (authorization == null) headers.remove("authorization");
        String accountId = headers.get("chatgpt-account-id");
        if (accountId == null) {
            for (String key : new java.util.ArrayList<>(headers.keySet())) {
                if (key.equalsIgnoreCase("chatgpt-account-id")) {
                    accountId = headers.remove(key);
                    break;
                }
            }
        }
        for (String key : new java.util.ArrayList<>(headers.keySet())) {
            if (key.equalsIgnoreCase("accept") || key.equalsIgnoreCase("content-type")
                    || key.equalsIgnoreCase("openai-beta") || key.equalsIgnoreCase("authorization")) {
                headers.remove(key);
            }
        }
        headers.put("Authorization", authorization == null ? "" : authorization);
        if (accountId != null) headers.put("chatgpt-account-id", accountId);
        headers.put("OpenAI-Beta", "responses_websockets=2026-02-06");
        String requestId = sessionId != null ? sessionId : java.util.UUID.randomUUID().toString();
        headers.put("x-client-request-id", requestId);
        headers.put("session-id", requestId);

        Request.Builder requestBuilder = new Request.Builder().url(wsUrl);
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            if (entry.getValue() != null && !entry.getValue().isEmpty()) {
                requestBuilder.header(entry.getKey(), entry.getValue());
            }
        }
        long connectTimeoutMs = options.websocketConnectTimeoutMs != null ? options.websocketConnectTimeoutMs : 15_000L;
        OkHttpClient client = PiHttp.client().newBuilder()
                .connectTimeout(connectTimeoutMs, TimeUnit.MILLISECONDS)
                .readTimeout(0, TimeUnit.SECONDS)
                .build();
        CompletableFuture<Void> done = new CompletableFuture<>();
        AtomicReference<WebSocket> socketRef = new AtomicReference<>();
        OpenAiResponsesApi.ResponsesState[] stateRef = new OpenAiResponsesApi.ResponsesState[1];
        ObjectNode frame = body.deepCopy();
        frame.put("type", "response.create");
        WebSocketListener listener = new WebSocketListener() {
            @Override
            public void onOpen(WebSocket webSocket, Response response) {
                try {
                    if (response != null) {
                        java.util.Map<String, String> responseHeaders = new java.util.LinkedHashMap<>();
                        for (String name : response.headers().names()) responseHeaders.put(name, response.header(name));
                        welsione.pi.sdk.ai.ProviderHooks.response(options, model, response.code(), responseHeaders);
                    }
                    started.set(true);
                    stream.push(new AssistantMessageEvent.Start(output));
                    stateRef[0] = new OpenAiResponsesApi.ResponsesState(model, output, stream);
                    webSocket.send(frame.toString());
                } catch (Throwable error) {
                    done.completeExceptionally(error);
                    webSocket.cancel();
                }
            }

            @Override
            public void onMessage(WebSocket webSocket, String text) {
                if (done.isDone()) {
                    return;
                }
                try {
                    JsonNode event = Json.parse(text);
                    welsione.pi.sdk.ai.ProviderHooks.streamEvent(options, model, event);
                    JsonNode mapped = mapCodexEvent(event);
                    if (stateRef[0] == null) {
                        stateRef[0] = new OpenAiResponsesApi.ResponsesState(model, output, stream);
                    }
                    stateRef[0].handle(mapped);
                    String type = event.path("type").asText("");
                    if ("response.completed".equals(type) || "response.done".equals(type)
                            || "response.incomplete".equals(type)) {
                        webSocket.close(1000, "done");
                        done.complete(null);
                    }
                } catch (Throwable error) {
                    done.completeExceptionally(error);
                    webSocket.cancel();
                }
            }

            @Override
            public void onClosing(WebSocket webSocket, int code, String reason) {
                webSocket.close(code, reason);
            }

            @Override
            public void onClosed(WebSocket webSocket, int code, String reason) {
                if (!done.isDone()) {
                    done.completeExceptionally(new java.io.IOException("WebSocket closed " + code + " " + reason));
                }
            }

            @Override
            public void onFailure(WebSocket webSocket, Throwable t, Response response) {
                done.completeExceptionally(t == null ? new java.io.IOException("WebSocket failure") : t);
            }
        };
        WebSocket socket = client.newWebSocket(requestBuilder.build(), listener);
        socketRef.set(socket);
        if (options.signal != null) {
            options.signal.onCancel(() -> {
                socket.cancel();
                done.completeExceptionally(new CancellationToken.CancelledException("Request was aborted"));
            });
        }
        try {
            done.get();
            if (stateRef[0] != null) {
                stateRef[0].finish();
            }
        } catch (java.util.concurrent.ExecutionException e) {
            Throwable cause = e.getCause() == null ? e : e.getCause();
            if (cause instanceof Exception ex) throw ex;
            throw new IllegalStateException(cause);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted");
        } finally {
            socket.cancel();
        }
    }

    private static String toWebSocketUrl(String url) {
        if (url.startsWith("https://")) return "wss://" + url.substring("https://".length());
        if (url.startsWith("http://")) return "ws://" + url.substring("http://".length());
        return url;
    }

    static String resolveCodexUrl(String baseUrl) {
        String raw = baseUrl == null || baseUrl.isBlank() ? DEFAULT_CODEX_BASE_URL : baseUrl.trim();
        String normalized = raw.replaceAll("/+$", "");
        if (normalized.endsWith("/codex/responses")) {
            return normalized;
        }
        if (normalized.endsWith("/codex")) {
            return normalized + "/responses";
        }
        return normalized + "/codex/responses";
    }

    ObjectNode buildRequestBody(Model model, List<Message> context, StreamOptions options, String sessionId) {
        OpenAiResponsesApi.Compat compat = OpenAiResponsesApi.Compat.from(model);
        if (model.compat == null || !model.compat.containsKey("supportsStrictMode")) {
            compat.supportsStrictMode = true;
        }
        ObjectNode body = new OpenAiResponsesApi().buildParams(model, context, options, compat);
        body.putObject("text").put("verbosity", "low");
        ArrayNode include = body.withArray("include");
        boolean hasEncrypted = false;
        for (JsonNode item : include) {
            if ("reasoning.encrypted_content".equals(item.asText())) {
                hasEncrypted = true;
                break;
            }
        }
        if (!hasEncrypted) {
            include.add("reasoning.encrypted_content");
        }
        body.put("tool_choice", options.toolChoice != null ? options.toolChoice : "auto");
        body.put("parallel_tool_calls", true);
        if (sessionId != null) {
            body.put("prompt_cache_key", sessionId);
        } else {
            body.remove("prompt_cache_key");
        }
        return body;
    }

    private static JsonNode mapCodexEvent(JsonNode event) {
        String type = event.path("type").asText("");
        if ("response.done".equals(type) || "response.completed".equals(type) || "response.incomplete".equals(type)) {
            ObjectNode copy = ((ObjectNode) event).deepCopy();
            copy.put("type", "response.completed");
            JsonNode response = copy.get("response");
            if (response instanceof ObjectNode resp) {
                String status = resp.path("status").asText(null);
                if (status == null || status.isBlank() || !isKnownCodexStatus(status)) {
                    resp.put("status", "completed");
                }
            }
            return copy;
        }
        if ("error".equals(type)) {
            JsonNode nested = event.path("error");
            if (nested.isObject()) {
                ObjectNode copy = ((ObjectNode) event).deepCopy();
                if (!copy.path("code").isTextual() && nested.path("code").isTextual()) {
                    copy.put("code", nested.get("code").asText());
                }
                if (!copy.path("message").isTextual() && nested.path("message").isTextual()) {
                    copy.put("message", nested.get("message").asText());
                }
                return copy;
            }
        }
        if ("response.failed".equals(type)) {
            JsonNode response = event.path("response");
            JsonNode error = response.path("error");
            if (error.isObject()) {
                ObjectNode copy = ((ObjectNode) event).deepCopy();
                ObjectNode resp = (ObjectNode) copy.get("response");
                ObjectNode err = resp.putObject("error");
                if (error.path("code").isTextual()) err.put("code", error.get("code").asText());
                if (error.path("message").isTextual()) err.put("message", error.get("message").asText());
                return copy;
            }
        }
        return event;
    }

    private static boolean isKnownCodexStatus(String status) {
        return switch (status) {
            case "completed", "incomplete", "failed", "cancelled", "queued", "in_progress" -> true;
            default -> false;
        };
    }

    private static String clampKey(String sessionId) {
        return sessionId.length() <= 64 ? sessionId : sessionId.substring(0, 64);
    }

    private static String headerIgnoreCase(Map<String, String> headers, String target) {
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(target)) {
                return entry.getValue();
            }
        }
        return null;
    }

    /** Extract {@code chatgpt_account_id} from the JWT auth claim of the access token. */
    static String extractAccountId(String token) {
        try {
            String[] parts = token.split("\\.");
            if (parts.length != 3) {
                throw new IllegalArgumentException("Invalid token");
            }
            byte[] payload = Base64.getUrlDecoder().decode(parts[1]);
            JsonNode json = Json.parse(new String(payload, StandardCharsets.UTF_8));
            String accountId = json.path(JWT_CLAIM_PATH).path("chatgpt_account_id").asText(null);
            if (accountId == null || accountId.isBlank()) {
                throw new IllegalArgumentException("No account ID in token");
            }
            return accountId;
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("Failed to extract accountId from token", e);
        }
    }
}
