package welsione.pi.sdk.core;

import java.nio.file.Path;

/** Resource source metadata (pi's {@code SourceInfo}). */
public final class SourceInfo {
    public final String path;
    public final String source;
    public final String scope;
    public final String baseDir;

    public SourceInfo(String path, String source, String scope, String baseDir) {
        this.path = path;
        this.source = source;
        this.scope = scope;
        this.baseDir = baseDir;
    }

    /** Create synthetic source info for a resource path (pi's {@code createSyntheticSourceInfo}). */
    public static SourceInfo synthetic(String path) {
        return new SourceInfo(path, "synthetic", null, null);
    }

    public static SourceInfo synthetic(String path, String source, String scope, String baseDir) {
        return new SourceInfo(path, source, scope, baseDir);
    }

    public static SourceInfo createSourceInfo(String path, String source, String scope, String origin, String baseDir) {
        SourceInfo info = new SourceInfo(path, source, scope, baseDir);
        return info;
    }

    public static SourceInfo createSyntheticSourceInfo(String path, String source, String scope, String origin, String baseDir) {
        SourceInfo info = new SourceInfo(path, source, scope == null ? "temporary" : scope, baseDir);
        return info;
    }

    public static String getSyntheticPathSource(String path) {
        if (path == null) return null;
        if (path.startsWith("builtin:")) return "builtin";
        if (path.startsWith("<") && path.endsWith(">")) {
            String inner = path.substring(1, path.length() - 1);
            int colon = inner.indexOf(':');
            String source = colon >= 0 ? inner.substring(0, colon) : inner;
            return source.isEmpty() ? "temporary" : source;
        }
        return null;
    }

    public static boolean isSyntheticPath(String path) {
        return path != null && (path.startsWith("builtin:") || path.startsWith("<"));
    }

    public static String getResourcePathKey(String path) {
        if (isSyntheticPath(path)) return path;
        try {
            return Path.of(path).toRealPath().toString();
        } catch (Exception e) {
            return Path.of(path).toAbsolutePath().normalize().toString();
        }
    }

    public static SourceInfo forFile(Path filePath) {
        Path baseDir = filePath == null ? null : filePath.getParent();
        return new SourceInfo(filePath == null ? null : filePath.toString(),
                "local", null, baseDir == null ? null : baseDir.toString());
    }

    @Override
    public String toString() {
        return "SourceInfo{path=" + path + ", source=" + source + ", scope=" + scope + ", baseDir=" + baseDir + "}";
    }
}
