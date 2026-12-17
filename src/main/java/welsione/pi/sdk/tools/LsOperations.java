package welsione.pi.sdk.tools;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** Pluggable operations for the ls tool (pi's {@code LsOperations}). */
public interface LsOperations {
    final class Stat {
        private final boolean directory;

        public Stat(boolean directory) {
            this.directory = directory;
        }

        public boolean isDirectory() {
            return directory;
        }
    }

    boolean exists(String absolutePath) throws Exception;

    Stat stat(String absolutePath) throws Exception;

    List<String> readdir(String absolutePath) throws Exception;

    static LsOperations local() {
        return new LsOperations() {
            @Override
            public boolean exists(String absolutePath) {
                return Files.exists(Path.of(absolutePath));
            }

            @Override
            public Stat stat(String absolutePath) throws Exception {
                return new Stat(Files.isDirectory(Path.of(absolutePath)));
            }

            @Override
            public List<String> readdir(String absolutePath) throws Exception {
                try (var stream = Files.list(Path.of(absolutePath))) {
                    return stream.map(p -> p.getFileName().toString()).sorted().toList();
                }
            }
        };
    }
}
