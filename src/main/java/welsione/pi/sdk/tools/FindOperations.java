package welsione.pi.sdk.tools;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** Pluggable operations for the find tool (pi's {@code FindOperations}). */
public interface FindOperations {
    boolean exists(String absolutePath) throws Exception;

    List<String> glob(String pattern, String cwd, List<String> ignore, int limit) throws Exception;

    static FindOperations local() {
        return new FindOperations() {
            @Override
            public boolean exists(String absolutePath) {
                return Files.exists(Path.of(absolutePath));
            }

            @Override
            public List<String> glob(String pattern, String cwd, List<String> ignore, int limit) {
                return List.of();
            }
        };
    }
}
