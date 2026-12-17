package welsione.pi.sdk.tools;

/** Options for {@code createLsTool} (pi's {@code LsToolOptions}). */
public final class LsToolOptions {
    public LsOperations operations;

    public LsToolOptions operations(LsOperations value) { operations = value; return this; }
}
