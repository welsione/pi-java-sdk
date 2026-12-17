package welsione.pi.sdk.ai;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Input for {@link ModelCollections#createProvider} (pi-ai's {@code CreateProviderOptions}). */
public final class ProviderOptions {
    public String id;
    public String name;
    public String baseUrl;
    public Map<String, String> headers;
    public Object auth;
    public List<Model> models = new ArrayList<>();
    public ProviderStreams api;
    public Map<String, ProviderStreams> apiByModel = new LinkedHashMap<>();
    public Map<String, ImageApi> images;
    public Map<String, ClassifierApi> classifiers;
    /** Credential-specific chat model filter (pi's filterModels). */
    public java.util.function.BiFunction<List<Model>, Object, List<Model>> filterModels;
    /** Credential-specific all-model filter (pi's filterAllModels). */
    public java.util.function.BiFunction<List<Model>, Object, List<Model>> filterAllModels;
    /** Dynamic model catalog fetcher (pi's fetchModels / refreshModels). */
    public java.util.function.Function<ModelCollections.RefreshModelsContext,
            java.util.concurrent.CompletableFuture<List<Model>>> fetchModels;
    public String refreshModelsAuth = "credential";
    /** Runtime-published dynamic model overlay (managed by ModelCollections refresh). */
    public List<Model> dynamicModels = new ArrayList<>();

    public ProviderOptions id(String value) { id = value; return this; }
    public ProviderOptions name(String value) { name = value; return this; }
    public ProviderOptions baseUrl(String value) { baseUrl = value; return this; }
    public ProviderOptions headers(Map<String, String> value) { headers = value; return this; }
    public ProviderOptions auth(Object value) { auth = value; return this; }
    public ProviderOptions models(List<Model> value) { models = value == null ? new ArrayList<>() : new ArrayList<>(value); return this; }
    public ProviderOptions api(ProviderStreams value) { api = value; return this; }
    public ProviderOptions api(String api, ProviderStreams value) { apiByModel.put(api, value); return this; }
    public ProviderOptions images(Map<String, ImageApi> value) { images = value; return this; }
    public ProviderOptions classifiers(Map<String, ClassifierApi> value) { classifiers = value; return this; }
    public ProviderOptions filterModels(java.util.function.BiFunction<List<Model>, Object, List<Model>> value) { filterModels = value; return this; }
    public ProviderOptions filterAllModels(java.util.function.BiFunction<List<Model>, Object, List<Model>> value) { filterAllModels = value; return this; }
    public ProviderOptions fetchModels(java.util.function.Function<ModelCollections.RefreshModelsContext,
            java.util.concurrent.CompletableFuture<List<Model>>> value) { fetchModels = value; return this; }
    public ProviderOptions refreshModelsAuth(String value) { refreshModelsAuth = value; return this; }
}
