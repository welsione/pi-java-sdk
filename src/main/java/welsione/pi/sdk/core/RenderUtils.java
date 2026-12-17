package welsione.pi.sdk.core;

/** Tool render helpers (pi's {@code core/tools/render-utils.ts}). */
public final class RenderUtils {
    private RenderUtils() {
    }

    /** Format finite numbers or numeric strings as a read line range; malformed ranges yield "". */
    public static String formatReadLineRange(Object offset, Object limit) {
        if (offset == null && limit == null) return "";
        Double start = parseLineNumber(offset);
        if (offset == null) start = 1.0;
        if (start == null) return "";
        long s = start.longValue();
        if (limit == null) return ":" + s;
        Double count = parseLineNumber(limit);
        if (count == null) return "";
        long end = s + count.longValue() - 1;
        return ":" + s + (end != 0 ? "-" + end : "");
    }

    private static Double parseLineNumber(Object value) {
        if (value instanceof Number n && Double.isFinite(n.doubleValue())) return n.doubleValue();
        if (value instanceof String s && !s.trim().isEmpty()) {
            try {
                double parsed = Double.parseDouble(s.trim());
                return Double.isFinite(parsed) ? parsed : null;
            } catch (NumberFormatException ignored) {
            }
        }
        return null;
    }
}
