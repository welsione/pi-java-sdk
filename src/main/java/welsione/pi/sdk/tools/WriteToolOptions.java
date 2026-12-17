package welsione.pi.sdk.tools;

/** Options for {@code createWriteTool} (pi's {@code WriteToolOptions}). */
public final class WriteToolOptions {
    public WriteOperations operations;

    public WriteToolOptions operations(WriteOperations value) { operations = value; return this; }
}
