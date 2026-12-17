package welsione.pi.sdk.core;

import welsione.pi.sdk.ai.ClassifierApi;
import welsione.pi.sdk.ai.ImageApi;
import welsione.pi.sdk.ai.Model;
import welsione.pi.sdk.ai.StreamFn;

import java.util.List;
import java.util.Map;

/** Extension provider configuration (pi's {@code ProviderConfig} extension input). */
public final class ProviderConfig {
    public String name;
    public String baseUrl;
    public String apiKey;
    /** API identifier (required when defining models). */
    public String api;
    public Map<String, String> headers;
    public List<Model> models;
    /** Optional custom stream handler for this provider. */
    public StreamFn streamSimple;
    /** Image-generation implementations keyed by image API id. */
    public Map<String, ImageApi> images;
    /** Classifier implementations keyed by classifier API id. */
    public Map<String, ClassifierApi> classifiers;
    /** Optional custom OAuth configuration ({@link ProviderOAuth} or metadata map). */
    public Object oauth;

    public ProviderConfig name(String value) { name = value; return this; }
    public ProviderConfig baseUrl(String value) { baseUrl = value; return this; }
    public ProviderConfig apiKey(String value) { apiKey = value; return this; }
    public ProviderConfig api(String value) { api = value; return this; }
    public ProviderConfig headers(Map<String, String> value) { headers = value; return this; }
    public ProviderConfig models(List<Model> value) { models = value; return this; }
    public ProviderConfig streamSimple(StreamFn value) { streamSimple = value; return this; }
    public ProviderConfig images(Map<String, ImageApi> value) { images = value; return this; }
    public ProviderConfig classifiers(Map<String, ClassifierApi> value) { classifiers = value; return this; }
    public ProviderConfig oauth(Map<String, Object> value) { oauth = value; return this; }
    public ProviderConfig oauth(ProviderOAuth value) { oauth = value; return this; }
}
