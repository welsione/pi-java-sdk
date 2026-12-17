package welsione.pi.sdk.core;

import java.util.LinkedHashSet;
import java.util.Set;

/** File operations tracked during compaction/branch summarization (pi's {@code FileOperations}). */
public final class FileOperations {
    public final Set<String> read = new LinkedHashSet<>();
    public final Set<String> written = new LinkedHashSet<>();
    public final Set<String> edited = new LinkedHashSet<>();
}
