package welsione.pi.sdk.tools;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/** Pluggable operations for the read tool (pi's {@code ReadOperations}). */
public interface ReadOperations {
    byte[] readFile(String absolutePath) throws Exception;

    void access(String absolutePath) throws Exception;

    /** Detect image MIME type; return null for non-images. Default uses the local extension map. */
    default String detectImageMimeType(String absolutePath) throws Exception {
        return ReadTool.detectImageMimeType(Path.of(absolutePath));
    }

    default byte[] readAll(String absolutePath) throws Exception {
        return readFile(absolutePath);
    }

    /**
     * Optional streaming reader. When non-null, text files are read chunk-by-chunk and only the
     * requested line range is retained in memory. Return null to use {@link #readFile(String)}.
     */
    default Iterable<byte[]> createReadStream(String absolutePath,
                                               welsione.pi.sdk.util.CancellationToken signal) throws Exception {
        return null;
    }

    static ReadOperations local() {
        return new ReadOperations() {
            @Override
            public byte[] readFile(String absolutePath) throws Exception {
                return Files.readAllBytes(Path.of(absolutePath));
            }

            @Override
            public void access(String absolutePath) throws Exception {
                Path path = Path.of(absolutePath);
                if (!Files.exists(path)) throw new java.nio.file.NoSuchFileException(absolutePath);
                if (!Files.isRegularFile(path)) throw new java.io.IOException("Not a file: " + absolutePath);
                if (!Files.isReadable(path)) throw new java.io.IOException("File is not readable: " + absolutePath);
            }
        };
    }
}
