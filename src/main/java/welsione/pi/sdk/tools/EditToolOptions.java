package welsione.pi.sdk.tools;

/** Options for {@code createEditTool} (pi's {@code EditToolOptions}). */
public final class EditToolOptions {
    public EditOperations operations;

    public EditToolOptions operations(EditOperations value) { operations = value; return this; }
}
