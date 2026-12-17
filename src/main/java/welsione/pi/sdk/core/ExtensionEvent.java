package welsione.pi.sdk.core;

import java.util.LinkedHashMap;
import java.util.Map;

/** One extension event with a mutable payload and optional result fields. */
public final class ExtensionEvent {
    public final String type;
    public final Map<String, Object> data = new LinkedHashMap<>();
    /** Set by tool_call handlers to block a tool invocation. */
    public boolean block;
    public String reason;
    /** Set by handlers that want to stop normal handling. */
    public boolean handled;
    /** Generic result payload for extension handlers. */
    public Object result;

    public ExtensionEvent(String type) {
        this.type = type;
    }

    public ExtensionEvent put(String key, Object value) {
        data.put(key, value);
        return this;
    }

    public Object get(String key) {
        return data.get(key);
    }

    @SuppressWarnings("unchecked")
    public <T> T get(String key, Class<T> type) {
        Object value = data.get(key);
        return type.isInstance(value) ? (T) value : null;
    }

    public boolean getBoolean(String key, boolean fallback) {
        Object value = data.get(key);
        return value instanceof Boolean b ? b : fallback;
    }
}
