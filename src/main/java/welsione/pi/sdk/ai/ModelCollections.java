package welsione.pi.sdk.ai;

import welsione.pi.sdk.ai.api.ApiRouter;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/** Implementations of pi-ai's {@code createModels} / {@code createProvider} collection API. */
public final class ModelCollections {
    private static final Map<Provider, ProviderOptions> PROVIDER_OPTIONS =
            java.util.Collections.synchronizedMap(new java.util.IdentityHashMap<>());

    private ModelCollections() {
    }

    public static MutableModels createModels(CreateModelsOptions options) {
        return new MutableModels(options);
    }

    public static MutableModels createModels() {
        return createModels(new CreateModelsOptions());
    }

    public static Provider createProvider(ProviderOptions input) {
        if (input == null || input.id == null || input.id.isBlank()) {
            throw new IllegalArgumentException("Provider id is required");
        }
        List<ProviderStreams> streams = new ArrayList<>();
        if (input.api != null) streams.add(input.api);
        else streams.addAll(input.apiByModel.values());
        int imagesCount = input.images == null ? 0 : input.images.size();
        int classifiersCount = input.classifiers == null ? 0 : input.classifiers.size();
        if (streams.isEmpty() && imagesCount == 0 && classifiersCount == 0) {
            throw new IllegalArgumentException("Provider " + input.id
                    + ": at least one of \"api\", \"images\", or \"classifiers\" is required.");
        }
        Supplier<ProviderStreams> resolveStreams = () -> {
            if (input.api != null) return input.api;
            return null;
        };
        Provider created = new Provider() {
            @Override public String id() { return input.id; }
            @Override public String name() { return input.name != null ? input.name : input.id; }
            @Override public String baseUrl() { return input.baseUrl; }
            @Override public Map<String, String> headers() { return input.headers; }
            @Override public Object auth() { return input.auth; }
            private List<Model> mergedModels() {
                List<Model> merged = new ArrayList<>();
                Map<String, Integer> index = new LinkedHashMap<>();
                if (input.models != null) {
                    for (Model model : input.models) {
                        String key = Thinking.getModelType(model) + "\0" + model.id;
                        if (!index.containsKey(key)) index.put(key, merged.size());
                        merged.add(model);
                    }
                }
                for (Model model : input.dynamicModels) {
                    String key = Thinking.getModelType(model) + "\0" + model.id;
                    Integer existing = index.get(key);
                    if (existing != null) merged.set(existing, model);
                    else { index.put(key, merged.size()); merged.add(model); }
                }
                return List.copyOf(merged);
            }
            @Override public List<Model> getAllModels() { return mergedModels(); }
            @Override public List<Model> getModels() {
                return getAllModels().stream().filter(m -> "chat".equals(Thinking.getModelType(m))).toList();
            }
            private ProviderStreams streamsFor(Model model) {
                return input.api != null ? input.api : input.apiByModel.get(model.api);
            }
            @Override public AssistantMessageEventStream streamSimple(Model model, List<Message> context, StreamOptions options) {
                ProviderStreams streams = streamsFor(model);
                if (streams == null) {
                    return Lazy.lazyStream(model, () -> {
                        throw new IllegalStateException("Provider " + input.id + " has no API implementation for \"" + model.api + "\"");
                    }, options == null ? null : options.signal);
                }
                StreamFn fn = streams.streamSimple != null ? streams.streamSimple : streams.stream;
                return fn != null ? fn.stream(model, context, options)
                        : Lazy.lazyStream(model, () -> { throw new IllegalStateException("Provider " + input.id + " has no stream implementation"); }, null);
            }
            @Override public AssistantMessageEventStream stream(Model model, List<Message> context, StreamOptions options) {
                ProviderStreams streams = streamsFor(model);
                if (streams == null) return streamSimple(model, context, options);
                StreamFn fn = streams.stream != null ? streams.stream : streams.streamSimple;
                return fn != null ? fn.stream(model, context, options) : streamSimple(model, context, options);
            }
            @Override public AssistantMessageEventStream fetchDeferred(Model model, DeferredHandle handle, StreamOptions options) {
                ProviderStreams streams = streamsFor(model);
                if (streams == null || streams.deferred == null) {
                    return Lazy.lazyStream(model, () -> { throw new IllegalStateException("Provider " + input.id + " does not support deferred responses"); }, null);
                }
                return streams.deferred.fetchDeferred(model, handle, options);
            }
            @Override public void cancelDeferred(Model model, DeferredHandle handle, StreamOptions options) throws Exception {
                ProviderStreams streams = streamsFor(model);
                if (streams == null || streams.deferred == null) {
                    throw new UnsupportedOperationException("Provider " + input.id + " cannot cancel deferred responses");
                }
                streams.deferred.cancelDeferred(model, handle, options);
            }
            @Override public AssistantImages generateImages(Model model, ImagesContext context, ImagesOptions options) {
                ImageApi impl = input.images == null ? null : input.images.get(model.api);
                if (impl == null) return Provider.super.generateImages(model, context, options);
                return impl.generateImages(model, context, options);
            }
            @Override public ClassifierResult classify(Model model, ClassifierContext context, ClassifierOptions options) {
                ClassifierApi impl = input.classifiers == null ? null : input.classifiers.get(model.api);
                if (impl == null) return Provider.super.classify(model, context, options);
                return impl.classify(model, context, options);
            }
        };
        PROVIDER_OPTIONS.put(created, input);
        return created;
    }

    public static final class RefreshResult {
        public boolean aborted;
        public final Map<String, Throwable> errors = new LinkedHashMap<>();
    }

    public static final class RefreshOptions {
        public Boolean allowNetwork = true;
        public List<String> providers;
        public boolean force;
        public welsione.pi.sdk.util.CancellationToken signal;

        public RefreshOptions allowNetwork(boolean value) { allowNetwork = value; return this; }
        public RefreshOptions providers(List<String> value) { providers = value; return this; }
        public RefreshOptions force(boolean value) { force = value; return this; }
        public RefreshOptions signal(welsione.pi.sdk.util.CancellationToken value) { signal = value; return this; }
    }

    public static final class RefreshModelsContext {
        public Object credential;
        public InMemoryModelsStore.ModelsEntry stored;
        public boolean allowNetwork = true;
        public boolean force;
        public welsione.pi.sdk.util.CancellationToken signal;
        public String baseUrl;
        public java.util.function.Consumer<InMemoryModelsStore.ModelsEntry> publish;
    }

    /** Mutable provider collection matching pi-ai's {@code Models} interface. */
    public static final class MutableModels {
        private final CreateModelsOptions options;
        private final Map<String, Provider> providers = new LinkedHashMap<>();

        MutableModels(CreateModelsOptions options) {
            this.options = options == null ? new CreateModelsOptions() : options;
            if (this.options.credentials == null) this.options.credentials = new InMemoryCredentialStore();
            if (this.options.modelsStore == null) this.options.modelsStore = new InMemoryModelsStore();
            if (this.options.authContext == null) this.options.authContext = ProviderAuthContext.defaultContext();
        }

        public synchronized void setProvider(Provider provider) {
            if (provider != null && provider.id() != null) providers.put(provider.id(), provider);
        }

        public synchronized void deleteProvider(String id) {
            providers.remove(id);
            options.credentials.delete(id);
        }

        public synchronized void clearProviders() {
            providers.clear();
        }

        public InMemoryCredentialStore getCredentials() { return options.credentials; }
        public InMemoryModelsStore getModelsStore() { return options.modelsStore; }

        public synchronized List<Provider> getProviders() { return new ArrayList<>(providers.values()); }

        public synchronized Provider getProvider(String id) { return providers.get(id); }

        public synchronized List<Model> getModels(String providerId) {
            if (providerId != null) {
                Provider provider = providers.get(providerId);
                return provider == null ? List.of() : safeModels(provider, false);
            }
            List<Model> result = new ArrayList<>();
            for (Provider provider : providers.values()) result.addAll(safeModels(provider, false));
            return result;
        }

        public List<Model> getModels() { return getModels(null); }

        private static List<Model> safeModels(Provider provider, boolean all) {
            try {
                return all ? provider.getAllModels() : provider.getModels();
            } catch (RuntimeException e) {
                return List.of();
            }
        }

        public synchronized Model getModel(String providerId, String id) {
            for (Model model : getModels(providerId)) {
                if (id != null && id.equals(model.id)) return model;
            }
            return null;
        }

        public synchronized List<Model> getModelsOfType(String type, String providerId) {
            String resolvedType = type == null ? "chat" : type;
            List<Model> result = new ArrayList<>();
            for (Model model : getAllModels(providerId)) {
                if (resolvedType.equalsIgnoreCase(Thinking.getModelType(model))) result.add(model);
            }
            return result;
        }

        public synchronized Model getModelOfType(String type, String providerId, String id) {
            for (Model model : getModelsOfType(type, providerId)) if (id != null && id.equals(model.id)) return model;
            return null;
        }

        public synchronized List<Model> getAllModels(String providerId) {
            if (providerId != null) {
                Provider provider = providers.get(providerId);
                return provider == null ? List.of() : safeModels(provider, true);
            }
            List<Model> result = new ArrayList<>();
            for (Provider provider : providers.values()) result.addAll(safeModels(provider, true));
            return result;
        }

        public List<Model> getAllModels() { return getAllModels(null); }

        public CompletableFuture<RefreshResult> refresh() {
            return refresh(new RefreshOptions());
        }

        public CompletableFuture<RefreshResult> refresh(RefreshOptions options) {
            RefreshOptions opts = options == null ? new RefreshOptions() : options;
            RefreshResult result = new RefreshResult();
            List<String> targets = opts.providers == null ? new ArrayList<>(providers.keySet()) : new ArrayList<>(opts.providers);
            for (String providerId : targets) {
                Provider provider = providers.get(providerId);
                if (provider == null) continue;
                ProviderOptions config = PROVIDER_OPTIONS.get(provider);
                if (config == null || config.fetchModels == null) continue;
                if (opts.signal != null && opts.signal.isCancelled()) {
                    result.aborted = true;
                    break;
                }
                if (opts.allowNetwork != null && !opts.allowNetwork) continue;
                try {
                    Map<String, Object> credential = this.options.credentials.read(providerId);
                    Object effectiveCredential = credential;
                    RefreshModelsContext context = new RefreshModelsContext();
                    context.credential = "configured".equals(config.refreshModelsAuth) ? null : effectiveCredential;
                    context.stored = this.options.modelsStore.readEntry(providerId);
                    context.allowNetwork = opts.allowNetwork == null || opts.allowNetwork;
                    context.force = opts.force;
                    context.signal = opts.signal;
                    context.baseUrl = provider.baseUrl();
                    List<Model> fetched = config.fetchModels.apply(context).get();
                    if (fetched != null) {
                        List<Model> filtered = new ArrayList<>();
                        for (Model model : fetched) {
                            if (model != null && model.id != null) {
                                if (model.provider == null) model.provider = providerId;
                                filtered.add(model);
                            }
                        }
                        config.dynamicModels = new ArrayList<>(filtered);
                        this.options.modelsStore.write(providerId, Map.of("models", filtered, "checkedAt", System.currentTimeMillis()));
                    }
                } catch (Exception error) {
                    result.errors.put(providerId, error.getCause() == null ? error : error.getCause());
                }
            }
            return CompletableFuture.completedFuture(result);
        }

        public synchronized boolean checkAuth(String providerId) {
            Provider provider = providers.get(providerId);
            if (provider == null) return false;
            return authResolution(providerId) != null;
        }

        private Map<String, Object> authResolution(String providerId) {
            Provider provider = providers.get(providerId);
            if (provider == null) return null;
            Object auth = provider.auth();
            Map<String, Object> stored = options.credentials.read(providerId);
            ProviderAuthContext ctx = options.authContext != null ? options.authContext : ProviderAuthContext.defaultContext();
            if (auth instanceof ApiKeyAuth apiKeyAuth) {
                return apiKeyAuth.resolve(ctx, stored);
            }
            if (auth instanceof welsione.pi.sdk.core.ProviderOAuth) {
                return stored == null ? null : stored;
            }
            if (auth == null) return new LinkedHashMap<>();
            return new LinkedHashMap<>();
        }

        public List<Model> getAvailable(String providerId) {
            if (!checkAuthConfigured(providerId)) return List.of();
            return applyFilter(providerId, getModels(providerId), false);
        }

        private List<Model> applyFilter(String providerId, List<Model> models, boolean all) {
            if (providerId != null) {
                Provider provider = providers.get(providerId);
                ProviderOptions config = provider == null ? null : PROVIDER_OPTIONS.get(provider);
                if (config != null) {
                    Object credential = options.credentials.read(providerId);
                    if (all ? config.filterAllModels != null : config.filterModels != null) {
                        return all ? config.filterAllModels.apply(models, credential) : config.filterModels.apply(models, credential);
                    }
                }
                return models;
            }
            List<Model> result = new ArrayList<>();
            for (String id : new ArrayList<>(providers.keySet())) {
                if (checkAuth(id)) result.addAll(applyFilter(id, all ? getAllModels(id) : getModels(id), all));
            }
            return result;
        }

        public List<Model> getAvailable() {
            return getAvailable(null);
        }

        private boolean checkAuthConfigured(String providerId) {
            if (providerId != null) return checkAuth(providerId);
            return providers.values().stream().anyMatch(p -> checkAuth(p.id()));
        }

        public List<Model> getAvailableOfType(String type, String providerId) {
            if (!checkAuthConfigured(providerId)) return List.of();
            String resolvedType = type == null ? "chat" : type;
            List<Model> result = new ArrayList<>();
            for (Model model : getAllAvailable(providerId)) {
                if (resolvedType.equalsIgnoreCase(Thinking.getModelType(model))) result.add(model);
            }
            return result;
        }

        public List<Model> getAvailableOfType(String type) {
            return getAvailableOfType(type, null);
        }

        public List<Model> getAllAvailable(String providerId) {
            if (!checkAuthConfigured(providerId)) return List.of();
            return applyFilter(providerId, getAllModels(providerId), true);
        }

        public List<Model> getAllAvailable() {
            return getAllAvailable(null);
        }

        public Map<String, Object> getAuth(String providerId) {
            Map<String, Object> resolution = authResolution(providerId);
            if (resolution == null) return null;
            Map<String, Object> auth = new LinkedHashMap<>();
            if (resolution.get("apiKey") != null) auth.put("apiKey", resolution.get("apiKey"));
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("auth", auth);
            if (resolution.get("source") != null) out.put("source", resolution.get("source"));
            return out;
        }

        public Map<String, Object> login(String providerId, Object credential) {
            Map<String, Object> stored = credential instanceof Map<?, ?> map
                    ? toMap(map) : new LinkedHashMap<>(Map.of("type", "api_key", "key", String.valueOf(credential)));
            options.credentials.modify(providerId, current -> stored);
            return stored;
        }

        public void logout(String providerId) {
            options.credentials.delete(providerId);
        }

        private static Map<String, Object> toMap(Map<?, ?> map) {
            Map<String, Object> out = new LinkedHashMap<>();
            map.forEach((k, v) -> out.put(String.valueOf(k), v));
            return out;
        }

        public AssistantMessageEventStream stream(Model model, Context context, StreamOptions streamOptions) {
            return dispatchStream(model, context, streamOptions, false);
        }

        public AssistantMessageEventStream streamSimple(Model model, Context context, StreamOptions streamOptions) {
            return dispatchStream(model, context, streamOptions, true);
        }

        private AssistantMessageEventStream dispatchStream(Model model, Context context, StreamOptions streamOptions,
                                                            boolean simple) {
            Provider provider = getProvider(model.provider);
            if (provider == null) {
                return Lazy.lazyStream(model, () -> {
                    throw new ModelsError("provider", "Unknown provider: " + model.provider);
                }, streamOptions == null ? null : streamOptions.signal);
            }
            StreamOptions effective = streamOptions == null ? StreamOptions.defaults() : streamOptions;
            Map<String, Object> stored = options.credentials.read(model.provider);
            Map<String, Object> resolution = authResolution(model.provider);
            if (effective.apiKey == null) {
                if (stored != null && stored.get("key") instanceof String key) {
                    effective = effective.withApiKey(key);
                } else if (resolution != null && resolution.get("apiKey") instanceof String key) {
                    effective = effective.withApiKey(key);
                }
            }
            if (options.identity != null) {
                Map<String, String> target = new LinkedHashMap<>();
                target.put("provider", model.provider);
                target.put("baseUrl", model.baseUrl == null ? "" : model.baseUrl);
                Map<String, String> identityHeaders = ClientIdentity.getIdentityHeaders(target, options.identity);
                StreamOptions.Builder builder = StreamOptions.builder();
                builder.apiKey(effective.apiKey).temperature(effective.temperature).maxTokens(effective.maxTokens)
                        .reasoning(effective.reasoning).toolChoice(effective.toolChoice).sessionId(effective.sessionId)
                        .signal(effective.signal).timeoutMs(effective.timeoutMs).maxRetries(effective.maxRetries)
                        .cacheRetention(effective.cacheRetention).transport(effective.transport);
                if (effective.headers != null) builder.headers(effective.headers);
                if (effective.websocketConnectTimeoutMs != null) builder.websocketConnectTimeoutMs(effective.websocketConnectTimeoutMs);
                java.util.function.UnaryOperator<Map<String, String>> existing = effective.transformHeaders;
                builder.transformHeaders(headers -> {
                    Map<String, String> out = existing != null ? existing.apply(headers) : new LinkedHashMap<>(headers);
                    for (var entry : identityHeaders.entrySet()) {
                        boolean has = out.keySet().stream().anyMatch(k -> k.equalsIgnoreCase(entry.getKey()));
                        if (!has) out.put(entry.getKey(), entry.getValue());
                    }
                    return out;
                });
                effective = builder.build();
            }
            List<Message> messages = Transcript.normalizeContext(context);
            return simple ? provider.streamSimple(model, messages, effective) : provider.stream(model, messages, effective);
        }

        public AssistantMessageEventStream stream(Model model, Context context) {
            return stream(model, context, null);
        }

        public AssistantMessageEventStream streamSimple(Model model, Context context) {
            return streamSimple(model, context, null);
        }

        public Message.AssistantMessage complete(Model model, Context context, StreamOptions streamOptions) {
            return stream(model, context, streamOptions).awaitResult();
        }

        public Message.AssistantMessage completeSimple(Model model, Context context, StreamOptions streamOptions) {
            return streamSimple(model, context, streamOptions).awaitResult();
        }

        public AssistantMessageEventStream streamDeferred(Model model, DeferredHandle handle, StreamOptions streamOptions) {
            Provider provider = getProvider(model.provider);
            if (provider == null) {
                return Lazy.lazyStream(model, () -> { throw new ModelsError("provider", "Unknown provider: " + model.provider); }, null);
            }
            return provider.fetchDeferred(model, handle, streamOptions);
        }

        public Message.AssistantMessage fetchDeferred(Model model, DeferredHandle handle, StreamOptions streamOptions) {
            return streamDeferred(model, handle, streamOptions).awaitResult();
        }

        public void cancelDeferred(Model model, DeferredHandle handle, StreamOptions streamOptions) throws Exception {
            Provider provider = getProvider(model.provider);
            if (provider == null) throw new ModelsError("provider", "Unknown provider: " + model.provider);
            provider.cancelDeferred(model, handle, streamOptions);
        }

        public AssistantImages generateImages(Model model, ImagesContext context, ImagesOptions imagesOptions) {
            Provider provider = getProvider(model.provider);
            if (provider == null) {
                AssistantImages output = new AssistantImages();
                output.api = model.api; output.provider = model.provider; output.model = model.id;
                output.stopReason = "error";
                output.errorMessage = "Unknown provider: " + model.provider;
                return output;
            }
            return provider.generateImages(model, context, imagesOptions);
        }

        public ClassifierResult classify(Model model, ClassifierContext context, ClassifierOptions classifierOptions) {
            Provider provider = getProvider(model.provider);
            if (provider == null) {
                ClassifierResult output = new ClassifierResult();
                output.api = model.api; output.provider = model.provider; output.model = model.id;
                output.stopReason = "error";
                output.errorMessage = "Unknown provider: " + model.provider;
                return output;
            }
            return provider.classify(model, context, classifierOptions);
        }

        public MutableModels withClientIdentity(ClientIdentity.Identity identity) {
            options.identity = identity;
            return this;
        }

        public ClientIdentity.Identity getClientIdentity() {
            return options.identity;
        }
    }
}
