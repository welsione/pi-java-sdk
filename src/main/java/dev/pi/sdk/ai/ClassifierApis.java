package dev.pi.sdk.ai;

import dev.pi.sdk.ai.api.CloudflareWorkersAiSystemOneApi;
import dev.pi.sdk.ai.api.OpenAiDecisionsApi;
import dev.pi.sdk.ai.api.PiDecisionApi;
import dev.pi.sdk.ai.api.LlamaCppClassifyApi;
import dev.pi.sdk.ai.api.TypesafeSystemOneApi;

import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Registry of classifier APIs by api identifier. */
public final class ClassifierApis {
    private static final Map<String, ClassifierApi> APIS = new ConcurrentHashMap<>();

    static {
        APIS.put("pi-decision", new PiDecisionApi());
        APIS.put("openai-decisions", new OpenAiDecisionsApi());
        APIS.put("typesafe-system-one", new TypesafeSystemOneApi());
        APIS.put("cloudflare-workers-ai-system-one", new CloudflareWorkersAiSystemOneApi());
        APIS.put("llama-cpp-classify", new LlamaCppClassifyApi());
    }

    private ClassifierApis() {
    }

    public static ClassifierApi get(String api) {
        return api == null ? null : APIS.get(api.toLowerCase(Locale.ROOT));
    }

    public static void register(String api, ClassifierApi implementation) {
        if (api != null && implementation != null) APIS.put(api.toLowerCase(Locale.ROOT), implementation);
    }
}
