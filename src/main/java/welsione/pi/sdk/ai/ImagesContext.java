package welsione.pi.sdk.ai;

import java.util.ArrayList;
import java.util.List;

/** Input context for image generation (pi's {@code ImagesContext}). */
public final class ImagesContext {
    public List<Content> input = new ArrayList<>();

    public ImagesContext() {
    }

    public ImagesContext(List<Content> input) {
        this.input = input == null ? new ArrayList<>() : new ArrayList<>(input);
    }

    public static ImagesContext of(Content... items) {
        return new ImagesContext(new ArrayList<>(List.of(items)));
    }
}
