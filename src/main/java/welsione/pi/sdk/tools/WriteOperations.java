package welsione.pi.sdk.tools;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/** Pluggable operations for the write tool (pi's {@code WriteOperations}). */
public interface WriteOperations {
    void writeFile(String absolutePath, String content) throws Exception;

    void mkdir(String dir) throws Exception;

    static WriteOperations local() {
        return new WriteOperations() {
            @Override
            public void writeFile(String absolutePath, String content) throws Exception {
                Path path = Path.of(absolutePath);
                if (Files.exists(path) && Files.isDirectory(path)) throw new java.io.IOException("Path is a directory");
                Files.writeString(path, content, StandardCharsets.UTF_8);
            }

            @Override
            public void mkdir(String dir) throws Exception {
                Files.createDirectories(Path.of(dir));
            }
        };
    }
}
