package welsione.pi.sdk.ai;

/**
 * Thinking/reasoning level for models that support it, ported from pi's {@code ThinkingLevel}.
 * {@link #XHIGH} and {@link #MAX} are only supported by selected model families; use the
 * model's thinking-level metadata to detect support.
 */
public enum ThinkingLevel {
    OFF("off"),
    MINIMAL("minimal"),
    LOW("low"),
    MEDIUM("medium"),
    HIGH("high"),
    XHIGH("xhigh"),
    MAX("max");

    private final String wire;

    ThinkingLevel(String wire) {
        this.wire = wire;
    }

    @com.fasterxml.jackson.annotation.JsonValue
    public String wire() {
        return wire;
    }

    public static ThinkingLevel fromWire(String value) {
        if (value == null) {
            return OFF;
        }
        for (ThinkingLevel level : values()) {
            if (level.wire.equalsIgnoreCase(value)) {
                return level;
            }
        }
        throw new IllegalArgumentException("Unknown thinking level: " + value);
    }

    /** Pi's default thinking level for new sessions. */
    public static ThinkingLevel defaultValue() {
        return MEDIUM;
    }

    /** Order index for comparison; higher means more thinking. */
    public int order() {
        return ordinal();
    }
}