package welsione.pi.sdk.tools;

import java.nio.file.FileSystems;
import java.nio.file.Path;
import java.nio.file.PathMatcher;

/**
 * Glob matching on the JDK's built-in {@code FileSystem.getPathMatcher("glob:...")}.
 *
 * <p>No custom glob-to-regex translation: the JDK matcher implements glob syntax
 * ({@code *} within a segment, {@code **} across segments, {@code ?}, character classes).
 * On top of it this adds the fd/rg convention used by the built-in search tools: a
 * pattern without {@code /} matches the basename at any depth, while a pattern with
 * {@code /} matches the path relative to the search root.</p>
 */
public final class GlobMatcher {

    private GlobMatcher() {
    }

    /** Whether a path matches the glob pattern as a whole path. */
    public static boolean matches(String glob, String path) {
        return pathMatcher(glob).matches(Path.of(path));
    }

    /**
     * rg/fd-style matching: a pattern without {@code /} matches the basename at any depth;
     * a pattern with {@code /} matches the full relative path.
     */
    public static boolean matchesGlob(String glob, String relativePath) {
        String pattern = glob;
        while (pattern.startsWith("./")) {
            pattern = pattern.substring(2);
        }
        if (!pattern.contains("/")) {
            int slash = relativePath.lastIndexOf('/');
            String basename = slash >= 0 ? relativePath.substring(slash + 1) : relativePath;
            return pathMatcher(pattern).matches(Path.of(basename));
        }
        return pathMatcher(pattern).matches(Path.of(relativePath));
    }

    private static PathMatcher pathMatcher(String glob) {
        return FileSystems.getDefault().getPathMatcher("glob:" + glob);
    }
}
