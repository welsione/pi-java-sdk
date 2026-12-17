package welsione.pi.sdk.ai;

/**
 * Stop reasons for assistant messages, ported from pi's {@code StopReason}.
 * Wire values match pi's session format exactly.
 */
public enum StopReason {
    PENDING("pending"),
    STOP("stop"),
    LENGTH("length"),
    TOOL_USE("toolUse"),
    ERROR("error"),
    ABORTED("aborted"),
    DEFERRED("deferred");

    private final String wire;

    StopReason(String wire) {
        this.wire = wire;
    }

    /** pi's wire value ({@code "toolUse"}, not {@code "tool_use"}). */
    @com.fasterxml.jackson.annotation.JsonValue
    public String wire() {
        return wire;
    }

    public static StopReason fromWire(String value) {
        for (StopReason reason : values()) {
            if (reason.wire.equals(value)) {
                return reason;
            }
        }
        throw new IllegalArgumentException("Unknown stop reason: " + value);
    }
}