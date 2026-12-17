package welsione.pi.sdk.ai;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Input context for classifier models (pi's {@code ClassifierContext}). */
public final class ClassifierContext {
    public Object state;
    public List<Content.ImageContent> images;
    /** Question id -> question object (type: choice|score|bool, instructions, criteria). */
    public Map<String, Map<String, Object>> questions = new LinkedHashMap<>();
}
