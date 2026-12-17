package welsione.pi.sdk.ai;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;

import java.util.List;
import java.util.Map;

/**
 * Transcript messages, ported from {@code @earendil-works/pi-ai} types.
 *
 * <p>{@link SystemMessage} carries the prompt and tool declarations; later system messages
 * patch it (pi's structured prompt). {@link UserMessage}, {@link AssistantMessage}, and
 * {@link ToolResultMessage} are the conversation roles. The discriminator is the {@code role}
 * field; deserialization goes through {@link MessageDeserializer}, registered on the shared
 * mapper (an interface annotation would be inherited by every implementation and recurse).</p>
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public interface Message {

    /** pi's wire role value. */
    String role();

    /**
     * System instructions and tool declarations. The leading message is the system prompt;
     * later messages change it: {@code content} adds instructions, {@code sections} replace or
     * remove named prompt sections ({@code null} value removes), and {@code toolsAdded} /
     * {@code toolsRemoved} change the tool set.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    final class SystemMessage implements Message {
        public String role = "system";
        /** Instruction text: a plain string or a list of text/image blocks. */
        @JsonDeserialize(using = Message.ContentOrBlocksDeserializer.class)
        public Object content;
        /** Named, ordered prompt sections; a {@code null} value removes the section. */
        public Map<String, String> sections;
        /** Complete definitions of tools that become available at this point. */
        public List<Tool> toolsAdded;
        /** Tools that stop being available at this point. */
        public List<ToolReference> toolsRemoved;
        public long timestamp;

        public SystemMessage() {
        }

        public SystemMessage(String content, long timestamp) {
            this.content = content;
            this.timestamp = timestamp;
        }

        @Override
        @JsonIgnore
        public String role() {
            return role;
        }
    }

    /** A user message: a plain string or a list of text/image blocks. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    final class UserMessage implements Message {
        public String role = "user";
        @JsonDeserialize(using = Message.ContentOrBlocksDeserializer.class)
        public Object content;
        public long timestamp;

        public UserMessage() {
        }

        public UserMessage(String text, long timestamp) {
            this.content = text;
            this.timestamp = timestamp;
        }

        public UserMessage(List<Content> content, long timestamp) {
            this.content = content;
            this.timestamp = timestamp;
        }

        @Override
        @JsonIgnore
        public String role() {
            return role;
        }

        /** Convenience: the message text when content is a string. */
        @JsonIgnore
        public String text() {
            return content instanceof String s ? s : Content.userContentText(content);
        }
    }

    /**
     * An assistant response. During streaming this object is mutated in place as deltas arrive;
     * the final object (delivered with {@code message_end}) is authoritative.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    final class AssistantMessage implements Message {
        public String role = "assistant";
        public List<Content> content;
        /** The API identifier that produced this message ({@code anthropic-messages}, ...). */
        public String api;
        public String provider;
        /** The requested model id. */
        public String model;
        /** The model the provider actually answered with (differs on server-side fallback). */
        public String responseModel;
        public String responseId;
        /** Exact provider-native effort level used for this response. */
        public String providerThinkingLevel;
        /** Pi thinking level the agent loop requested for this response. */
        public String thinkingLevel;
        public Usage usage;
        public StopReason stopReason;
        public String errorMessage;
        public String rawStopReason;
        /** Provider indication of whether the model explicitly ended its turn. */
        public Boolean endTurn;
        public long timestamp;
        /** Milliseconds from request start to response end (monotonic). */
        public Long durationMs;
        /** Deferred response handle when stopReason is deferred. */
        public DeferredHandle deferred;
        /** Optional request diagnostics attached by adapters/hosts. */
        public List<AssistantMessageDiagnostic> diagnostics;

        public AssistantMessage() {
        }

        public AssistantMessage(String api, String provider, String model, long timestamp) {
            this.api = api;
            this.provider = provider;
            this.model = model;
            this.timestamp = timestamp;
            this.usage = Usage.empty();
            this.stopReason = StopReason.PENDING;
            this.content = new java.util.ArrayList<>();
        }

        @Override
        @JsonIgnore
        public String role() {
            return role;
        }

        /** All text blocks joined with newlines. */
        @JsonIgnore
        public String text() {
            return Content.contentText(content);
        }

        /** Tool calls in this message, in order. */
        @JsonIgnore
        public List<Content.ToolCall> toolCalls() {
            return content.stream()
                    .filter(block -> block instanceof Content.ToolCall)
                    .map(block -> (Content.ToolCall) block)
                    .toList();
        }

        @JsonIgnore
        public boolean isError() {
            return stopReason == StopReason.ERROR || stopReason == StopReason.ABORTED;
        }
    }

    /** The result of one tool execution, sent back to the model. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    final class ToolResultMessage implements Message {
        public String role = "toolResult";
        public String toolCallId;
        public String toolName;
        public List<Content> content;
        /** Arbitrary structured details for logs or UI rendering (not sent to the model). */
        public JsonNode details;
        /** Usage from the tool execution itself, if available. */
        public Usage usage;
        public boolean isError;
        public long timestamp;
        /** Milliseconds the tool's execution took. */
        public Long durationMs;

        public ToolResultMessage() {
        }

        public ToolResultMessage(String toolCallId, String toolName, List<Content> content, boolean isError, long timestamp) {
            this.toolCallId = toolCallId;
            this.toolName = toolName;
            this.content = content;
            this.isError = isError;
            this.timestamp = timestamp;
        }

        @Override
        @JsonIgnore
        public String role() {
            return role;
        }
    }

    /** An extension-injected custom message, converted to a user message for the LLM. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    final class CustomMessage implements Message {
        public String role = "custom";
        public String customType;
        @JsonDeserialize(using = Message.ContentOrBlocksDeserializer.class)
        public Object content;
        public boolean display = true;
        public com.fasterxml.jackson.databind.JsonNode details;
        public long timestamp;

        public CustomMessage() {
        }

        public CustomMessage(String customType, Object content, boolean display,
                             com.fasterxml.jackson.databind.JsonNode details, long timestamp) {
            this.customType = customType;
            this.content = content;
            this.display = display;
            this.details = details;
            this.timestamp = timestamp;
        }

        @Override
        @JsonIgnore
        public String role() {
            return role;
        }
    }

    /** A session-level bash execution recorded in history (role {@code bashExecution}). */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    final class BashExecutionMessage implements Message {
        public String role = "bashExecution";
        public String command;
        public String output;
        public Integer exitCode;
        public boolean cancelled;
        public boolean truncated;
        public String fullOutputPath;
        public String fullOutputError;
        public Long timestamp;
        public Boolean excludeFromContext;

        public BashExecutionMessage() {
        }

        public BashExecutionMessage(String command, String output, Integer exitCode, boolean cancelled,
                                    boolean truncated, String fullOutputPath, String fullOutputError, long timestamp) {
            this.command = command;
            this.output = output;
            this.exitCode = exitCode;
            this.cancelled = cancelled;
            this.truncated = truncated;
            this.fullOutputPath = fullOutputPath;
            this.fullOutputError = fullOutputError;
            this.timestamp = timestamp;
        }

        @Override
        @JsonIgnore
        public String role() {
            return role;
        }

        /** Render as the text a model sees (pi's {@code bashExecutionToText}). */
        public String toContextText() {
            StringBuilder sb = new StringBuilder("Ran `").append(command).append("`\n");
            if (output != null && !output.isEmpty()) {
                sb.append("```\n").append(output).append("\n```");
            } else {
                sb.append("(no output)");
            }
            if (cancelled) {
                sb.append("\n\n(command cancelled)");
            } else if (exitCode != null && exitCode != 0) {
                sb.append("\n\nCommand exited with code ").append(exitCode);
            }
            if (truncated) {
                if (fullOutputPath != null) {
                    sb.append("\n\n[Output truncated. Full output: ").append(fullOutputPath).append("]");
                } else if (fullOutputError != null) {
                    sb.append("\n\n[Output truncated. Could not save the full output: ").append(fullOutputError).append("]");
                } else {
                    sb.append("\n\n[Output truncated]");
                }
            }
            return sb.toString();
        }
    }

    /** Deserializer switching on the {@code role} discriminator field. */
    final class MessageDeserializer extends com.fasterxml.jackson.databind.JsonDeserializer<Message> {
        @Override
        public Message deserialize(com.fasterxml.jackson.core.JsonParser p,
                                   com.fasterxml.jackson.databind.DeserializationContext ctxt) throws java.io.IOException {
            JsonNode node = p.readValueAsTree();
            return messageFrom(node);
        }

        /** Parse one message JSON node (used by the session codec). */
        public static Message messageFrom(JsonNode node) {
            String role = node.path("role").asText("");
            try {
                return switch (role) {
                    case "system" -> welsione.pi.sdk.util.Json.MAPPER.treeToValue(node, SystemMessage.class);
                    case "user" -> welsione.pi.sdk.util.Json.MAPPER.treeToValue(node, UserMessage.class);
                    case "assistant" -> welsione.pi.sdk.util.Json.MAPPER.treeToValue(node, AssistantMessage.class);
                    case "toolResult" -> welsione.pi.sdk.util.Json.MAPPER.treeToValue(node, ToolResultMessage.class);
                    case "custom" -> welsione.pi.sdk.util.Json.MAPPER.treeToValue(node, CustomMessage.class);
                    case "bashExecution" -> welsione.pi.sdk.util.Json.MAPPER.treeToValue(node, BashExecutionMessage.class);
                    default -> throw new IllegalArgumentException("Unknown message role: " + role);
                };
            } catch (IllegalArgumentException e) {
                throw e;
            } catch (Exception e) {
                throw new IllegalArgumentException("Could not parse message: " + e.getMessage(), e);
            }
        }
    }

    /**
     * Deserializer for {@code Object} content fields that hold either a plain string or a
     * list of content blocks (pi's user/system message shape).
     */
    public static final class ContentOrBlocksDeserializer extends com.fasterxml.jackson.databind.JsonDeserializer<Object> {
        @Override
        public Object deserialize(com.fasterxml.jackson.core.JsonParser p,
                                  com.fasterxml.jackson.databind.DeserializationContext ctxt) throws java.io.IOException {
            JsonNode node = p.readValueAsTree();
            if (node.isTextual()) {
                return node.asText();
            }
            if (node.isArray()) {
                java.util.List<Content> blocks = new java.util.ArrayList<>();
                for (JsonNode block : node) {
                    blocks.add(Content.ContentDeserializer.contentFrom(block));
                }
                return blocks;
            }
            return null;
        }
    }
}