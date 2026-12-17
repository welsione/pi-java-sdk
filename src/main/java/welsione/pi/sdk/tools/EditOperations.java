package welsione.pi.sdk.tools;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/** Pluggable operations for the edit tool (pi's {@code EditOperations}). */
public interface EditOperations {
    byte[] readFile(String absolutePath) throws Exception;

    void writeFile(String absolutePath, String content) throws Exception;

    void access(String absolutePath) throws Exception;

    static EditOperations local() {
        return new EditOperations() {
            @Override
            public byte[] readFile(String absolutePath) throws Exception {
                return Files.readAllBytes(Path.of(absolutePath));
            }

            @Override
            public void writeFile(String absolutePath, String content) throws Exception {
                Files.writeString(Path.of(absolutePath), content, StandardCharsets.UTF_8);
            }

            @Override
            public void access(String absolutePath) throws Exception {
                Path path = Path.of(absolutePath);
                if (!Files.exists(path)) throw new java.nio.file.NoSuchFileException(absolutePath);
                if (!Files.isReadable(path)) throw new java.io.IOException("File is not readable: " + absolutePath);
                if (!Files.isWritable(path)) throw new java.io.IOException("File is not writable: " + absolutePath);
            }
        };
    }
}
