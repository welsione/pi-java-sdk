package welsione.pi.sdk.ai;

import java.util.LinkedHashMap;
import java.util.Map;

/** Result of a classifier call (pi's {@code ClassifierResult}). */
public final class ClassifierResult {
    public String api;
    public String provider;
    public String model;
    public Map<String, Object> answers = new LinkedHashMap<>();
    public Usage usage;
    public String responseId;
    public String stopReason = "stop"; // stop | error | aborted
    public String errorMessage;
    public long timestamp = System.currentTimeMillis();
}
