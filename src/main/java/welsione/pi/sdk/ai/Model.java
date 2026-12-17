package welsione.pi.sdk.ai;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A chat model definition, ported from pi's {@code Model}. {@code cost} rates are per
 * million tokens. {@code thinkingLevelMap} maps pi thinking levels to provider-specific
 * values; a {@code null} value marks a level as unsupported by the model.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public final class Model {

    public String id;
    public String name;
    /** API identifier that serves this model ({@code anthropic-messages}, {@code openai-completions}, ...). */
    public String api;
    public String provider;
    /** Model type: chat (default), image, or classifier. */
    public String type;
    public String baseUrl;
    /** Input modalities: {@code "text"}, {@code "image"}. */
    public List<String> input;
    /** Output modalities for image models: {@code "text"}, {@code "image"}. */
    public List<String> output;
    /** Input modality limits (e.g. image resize dimensions/bytes). */
    public Map<String, Object> inputLimits;
    public ModelCost cost = new ModelCost();
    public int contextWindow;
    public int maxTokens;
    /** Whether the model supports reasoning/thinking output. */
    public boolean reasoning;
    /** Maps pi thinking levels to provider-specific values; missing keys use provider defaults, {@code null} means unsupported. */
    public Map<String, String> thinkingLevelMap;
    /** Provider-specific compatibility overrides, kept opaque. */
    public Map<String, Object> compat;
    /** Extra HTTP headers sent with requests for this model. */
    public Map<String, String> headers;
    /** Place among similar matches in model lists; lower sorts first. */
    public Integer rank;
    /** Short note shown in model lists. */
    public String label;
    /** Default sampling parameters merged into requests. */
    public Map<String, Object> samplingParams;
    /** Prompt cache retention tiers in seconds, e.g. {@code {short: 300, long: 3600}}. */
    public Map<String, Long> promptCache;

    public Model() {
    }

    public Model(String id, String name, String api, String provider, String baseUrl) {
        this.id = id;
        this.name = name;
        this.api = api;
        this.provider = provider;
        this.baseUrl = baseUrl;
        this.input = List.of("text");
    }

    /** Whether this model accepts image input. */
    @JsonIgnore
    public boolean supportsImages() {
        return input != null && input.contains("image");
    }

    /** Whether the model supports the given pi thinking level (explicit {@code null} map value means unsupported). */
    @JsonIgnore
    public boolean supportsThinkingLevel(ThinkingLevel level) {
        if (!reasoning || level == ThinkingLevel.OFF) {
            return level == ThinkingLevel.OFF;
        }
        if (thinkingLevelMap == null) {
            return true;
        }
        return thinkingLevelMap.containsKey(level.wire()) && thinkingLevelMap.get(level.wire()) != null;
    }

    /**
     * Clamp a requested thinking level to what this model supports, falling back to lower
     * levels and finally {@code OFF}, like pi's {@code clampThinkingLevel}.
     */
    @JsonIgnore
    public ThinkingLevel clampThinkingLevel(ThinkingLevel requested) {
        if (requested == null || requested == ThinkingLevel.OFF) {
            return ThinkingLevel.OFF;
        }
        if (!reasoning) {
            return ThinkingLevel.OFF;
        }
        ThinkingLevel level = requested;
        while (level.order() > ThinkingLevel.OFF.order()) {
            if (thinkingLevelMap == null || supportsThinkingLevel(level)) {
                return level;
            }
            level = lower(level);
        }
        return ThinkingLevel.OFF;
    }

    private static ThinkingLevel lower(ThinkingLevel level) {
        ThinkingLevel[] values = ThinkingLevel.values();
        return level.ordinal() <= 0 ? ThinkingLevel.OFF : values[level.ordinal() - 1];
    }

    /** Resolve the provider-specific thinking value for a pi level ({@code null} = unsupported). */
    @JsonIgnore
    public String providerThinkingValue(ThinkingLevel level) {
        if (thinkingLevelMap == null) {
            return level.wire();
        }
        return thinkingLevelMap.get(level.wire());
    }

    /** Deep copy. */
    public Model copy() {
        Model copy = new Model();
        copy.id = id;
        copy.name = name;
        copy.api = api;
        copy.provider = provider;
        copy.type = type;
        copy.baseUrl = baseUrl;
        copy.input = input == null ? null : List.copyOf(input);
        copy.output = output == null ? null : List.copyOf(output);
        copy.inputLimits = inputLimits == null ? null : new LinkedHashMap<>(inputLimits);
        copy.cost = cost.copy();
        copy.promptCache = promptCache == null ? null : new LinkedHashMap<>(promptCache);
        copy.contextWindow = contextWindow;
        copy.maxTokens = maxTokens;
        copy.reasoning = reasoning;
        copy.thinkingLevelMap = thinkingLevelMap == null ? null : new LinkedHashMap<>(thinkingLevelMap);
        copy.compat = compat;
        copy.headers = headers == null ? null : new LinkedHashMap<>(headers);
        copy.rank = rank;
        copy.label = label;
        copy.samplingParams = samplingParams;
        return copy;
    }

    @Override
    public String toString() {
        return provider + "/" + id;
    }

    /** Per-million-token cost rates, ported from pi's {@code ModelCost}. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static final class ModelCost {
        public double input;
        public double output;
        public double cacheRead;
        public double cacheWrite;
        /** Optional separate output rate for image tokens (image models). */
        public Double imageOutput;

        public ModelCost() {
        }

        public ModelCost(double input, double output, double cacheRead, double cacheWrite) {
            this.input = input;
            this.output = output;
            this.cacheRead = cacheRead;
            this.cacheWrite = cacheWrite;
        }

        ModelCost copy() {
            ModelCost copy = new ModelCost(input, output, cacheRead, cacheWrite);
            copy.imageOutput = imageOutput;
            return copy;
        }

        @Override
        public String toString() {
            return "{in=" + input + ", out=" + output + ", cr=" + cacheRead + ", cw=" + cacheWrite + "}";
        }
    }
}