package welsione.pi.sdk.core;

import welsione.pi.sdk.ai.AssistantMessageEventStream;
import welsione.pi.sdk.ai.Credentials;
import welsione.pi.sdk.ai.Message;
import welsione.pi.sdk.ai.Model;
import welsione.pi.sdk.ai.Models;
import welsione.pi.sdk.ai.StreamOptions;
import welsione.pi.sdk.ai.StreamFn;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Model runtime for sessions: resolves models and credentials, caches auth state, and
 * produces the stream function a session runs with. Ported from pi's
 * {@code model-registry.js} and {@code AuthStorage} in spirit.
 */
public final class ModelRuntime {

    /** Options for {@link #create(CreateOptions)} (pi's {@code CreateModelRuntimeOptions}). */
    public static final class CreateOptions {
        public java.nio.file.Path authPath;
        public java.nio.file.Path modelsPath;
        public boolean allowModelNetwork;
        public boolean refreshOnCreate = true;
        public String catalogBaseUrl = "https://pi.dev";
        public long modelRefreshTimeoutMs = 4000;

        public CreateOptions authPath(java.nio.file.Path value) { authPath = value; return this; }
        public CreateOptions modelsPath(java.nio.file.Path value) { modelsPath = value; return this; }
        public CreateOptions allowModelNetwork(boolean value) { allowModelNetwork = value; return this; }
        public CreateOptions refreshOnCreate(boolean value) { refreshOnCreate = value; return this; }
        public CreateOptions catalogBaseUrl(String value) { catalogBaseUrl = value; return this; }
        public CreateOptions modelRefreshTimeoutMs(long value) { modelRefreshTimeoutMs = value; return this; }
    }

    private final Map<String, String> authCache = new LinkedHashMap<>();
    private final Map<String, String> runtimeKeys = new LinkedHashMap<>();
    private Model currentModel;
    private StreamOptions currentStreamOptions;
    /** Explicit API key override (tests, or callers that manage credentials themselves). */
    private String fixedApiKey;
    /** Agent directory used for auth.json lookup (defaults to ~/.pi/agent). */
    private java.nio.file.Path agentDir = Credentials.defaultAgentDir();
    /** Explicit auth.json path override from {@link CreateOptions}. */
    private java.nio.file.Path authPath;
    private String catalogBaseUrl = "https://pi.dev";
    private boolean allowModelNetwork;
    private long modelRefreshTimeoutMs = 4000;
    private java.nio.file.Path modelsStorePath;

    private ModelRuntime(Model model, StreamOptions options) {
        this.currentModel = model;
        this.currentStreamOptions = options;
    }

    /** Auth check result for a provider. */
    public record AuthCheck(boolean authenticated, String source) {
    }

    /** Provider ids known to the catalog. */
    public List<String> getProviders() {
        return new java.util.ArrayList<>(Models.getProviders());
    }

    public List<String> getRegisteredProviderIds() {
        return getProviders();
    }

    /** Provider configuration from models.json, if any. */
    public Models.ProviderConfig getProvider(String providerId) {
        return Models.providerConfig(providerId);
    }

    public List<Model> getAllModels(String providerId) {
        return getModels(providerId);
    }

    /** Register a provider configuration and its models at runtime. */
    public void registerProvider(String providerId, Models.ProviderConfig config, List<Model> models) {
        Models.registerProvider(providerId, config, models);
    }

    /** Remove a provider and its models at runtime. */
    public void unregisterProvider(String providerId) {
        Models.unregisterProvider(providerId);
        authCache.remove(providerId);
        runtimeKeys.remove(providerId);
    }

    /** Credential info for a provider (same as {@link #checkAuth}). */
    public AuthCheck getAuth(String providerId) {
        return checkAuth(providerId);
    }

    /** Check configured credentials for a provider. */
    public AuthCheck checkAuth(String provider) {
        if (fixedApiKey != null && (currentModel == null || currentModel.provider == null
                || currentModel.provider.equalsIgnoreCase(provider))) {
            return new AuthCheck(true, "runtime api key");
        }
        if (runtimeKeys.containsKey(provider)) {
            return new AuthCheck(true, "runtime api key");
        }
        if (Models.providerApiKey(provider) != null) {
            return new AuthCheck(true, "configured API key");
        }
        if (authPath != null) {
            return Credentials.readStoredCredential(authPath, provider) != null
                    ? new AuthCheck(true, "stored credential") : null;
        }
        return Credentials.resolve(provider, agentDir) != null
                ? new AuthCheck(true, "configured credential") : null;
    }

    /** Store an API-key credential in auth.json and use it in this runtime. */
    public void loginWithApiKey(String provider, String apiKey) {
        java.nio.file.Path target = authPath != null ? authPath : agentDir.resolve("auth.json");
        Credentials.writeStoredCredential(target, provider, apiKey);
        runtimeKeys.put(provider, apiKey);
        runtimeKeys.put(provider.toLowerCase(java.util.Locale.ROOT), apiKey);
        authCache.remove(provider);
        authCache.clear();
    }

    /** Remove stored and runtime credentials for a provider. */
    public void logout(String provider) {
        java.nio.file.Path target = authPath != null ? authPath : agentDir.resolve("auth.json");
        Credentials.removeStoredCredential(target, provider);
        runtimeKeys.remove(provider);
        runtimeKeys.remove(provider.toLowerCase(java.util.Locale.ROOT));
        authCache.remove(provider);
    }

    public boolean isUsingOAuth(String providerId) {
        java.nio.file.Path target = authPath != null ? authPath : agentDir.resolve("auth.json");
        Credentials.StoredCredential stored = Credentials.readStoredCredentialFull(target, providerId);
        return stored != null && stored.isOAuth();
    }

    public boolean isUsingSubscription(String providerId) {
        return false;
    }

    /** Refresh model catalogs from the remote catalog endpoint (pi's remote-catalog-provider). */
    public boolean refresh() {
        return refreshRemoteCatalog();
    }

    /** Fetch pi.dev model catalogs for all known providers, merging new models and caching the result. */
    private boolean refreshRemoteCatalog() {
        if (modelsStorePath == null) {
            modelsStorePath = agentDir.resolve("models-store.json");
        }
        boolean changed = false;
        com.fasterxml.jackson.databind.node.ObjectNode store = com.fasterxml.jackson.databind.node.ObjectNode.class
                .cast(welsione.pi.sdk.util.Json.MAPPER.createObjectNode());
        if (java.nio.file.Files.isRegularFile(modelsStorePath)) {
            try {
                com.fasterxml.jackson.databind.JsonNode existing = welsione.pi.sdk.util.Json.MAPPER
                        .readTree(java.nio.file.Files.readString(modelsStorePath));
                if (existing instanceof com.fasterxml.jackson.databind.node.ObjectNode obj) {
                    store = obj;
                }
            } catch (Exception ignored) {
                // Malformed cache: start fresh.
            }
        }
        java.net.http.HttpClient client = java.net.http.HttpClient.newBuilder()
                .connectTimeout(java.time.Duration.ofMillis(modelRefreshTimeoutMs))
                .build();
        java.util.List<String> providers = new java.util.ArrayList<>(Models.getProviders());
        for (String provider : providers) {
            String url = catalogBaseUrl.replaceAll("/+$", "") + "/api/models/providers/"
                    + java.net.URLEncoder.encode(provider, java.nio.charset.StandardCharsets.UTF_8)
                    + "?types=chat,image,classifier";
            try {
                java.net.http.HttpRequest request = java.net.http.HttpRequest.newBuilder(java.net.URI.create(url))
                        .header("Accept", "application/json")
                        .header("User-Agent", "pi-java-sdk/0.1.0")
                        .timeout(java.time.Duration.ofMillis(modelRefreshTimeoutMs))
                        .GET().build();
                java.net.http.HttpResponse<String> response = client.send(request,
                        java.net.http.HttpResponse.BodyHandlers.ofString(java.nio.charset.StandardCharsets.UTF_8));
                if (response.statusCode() == 404 || response.statusCode() == 501) {
                    continue;
                }
                if (response.statusCode() < 200 || response.statusCode() >= 300) {
                    continue;
                }
                com.fasterxml.jackson.databind.JsonNode body = welsione.pi.sdk.util.Json.parse(response.body());
                com.fasterxml.jackson.databind.JsonNode entries = body;
                if (body.isObject()) {
                    if (body.path("models").isArray()) {
                        entries = body.get("models");
                    } else {
                        com.fasterxml.jackson.databind.node.ArrayNode arr = welsione.pi.sdk.util.Json.MAPPER.createArrayNode();
                        body.elements().forEachRemaining(arr::add);
                        entries = arr;
                    }
                }
                if (!entries.isArray()) {
                    continue;
                }
                com.fasterxml.jackson.databind.node.ArrayNode modelNodes = welsione.pi.sdk.util.Json.MAPPER.createArrayNode();
                for (com.fasterxml.jackson.databind.JsonNode entry : entries) {
                    if (entry == null || !entry.isObject() || !entry.has("id")) {
                        continue;
                    }
                    String type = entry.path("type").asText("chat");
                    if (!"chat".equals(type)) {
                        continue;
                    }
                    try {
                        Model model = welsione.pi.sdk.util.Json.MAPPER.treeToValue(entry, Model.class);
                        model.provider = provider;
                        if (model.api == null && entry.path("api").isTextual()) {
                            model.api = entry.path("api").asText();
                        }
                        Models.register(model);
                        modelNodes.add(entry);
                        changed = true;
                    } catch (Exception ignored) {
                        // Skip malformed remote entries.
                    }
                }
                com.fasterxml.jackson.databind.node.ObjectNode providerEntry = store.putObject(provider);
                providerEntry.put("checkedAt", System.currentTimeMillis());
                providerEntry.set("models", modelNodes);
            } catch (Exception ignored) {
                // Network failure for one provider does not block other catalog refreshes.
            }
        }
        try {
            if (modelsStorePath.getParent() != null) {
                java.nio.file.Files.createDirectories(modelsStorePath.getParent());
            }
            java.nio.file.Files.writeString(modelsStorePath,
                    welsione.pi.sdk.util.Json.MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(store) + "\n");
        } catch (java.io.IOException ignored) {
            // Best-effort cache persistence.
        }
        return changed;
    }

    /** Restore cached remote catalog models from models-store.json (offline overlay). */
    private void loadCachedCatalog() {
        if (modelsStorePath == null || !java.nio.file.Files.isRegularFile(modelsStorePath)) {
            return;
        }
        try {
            com.fasterxml.jackson.databind.JsonNode store = welsione.pi.sdk.util.Json.MAPPER
                    .readTree(java.nio.file.Files.readString(modelsStorePath));
            if (!store.isObject()) {
                return;
            }
            var providers = store.fields();
            while (providers.hasNext()) {
                var providerEntry = providers.next();
                String provider = providerEntry.getKey();
                com.fasterxml.jackson.databind.JsonNode models = providerEntry.getValue().path("models");
                if (!models.isArray()) {
                    continue;
                }
                for (com.fasterxml.jackson.databind.JsonNode entry : models) {
                    try {
                        Model model = welsione.pi.sdk.util.Json.MAPPER.treeToValue(entry, Model.class);
                        model.provider = provider;
                        if (model.api != null) {
                            Models.register(model);
                        }
                    } catch (Exception ignored) {
                        // Skip malformed cache entries.
                    }
                }
            }
        } catch (Exception ignored) {
            // Ignore malformed cache.
        }
    }

    /** Synchronous placeholder for pending credential writes. */
    public void settleCredentialWrites() {
        // Writes in this port are synchronous.
    }

    /** Configured/stored provider ids. */
    public List<String> listCredentials() {
        List<String> result = new java.util.ArrayList<>();
        for (String provider : Models.getProviders()) {
            if (checkAuth(provider) != null) {
                result.add(provider);
            }
        }
        for (String provider : runtimeKeys.keySet()) {
            if (!result.contains(provider)) {
                result.add(provider);
            }
        }
        return result;
    }

    /** Create a runtime with the default agent dir (pi's {@code ModelRuntime.create}). */
    public static ModelRuntime create() {
        return create(new CreateOptions());
    }

    /** Create a runtime with custom auth/models paths. */
    public static ModelRuntime create(CreateOptions options) {
        CreateOptions opts = options == null ? new CreateOptions() : options;
        java.nio.file.Path dir = Credentials.defaultAgentDir();
        if (opts.authPath != null && opts.authPath.getParent() != null) {
            dir = opts.authPath.getParent();
        }
        java.nio.file.Path modelsFile = opts.modelsPath != null ? opts.modelsPath : dir.resolve("models.json");
        Models.loadCustomModels(modelsFile);
        ModelRuntime runtime = new ModelRuntime(Models.getDefaultModel(), StreamOptions.defaults());
        runtime.withAgentDir(dir);
        runtime.authPath = opts.authPath;
        runtime.catalogBaseUrl = opts.catalogBaseUrl == null ? "https://pi.dev" : opts.catalogBaseUrl;
        runtime.allowModelNetwork = opts.allowModelNetwork;
        runtime.modelRefreshTimeoutMs = opts.modelRefreshTimeoutMs > 0 ? opts.modelRefreshTimeoutMs : 4000;
        runtime.modelsStorePath = dir.resolve("models-store.json");
        runtime.loadCachedCatalog();
        if (opts.allowModelNetwork && opts.refreshOnCreate) {
            runtime.refresh();
        }
        return runtime;
    }

    /** Create a runtime loading models.json and credentials from {@code agentDir}. */
    public static ModelRuntime create(java.nio.file.Path agentDir) {
        return create(new CreateOptions().authPath(agentDir == null ? null : agentDir.resolve("auth.json"))
                .modelsPath(agentDir == null ? null : agentDir.resolve("models.json")));
    }

    /** Sync snapshot of available models (models whose provider has credentials). */
    public List<Model> getAvailable() {
        return getAvailableSnapshot();
    }

    /** Set an in-memory runtime API key override for a provider. */
    public ModelRuntime setRuntimeApiKey(String provider, String apiKey) {
        if (provider == null) {
            return this;
        }
        if (apiKey == null) {
            runtimeKeys.remove(provider);
            runtimeKeys.remove(provider.toLowerCase(java.util.Locale.ROOT));
        } else {
            runtimeKeys.put(provider, apiKey);
            runtimeKeys.put(provider.toLowerCase(java.util.Locale.ROOT), apiKey);
        }
        authCache.clear();
        return this;
    }

    /** Remove an in-memory runtime API key override. */
    public ModelRuntime removeRuntimeApiKey(String provider) {
        return setRuntimeApiKey(provider, null);
    }

    /** Models of a provider (or all models when null). */
    public List<Model> getModels(String provider) {
        return provider == null ? Models.getAllModels() : Models.getModels(provider);
    }

    public List<Model> getModels() {
        return Models.getAllModels();
    }

    /** Look up a model by provider and id. */
    public Model getModel(String provider, String id) {
        return Models.getModel(provider, id);
    }

    /** Models whose provider has configured credentials. */
    public List<Model> getAvailableSnapshot() {
        List<Model> available = new java.util.ArrayList<>();
        for (Model model : Models.getAllModels()) {
            if (hasConfiguredAuth(model.provider)) {
                available.add(model);
            }
        }
        return available;
    }

    /** Whether credentials are configured for a provider. */
    public boolean hasConfiguredAuth(String provider) {
        if (fixedApiKey != null && (currentModel == null || currentModel.provider == null
                || currentModel.provider.equalsIgnoreCase(provider))) {
            return true;
        }
        if (runtimeKeys.containsKey(provider)
                || (provider != null && runtimeKeys.containsKey(provider.toLowerCase(java.util.Locale.ROOT)))) {
            return true;
        }
        if (provider != null && nativeProviders.containsKey(provider)) return true;
        if (provider != null && !Models.getVirtualModels(provider).isEmpty()
                && Models.getPhysicalModels(provider).isEmpty()) {
            return true;
        }
        return Credentials.resolve(provider, agentDir) != null;
    }

    public boolean hasConfiguredAuth(Model model) {
        return hasConfiguredAuth(model.provider);
    }

    /** Stream one response using this runtime's credentials and model resolution. */
    public AssistantMessageEventStream stream(Model model, List<Message> context, StreamOptions options) {
        return streamWithRouting(model, context, options);
    }

    /** Blocking convenience wrapper around {@link #stream}. */
    public Message.AssistantMessage complete(Model model, List<Message> context, StreamOptions options) {
        return stream(model, context, options).awaitResult();
    }

    /** Stream using a simple reasoning-level option (same as stream with reasoning set). */
    public AssistantMessageEventStream streamSimple(Model model, List<Message> context, StreamOptions options) {
        return streamWithRouting(model, context, options);
    }

    public Message.AssistantMessage completeSimple(Model model, List<Message> context, StreamOptions options) {
        return complete(model, context, options);
    }

    /** Models of a given type (chat or image; classifier models are not cataloged here). */
    public List<Model> getModelsOfType(String type, String providerId) {
        if (type == null || "chat".equalsIgnoreCase(type)) {
            return getModels(providerId);
        }
        if ("image".equalsIgnoreCase(type)) {
            return providerId == null ? Models.getAllImageModels() : Models.getImageModels(providerId);
        }
        if ("classifier".equalsIgnoreCase(type)) {
            return providerId == null ? Models.getAllClassifierModels() : Models.getClassifierModels(providerId);
        }
        return List.of();
    }

    public Model getModelOfType(String type, String providerId, String modelId) {
        if (type == null || "chat".equalsIgnoreCase(type)) {
            return getModel(providerId, modelId);
        }
        if ("image".equalsIgnoreCase(type)) {
            return Models.getImageModel(providerId, modelId);
        }
        if ("classifier".equalsIgnoreCase(type)) {
            return Models.getClassifierModel(providerId, modelId);
        }
        return null;
    }

    /** Generate images using the model's image API (pi's {@code generateImages}). */
    public welsione.pi.sdk.ai.AssistantImages generateImages(Model model, welsione.pi.sdk.ai.ImagesContext context,
                                                        welsione.pi.sdk.ai.ImagesOptions options) {
        Object nativeProvider = nativeProviders.get(model.provider);
        if (nativeProvider instanceof welsione.pi.sdk.ai.Provider provider) {
            return provider.generateImages(model, context, options == null ? new welsione.pi.sdk.ai.ImagesOptions() : options);
        }
        Models.ProviderConfig providerConfig = Models.providerConfig(model.provider);
        welsione.pi.sdk.ai.ImageApi api = providerConfig != null && providerConfig.images != null
                ? providerConfig.images.get(model.api) : null;
        if (api == null) api = welsione.pi.sdk.ai.ImageApis.get(model.api);
        if (api == null) {
            welsione.pi.sdk.ai.AssistantImages output = new welsione.pi.sdk.ai.AssistantImages();
            output.api = model.api;
            output.provider = model.provider;
            output.model = model.id;
            output.stopReason = "error";
            output.errorMessage = "Unknown image API: " + model.api;
            return output;
        }
        return api.generateImages(model, context, options == null ? new welsione.pi.sdk.ai.ImagesOptions() : options);
    }

    /** Classify with the model's classifier API (pi's {@code classify}). */
    public welsione.pi.sdk.ai.ClassifierResult classify(Model model, welsione.pi.sdk.ai.ClassifierContext context,
                                                   welsione.pi.sdk.ai.ClassifierOptions options) {
        Object nativeProvider = nativeProviders.get(model.provider);
        if (nativeProvider instanceof welsione.pi.sdk.ai.Provider provider) {
            return provider.classify(model, context, options == null ? new welsione.pi.sdk.ai.ClassifierOptions() : options);
        }
        Models.ProviderConfig providerConfig = Models.providerConfig(model.provider);
        welsione.pi.sdk.ai.ClassifierApi api = providerConfig != null && providerConfig.classifiers != null
                ? providerConfig.classifiers.get(model.api) : null;
        if (api == null) api = welsione.pi.sdk.ai.ClassifierApis.get(model.api);
        if (api == null) {
            welsione.pi.sdk.ai.ClassifierResult output = new welsione.pi.sdk.ai.ClassifierResult();
            output.api = model.api;
            output.provider = model.provider;
            output.model = model.id;
            output.stopReason = "error";
            output.errorMessage = "Unknown classifier API: " + model.api;
            return output;
        }
        return api.classify(model, context, options == null ? new welsione.pi.sdk.ai.ClassifierOptions() : options);
    }

    /** Available models of a type (chat, image, classifier) whose provider has credentials. */
    public List<Model> getAvailableOfType(String type, String providerId) {
        List<Model> result = new java.util.ArrayList<>();
        for (Model model : getModelsOfType(type, providerId)) {
            if (hasConfiguredAuth(model.provider)) result.add(model);
        }
        return result;
    }

    public String getProviderDisplayName(String providerId) {
        return providerId;
    }

    /** All known models of any type whose provider has credentials, optionally for one provider. */
    public List<Model> getAllAvailable(String providerId) {
        List<Model> result = new java.util.ArrayList<>();
        for (Model model : getModels(providerId)) if (hasConfiguredAuth(model.provider)) result.add(model);
        for (Model model : getModelsOfType("image", providerId)) if (hasConfiguredAuth(model.provider)) result.add(model);
        for (Model model : getModelsOfType("classifier", providerId)) if (hasConfiguredAuth(model.provider)) result.add(model);
        return result;
    }

    public List<Model> getAllAvailable() {
        return getAllAvailable(null);
    }

    /** Compatibility request config used when provider auth is unconfigured. */
    public Map<String, Object> getCompatibilityRequestConfig(Model model) {
        Map<String, Object> result = new LinkedHashMap<>();
        Models.ProviderConfig config = model == null ? null : Models.providerConfig(model.provider);
        if (config != null && config.headers != null) result.put("headers", config.headers);
        return result;
    }

    /** Provider auth status for UIs ({@code {configured, source}}). */
    public Map<String, Object> getProviderAuthStatus(String providerId) {
        Map<String, Object> status = new LinkedHashMap<>();
        if (providerId != null && nativeProviders.containsKey(providerId)) {
            status.put("configured", true);
            status.put("source", "native");
            return status;
        }
        if (runtimeKeys.containsKey(providerId)
                || (providerId != null && runtimeKeys.containsKey(providerId.toLowerCase(java.util.Locale.ROOT)))) {
            status.put("configured", true);
            status.put("source", "runtime");
            return status;
        }
        AuthCheck check = checkAuth(providerId);
        if (check != null) {
            status.put("configured", true);
            status.put("source", check.source());
        } else {
            status.put("configured", false);
        }
        return status;
    }

    /** A catalog chat model that is not virtual. */
    public Model getPhysicalModel(String providerId, String modelId) {
        return Models.getPhysicalModel(providerId, modelId);
    }

    private final Map<String, Object> nativeProviders = new LinkedHashMap<>();
    private final Map<String, Object> virtualModels = new LinkedHashMap<>();
    private final Map<String, welsione.pi.sdk.ai.VirtualModels.VirtualModelDefinition> virtualDefinitions = new LinkedHashMap<>();
    private welsione.pi.sdk.ai.ClientIdentity.Identity clientIdentity;

    public void registerNativeProvider(Object provider) {
        if (provider == null) return;
        try {
            java.lang.reflect.Field idField = provider.getClass().getField("id");
            Object id = idField.get(provider);
            if (id != null) nativeProviders.put(String.valueOf(id), provider);
        } catch (Exception ignored) {
            nativeProviders.put(provider.getClass().getName(), provider);
        }
    }

    public void registerNativeProvider(String providerId, Object provider) {
        if (providerId != null && provider != null) nativeProviders.put(providerId, provider);
    }

    public void registerNativeProvider(welsione.pi.sdk.ai.Provider provider) {
        if (provider == null || provider.id() == null) return;
        nativeProviders.put(provider.id(), provider);
        java.util.List<Model> models = provider.getAllModels();
        if (!models.isEmpty()) {
            for (Model model : models) if (model.provider == null) model.provider = provider.id();
            Models.registerProvider(provider.id(), new Models.ProviderConfig(), models);
        }
    }

    public void unregisterNativeProvider(String providerId) {
        if (providerId == null) return;
        nativeProviders.remove(providerId);
        Models.unregisterProvider(providerId);
    }

    public Object getRegisteredNativeProvider(String providerId) {
        return providerId == null ? null : nativeProviders.get(providerId);
    }

    public void registerVirtualModel(String provider, String id, Object definition) {
        if (definition instanceof welsione.pi.sdk.ai.VirtualModels.VirtualModelDefinition def) {
            if (def.provider == null) def.provider = provider;
            if (def.id == null) def.id = id;
            registerVirtualModel(def);
            return;
        }
        if (provider != null && id != null) virtualModels.put(provider + "/" + id, definition);
    }

    public void registerVirtualModel(welsione.pi.sdk.ai.VirtualModels.VirtualModelDefinition definition) {
        if (definition == null || definition.provider == null || definition.provider.isBlank()
                || definition.id == null || definition.id.isBlank()) {
            throw new IllegalArgumentException("Virtual model provider and id must not be empty.");
        }
        Model existing = Models.getPhysicalModel(definition.provider, definition.id);
        if (existing != null && !welsione.pi.sdk.ai.VirtualModels.isVirtualModel(existing)) {
            throw new IllegalArgumentException("Virtual model " + definition.provider + "/" + definition.id
                    + " conflicts with a physical model.");
        }
        Model virtualModel = welsione.pi.sdk.ai.VirtualModels.createVirtualModel(definition);
        virtualDefinitions.put(definition.provider + "/" + definition.id, definition);
        Models.registerVirtualModel(virtualModel);
    }

    public void registerVirtualModel(Object definition) {
        if (definition instanceof welsione.pi.sdk.ai.VirtualModels.VirtualModelDefinition def) {
            registerVirtualModel(def);
        } else if (definition != null) {
            virtualModels.put("virtual/" + definition.hashCode(), definition);
        }
    }

    public void unregisterVirtualModel(String provider, String id) {
        if (provider == null || id == null) return;
        virtualModels.remove(provider + "/" + id);
        virtualDefinitions.remove(provider + "/" + id);
        Models.unregisterVirtualModel(provider, id);
    }

    /** Route a virtual model request (typed pi contract). */
    public welsione.pi.sdk.ai.VirtualModels.RouteResult resolveModel(Model model, List<Message> messages,
            welsione.pi.sdk.ai.VirtualModels.RouteRequest options) {
        welsione.pi.sdk.ai.VirtualModels.VirtualModelDefinition def = model == null ? null
                : virtualDefinitions.get(model.provider + "/" + model.id);
        String name = "Virtual model " + (model == null ? "null" : model.provider + "/" + model.id);
        if (def == null) throw new IllegalStateException(name + " is not registered.");
        if (def.route == null) throw new IllegalStateException(name + " has no router.");
        welsione.pi.sdk.ai.VirtualModels.RouteRequest request = options == null
                ? new welsione.pi.sdk.ai.VirtualModels.RouteRequest() : options;
        request.model = model;
        request.messages = messages == null ? List.of() : messages;
        Message.AssistantMessage latest = welsione.pi.sdk.ai.VirtualModels.findLatestResponse(messages);
        if (latest != null && request.previous == null) {
            Model previousModel = Models.getPhysicalModel(latest.provider, latest.model);
            if (previousModel != null) {
                request.previous = new welsione.pi.sdk.ai.VirtualModels.RouteTarget(previousModel, latest.thinkingLevel);
            }
        }
        welsione.pi.sdk.ai.VirtualModels.RouteResult route;
        try {
            route = def.route.route(request);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new RuntimeException(e.getMessage() == null ? e.toString() : e.getMessage(), e);
        }
        if (route == null || route.model == null) {
            throw new IllegalStateException(name + " route returned no model");
        }
        Model target = Models.getPhysicalModel(route.model.provider, route.model.id);
        String routed = name + " routed to " + route.model.provider + "/" + route.model.id;
        if (target == null) throw new IllegalStateException(routed + ", which is not a physical model.");
        if (!hasConfiguredAuth(target.provider)) {
            throw new IllegalStateException(routed + ", which has no credentials.");
        }
        String level = route.thinkingLevel == null ? "off" : route.thinkingLevel;
        welsione.pi.sdk.ai.VirtualModels.RouteResult resolved = new welsione.pi.sdk.ai.VirtualModels.RouteResult();
        resolved.model = target;
        resolved.thinkingLevel = welsione.pi.sdk.ai.Thinking.clampThinkingLevel(target, level);
        resolved.state = route.state;
        return resolved;
    }

    /** Route a virtual model request; returns a map with model/thinkingLevel/state. */
    public Map<String, Object> resolveModel(Model model, List<Message> messages, Map<String, Object> options) {
        Map<String, Object> route = new LinkedHashMap<>();
        if (model != null && virtualDefinitions.containsKey(model.provider + "/" + model.id)) {
            welsione.pi.sdk.ai.VirtualModels.RouteRequest request = new welsione.pi.sdk.ai.VirtualModels.RouteRequest();
            if (options != null) {
                if (options.get("reason") instanceof String reason) request.reason = reason;
                if (options.get("thinkingLevel") instanceof String level) request.thinkingLevel = level;
                else if (options.get("thinkingLevel") instanceof welsione.pi.sdk.ai.ThinkingLevel level) request.thinkingLevel = level.wire();
                request.state = options.get("state");
                if (options.get("signal") instanceof welsione.pi.sdk.util.CancellationToken token) request.signal = token;
            }
            welsione.pi.sdk.ai.VirtualModels.RouteResult resolved = resolveModel(model, messages, request);
            route.put("model", resolved.model);
            route.put("thinkingLevel", resolved.thinkingLevel);
            route.put("state", resolved.state);
            return route;
        }
        Model physical = model == null ? null : Models.getPhysicalModel(model.provider, model.id);
        if (physical == null) physical = currentModel != null ? currentModel : model;
        route.put("model", physical);
        if (options != null && options.get("thinkingLevel") != null) {
            route.put("thinkingLevel", options.get("thinkingLevel"));
        }
        return route;
    }

    /** Interactive OAuth login for a provider (anthropic, openai-codex). */
    public Credentials.StoredCredential login(String providerId, String type, java.nio.file.Path authFile,
                                              java.util.function.Consumer<String> onAuthUrl) throws Exception {
        java.nio.file.Path target = authFile != null ? authFile : (authPath != null ? authPath : agentDir.resolve("auth.json"));
        String id = providerId == null ? "" : providerId.toLowerCase(java.util.Locale.ROOT);
        ProviderOAuth oauth = customOAuthFor(providerId);
        if (oauth != null && oauth.login != null) {
            ProviderOAuth.LoginCallbacks callbacks = new ProviderOAuth.LoginCallbacks();
            callbacks.onAuthUrl = onAuthUrl;
            callbacks.signal = welsione.pi.sdk.util.CancellationToken.create();
            try {
                Credentials.StoredCredential credential = oauth.login.login(callbacks);
                if (credential == null) throw new IllegalStateException("OAuth login returned no credential");
                String access = credential.access() != null ? credential.access() : credential.key();
                Credentials.writeOAuthCredential(target, providerId, access, credential.refresh(),
                        credential.expires(), null);
                runtimeKeys.remove(providerId);
                authCache.clear();
                return credential;
            } catch (RuntimeException e) {
                throw e;
            } catch (Exception e) {
                throw new RuntimeException(e.getMessage() == null ? e.toString() : e.getMessage(), e);
            }
        }
        Credentials.StoredCredential credential;
        if (id.contains("anthropic")) {
            credential = welsione.pi.sdk.ai.OAuthLogin.loginAnthropicBrowser(target, onAuthUrl);
        } else if (id.contains("codex") || id.contains("openai")) {
            credential = welsione.pi.sdk.ai.OAuthLogin.loginCodexBrowser(target, onAuthUrl);
        } else {
            throw new IllegalArgumentException("No interactive OAuth login available for provider: " + providerId);
        }
        runtimeKeys.remove(providerId);
        authCache.clear();
        return credential;
    }

    public Models.ProviderConfig getRegisteredProviderConfig(String providerId) {
        return Models.providerConfig(providerId);
    }

    /** Stream a deferred response handle through the model API's deferred hooks. */
    public AssistantMessageEventStream streamDeferred(Model model, welsione.pi.sdk.ai.DeferredHandle handle,
                                                      StreamOptions options) {
        Object nativeProvider = nativeProviders.get(model.provider);
        if (nativeProvider instanceof welsione.pi.sdk.ai.Provider provider) {
            return provider.fetchDeferred(model, handle, options == null ? StreamOptions.defaults() : options);
        }
        Models.ProviderConfig providerConfig = Models.providerConfig(model.provider);
        welsione.pi.sdk.ai.api.ApiRouter.DeferredOperations ops = providerConfig != null && providerConfig.deferredOps != null
                ? providerConfig.deferredOps : welsione.pi.sdk.ai.api.ApiRouter.getDeferredOperations(model.api);
        if (ops == null) {
            AssistantMessageEventStream stream = new AssistantMessageEventStream();
            Message.AssistantMessage output = new Message.AssistantMessage(
                    model.api, model.provider, model.id, System.currentTimeMillis());
            output.stopReason = welsione.pi.sdk.ai.StopReason.ERROR;
            output.errorMessage = "Provider " + model.provider + " does not support deferred responses";
            stream.push(new welsione.pi.sdk.ai.AssistantMessageEvent.Error(
                    welsione.pi.sdk.ai.StopReason.ERROR, output));
            stream.end(output);
            return stream;
        }
        return ops.fetchDeferred(model, handle, options == null ? StreamOptions.defaults() : options);
    }

    public Message.AssistantMessage fetchDeferred(Model model, welsione.pi.sdk.ai.DeferredHandle handle,
                                                   StreamOptions options) {
        return streamDeferred(model, handle, options).awaitResult();
    }

    /** Ask the provider to cancel a deferred response. */
    public void cancelDeferred(Model model, welsione.pi.sdk.ai.DeferredHandle handle, StreamOptions options) {
        Object nativeProvider = nativeProviders.get(model.provider);
        if (nativeProvider instanceof welsione.pi.sdk.ai.Provider provider) {
            try {
                provider.cancelDeferred(model, handle, options == null ? StreamOptions.defaults() : options);
                return;
            } catch (UnsupportedOperationException e) {
                // fall through to standard unsupported error
            } catch (Exception e) {
                throw new RuntimeException(e.getMessage() == null ? e.toString() : e.getMessage(), e);
            }
        }
        welsione.pi.sdk.ai.api.ApiRouter.DeferredOperations ops =
                welsione.pi.sdk.ai.api.ApiRouter.getDeferredOperations(model.api);
        if (ops == null) {
            throw new IllegalStateException("Provider " + model.provider + " cannot cancel deferred responses");
        }
        try {
            ops.cancelDeferred(model, handle, options == null ? StreamOptions.defaults() : options);
        } catch (Exception e) {
            throw new RuntimeException(e.getMessage() == null ? e.toString() : e.getMessage(), e);
        }
    }

    /** Error from the last configuration load, if any. */
    public String getError() {
        return null;
    }

    /** Create a runtime for the given model with default stream options. */
    public static ModelRuntime forModel(Model model) {
        return new ModelRuntime(model, StreamOptions.defaults());
    }

    /** Create a runtime for the given model and stream options. */
    public static ModelRuntime forModel(Model model, StreamOptions options) {
        return new ModelRuntime(model, options);
    }

    /** Create a runtime with an explicit API key (skips env/auth-store lookup). */
    public static ModelRuntime forModelWithApiKey(Model model, String apiKey) {
        ModelRuntime runtime = new ModelRuntime(model, StreamOptions.defaults());
        runtime.fixedApiKey = apiKey;
        return runtime;
    }

    /** Use a specific agent directory for auth.json credential lookup. */
    public ModelRuntime withAgentDir(java.nio.file.Path dir) {
        if (dir != null) {
            this.agentDir = dir;
            this.authCache.clear();
        }
        return this;
    }

    /** The currently selected model. */
    public Model currentModel() {
        return currentModel;
    }

    /** Switch the active model. */
    public void setModel(Model model) {
        this.currentModel = model;
    }

    /** The current stream options (headers, timeout, retries). */
    public StreamOptions currentStreamOptions() {
        return currentStreamOptions;
    }

    /** Replace the stream options. */
    public void setStreamOptions(StreamOptions options) {
        this.currentStreamOptions = options;
    }

    /**
     * The stream function for this runtime: resolves credentials for the current model
     * and delegates to the built-in API router.
     */
    public StreamFn streamFn() {
        return (model, context, options) -> streamWithRouting(model, context, options);
    }

    /** Attach client identity headers/User-Agent to requests made by this runtime. */
    public ModelRuntime withClientIdentity(welsione.pi.sdk.ai.ClientIdentity.Identity identity) {
        this.clientIdentity = identity;
        return this;
    }

    public welsione.pi.sdk.ai.ClientIdentity.Identity getClientIdentity() {
        return clientIdentity;
    }

    private StreamOptions applyIdentityHeaders(Model target, StreamOptions effective) {
        if (clientIdentity == null) return effective;
        java.util.Map<String, String> targetInfo = new LinkedHashMap<>();
        targetInfo.put("provider", target.provider);
        targetInfo.put("baseUrl", target.baseUrl);
        java.util.function.UnaryOperator<Map<String, String>> existing = effective.transformHeaders;
        java.util.Map<String, String> identityHeaders = welsione.pi.sdk.ai.ClientIdentity.getIdentityHeaders(targetInfo, clientIdentity);
        StreamOptions.Builder builder = copyRuntimeOptions(effective);
        builder.transformHeaders(headers -> {
            java.util.Map<String, String> base = existing != null ? existing.apply(headers)
                    : new LinkedHashMap<>(headers);
            java.util.Map<String, String> out = new LinkedHashMap<>(base);
            boolean configuredUserAgent = (target.headers != null && hasHeaderIgnoreCase(target.headers.keySet(), "user-agent"))
                    || (effective.headers != null && hasHeaderIgnoreCase(effective.headers.keySet(), "user-agent"));
            for (java.util.Map.Entry<String, String> entry : identityHeaders.entrySet()) {
                if ("User-Agent".equalsIgnoreCase(entry.getKey())) {
                    if (configuredUserAgent) continue;
                    out.keySet().removeIf(key -> key.equalsIgnoreCase("User-Agent"));
                    out.put("User-Agent", entry.getValue());
                    continue;
                }
                if (!hasHeaderIgnoreCase(out.keySet(), entry.getKey())) out.put(entry.getKey(), entry.getValue());
            }
            return out;
        });
        return builder.build();
    }

    private static boolean hasHeaderIgnoreCase(java.util.Set<String> keys, String name) {
        for (String key : keys) if (key != null && key.equalsIgnoreCase(name)) return true;
        return false;
    }

    private StreamOptions.Builder copyRuntimeOptions(StreamOptions base) {
        StreamOptions.Builder builder = StreamOptions.builder();
        builder.apiKey(base.apiKey).temperature(base.temperature).maxTokens(base.maxTokens)
                .reasoning(base.reasoning).toolChoice(base.toolChoice).sessionId(base.sessionId)
                .signal(base.signal).timeoutMs(base.timeoutMs).maxRetries(base.maxRetries)
                .cacheRetention(base.cacheRetention).transport(base.transport)
                .transformHeaders(base.transformHeaders).onPayload(base.onPayload)
                .onResponse(base.onResponse).onProviderStreamEvent(base.onProviderStreamEvent);
        builder.deferred = base.deferred;
        if (base.websocketConnectTimeoutMs != null) builder.websocketConnectTimeoutMs(base.websocketConnectTimeoutMs);
        if (base.headers != null) builder.headers(base.headers);
        if (base.env != null) builder.env = new LinkedHashMap<>(base.env);
        if (base.thinkingBudgets != null) builder.thinkingBudgets = new LinkedHashMap<>(base.thinkingBudgets);
        return builder;
    }

    private AssistantMessageEventStream streamWithRouting(Model model, List<Message> context, StreamOptions options) {
        StreamOptions effectiveBase = options != null ? options : currentStreamOptions;
        Model target = model;
        StreamOptions effective = effectiveBase;
        if (welsione.pi.sdk.ai.VirtualModels.isVirtualModel(model)) {
            welsione.pi.sdk.ai.VirtualModels.RouteRequest request = new welsione.pi.sdk.ai.VirtualModels.RouteRequest();
            request.reason = inferRouteReason(context);
            request.thinkingLevel = effectiveBase.reasoning == null ? "off" : effectiveBase.reasoning.wire();
            request.signal = effectiveBase.signal;
            welsione.pi.sdk.ai.VirtualModels.RouteResult route = resolveModel(model, context, request);
            target = route.model;
            StreamOptions.Builder builder = StreamOptions.builder();
            Integer routedMaxTokens = effectiveBase.maxTokens;
            if (target.maxTokens > 0 && routedMaxTokens != null) routedMaxTokens = Math.min(routedMaxTokens, target.maxTokens);
            builder.apiKey(target.provider.equals(model.provider) ? effectiveBase.apiKey : null)
                    .temperature(effectiveBase.temperature)
                    .maxTokens(routedMaxTokens)
                    .reasoning(welsione.pi.sdk.ai.Thinking.parseThinkingLevel(route.thinkingLevel))
                    .toolChoice(effectiveBase.toolChoice).sessionId(effectiveBase.sessionId)
                    .signal(effectiveBase.signal).timeoutMs(effectiveBase.timeoutMs)
                    .maxRetries(effectiveBase.maxRetries).cacheRetention(effectiveBase.cacheRetention)
                    .transport(effectiveBase.transport)
                    .transformHeaders(effectiveBase.transformHeaders).onPayload(effectiveBase.onPayload)
                    .onResponse(effectiveBase.onResponse).onProviderStreamEvent(effectiveBase.onProviderStreamEvent);
            if (effectiveBase.headers != null) builder.headers(effectiveBase.headers);
            if (effectiveBase.env != null) builder.env = new LinkedHashMap<>(effectiveBase.env);
            if (effectiveBase.thinkingBudgets != null) builder.thinkingBudgets = new LinkedHashMap<>(effectiveBase.thinkingBudgets);
            if (effectiveBase.websocketConnectTimeoutMs != null) builder.websocketConnectTimeoutMs(effectiveBase.websocketConnectTimeoutMs);
            builder.deferred(effectiveBase.deferred);
            effective = builder.build();
        }
        effective = applyIdentityHeaders(target, effective);
        String apiKey = target.provider.equals(model.provider) && fixedApiKey != null
                ? fixedApiKey : resolveApiKey(target);
        Models.ProviderConfig providerConfig = Models.providerConfig(target.provider);
        Object nativeProvider = nativeProviders.get(target.provider);
        boolean customHandler = (providerConfig != null && providerConfig.streamFn != null)
                || nativeProvider instanceof welsione.pi.sdk.ai.Provider;
        if (apiKey == null && !customHandler) {
            throw new IllegalStateException("No API key for model " + target.id
                    + ". Set " + String.join(" or ", Credentials.envVarNames(target.provider))
                    + " or log in with pi.");
        }
        if (apiKey != null && effective.apiKey == null) effective = effective.withApiKey(apiKey);
        if (nativeProvider instanceof welsione.pi.sdk.ai.Provider provider) {
            return provider.streamSimple(target, context, effective);
        }
        if (providerConfig != null && providerConfig.streamFn != null) {
            return providerConfig.streamFn.stream(target, context, effective);
        }
        return welsione.pi.sdk.ai.api.ApiRouter.getStreamFn(target).stream(target, context, effective);
    }

    private static String inferRouteReason(List<Message> context) {
        if (context == null || context.isEmpty()) return "direct";
        Message last = context.get(context.size() - 1);
        if (last instanceof Message.UserMessage) return "user";
        if (last instanceof Message.ToolResultMessage || last instanceof Message.CustomMessage
                || last instanceof Message.BashExecutionMessage) return "continuation";
        return "direct";
    }

    @SuppressWarnings("unchecked")
    private ProviderOAuth customOAuthFor(String provider) {
        if (provider == null) return null;
        Models.ProviderConfig config = Models.providerConfig(provider);
        if (config == null || config.oauth == null) return null;
        if (config.oauth instanceof ProviderOAuth oauth) return oauth;
        if (config.oauth instanceof Map<?, ?> map) {
            ProviderOAuth oauth = new ProviderOAuth();
            if (map.get("login") instanceof ProviderOAuth.Login login) oauth.login = login;
            if (map.get("refreshToken") instanceof java.util.function.BiFunction<?, ?, ?> refresh) {
                oauth.refreshToken = (java.util.function.BiFunction<Credentials.StoredCredential,
                        welsione.pi.sdk.util.CancellationToken, Credentials.StoredCredential>) refresh;
            }
            if (map.get("getApiKey") instanceof java.util.function.Function<?, ?> getKey) {
                oauth.getApiKey = (java.util.function.Function<Credentials.StoredCredential, String>) getKey;
            }
            if (map.get("name") instanceof String name) oauth.name = name;
            if (map.get("isSubscription") instanceof Boolean sub) oauth.isSubscription = sub;
            if (map.get("usesCallbackServer") instanceof Boolean cb) oauth.usesCallbackServer = cb;
            return oauth.login != null || oauth.refreshToken != null || oauth.getApiKey != null ? oauth : null;
        }
        return null;
    }

    private String resolveCustomOAuthApiKey(Model model, ProviderOAuth oauth) {
        java.nio.file.Path authFile = authPath != null ? authPath : agentDir.resolve("auth.json");
        Credentials.StoredCredential stored = Credentials.readStoredCredentialFull(authFile, model.provider);
        if (stored == null || !stored.isOAuth()) return null;
        long now = System.currentTimeMillis();
        boolean expiring = stored.expires() > 0 && stored.expires() - now < 5 * 60 * 1000.0;
        if (expiring && stored.refresh() != null && !stored.refresh().isBlank() && oauth.refreshToken != null) {
            try {
                Credentials.StoredCredential refreshed = oauth.refreshToken.apply(stored,
                        welsione.pi.sdk.util.CancellationToken.never());
                if (refreshed != null && refreshed.access() != null && !refreshed.access().isBlank()) {
                    Credentials.writeOAuthCredential(authFile, model.provider, refreshed.access(),
                            refreshed.refresh() != null ? refreshed.refresh() : stored.refresh(),
                            refreshed.expires(), null);
                    stored = refreshed;
                }
            } catch (Exception ignored) {
                // Fall back to existing access token; provider will reject if truly expired.
            }
        }
        String apiKey = oauth.getApiKey != null ? oauth.getApiKey.apply(stored)
                : (stored.access() != null ? stored.access() : stored.key());
        return apiKey == null || apiKey.isBlank() ? null : apiKey;
    }

    /** Resolve an API key for the model (runtime override, env var, then auth storage). */
    public String resolveApiKey(Model model) {
        if (fixedApiKey != null) {
            return fixedApiKey;
        }
        String runtime = runtimeKeys.get(model.provider);
        if (runtime == null && model.provider != null) {
            runtime = runtimeKeys.get(model.provider.toLowerCase(java.util.Locale.ROOT));
        }
        if (runtime != null) {
            return runtime;
        }
        ProviderOAuth customOAuth = customOAuthFor(model.provider);
        if (customOAuth != null) {
            String customKey = resolveCustomOAuthApiKey(model, customOAuth);
            if (customKey != null) return customKey;
        }
        final java.nio.file.Path explicitAuth = authPath;
        return authCache.computeIfAbsent(model.provider, provider -> {
            java.nio.file.Path authFile = explicitAuth != null ? explicitAuth : agentDir.resolve("auth.json");
            Credentials.StoredCredential stored = Credentials.readStoredCredentialFull(authFile, provider);
            if (stored != null && stored.isOAuth()) {
                boolean expiring = stored.expires() > 0
                        && stored.expires() - System.currentTimeMillis() < 5 * 60 * 1000.0;
                if (expiring && stored.refresh() != null && !stored.refresh().isBlank()) {
                    try {
                        Credentials.StoredCredential refreshed = Credentials.refreshOAuth(authFile, provider);
                        if (refreshed != null) {
                            return refreshed.access();
                        }
                    } catch (java.io.IOException ignored) {
                        // Fall through to the existing access token; the provider will reject it if truly expired.
                    }
                }
            }
            return explicitAuth != null
                    ? Credentials.resolveFromAuthPath(provider, explicitAuth)
                    : Credentials.resolve(provider, agentDir);
        });
    }

    /** Find a model by provider and id. */
    public static java.util.Optional<Model> findModel(String provider, String id) {
        return Models.findModel(provider, id);
    }

    /** Find a model by provider/model id. */
    public static java.util.Optional<Model> findModel(String providerAndId) {
        return Models.find(providerAndId);
    }
}