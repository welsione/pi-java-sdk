package welsione.pi.sdk.ai;

import java.util.List;

/**
 * Token estimation heuristics, ported from pi's {@code utils/estimate.js}. These are
 * estimates for context accounting (compaction thresholds, overflow detection), not
 * provider-billed counts.
 */
public final class TokenEstimator {

    /** pi uses 3.5 characters per token as its general heuristic. */
    public static final double CHARS_PER_TOKEN = 3.5;
    /** Estimated characters for one image block. */
    public static final int ESTIMATED_IMAGE_CHARS = 4800;

    private TokenEstimator() {
    }

    public static long estimateTextTokens(String text) {
        return (long) Math.ceil(text.length() / CHARS_PER_TOKEN);
    }

    public static long estimateContentTokens(List<Content> content) {
        long chars = 0;
        if (content != null) {
            for (Content block : content) {
                if (block instanceof Content.TextContent text) {
                    chars += text.text == null ? 0 : text.text.length();
                } else if (block instanceof Content.ImageContent) {
                    chars += ESTIMATED_IMAGE_CHARS;
                }
            }
        }
        return (long) Math.ceil(chars / CHARS_PER_TOKEN);
    }

    public static long estimateMessageTokens(Message message) {
        if (message instanceof Message.SystemMessage system) {
            return estimateTextTokens(Transcript.getSystemMessageText(system))
                    + estimateToolsTokens(system.toolsAdded)
                    + estimateToolsTokens(system.toolsRemoved == null ? null
                            : system.toolsRemoved.stream().map(ref -> {
                                Tool tool = new Tool();
                                tool.name = ref.name;
                                return tool;
                            }).toList());
        }
        if (message instanceof Message.UserMessage user) {
            return estimateUserContentTokens(user.content);
        }
        if (message instanceof Message.ToolResultMessage result) {
            return estimateContentTokens(result.content);
        }
        if (message instanceof Message.AssistantMessage assistant) {
            long chars = 0;
            for (Content block : assistant.content == null ? List.<Content>of() : assistant.content) {
                if (block instanceof Content.TextContent text) {
                    chars += text.text == null ? 0 : text.text.length();
                } else if (block instanceof Content.ThinkingContent thinking) {
                    chars += thinking.thinking == null ? 0 : thinking.thinking.length();
                } else if (block instanceof Content.ToolCall call) {
                    chars += (call.name == null ? 0 : call.name.length())
                            + (call.arguments == null ? 0 : call.arguments.toString().length());
                }
            }
            return (long) Math.ceil(chars / CHARS_PER_TOKEN);
        }
        return 0;
    }

    private static long estimateUserContentTokens(Object content) {
        if (content instanceof String s) {
            return estimateTextTokens(s);
        }
        if (content instanceof List<?> list) {
            long chars = 0;
            for (Object block : list) {
                if (block instanceof Content.TextContent text) {
                    chars += text.text == null ? 0 : text.text.length();
                } else if (block instanceof Content.ImageContent) {
                    chars += ESTIMATED_IMAGE_CHARS;
                }
            }
            return (long) Math.ceil(chars / CHARS_PER_TOKEN);
        }
        return 0;
    }

    private static long estimateToolsTokens(List<Tool> tools) {
        if (tools == null) {
            return 0;
        }
        long chars = 0;
        for (Tool tool : tools) {
            chars += (tool.name == null ? 0 : tool.name.length())
                    + (tool.description == null ? 0 : tool.description.length())
                    + (tool.parameters == null ? 0 : tool.parameters.toString().length());
        }
        return (long) Math.ceil(chars / CHARS_PER_TOKEN);
    }

    /** Total estimated context tokens for a message list. */
    public static long estimateMessagesTokens(List<Message> messages) {
        long total = 0;
        for (Message message : messages) {
            total += estimateMessageTokens(message);
        }
        return total;
    }

    /** pi's {@code calculateContextTokens}: prefer provider-reported totals, else sum components. */
    public static long contextTokens(Usage usage) {
        return usage.totalTokens > 0
                ? usage.totalTokens
                : usage.input + usage.output + usage.cacheRead + usage.cacheWrite;
    }
}