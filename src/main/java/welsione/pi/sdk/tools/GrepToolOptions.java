package welsione.pi.sdk.tools;

/** Options for {@code createGrepTool} (pi's {@code GrepToolOptions}). */
public final class GrepToolOptions {
    public GrepOperations operations;

    public GrepToolOptions operations(GrepOperations value) { operations = value; return this; }
}
