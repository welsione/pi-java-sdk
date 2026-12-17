package welsione.pi.sdk.core;

import com.fasterxml.jackson.databind.JsonNode;
import welsione.pi.sdk.ai.ImageHttp;
import welsione.pi.sdk.util.Json;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/** Client for a llama.cpp router server, ported from pi's {@code extensions/llama/client.ts}. */
public final class LlamaClient {
    public final String serverUrl;
    public final String apiKey;

    public LlamaClient(String serverUrl, String apiKey) {
        this.serverUrl = normalizeLlamaServerUrl(serverUrl);
        this.apiKey = apiKey;
    }

    public static String normalizeLlamaServerUrl(String value) {
        if (value == null) throw new IllegalArgumentException("Server URL is required");
        try {
            URI uri = URI.create(value.trim());
            String scheme = uri.getScheme();
            if (!"http".equals(scheme) && !"https".equals(scheme)) {
                throw new IllegalArgumentException("Server URL must use http or https");
            }
            String path = uri.getRawPath() == null ? "" : uri.getRawPath();
            path = path.replaceAll("/+$", "").replaceAll("/v1$", "");
            String port = uri.getPort() == -1 ? "" : ":" + uri.getPort();
            return scheme + "://" + uri.getHost() + port + path;
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("Invalid server URL: " + value, e);
        }
    }

    public static String llamaInferenceUrl(String serverUrl) {
        return normalizeLlamaServerUrl(serverUrl) + "/v1";
    }

    public static String formatBytes(long bytes) {
        if (bytes < 1024) return bytes + " B";
        String[] units = {"KiB", "MiB", "GiB", "TiB"};
        double value = bytes / 1024.0;
        int index = 0;
        while (value >= 1024 && index < units.length - 1) {
            value /= 1024.0;
            index++;
        }
        return String.format(java.util.Locale.ROOT, value >= 10 ? "%.1f %s" : "%.2f %s", value, units[index]);
    }

    public Map<String, Object> props(String model, welsione.pi.sdk.util.CancellationToken signal) {
        String query = model == null ? "" : "?model=" + java.net.URLEncoder.encode(model, StandardCharsets.UTF_8)
                + "&autoload=false";
        try {
            JsonNode payload = request("GET", "/props" + query, null, signal);
            Map<String, Object> result = new LinkedHashMap<>();
            if (payload == null || !payload.isObject()) return result;
            if (payload.path("models_autoload").isBoolean()) result.put("models_autoload", payload.get("models_autoload").asBoolean());
            if (payload.path("chat_template").isTextual()) result.put("chat_template", payload.get("chat_template").asText());
            JsonNode caps = payload.get("chat_template_caps");
            if (caps != null && caps.isObject() && caps.path("reasoning_effort_levels").isArray()) {
                List<String> levels = new ArrayList<>();
                for (JsonNode level : caps.get("reasoning_effort_levels")) {
                    if (level.isTextual()) levels.add(level.asText());
                }
                result.put("chat_template_caps", Map.of("reasoning_effort_levels", levels));
            }
            return result;
        } catch (Exception e) {
            return new LinkedHashMap<>();
        }
    }

    public List<JsonNode> list(boolean reload, welsione.pi.sdk.util.CancellationToken signal) throws Exception {
        JsonNode payload = request("GET", "/models" + (reload ? "?reload=1" : ""), null, signal);
        if (payload == null || !payload.path("data").isArray()) {
            throw new IllegalStateException("llama.cpp returned an invalid model catalog");
        }
        List<JsonNode> models = new ArrayList<>();
        for (JsonNode item : payload.get("data")) {
            if (!item.isObject() || !item.path("id").isTextual()
                    || !item.path("status").path("value").isTextual()) {
                throw new IllegalStateException("Server is not running in llama.cpp router mode");
            }
            models.add(item);
        }
        return models;
    }

    public List<JsonNode> list(welsione.pi.sdk.util.CancellationToken signal) throws Exception {
        return list(false, signal);
    }

    public void load(String model, welsione.pi.sdk.util.CancellationToken signal) throws Exception {
        request("POST", "/models/load", Map.of("model", model), signal);
    }

    public void unload(String model, welsione.pi.sdk.util.CancellationToken signal) throws Exception {
        request("POST", "/models/unload", Map.of("model", model), signal);
    }

    public void download(String model, welsione.pi.sdk.util.CancellationToken signal) throws Exception {
        request("POST", "/models", Map.of("model", model), signal);
    }

    public void unloadAndWait(String model, welsione.pi.sdk.util.CancellationToken signal) throws Exception {
        unload(model, signal);
        while (true) {
            boolean stillLoaded = false;
            for (JsonNode entry : list(signal)) {
                if (model.equals(entry.path("id").asText()) && !"unloaded".equals(entry.path("status").path("value").asText())) {
                    stillLoaded = true;
                    break;
                }
            }
            if (!stillLoaded) return;
            if (signal != null && signal.isCancelled()) throw new RuntimeException("Cancelled");
            Thread.sleep(100);
        }
    }

    public void loadAndWait(String model, java.util.function.Consumer<Map<String, Object>> onProgress,
                            welsione.pi.sdk.util.CancellationToken signal) throws Exception {
        Thread watcher = new Thread(() -> watch(event -> {
            if (!model.equals(event.path("model").asText())) return;
            String type = event.path("event").asText();
            if (!"model_status".equals(type) && !"status_change".equals(type)) return;
            Map<String, Object> progress = parseLoadProgress(event.get("data"));
            if (progress != null && onProgress != null) onProgress.accept(progress);
        }, signal), "pi-llama-watch");
        watcher.setDaemon(true);
        watcher.start();
        try {
            load(model, signal);
            if (onProgress != null) onProgress.accept(Map.of("message", "Loading model"));
        } finally {
            // Watcher ends when stream ends or signal cancels.
        }
    }

    /** Consume the router SSE stream, invoking {@code onEvent} for each parsed event object. */
    public void watch(java.util.function.Consumer<JsonNode> onEvent, welsione.pi.sdk.util.CancellationToken signal) {
        try {
            okhttp3.OkHttpClient client = welsione.pi.sdk.ai.PiHttp.client();
            okhttp3.Request.Builder builder = new okhttp3.Request.Builder()
                    .url(serverUrl + "/models/sse").get();
            if (apiKey != null && !apiKey.isBlank()) builder.header("Authorization", "Bearer " + apiKey);
            okhttp3.Call call = client.newCall(builder.build());
            if (signal != null) signal.onCancel(call::cancel);
            try (okhttp3.Response response = call.execute()) {
                if (!response.isSuccessful() || response.body() == null) return;
                try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                        response.body().byteStream(), StandardCharsets.UTF_8))) {
                    String data = null;
                    String line;
                    while ((line = reader.readLine()) != null) {
                        if (line.isEmpty()) {
                            if (data != null) {
                                try {
                                    JsonNode event = Json.parse(data);
                                    if (event.isObject() && event.has("model") && event.has("event")) onEvent.accept(event);
                                } catch (Exception ignored) {
                                }
                            }
                            data = null;
                        } else if (line.startsWith("data:")) {
                            String part = line.substring(5).trim();
                            data = data == null ? part : data + "\n" + part;
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }
    }

    public static Map<String, Object> parseLoadProgress(JsonNode data) {
        if (data == null || !data.isObject()) return null;
        JsonNode progress = data.get("progress");
        if (progress == null || !progress.isObject()) return null;
        String stage = progress.path("current").isTextual() ? progress.get("current").asText()
                : progress.path("stage").isTextual() ? progress.get("stage").asText() : null;
        List<String> stages = new ArrayList<>();
        if (progress.path("stages").isArray()) {
            for (JsonNode entry : progress.get("stages")) if (entry.isTextual()) stages.add(entry.asText());
        }
        Double stageRatio = progress.path("value").isNumber()
                ? Math.max(0, Math.min(1, progress.get("value").asDouble())) : null;
        Double ratio = stageRatio;
        if (stage != null && !stages.isEmpty()) {
            int index = stages.indexOf(stage);
            if (index >= 0) ratio = (index + (stageRatio == null ? 0 : stageRatio)) / stages.size();
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("message", stage != null ? "Loading " + stage.replace('_', ' ') : "Loading model");
        if (ratio != null) result.put("ratio", ratio);
        return result;
    }

    private JsonNode request(String method, String path, Object body, welsione.pi.sdk.util.CancellationToken signal)
            throws Exception {
        String url = serverUrl + path;
        Map<String, String> headers = new LinkedHashMap<>();
        if (apiKey != null && !apiKey.isBlank()) headers.put("Authorization", "Bearer " + apiKey);
        try {
            if ("GET".equals(method)) {
                okhttp3.OkHttpClient client = welsione.pi.sdk.ai.PiHttp.client();
                okhttp3.Request.Builder builder = new okhttp3.Request.Builder().url(url).get();
                headers.forEach(builder::header);
                okhttp3.Call call = client.newCall(builder.build());
                if (signal != null) signal.onCancel(call::cancel);
                try (okhttp3.Response response = call.execute()) {
                    String text = response.body() == null ? "" : response.body().string();
                    if (!response.isSuccessful()) throw new IllegalStateException(errorMessage(text,
                            "llama.cpp returned HTTP " + response.code()));
                    return text.isBlank() ? Json.MAPPER.createObjectNode() : Json.parse(text);
                }
            }
            return ImageHttp.postJson(url, body == null ? Map.of() : body, headers, 15_000L, signal);
        } catch (java.io.IOException e) {
            if (signal != null && signal.isCancelled()) throw e;
            throw new IllegalStateException("Could not reach llama.cpp server at " + serverUrl + ": " + e.getMessage(), e);
        }
    }

    private static String errorMessage(String payloadText, String fallback) {
        try {
            JsonNode payload = Json.parse(payloadText);
            JsonNode error = payload.path("error");
            if (error.isObject() && error.path("message").isTextual() && !error.get("message").asText().isEmpty()) {
                return error.get("message").asText();
            }
        } catch (Exception ignored) {
        }
        return fallback;
    }
}
