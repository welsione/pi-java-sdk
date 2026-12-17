package welsione.pi.sdk.ai;

import java.util.ArrayList;
import java.util.List;

/** Result of an image generation request (pi's {@code AssistantImages}). */
public final class AssistantImages {
    public String api;
    public String provider;
    public String model;
    public List<Content> output = new ArrayList<>();
    public String responseId;
    public Usage usage;
    public String stopReason = "stop"; // stop | error | aborted
    public String errorMessage;
    public long timestamp = System.currentTimeMillis();
}
