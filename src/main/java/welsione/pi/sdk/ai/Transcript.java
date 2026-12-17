package welsione.pi.sdk.ai;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Transcript helpers ported from pi-ai's {@code utils/transcript.js} and {@code utils/text.js}:
 * system-message replay, tool-state resolution, and tool-change diffs.
 */
public final class Transcript {

    private Transcript() {
    }

    /**
     * Build the leading system message for a prompt and tool set. Returns {@code null} when
     * both are empty, so an empty transcript stays empty.
     */
    public static Message.SystemMessage createInitialSystemMessage(String systemPrompt, List<Tool> tools) {
        boolean hasSystemPrompt = systemPrompt != null && !systemPrompt.isEmpty();
        boolean hasTools = tools != null && !tools.isEmpty();
        if (!hasSystemPrompt && !hasTools) {
            return null;
        }
        Message.SystemMessage message = new Message.SystemMessage(systemPrompt == null ? "" : systemPrompt, 0);
        if (hasTools) {
            message.toolsAdded = tools;
        }
        return message;
    }

    /** Return the leading system message, if the transcript starts with one. */
    public static Message.SystemMessage getInitialSystemMessage(List<Message> messages) {
        Message first = messages.isEmpty() ? null : messages.get(0);
        return first instanceof Message.SystemMessage system ? system : null;
    }

    /** Drop the leading system message for APIs that carry the prompt outside the message list. */
    public static List<Message> withoutInitialSystemMessage(List<Message> messages) {
        return getInitialSystemMessage(messages) != null ? messages.subList(1, messages.size()) : messages;
    }

    /** Resolve the tools available after applying every transcript delta in order. */
    public static List<Tool> getCurrentTools(List<Message> messages) {
        Map<String, Tool> tools = new LinkedHashMap<>();
        for (Message message : messages) {
            if (!(message instanceof Message.SystemMessage system)) {
                continue;
            }
            if (system.toolsRemoved != null) {
                for (ToolReference ref : system.toolsRemoved) {
                    tools.remove(ref.name);
                }
            }
            if (system.toolsAdded != null) {
                for (Tool tool : system.toolsAdded) {
                    tools.put(tool.name, tool);
                }
            }
        }
        return new ArrayList<>(tools.values());
    }

    /**
     * Replay every system message into one leading system message holding the current
     * prompt and tools. Later {@code content} is appended, {@code sections} are patched by
     * name, and tools are resolved with {@link #getCurrentTools}.
     */
    public static Message.SystemMessage getCurrentSystemMessage(List<Message> messages) {
        List<String> content = new ArrayList<>();
        Map<String, String> sections = new LinkedHashMap<>();
        Long timestamp = null;
        for (Message message : messages) {
            if (!(message instanceof Message.SystemMessage system)) {
                continue;
            }
            if (timestamp == null) {
                timestamp = system.timestamp;
            }
            String text = systemContentText(system);
            if (!text.isEmpty()) {
                content.add(text);
            }
            if (system.sections != null) {
                for (Map.Entry<String, String> entry : system.sections.entrySet()) {
                    if (entry.getValue() == null) {
                        sections.remove(entry.getKey());
                    } else {
                        sections.put(entry.getKey(), entry.getValue());
                    }
                }
            }
        }
        List<Tool> tools = getCurrentTools(messages);
        if (timestamp == null && tools.isEmpty()) {
            return null;
        }
        Message.SystemMessage result = new Message.SystemMessage(String.join("\n\n", content), timestamp == null ? 0 : timestamp);
        if (!sections.isEmpty()) {
            result.sections = sections;
        }
        if (!tools.isEmpty()) {
            result.toolsAdded = tools;
        }
        return result;
    }

    /** Fold a Context's systemPrompt and tools into a leading system message. */
    public static List<Message> normalizeContext(Context context) {
        if (context == null) return List.of();
        Message.SystemMessage initial = createInitialSystemMessage(context.systemPrompt, context.tools);
        List<Message> messages = new ArrayList<>();
        if (initial != null) messages.add(initial);
        if (context.messages != null) messages.addAll(context.messages);
        return messages;
    }

    /** Resolve transcript for APIs with/without mid-conversation system messages. */
    public static List<Message> resolveTranscript(Context context, boolean supportsMidConvoSystemMessages) {
        if (context == null) return List.of();
        List<Message> normalized = normalizeContext(context);
        return supportsMidConvoSystemMessages ? normalized : collapseSystemMessages(normalized);
    }

    /** Strip executable/display-only fields from a tool before transcript comparison/persistence. */
    public static Tool toToolDeclaration(Tool tool) {
        if (tool == null) return null;
        Tool copy = new Tool();
        copy.name = tool.name;
        copy.description = tool.description;
        copy.parameters = tool.parameters == null ? null : welsione.pi.sdk.util.Json.canonical(tool.parameters);
        return copy;
    }

    /** Every definition referenced by transcript tool state, in first-declaration order. */
    public static List<Tool> getDeclaredTools(List<Message> messages) {
        Map<String, Tool> declared = new LinkedHashMap<>();
        if (messages != null) {
            for (Message message : messages) {
                if (!(message instanceof Message.SystemMessage system) || system.toolsAdded == null) continue;
                for (Tool tool : system.toolsAdded) declared.put(tool.name, tool);
            }
        }
        return new ArrayList<>(declared.values());
    }

    /** Whether a tool name was declared twice with different definitions. */
    public static boolean hasToolRedefinitions(List<Message> messages) {
        Map<String, Tool> declared = new LinkedHashMap<>();
        if (messages == null) return false;
        for (Message message : messages) {
            if (!(message instanceof Message.SystemMessage system) || system.toolsAdded == null) continue;
            for (Tool tool : system.toolsAdded) {
                Tool previous = declared.get(tool.name);
                if (previous != null && !declarationsEqual(previous, tool)) return true;
                declared.put(tool.name, tool);
            }
        }
        return false;
    }

    /** Whether tool history contains a removal or same-name redeclaration. */
    public static boolean hasNonAdditiveToolChanges(List<Message> messages) {
        java.util.Set<String> declared = new java.util.HashSet<>();
        if (messages == null) return false;
        for (Message message : messages) {
            if (!(message instanceof Message.SystemMessage system)) continue;
            if (system.toolsRemoved != null && !system.toolsRemoved.isEmpty()) return true;
            if (system.toolsAdded != null) {
                for (Tool tool : system.toolsAdded) {
                    if (declared.contains(tool.name)) return true;
                    declared.add(tool.name);
                }
            }
        }
        return false;
    }

    public record TranscriptToolResolution(List<Tool> requestTools, int foldedSystemMessages) {
    }

    /** Split tool declarations between the request field and in-place changes. */
    public static TranscriptToolResolution resolveTranscriptTools(List<Message> messages, String support) {
        List<Message> systemMessages = new ArrayList<>();
        if (messages != null) {
            for (Message message : messages) if (message instanceof Message.SystemMessage) systemMessages.add(message);
        }
        if ("none".equals(support)) {
            return new TranscriptToolResolution(getCurrentTools(systemMessages), systemMessages.size());
        }
        if ("changes".equals(support)) {
            return new TranscriptToolResolution(List.of(), 0);
        }
        int lastChange = -1;
        java.util.Set<String> declared = new java.util.HashSet<>();
        for (int i = 0; i < systemMessages.size(); i++) {
            Message.SystemMessage system = (Message.SystemMessage) systemMessages.get(i);
            if (system.toolsRemoved != null && !system.toolsRemoved.isEmpty()) lastChange = i;
            if (system.toolsAdded != null) {
                for (Tool tool : system.toolsAdded) {
                    if (declared.contains(tool.name)) lastChange = i;
                    declared.add(tool.name);
                }
            }
        }
        int folded = Math.max(getInitialSystemMessage(messages) != null ? 1 : 0, lastChange + 1);
        return new TranscriptToolResolution(getCurrentTools(systemMessages.subList(0, folded)), folded);
    }

    /** Render the current system prompt text after replaying every system message. */
    public static String getCurrentSystemPrompt(List<Message> messages) {
        Message.SystemMessage message = getCurrentSystemMessage(messages);
        return message == null ? "" : getSystemMessageText(message);
    }

    /** Render a system message as a complete prompt: its content followed by its sections. */
    public static String getSystemMessageText(Message.SystemMessage message) {
        List<String> parts = new ArrayList<>();
        String text = systemContentText(message);
        if (!text.isEmpty()) {
            parts.add(text);
        }
        if (message.sections != null) {
            for (String value : message.sections.values()) {
                if (value != null && !value.isEmpty()) {
                    parts.add(value);
                }
            }
        }
        return String.join("\n\n", parts);
    }

    /** Extract text from a system message's content (string or block list). */
    public static String systemContentText(Message.SystemMessage message) {
        if (message.content instanceof String s) {
            return s;
        }
        if (message.content instanceof List<?> list) {
            List<Content> blocks = new ArrayList<>();
            for (Object block : list) {
                if (block instanceof Content content) {
                    blocks.add(content);
                }
            }
            return Content.contentText(blocks);
        }
        return "";
    }

    /**
     * Render a later system message for APIs that accept system messages mid-conversation.
     * Section changes are framed by name so the model can relate them to the leading prompt.
     */
    public static String renderSystemMessageUpdate(Message.SystemMessage message) {
        List<String> parts = new ArrayList<>();
        String text = systemContentText(message);
        if (!text.isEmpty()) {
            parts.add(text);
        }
        if (message.sections != null) {
            for (Map.Entry<String, String> entry : message.sections.entrySet()) {
                parts.add(entry.getValue() == null
                        ? "Removed system prompt section \"" + entry.getKey() + "\"."
                        : "Updated system prompt section \"" + entry.getKey() + "\":\n\n" + entry.getValue());
            }
        }
        return String.join("\n\n", parts);
    }

    /**
     * Rebuild the transcript for APIs without mid-conversation system messages: the replayed
     * system message leads, and every later system message is dropped.
     */
    public static List<Message> collapseSystemMessages(List<Message> messages) {
        Message.SystemMessage head = getCurrentSystemMessage(messages);
        List<Message> result = new ArrayList<>();
        if (head != null) {
            result.add(head);
        }
        for (Message message : messages) {
            if (!(message instanceof Message.SystemMessage)) {
                result.add(message);
            }
        }
        return result;
    }

    /**
     * Transform agent messages (including custom and bash-execution messages) into
     * LLM-compatible messages, like pi's {@code convertToLlm}.
     */
    public static List<Message> convertToLlm(List<Message> messages) {
        List<Message> result = new ArrayList<>();
        for (Message message : messages) {
            if (message instanceof Message.CustomMessage custom) {
                Object content = custom.content;
                List<Content> blocks;
                if (content instanceof String text) {
                    blocks = List.of(new Content.TextContent(text));
                } else if (content instanceof List<?> list) {
                    blocks = new ArrayList<>();
                    for (Object part : list) {
                        if (part instanceof Content block) {
                            blocks.add(block);
                        } else {
                            try {
                                Content block = welsione.pi.sdk.util.Json.MAPPER.convertValue(part, Content.class);
                                blocks.add(block);
                            } catch (RuntimeException ignored) {
                                blocks.add(new Content.TextContent(String.valueOf(part)));
                            }
                        }
                    }
                } else if (content instanceof com.fasterxml.jackson.databind.JsonNode node) {
                    try {
                        blocks = List.of(Content.ContentDeserializer.contentFrom(node));
                    } catch (RuntimeException e) {
                        blocks = List.of(new Content.TextContent(node.asText("")));
                    }
                } else {
                    blocks = List.of();
                }
                result.add(new Message.UserMessage(new ArrayList<>(blocks), custom.timestamp));
            } else if (message instanceof Message.BashExecutionMessage bash) {
                if (Boolean.TRUE.equals(bash.excludeFromContext)) {
                    continue;
                }
                long ts = bash.timestamp == null ? System.currentTimeMillis() : bash.timestamp;
                result.add(new Message.UserMessage(
                        new ArrayList<>(List.of(new Content.TextContent(bash.toContextText()))), ts));
            } else if (message instanceof Message.SystemMessage
                    || message instanceof Message.UserMessage
                    || message instanceof Message.AssistantMessage
                    || message instanceof Message.ToolResultMessage) {
                result.add(message);
            }
        }
        return result;
    }

    /** Compare two tool declarations for equality (deep JSON comparison after canonicalization). */
    public static boolean declarationsEqual(Tool left, Tool right) {
        if (left == null || right == null) {
            return left == right;
        }
        if (!java.util.Objects.equals(left.name, right.name)) {
            return false;
        }
        if (!java.util.Objects.equals(left.description, right.description)) {
            return false;
        }
        String leftJson = left.parameters == null ? "null" : welsione.pi.sdk.util.Json.canonical(left.parameters).toString();
        String rightJson = right.parameters == null ? "null" : welsione.pi.sdk.util.Json.canonical(right.parameters).toString();
        return leftJson.equals(rightJson);
    }

    /** Tool-state diff: added/changed tools and removed/changed tool names. */
    public record ToolChanges(List<Tool> toolsAdded, List<ToolReference> toolsRemoved) {
        public boolean isEmpty() {
            return toolsAdded.isEmpty() && toolsRemoved.isEmpty();
        }
    }

    /** Compare two complete tool states. A changed definition is a removal followed by an addition. */
    public static ToolChanges getToolStateChanges(List<Tool> previous, List<Tool> current) {
        Map<String, Tool> previousTools = new LinkedHashMap<>();
        for (Tool tool : previous) {
            previousTools.put(tool.name, tool);
        }
        Map<String, Tool> currentTools = new LinkedHashMap<>();
        for (Tool tool : current) {
            currentTools.put(tool.name, tool);
        }
        List<Tool> added = new ArrayList<>();
        for (Tool tool : current) {
            Tool previousTool = previousTools.get(tool.name);
            if (previousTool == null || !declarationsEqual(previousTool, tool)) {
                added.add(tool.declarationCopy());
            }
        }
        List<ToolReference> removed = new ArrayList<>();
        for (Tool tool : previous) {
            Tool currentTool = currentTools.get(tool.name);
            if (currentTool == null || !declarationsEqual(tool, currentTool)) {
                removed.add(new ToolReference(tool.name));
            }
        }
        return new ToolChanges(added, removed);
    }
}