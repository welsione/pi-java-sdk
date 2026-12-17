package welsione.pi.sdk.ai;

import java.util.List;
import java.util.regex.Pattern;

/** Context-overflow detection matching pi-ai's {@code utils/overflow.js}. */
public final class Overflow {
    private static final List<Pattern> OVERFLOW_PATTERNS = compile(
            "prompt (?:is )?too long",
            "prompt exceeds max length",
            "(?<![a-z0-9_])request_too_large(?![a-z0-9_])",
            "decoded body exceeds \\d+ bytes",
            "input is too long for requested model",
            "exceeds the context window",
            "exceeds (?:the )?(?:model'?s )?maximum context length(?: of [\\d,]+ tokens?|\\s*\\([\\d,]+\\))",
            "context window exceeded",
            "input token count.*exceeds the maximum",
            "maximum prompt length is \\d+",
            "reduce the length of the messages",
            "maximum context length is \\d+ tokens",
            "exceeds (?:the )?maximum allowed input length of [\\d,]+ tokens?",
            "input \\(\\d+ tokens\\) is longer than the model'?s context length \\(\\d+ tokens\\)",
            "exceeds the limit of \\d+",
            "exceeds the available context size",
            "greater than the context length",
            "context window exceeds limit",
            "exceeded model token limit",
            "too large for model with \\d+ maximum context length",
            "prompt has [\\d,]+ tokens?, but the configured context size is [\\d,]+ tokens?",
            "model_context_window_exceeded",
            "prompt too long; exceeded (?:max )?context length",
            "range of input length should be",
            "context[_ ]length[_ ]exceeded",
            "too many tokens",
            "token limit exceeded",
            "^(?:[\\w -]+ API error \\(413\\):|413(?:\\s|:|$))");
    private static final Pattern CEREBRAS_BODYLESS = Pattern.compile("^4(?:00|13)\\s*(?:status code)?\\s*\\(no body\\)", Pattern.CASE_INSENSITIVE);
    private static final List<Pattern> NON_OVERFLOW = compile(
            "^(Throttling error|Service unavailable):", "rate limit", "too many requests");

    private Overflow() {
    }

    private static List<Pattern> compile(String... patterns) {
        return java.util.Arrays.stream(patterns).map(p -> Pattern.compile(p, Pattern.CASE_INSENSITIVE)).toList();
    }

    public static boolean isContextOverflow(Message.AssistantMessage message, Long contextWindow) {
        if (message == null) return false;
        if (message.stopReason == StopReason.ERROR && message.errorMessage != null) {
            boolean nonOverflow = NON_OVERFLOW.stream().anyMatch(p -> p.matcher(message.errorMessage).find());
            if (!nonOverflow) {
                if (OVERFLOW_PATTERNS.stream().anyMatch(p -> p.matcher(message.errorMessage).find())) return true;
                if ("cerebras".equals(message.provider) && CEREBRAS_BODYLESS.matcher(message.errorMessage).find()) return true;
            }
        }
        Usage usage = message.usage;
        if (usage == null) return false;
        long inputTokens = usage.input + usage.cacheRead;
        if (contextWindow != null && contextWindow > 0) {
            if (message.stopReason == StopReason.STOP && inputTokens > contextWindow) return true;
            if (message.stopReason == StopReason.LENGTH && usage.output == 0 && inputTokens >= contextWindow * 0.99) return true;
        }
        return false;
    }

    public static boolean isContextOverflow(Message.AssistantMessage message) {
        return isContextOverflow(message, null);
    }

    public static boolean isRecoverableLength(Message.AssistantMessage message, long desiredMaxOutput) {
        if (message == null || message.stopReason != StopReason.LENGTH || desiredMaxOutput <= 0) return false;
        long output = message.usage == null ? 0 : message.usage.output;
        return output < desiredMaxOutput;
    }

    public static List<Pattern> getOverflowPatterns() {
        return OVERFLOW_PATTERNS;
    }
}
