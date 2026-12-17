package welsione.pi.sdk.tools;

/** Options for {@code createFindTool} (pi's {@code FindToolOptions}). */
public final class FindToolOptions {
    public FindOperations operations;

    public FindToolOptions operations(FindOperations value) { operations = value; return this; }
}
