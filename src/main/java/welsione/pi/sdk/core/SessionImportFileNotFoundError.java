package welsione.pi.sdk.core;

import java.io.IOException;
import java.nio.file.Path;

/** Thrown when importing a session JSONL path that does not exist. */
public final class SessionImportFileNotFoundError extends IOException {
    public final Path filePath;

    public SessionImportFileNotFoundError(Path filePath) {
        super("Session file not found: " + filePath);
        this.filePath = filePath;
    }
}
