package welsione.pi.sdk.core;

import welsione.pi.sdk.ai.AssistantImages;
import welsione.pi.sdk.ai.AssistantMessageEventStream;
import welsione.pi.sdk.ai.ClassifierContext;
import welsione.pi.sdk.ai.ClassifierOptions;
import welsione.pi.sdk.ai.ClassifierResult;
import welsione.pi.sdk.ai.ImagesContext;
import welsione.pi.sdk.ai.ImagesOptions;
import welsione.pi.sdk.ai.Message;
import welsione.pi.sdk.ai.Model;
import welsione.pi.sdk.ai.Models;
import welsione.pi.sdk.ai.StreamOptions;

import java.util.List;
import java.util.Map;

/** Synchronous compatibility facade over {@link ModelRuntime} (pi's extension-facing {@code ModelRegistry}). */
public final class ModelRegistry {
    private final ModelRuntime runtime;

    public ModelRegistry(ModelRuntime runtime) {
        this.runtime = runtime;
    }

    public ModelRuntime getRuntime() {
        return runtime;
    }

    public boolean refresh() {
        return runtime.refresh();
    }

    public String getError() {
        return runtime.getError();
    }

    public List<Model> getAll() {
        return List.copyOf(runtime.getModels());
    }

    public List<Model> getAvailable() {
        return List.copyOf(runtime.getAvailable());
    }

    public Model find(String provider, String modelId) {
        return runtime.getModel(provider, modelId);
    }

    public Model findOfType(String type, String provider, String modelId) {
        return runtime.getModelOfType(type, provider, modelId);
    }

    public boolean hasConfiguredAuth(Model model) {
        return runtime.hasConfiguredAuth(model.provider);
    }

    public Map<String, Object> getApiKeyAndHeaders(Model model) {
        if (!runtime.hasConfiguredAuth(model)) {
            return Map.of("ok", false, "error", "No API key found for \"" + model.provider + "\"");
        }
        Map<String, Object> result = new java.util.LinkedHashMap<>();
        result.put("ok", true);
        Models.ProviderConfig config = Models.providerConfig(model.provider);
        if (config != null && config.headers != null) result.put("headers", config.headers);
        return result;
    }

    public boolean hasAuth(String provider) {
        return runtime.checkAuth(provider) != null;
    }

    public ModelRuntime.AuthCheck getProviderAuth(String provider) {
        return runtime.getAuth(provider);
    }

    public AssistantMessageEventStream stream(Model model, List<Message> context, StreamOptions options) {
        return runtime.stream(model, context, options);
    }

    public AssistantMessageEventStream streamSimple(Model model, List<Message> context, StreamOptions options) {
        return runtime.streamSimple(model, context, options);
    }

    public Message.AssistantMessage complete(Model model, List<Message> context, StreamOptions options) {
        return runtime.complete(model, context, options);
    }

    public Message.AssistantMessage completeSimple(Model model, List<Message> context, StreamOptions options) {
        return runtime.completeSimple(model, context, options);
    }

    public List<Model> getModelsOfType(String type, String provider) {
        return runtime.getModelsOfType(type, provider);
    }

    public List<Model> getAvailableOfType(String type, String provider) {
        return runtime.getAvailableOfType(type, provider);
    }

    public Model getModelOfType(String type, String provider, String modelId) {
        return runtime.getModelOfType(type, provider, modelId);
    }

    public ClassifierResult classify(Model model, ClassifierContext context, ClassifierOptions options) {
        return runtime.classify(model, context, options);
    }

    public AssistantImages generateImages(Model model, ImagesContext context, ImagesOptions options) {
        return runtime.generateImages(model, context, options);
    }

    /** Native provider registered with the runtime, if any. */
    public Object getProvider(String provider) {
        Object nativeProvider = runtime.getRegisteredNativeProvider(provider);
        if (nativeProvider != null) return nativeProvider;
        return runtime.getProvider(provider);
    }

    public Map<String, Object> getProviderAuthStatus(String provider) {
        return runtime.getProviderAuthStatus(provider);
    }

    public Object getRegisteredNativeProvider(String provider) {
        return runtime.getRegisteredNativeProvider(provider);
    }

    public String getProviderDisplayName(String provider) {
        return runtime.getProviderDisplayName(provider);
    }

    public String getApiKeyForProvider(String provider) {
        return runtime.hasConfiguredAuth(provider) ? Models.providerApiKey(provider) : null;
    }

    public boolean isUsingOAuth(Model model) {
        return runtime.isUsingOAuth(model.provider);
    }

    public void registerProvider(String providerName, Models.ProviderConfig config) {
        runtime.registerProvider(providerName, config, List.of());
    }

    public void unregisterProvider(String providerName) {
        runtime.unregisterProvider(providerName);
    }

    public Models.ProviderConfig getRegisteredProviderConfig(String providerName) {
        return runtime.getRegisteredProviderConfig(providerName);
    }

    public List<String> getRegisteredProviderIds() {
        return runtime.getRegisteredProviderIds();
    }

    public void registerVirtualModel(Object definition) {
        // Virtual model registry is not implemented in this port.
    }

    public void unregisterVirtualModel(String providerName, String id) {
        // Virtual model registry is not implemented in this port.
    }
}
