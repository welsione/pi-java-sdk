package welsione.pi.sdk.core;

import java.util.ArrayList;
import java.util.List;

/**
 * Result of loading extensions, pi's {@code LoadExtensionsResult}. The Java SDK has no
 * JavaScript extension runtime, so the lists stay empty unless Java extension hooks are
 * added; the type keeps the SDK result shape aligned.
 */
public final class LoadExtensionsResult {
    public List<Object> extensions = new ArrayList<>();
    public List<ExtensionError> errors = new ArrayList<>();
    public List<ExtensionWarning> warnings = new ArrayList<>();
    public Object runtime;
    /** JS/TS extension files or directories discovered for the Node bridge. */
    public List<String> jsExtensionPaths = new ArrayList<>();

    public record ExtensionError(String path, String error) {
    }

    public record ExtensionWarning(String path, String warning) {
    }
}
