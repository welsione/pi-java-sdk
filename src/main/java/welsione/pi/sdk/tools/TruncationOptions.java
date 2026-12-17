package welsione.pi.sdk.tools;

/** Options for truncation helpers (pi's {@code TruncationOptions}). */
public final class TruncationOptions {
    public Integer maxLines;
    public Integer maxBytes;

    public TruncationOptions maxLines(int value) { maxLines = value; return this; }
    public TruncationOptions maxBytes(int value) { maxBytes = value; return this; }
}
