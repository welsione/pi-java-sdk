package welsione.pi.sdk.ai;

import com.fasterxml.jackson.databind.JsonNode;
import welsione.pi.sdk.util.Json;

import java.io.IOException;
import java.io.InputStream;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Model catalog and lookup, the Java counterpart of pi's generated model catalog
 * ({@code @earendil-works/pi-ai} models).
 *
 * <p>The built-in catalog is a curated subset of pi's (the models most commonly used with
 * the SDK); costs are per-million-token rates in USD. Register custom models with
 * {@link #register} or build ad-hoc definitions with {@link #custom}.</p>
 */
public final class Models {

    private static final Map<String, Map<String, Model>> CATALOG = new ConcurrentHashMap<>();
    private static final Map<String, Map<String, Model>> IMAGE_CATALOG = new ConcurrentHashMap<>();
    private static final Map<String, Map<String, Model>> CLASSIFIER_CATALOG = new ConcurrentHashMap<>();
    private static final Map<String, Map<String, Model>> VIRTUAL_CATALOG = new ConcurrentHashMap<>();
    private static final Map<String, ProviderConfig> PROVIDERS = new ConcurrentHashMap<>();

    /** Per-provider configuration from {@code ~/.pi/agent/models.json}. */
    public static final class ProviderConfig {
        public String name;
        public String api;
        public String baseUrl;
        public String apiKey;
        public Map<String, String> headers;
        public Map<String, Object> compat;
        /** Optional custom stream handler for this provider (extension-registered). */
        public StreamFn streamFn;
        /** Optional image generation handlers keyed by image API id. */
        public Map<String, ImageApi> images;
        /** Optional classifier handlers keyed by classifier API id. */
        public Map<String, ClassifierApi> classifiers;
        /** Optional deferred response hooks for this provider. */
        public welsione.pi.sdk.ai.api.ApiRouter.DeferredOperations deferredOps;
        /** Optional custom OAuth configuration object (ProviderOAuth). */
        public Object oauth;
    }

    private Models() {
    }

    /** Provider-level configuration loaded from {@code models.json}, or {@code null}. */
    public static ProviderConfig providerConfig(String provider) {
        return provider == null ? null : PROVIDERS.get(provider.toLowerCase(Locale.ROOT));
    }

    /** The configured literal/env API key for a provider from {@code models.json}, if any. */
    public static String providerApiKey(String provider) {
        ProviderConfig config = providerConfig(provider);
        if (config == null || config.apiKey == null) {
            return null;
        }
        String resolved = Credentials.resolveConfigValue(config.apiKey);
        return resolved == null || resolved.isBlank() ? null : resolved;
    }

    /**
     * Load custom providers/models from a pi {@code models.json} file (default
     * {@code ~/.pi/agent/models.json}). Provider entries may add models, override the
     * {@code baseUrl}/headers/compat of a built-in provider's models, or define a new
     * provider. Each model may override {@code api} and {@code baseUrl} individually.
     *
     * @throws IllegalArgumentException when the file is not valid models.json
     */
    public static synchronized void loadCustomModels(Path modelsJson) {
        if (modelsJson == null || !Files.isRegularFile(modelsJson)) {
            return;
        }
        JsonNode root;
        try {
            root = Json.parse(Files.readString(modelsJson, StandardCharsets.UTF_8));
        } catch (IOException | RuntimeException e) {
            throw new IllegalArgumentException("Failed to read " + modelsJson + ": " + e.getMessage(), e);
        }
        JsonNode providers = root.path("providers");
        if (!providers.isObject()) {
            return;
        }
        var fields = providers.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> entry = fields.next();
            String providerId = entry.getKey();
            JsonNode config = entry.getValue();
            if (!config.isObject()) {
                continue;
            }
            ProviderConfig providerConfig = new ProviderConfig();
            providerConfig.api = textOrNull(config, "api");
            providerConfig.baseUrl = textOrNull(config, "baseUrl");
            providerConfig.apiKey = textOrNull(config, "apiKey");
            providerConfig.headers = readStringMap(config.get("headers"));
            providerConfig.compat = readObjectMap(config.get("compat"));
            PROVIDERS.put(providerId.toLowerCase(Locale.ROOT), providerConfig);

            Map<String, Model> existing = CATALOG.computeIfAbsent(providerId.toLowerCase(Locale.ROOT),
                    k -> new LinkedHashMap<>());
            // Provider-level settings apply to existing models of this provider (baseUrl,
            // headers, compat), like pi's applyModelsJson.
            if (providerConfig.baseUrl != null || providerConfig.headers != null || providerConfig.compat != null) {
                for (Map.Entry<String, Model> modelEntry : new ArrayList<>(existing.entrySet())) {
                    Model copy = modelEntry.getValue().copy();
                    if (providerConfig.baseUrl != null) {
                        copy.baseUrl = providerConfig.baseUrl;
                    }
                    copy.headers = mergeStringMaps(copy.headers, providerConfig.headers);
                    copy.compat = mergeObjectMaps(copy.compat, providerConfig.compat);
                    existing.put(modelEntry.getKey(), copy);
                }
            }
            JsonNode models = config.get("models");
            if (models == null || !models.isArray()) {
                continue;
            }
            for (JsonNode definition : models) {
                String id = textOrNull(definition, "id");
                if (id == null || id.isBlank()) {
                    continue;
                }
                Model model = parseModel(providerId, id, definition, providerConfig, existing.get(id));
                existing.put(id, model);
            }
        }
    }

    private static Model parseModel(String providerId, String id, JsonNode definition,
                                    ProviderConfig providerConfig, Model existing) {
        Model model = existing != null ? existing.copy() : new Model();
        model.provider = providerId;
        model.id = id;
        model.name = textOrNull(definition, "name");
        if (model.name == null) {
            model.name = id;
        }
        String api = textOrNull(definition, "api");
        if (api == null) {
            api = providerConfig.api;
        }
        if (api == null && existing != null) {
            api = existing.api;
        }
        if (api == null) {
            throw new IllegalArgumentException("Provider " + providerId + ", model " + id
                    + ": no \"api\" specified. Set it at provider or model level.");
        }
        model.api = api;
        String baseUrl = textOrNull(definition, "baseUrl");
        if (baseUrl == null) {
            baseUrl = providerConfig.baseUrl;
        }
        if (baseUrl == null && existing != null) {
            baseUrl = existing.baseUrl;
        }
        if (baseUrl == null) {
            throw new IllegalArgumentException("Provider " + providerId
                    + ": \"baseUrl\" is required when defining custom models.");
        }
        model.baseUrl = baseUrl;
        if (definition.has("reasoning")) {
            model.reasoning = definition.get("reasoning").asBoolean(model.reasoning);
        }
        if (definition.has("contextWindow")) {
            model.contextWindow = definition.get("contextWindow").asInt(model.contextWindow);
        } else if (model.contextWindow <= 0) {
            model.contextWindow = 128000;
        }
        if (definition.has("maxTokens")) {
            model.maxTokens = definition.get("maxTokens").asInt(model.maxTokens);
        } else if (model.maxTokens <= 0) {
            model.maxTokens = 16384;
        }
        JsonNode input = definition.get("input");
        if (input != null && input.isArray()) {
            List<String> modalities = new ArrayList<>();
            input.forEach(node -> modalities.add(node.asText()));
            model.input = modalities;
        } else if (model.input == null) {
            model.input = List.of("text");
        }
        JsonNode cost = definition.get("cost");
        if (cost != null && cost.isObject()) {
            if (model.cost == null) {
                model.cost = new Model.ModelCost();
            }
            model.cost.input = cost.path("input").asDouble(model.cost.input);
            model.cost.output = cost.path("output").asDouble(model.cost.output);
            model.cost.cacheRead = cost.path("cacheRead").asDouble(model.cost.cacheRead);
            model.cost.cacheWrite = cost.path("cacheWrite").asDouble(model.cost.cacheWrite);
        }
        JsonNode thinkingLevelMap = definition.get("thinkingLevelMap");
        if (thinkingLevelMap != null && thinkingLevelMap.isObject()) {
            Map<String, String> map = model.thinkingLevelMap == null
                    ? new LinkedHashMap<>() : new LinkedHashMap<>(model.thinkingLevelMap);
            var levels = thinkingLevelMap.fields();
            while (levels.hasNext()) {
                Map.Entry<String, JsonNode> level = levels.next();
                map.put(level.getKey(), level.getValue().isNull() ? null : level.getValue().asText());
            }
            model.thinkingLevelMap = map;
        }
        model.headers = mergeStringMaps(model.headers, readStringMap(definition.get("headers")));
        model.compat = mergeObjectMaps(model.compat, readObjectMap(definition.get("compat")));
        model.compat = mergeObjectMaps(model.compat, providerConfig.compat);
        model.samplingParams = mergeObjectMaps(model.samplingParams, readObjectMap(definition.get("samplingParams")));
        JsonNode inputLimits = definition.get("inputLimits");
        if (inputLimits != null && inputLimits.isObject()) {
            @SuppressWarnings("unchecked")
            Map<String, Object> limits = Json.MAPPER.convertValue(inputLimits, LinkedHashMap.class);
            model.inputLimits = limits;
        }
        String label = textOrNull(definition, "label");
        if (label != null) {
            model.label = label;
        }
        return model;
    }

    private static String textOrNull(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value != null && value.isTextual() ? value.asText() : null;
    }

    private static Map<String, String> readStringMap(JsonNode node) {
        if (node == null || !node.isObject()) {
            return null;
        }
        Map<String, String> map = new LinkedHashMap<>();
        var fields = node.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> entry = fields.next();
            map.put(entry.getKey(), entry.getValue().asText());
        }
        return map;
    }

    private static Map<String, Object> readObjectMap(JsonNode node) {
        if (node == null || !node.isObject()) {
            return null;
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> map = Json.MAPPER.convertValue(node, LinkedHashMap.class);
        return map;
    }

    private static Map<String, String> mergeStringMaps(Map<String, String> base, Map<String, String> override) {
        if (base == null && override == null) {
            return null;
        }
        Map<String, String> merged = new LinkedHashMap<>();
        if (base != null) {
            merged.putAll(base);
        }
        if (override != null) {
            merged.putAll(override);
        }
        return merged;
    }

    private static Map<String, Object> mergeObjectMaps(Map<String, Object> base, Map<String, Object> override) {
        if (base == null && override == null) {
            return null;
        }
        Map<String, Object> merged = new LinkedHashMap<>();
        if (base != null) {
            merged.putAll(base);
        }
        if (override != null) {
            merged.putAll(override);
        }
        return merged;
    }

    /** Registered provider ids (including virtual-only providers). */
    public static java.util.Set<String> getProviders() {
        return combinedProviderKeys();
    }

    /** Physical chat models only of a provider (no virtual catalog entries). */
    public static List<Model> getPhysicalModels(String provider) {
        Map<String, Model> models = CATALOG.get(provider.toLowerCase(Locale.ROOT));
        return models == null ? List.of() : new ArrayList<>(models.values());
    }

    /** Registered image models of a provider. */
    public static List<Model> getImageModels(String provider) {
        Map<String, Model> models = IMAGE_CATALOG.get(provider.toLowerCase(Locale.ROOT));
        return models == null ? List.of() : new ArrayList<>(models.values());
    }

    /** Registered classifier models of a provider. */
    public static List<Model> getClassifierModels(String provider) {
        Map<String, Model> models = CLASSIFIER_CATALOG.get(provider.toLowerCase(Locale.ROOT));
        return models == null ? List.of() : new ArrayList<>(models.values());
    }

    /** All registered classifier models. */
    public static List<Model> getAllClassifierModels() {
        List<Model> all = new ArrayList<>();
        for (Map<String, Model> models : CLASSIFIER_CATALOG.values()) all.addAll(models.values());
        return all;
    }

    /** Look up a classifier model by provider and id. */
    public static Model getClassifierModel(String provider, String id) {
        Map<String, Model> models = CLASSIFIER_CATALOG.get(provider.toLowerCase(Locale.ROOT));
        if (models == null) return null;
        Model exact = models.get(id);
        if (exact != null) return exact;
        for (Model model : models.values()) if (model.id.equalsIgnoreCase(id)) return model;
        return null;
    }

    /** All registered image models. */
    public static List<Model> getAllImageModels() {
        List<Model> all = new ArrayList<>();
        for (Map<String, Model> models : IMAGE_CATALOG.values()) {
            all.addAll(models.values());
        }
        return all;
    }

    /** Look up an image model by provider and id. */
    public static Model getImageModel(String provider, String id) {
        Map<String, Model> models = IMAGE_CATALOG.get(provider.toLowerCase(Locale.ROOT));
        if (models == null) return null;
        Model exact = models.get(id);
        if (exact != null) return exact;
        for (Model model : models.values()) {
            if (model.id.equalsIgnoreCase(id)) return model;
        }
        return null;
    }

    /** Register (or replace) a virtual catalog model. */
    public static void registerVirtualModel(Model model) {
        if (model == null || model.provider == null || model.id == null) return;
        VIRTUAL_CATALOG.computeIfAbsent(model.provider.toLowerCase(Locale.ROOT), k -> new LinkedHashMap<>())
                .put(model.id, model);
    }

    public static void unregisterVirtualModel(String provider, String id) {
        if (provider == null || id == null) return;
        Map<String, Model> models = VIRTUAL_CATALOG.get(provider.toLowerCase(Locale.ROOT));
        if (models != null) {
            models.remove(id);
            if (models.isEmpty()) VIRTUAL_CATALOG.remove(provider.toLowerCase(Locale.ROOT));
        }
    }

    public static Model getVirtualModel(String provider, String id) {
        if (provider == null || id == null) return null;
        Map<String, Model> models = VIRTUAL_CATALOG.get(provider.toLowerCase(Locale.ROOT));
        return models == null ? null : models.get(id);
    }

    public static List<Model> getVirtualModels(String provider) {
        Map<String, Model> models = VIRTUAL_CATALOG.get(provider.toLowerCase(Locale.ROOT));
        return models == null ? List.of() : new ArrayList<>(models.values());
    }

    public static List<Model> getAllVirtualModels() {
        List<Model> all = new ArrayList<>();
        for (Map<String, Model> models : VIRTUAL_CATALOG.values()) all.addAll(models.values());
        return all;
    }

    /** Physical chat model only (never a virtual catalog entry). */
    public static Model getPhysicalModel(String provider, String id) {
        Map<String, Model> models = CATALOG.get(provider.toLowerCase(Locale.ROOT));
        if (models == null) return null;
        Model exact = models.get(id);
        if (exact != null) return exact;
        for (Model model : models.values()) {
            if (model.id.equalsIgnoreCase(id)) return model;
        }
        return null;
    }

    /** All registered models of a provider, including virtual catalog entries. */
    public static List<Model> getModels(String provider) {
        Map<String, Model> models = CATALOG.get(provider.toLowerCase(Locale.ROOT));
        Map<String, Model> virtuals = VIRTUAL_CATALOG.get(provider.toLowerCase(Locale.ROOT));
        List<Model> result = new ArrayList<>();
        if (models != null) {
            for (Model model : models.values()) {
                if (virtuals != null && virtuals.containsKey(model.id) && "chat".equals(model.type == null ? "chat" : model.type)) {
                    continue;
                }
                result.add(model);
            }
        }
        if (virtuals != null) result.addAll(virtuals.values());
        return result;
    }

    /** Every registered chat model across providers, including virtual models. */
    public static List<Model> getAllModels() {
        List<Model> all = new ArrayList<>();
        for (String provider : new java.util.LinkedHashSet<>(combinedProviderKeys())) {
            all.addAll(getModels(provider));
        }
        return all;
    }

    private static java.util.Set<String> combinedProviderKeys() {
        java.util.Set<String> keys = new java.util.LinkedHashSet<>();
        keys.addAll(CATALOG.keySet());
        keys.addAll(VIRTUAL_CATALOG.keySet());
        return keys;
    }

    /**
     * Look up a model by provider and id. The id match is exact, then case-insensitive,
     * then a fuzzy contains-match on the name (pi's lookup order, simplified).
     *
     * @return the model, or {@code null} when unknown
     */
    public static Model getModel(String provider, String id) {
        Model virtual = getVirtualModel(provider, id);
        if (virtual != null) return virtual;
        Map<String, Model> models = CATALOG.get(provider.toLowerCase(Locale.ROOT));
        if (models == null) {
            return null;
        }
        Model exact = models.get(id);
        if (exact != null) {
            return exact;
        }
        for (Model model : models.values()) {
            if (model.id.equalsIgnoreCase(id)) {
                return model;
            }
        }
        String needle = id.toLowerCase(Locale.ROOT);
        for (Model model : models.values()) {
            if ((model.name != null && model.name.toLowerCase(Locale.ROOT).contains(needle))
                    || (model.id != null && model.id.contains(needle))) {
                return model;
            }
        }
        return null;
    }

    /** Look up a model by provider and id, or empty when unknown. */
    public static java.util.Optional<Model> findModel(String provider, String id) {
        return java.util.Optional.ofNullable(getModel(provider, id));
    }

    /**
     * Look up a model by {@code provider/id} string, or empty when unknown. Model ids may
     * themselves contain slashes (e.g. {@code magpie/qwen4/splash/qwen4}), so the longest
     * registered provider prefix wins before falling back to the first slash.
     */
    public static java.util.Optional<Model> find(String providerAndId) {
        if (providerAndId == null) {
            return java.util.Optional.empty();
        }
        String lowered = providerAndId.toLowerCase(Locale.ROOT);
        String bestProvider = null;
        for (String provider : combinedProviderKeys()) {
            if (lowered.startsWith(provider + "/")
                    && (bestProvider == null || provider.length() > bestProvider.length())) {
                bestProvider = provider;
            }
        }
        if (bestProvider != null) {
            Model model = getModel(bestProvider, providerAndId.substring(bestProvider.length() + 1));
            if (model != null) {
                return java.util.Optional.of(model);
            }
        }
        int slash = providerAndId.indexOf('/');
        if (slash <= 0 || slash == providerAndId.length() - 1) {
            return java.util.Optional.empty();
        }
        return findModel(providerAndId.substring(0, slash), providerAndId.substring(slash + 1));
    }

    /** The default model used when none is configured. */
    public static Model getDefaultModel() {
        Model model = getModel("anthropic", "claude-sonnet-4-5");
        if (model != null) {
            return model;
        }
        List<Model> all = getAllModels();
        if (!all.isEmpty()) {
            return all.get(0);
        }
        throw new IllegalStateException("Model catalog is empty");
    }

    /** Register provider-level configuration (models.json style) and its models. */
    public static void registerProvider(String providerId, ProviderConfig config, List<Model> models) {
        if (providerId == null) {
            return;
        }
        if (config != null) {
            PROVIDERS.put(providerId.toLowerCase(Locale.ROOT), config);
        }
        if (models != null) {
            for (Model model : models) {
                if (model.provider == null) {
                    model.provider = providerId;
                }
                register(model);
            }
        }
    }

    /** Remove a provider's configuration and models from the catalog. */
    public static void unregisterProvider(String providerId) {
        if (providerId == null) {
            return;
        }
        PROVIDERS.remove(providerId.toLowerCase(Locale.ROOT));
        CATALOG.remove(providerId.toLowerCase(Locale.ROOT));
        IMAGE_CATALOG.remove(providerId.toLowerCase(Locale.ROOT));
        CLASSIFIER_CATALOG.remove(providerId.toLowerCase(Locale.ROOT));
        VIRTUAL_CATALOG.remove(providerId.toLowerCase(Locale.ROOT));
    }

    /** Register (or replace) a classifier model at runtime. */
    public static void registerClassifier(Model model) {
        if (model != null && model.provider != null && model.id != null) {
            CLASSIFIER_CATALOG.computeIfAbsent(model.provider.toLowerCase(Locale.ROOT),
                    k -> new LinkedHashMap<>()).put(model.id, model);
        }
    }

    /** Register (or replace) a model in the catalog. */
    public static void register(Model model) {
        CATALOG.computeIfAbsent(model.provider.toLowerCase(Locale.ROOT), k -> new LinkedHashMap<>())
                .put(model.id, model);
    }

    /** Remove a model from the catalog (test helper). */
    public static void unregister(String provider, String id) {
        Map<String, Model> models = CATALOG.get(provider.toLowerCase(Locale.ROOT));
        if (models != null) {
            models.remove(id);
        }
    }

    /**
     * Start a custom model definition. Finish with {@link Builder#build()} and pass it to
     * {@link #register}, or use it directly as the session model.
     */
    public static Builder custom(String provider, String id) {
        return new Builder(provider, id);
    }

    /** Fluent builder for custom models (OpenAI-compatible servers, proxies, new models). */
    public static final class Builder {
        private final Model model;

        Builder(String provider, String id) {
            model = new Model();
            model.provider = provider;
            model.id = id;
            model.name = id;
        }

        public Builder name(String value) {
            model.name = value;
            return this;
        }

        public Builder api(String value) {
            model.api = value;
            return this;
        }

        public Builder baseUrl(String value) {
            model.baseUrl = value;
            return this;
        }

        public Builder reasoning(boolean value) {
            model.reasoning = value;
            return this;
        }

        public Builder input(String... modalities) {
            model.input = List.of(modalities);
            return this;
        }

        /** Cost rates per million tokens. */
        public Builder cost(double input, double output, double cacheRead, double cacheWrite) {
            model.cost = new Model.ModelCost(input, output, cacheRead, cacheWrite);
            return this;
        }

        public Builder contextWindow(int value) {
            model.contextWindow = value;
            return this;
        }

        public Builder maxTokens(int value) {
            model.maxTokens = value;
            return this;
        }

        /** Map a pi thinking level to a provider value; {@code null} marks it unsupported. */
        public Builder thinkingLevel(String piLevel, String providerValue) {
            if (model.thinkingLevelMap == null) {
                model.thinkingLevelMap = new LinkedHashMap<>();
            }
            model.thinkingLevelMap.put(piLevel, providerValue);
            return this;
        }

        public Builder header(String name, String value) {
            if (model.headers == null) {
                model.headers = new LinkedHashMap<>();
            }
            model.headers.put(name, value);
            return this;
        }

        public Builder compat(String key, Object value) {
            if (model.compat == null) {
                model.compat = new LinkedHashMap<>();
            }
            model.compat.put(key, value);
            return this;
        }

        public Model build() {
            if (model.api == null) {
                throw new IllegalStateException("Model api is required (anthropic-messages, openai-completions, google-generative-ai)");
            }
            if (model.baseUrl == null) {
                throw new IllegalStateException("Model baseUrl is required");
            }
            if (model.input == null) {
                model.input = List.of("text");
            }
            return model;
        }
    }

    static {
        // ---- Anthropic (anthropic-messages) ----
        anthropic("claude-opus-4-5", "Claude Opus 4.5", 5, 25, 0.5, 6.25, 200_000, 64_000);
        anthropic("claude-sonnet-4-5", "Claude Sonnet 4.5", 3, 15, 0.3, 3.75, 200_000, 64_000);
        anthropic("claude-haiku-4-5", "Claude Haiku 4.5", 1, 5, 0.1, 1.25, 200_000, 64_000);
        anthropic("claude-opus-4-1", "Claude Opus 4.1", 15, 75, 1.5, 18.75, 200_000, 32_000);
        anthropic("claude-sonnet-4-0", "Claude Sonnet 4", 3, 15, 0.3, 3.75, 200_000, 64_000);

        // ---- OpenAI (served through the OpenAI-compatible chat completions API) ----
        openai("gpt-5", "GPT-5", 1.25, 10, 0.125, 0, 400_000, 128_000, true, "minimal", "low", "medium", "high");
        openai("gpt-5-mini", "GPT-5 Mini", 0.25, 2, 0.025, 0, 400_000, 128_000, true, "minimal", "low", "medium", "high");
        openai("gpt-4.1", "GPT-4.1", 2, 8, 0.5, 0, 1_047_576, 32_768, false);
        openai("gpt-4o", "GPT-4o", 2.5, 10, 1.25, 0, 128_000, 16_384, false);
        openai("o3", "o3", 2, 8, 0.5, 0, 200_000, 100_000, true, "low", "medium", "high");

        // ---- DeepSeek (openai-completions) ----
        deepseek("deepseek-chat", "DeepSeek Chat", 0.27, 1.10, 0.07, 0, 65_536, 8_192, false);
        deepseek("deepseek-reasoner", "DeepSeek Reasoner", 0.27, 1.10, 0.07, 0, 65_536, 65_536, true);

        // ---- Google (google-generative-ai) ----
        google("gemini-2.5-pro", "Gemini 2.5 Pro", 0.75, 3.75, 0.075, 0, 1_048_576, 65_536);
        google("gemini-2.5-flash", "Gemini 2.5 Flash", 0.3, 2.5, 0.03, 0, 1_048_576, 65_536);

        // The full pi model catalog (generated from @earendil-works/pi-ai) takes
        // precedence over the curated fallback entries above.
        loadBuiltinCatalog();
        loadImageCatalog();
        loadClassifierCatalog();
    }

    private static void loadImageCatalog() {
        try (InputStream in = Models.class.getResourceAsStream("/welsione/pi/sdk/ai/image-models-catalog.json")) {
            if (in == null) return;
            JsonNode array = Json.MAPPER.readTree(in);
            if (array == null || !array.isArray()) return;
            for (JsonNode node : array) {
                try {
                    Model model = Json.MAPPER.treeToValue(node, Model.class);
                    if (model.id != null && model.provider != null && model.api != null) {
                        IMAGE_CATALOG.computeIfAbsent(model.provider.toLowerCase(Locale.ROOT), k -> new LinkedHashMap<>())
                                .put(model.id, model);
                    }
                } catch (Exception ignored) {
                    // Skip malformed image entries.
                }
            }
        } catch (IOException ignored) {
            // No image catalog resource.
        }
    }

    private static void loadClassifierCatalog() {
        try (InputStream in = Models.class.getResourceAsStream("/welsione/pi/sdk/ai/classifier-models-catalog.json")) {
            if (in == null) return;
            JsonNode array = Json.MAPPER.readTree(in);
            if (array == null || !array.isArray()) return;
            for (JsonNode node : array) {
                try {
                    Model model = Json.MAPPER.treeToValue(node, Model.class);
                    if (model.id != null && model.provider != null && model.api != null) {
                        CLASSIFIER_CATALOG.computeIfAbsent(model.provider.toLowerCase(Locale.ROOT),
                                k -> new LinkedHashMap<>()).put(model.id, model);
                    }
                } catch (Exception ignored) {
                }
            }
        } catch (IOException ignored) {
        }
    }

    private static void loadBuiltinCatalog() {
        try (InputStream in = Models.class.getResourceAsStream("/welsione/pi/sdk/ai/models-catalog.json")) {
            if (in == null) {
                return;
            }
            JsonNode array = Json.MAPPER.readTree(in);
            if (array == null || !array.isArray()) {
                return;
            }
            for (JsonNode node : array) {
                try {
                    Model model = Json.MAPPER.treeToValue(node, Model.class);
                    if (model.id != null && model.provider != null && model.api != null && model.name != null) {
                        register(model);
                    }
                } catch (Exception ignored) {
                    // Skip malformed catalog entries rather than failing startup.
                }
            }
        } catch (IOException ignored) {
            // Catalog resource unreadable: keep the curated fallback entries.
        }
    }

    private static void anthropic(String id, String name, double in, double out, double cacheRead, double cacheWrite,
                                  int contextWindow, int maxTokens) {
        Model model = new Model(id, name, "anthropic-messages", "anthropic", "https://api.anthropic.com");
        model.reasoning = true;
        model.input = List.of("text", "image");
        model.cost = new Model.ModelCost(in, out, cacheRead, cacheWrite);
        model.contextWindow = contextWindow;
        model.maxTokens = maxTokens;
        register(model);
    }

    private static void openai(String id, String name, double in, double out, double cacheRead, double cacheWrite,
                               int contextWindow, int maxTokens, boolean reasoning, String... thinkingLevels) {
        Model model = new Model(id, name, "openai-completions", "openai", "https://api.openai.com/v1");
        model.reasoning = reasoning;
        model.input = List.of("text", "image");
        model.cost = new Model.ModelCost(in, out, cacheRead, cacheWrite);
        model.contextWindow = contextWindow;
        model.maxTokens = maxTokens;
        if (reasoning) {
            model.thinkingLevelMap = new LinkedHashMap<>();
            model.thinkingLevelMap.put("off", null);
            for (String level : thinkingLevels) {
                model.thinkingLevelMap.put(level, level);
            }
            model.thinkingLevelMap.put("xhigh", null);
            model.thinkingLevelMap.put("max", null);
        }
        register(model);
    }

    private static void deepseek(String id, String name, double in, double out, double cacheRead, double cacheWrite,
                                 int contextWindow, int maxTokens, boolean reasoning) {
        Model model = new Model(id, name, "openai-completions", "deepseek", "https://api.deepseek.com");
        model.reasoning = reasoning;
        model.input = List.of("text");
        model.cost = new Model.ModelCost(in, out, cacheRead, cacheWrite);
        model.contextWindow = contextWindow;
        model.maxTokens = maxTokens;
        if (reasoning) {
            model.thinkingLevelMap = new LinkedHashMap<>();
            model.thinkingLevelMap.put("off", null);
        }
        register(model);
    }

    private static void google(String id, String name, double in, double out, double cacheRead, double cacheWrite,
                               int contextWindow, int maxTokens) {
        Model model = new Model(id, name, "google-generative-ai", "google", "https://generativelanguage.googleapis.com/v1beta");
        model.reasoning = true;
        model.input = List.of("text", "image");
        model.cost = new Model.ModelCost(in, out, cacheRead, cacheWrite);
        model.contextWindow = contextWindow;
        model.maxTokens = maxTokens;
        register(model);
    }
}