package welsione.pi.sdk.tools;

import java.util.Map;

/** Options for {@code createReadTool} (pi's {@code ReadToolOptions}). */
public final class ReadToolOptions {
    public boolean autoResizeImages = true;
    public Map<String, Object> resizeOptions;
    public ReadOperations operations;

    public ReadToolOptions autoResizeImages(boolean value) { autoResizeImages = value; return this; }
    public ReadToolOptions resizeOptions(Map<String, Object> value) { resizeOptions = value; return this; }
    public ReadToolOptions operations(ReadOperations value) { operations = value; return this; }
}
