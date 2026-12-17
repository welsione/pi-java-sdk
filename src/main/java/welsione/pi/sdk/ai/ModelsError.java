package welsione.pi.sdk.ai;

/** Error raised by the models/provider layer (pi-ai's {@code ModelsError}). */
public final class ModelsError extends RuntimeException {
    public final String category;

    public ModelsError(String category, String message) {
        super(message);
        this.category = category;
    }

    public ModelsError(String category, String message, Throwable cause) {
        super(message, cause);
        this.category = category;
    }
}
