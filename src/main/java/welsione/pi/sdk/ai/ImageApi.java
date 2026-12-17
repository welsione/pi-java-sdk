package welsione.pi.sdk.ai;

/** Image-generation API implementation (pi's image API module contract). */
@FunctionalInterface
public interface ImageApi {
    AssistantImages generateImages(Model model, ImagesContext context, ImagesOptions options);
}
