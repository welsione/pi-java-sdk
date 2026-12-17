package welsione.pi.sdk.core;

/** Diagnostic collected while loading resources (pi's {@code ResourceDiagnostic}). */
public final class ResourceDiagnostic {
    public String type; // "warning" | "error" | "collision"
    public String message;
    public String path;

    public ResourceDiagnostic() {
    }

    public ResourceDiagnostic(String type, String message) {
        this.type = type;
        this.message = message;
    }

    public ResourceDiagnostic(String type, String message, String path) {
        this.type = type;
        this.message = message;
        this.path = path;
    }
}
