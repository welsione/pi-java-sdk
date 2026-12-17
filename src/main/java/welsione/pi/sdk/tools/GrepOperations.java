package welsione.pi.sdk.tools;

import java.nio.file.Files;
import java.nio.file.Path;

/** Pluggable operations for the grep tool (pi's {@code GrepOperations}). */
public interface GrepOperations {
    boolean isDirectory(String absolutePath) throws Exception;

    static GrepOperations local() {
        return absolutePath -> Files.isDirectory(Path.of(absolutePath));
    }
}
