package welsione.pi.sdk.ai;

import welsione.pi.sdk.ai.api.OpenRouterChatImagesApi;
import welsione.pi.sdk.ai.api.OpenRouterImagesApi;
import welsione.pi.sdk.ai.api.PiImageApi;

import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Registry of image-generation APIs by api identifier (pi's {@code images-api-registry}). */
public final class ImageApis {
    private static final Map<String, ImageApi> APIS = new ConcurrentHashMap<>();

    static {
        APIS.put("pi-image", new PiImageApi());
        APIS.put("openrouter-images", new OpenRouterImagesApi());
        APIS.put("openrouter-chat-images", new OpenRouterChatImagesApi());
    }

    private ImageApis() {
    }

    public static ImageApi get(String api) {
        return api == null ? null : APIS.get(api.toLowerCase(Locale.ROOT));
    }

    public static void register(String api, ImageApi implementation) {
        if (api != null && implementation != null) {
            APIS.put(api.toLowerCase(Locale.ROOT), implementation);
        }
    }
}
