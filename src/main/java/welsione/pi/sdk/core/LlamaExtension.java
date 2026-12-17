package welsione.pi.sdk.core;

import com.fasterxml.jackson.databind.JsonNode;
import welsione.pi.sdk.ai.Model;
import welsione.pi.sdk.ai.Models;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Built-in llama.cpp extension (provider registration from a router catalog); UI commands are simplified. */
public final class LlamaExtension {
    public static final String LLAMA_PROVIDER_ID = "llama.cpp";
    public static final String DEFAULT_LLAMA_SERVER_URL = "http://127.0.0.1:9931";

    private LlamaExtension() {
    }

    /** Resolve the server URL from {@code LLAMA_BASE_URL} / stored credential env, else default. */
    public static String configuredServerUrl(String envServerUrl) {
        String value = envServerUrl;
        if (value == null || value.isBlank()) value = System.getenv("LLAMA_BASE_URL");
        if (value == null || value.isBlank()) value = DEFAULT_LLAMA_SERVER_URL;
        return LlamaClient.normalizeLlamaServerUrl(value);
    }

    /** Convert a llama.cpp router catalog into pi chat models. */
    public static List<Model> toChatModels(List<JsonNode> catalog, String serverUrl) {
        List<Model> models = new ArrayList<>();
        for (JsonNode entry : catalog) {
            boolean decision = entry.path("architecture").path("output_modalities").isArray()
                    && containsText(entry.path("architecture").get("output_modalities"), "decisions");
            boolean chat = !decision || containsText(entry.path("architecture").path("output_modalities"), "text");
            if (!chat) continue;
            String id = entry.path("id").asText();
            Model model = new Model();
            model.id = id;
            model.name = id;
            model.api = "openai-completions";
            model.provider = LLAMA_PROVIDER_ID;
            model.baseUrl = LlamaClient.llamaInferenceUrl(serverUrl);
            model.input = containsText(entry.path("architecture").path("input_modalities"), "image")
                    ? List.of("text", "image") : List.of("text");
            model.output = List.of("text");
            model.cost = new Model.ModelCost(0, 0, 0, 0);
            long context = entry.path("meta").path("n_ctx").asLong(0);
            if (context <= 0) context = entry.path("context_length").asLong(0);
            if (context <= 0) context = 128_000;
            model.contextWindow = (int) context;
            model.maxTokens = (int) context;
            model.compat = new LinkedHashMap<>();
            model.compat.put("supportsStore", false);
            model.compat.put("supportsUsageInStreaming", true);
            model.compat.put("supportsStrictMode", false);
            model.compat.put("maxTokensField", "max_tokens");
            models.add(model);
        }
        return models;
    }

    private static boolean containsText(JsonNode array, String needle) {
        if (array == null || !array.isArray()) return false;
        for (JsonNode value : array) if (value.isTextual() && needle.equals(value.asText())) return true;
        return false;
    }

    /** Convert a llama.cpp router catalog into pi classifier models. */
    public static List<Model> toClassifierModels(List<JsonNode> catalog, String serverUrl) {
        List<Model> classifiers = new ArrayList<>();
        for (JsonNode entry : catalog) {
            boolean decision = entry.path("architecture").path("output_modalities").isArray()
                    && containsText(entry.path("architecture").get("output_modalities"), "decisions");
            String id = entry.path("id").asText();
            Model model = new Model();
            model.id = id;
            model.name = id;
            model.type = "classifier";
            model.provider = LLAMA_PROVIDER_ID;
            model.api = decision ? "typesafe-system-one" : "llama-cpp-classify";
            boolean image = decision && containsText(entry.path("architecture").path("input_modalities"), "image");
            model.input = image ? List.of("text", "image") : List.of("text");
            model.output = List.of("text");
            model.cost = new Model.ModelCost(0, 0, 0, 0);
            long context = entry.path("meta").path("n_ctx").asLong(0);
            if (context <= 0) context = entry.path("context_length").asLong(0);
            if (context <= 0) context = 128_000;
            model.contextWindow = (int) context;
            model.baseUrl = decision ? LlamaClient.llamaInferenceUrl(serverUrl)
                    : LlamaClient.normalizeLlamaServerUrl(serverUrl);
            if (image) {
                model.compat = new LinkedHashMap<>();
                model.compat.put("imageInput", "images");
                model.compat.put("sendImageOptInHeader", false);
            }
            classifiers.add(model);
        }
        return classifiers;
    }

    /** Register/refresh the llama.cpp provider on a runtime from a server URL. */
    public static List<Model> registerProvider(ModelRuntime runtime, String serverUrl, String apiKey)
            throws Exception {
        LlamaClient client = new LlamaClient(serverUrl, apiKey);
        List<JsonNode> catalog = client.list(null);
        List<Model> models = toChatModels(catalog, client.serverUrl);
        Models.ProviderConfig config = new Models.ProviderConfig();
        config.api = "openai-completions";
        config.baseUrl = LlamaClient.llamaInferenceUrl(client.serverUrl);
        config.apiKey = apiKey == null || apiKey.isBlank() ? "local" : apiKey;
        runtime.registerProvider(LLAMA_PROVIDER_ID, config, models);
        for (Model classifier : toClassifierModels(catalog, client.serverUrl)) {
            Models.registerClassifier(classifier);
        }
        return models;
    }

    /** Extension factory: registers the llama.cpp provider and /llama command. */
    public static ExtensionFactory factory() {
        return api -> {
            api.registerCommand("llama", ctx -> {
                String serverUrl = configuredServerUrl(null);
                String apiKey = System.getenv("LLAMA_API_KEY");
                handleCommand(ctx, serverUrl, apiKey);
            });
        };
    }

    /** Non-interactive /llama command handler: list, refresh, load, unload, download, props. */
    public static void handleCommand(ExtensionCommandContext ctx, String serverUrl, String apiKey) {
        String raw = ctx.args() == null ? "" : ctx.args().trim();
        String[] parts = raw.isEmpty() ? new String[0] : raw.split("\\s+", 2);
        String subcommand = parts.length == 0 ? "list" : parts[0].toLowerCase(java.util.Locale.ROOT);
        String argument = parts.length > 1 ? parts[1].trim() : null;
        try {
            String normalized = LlamaClient.normalizeLlamaServerUrl(serverUrl);
            LlamaClient client = new LlamaClient(normalized, apiKey);
            switch (subcommand) {
                case "list", "ls" -> {
                    List<com.fasterxml.jackson.databind.JsonNode> catalog = client.list(null);
                    StringBuilder sb = new StringBuilder();
                    for (com.fasterxml.jackson.databind.JsonNode entry : catalog) {
                        if (sb.length() > 0) sb.append("\n");
                        sb.append(entry.path("id").asText())
                                .append(" [").append(entry.path("status").path("value").asText("unknown")).append("]");
                    }
                    ctx.notify(sb.length() == 0 ? "No llama.cpp models" : sb.toString(), "info");
                }
                case "refresh", "reload" -> {
                    List<Model> models = registerProvider(ctx.getSession().getModelRuntime(), normalized, apiKey);
                    ctx.notify("Loaded " + models.size() + " llama.cpp model(s) from " + normalized, "info");
                }
                case "load" -> {
                    if (argument == null || argument.isBlank()) {
                        ctx.notify("Usage: /llama load <model>", "warning");
                        return;
                    }
                    client.load(argument, null);
                    ctx.notify("Load requested for " + argument, "info");
                }
                case "unload" -> {
                    if (argument == null || argument.isBlank()) {
                        ctx.notify("Usage: /llama unload <model>", "warning");
                        return;
                    }
                    client.unloadAndWait(argument, null);
                    ctx.notify("Unloaded " + argument, "info");
                }
                case "download" -> {
                    if (argument == null || argument.isBlank()) {
                        ctx.notify("Usage: /llama download <model>", "warning");
                        return;
                    }
                    client.download(argument, null);
                    ctx.notify("Download requested for " + argument, "info");
                }
                case "props" -> {
                    Map<String, Object> props = client.props(argument, null);
                    ctx.notify(welsione.pi.sdk.util.Json.stringify(props), "info");
                }
                default -> ctx.notify("Usage: /llama [list|refresh|load <id>|unload <id>|download <model>|props [id]]",
                        "warning");
            }
        } catch (Exception e) {
            ctx.notify("llama.cpp: " + (e.getMessage() == null ? e.toString() : e.getMessage()), "warning");
        }
    }
}
