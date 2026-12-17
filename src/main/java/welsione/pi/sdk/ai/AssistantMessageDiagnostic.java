package welsione.pi.sdk.ai;

import java.util.LinkedHashMap;
import java.util.Map;

/** Diagnostic attached to an assistant message (pi-ai's {@code AssistantMessageDiagnostic}). */
public final class AssistantMessageDiagnostic {
    public String type;
    public long timestamp = System.currentTimeMillis();
    public Map<String, Object> error = new LinkedHashMap<>();
    public Object details;
}
