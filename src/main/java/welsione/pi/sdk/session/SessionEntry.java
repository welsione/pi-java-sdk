package welsione.pi.sdk.session;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import welsione.pi.sdk.ai.Message;
import welsione.pi.sdk.ai.Usage;
import welsione.pi.sdk.util.Json;

import java.util.ArrayList;
import java.util.List;

/**
 * Session file entries, ported from pi's {@code session-manager.ts} entry types and the
 * documented Session File Format (version 3). Entries form a tree via {@code id}/{@code parentId};
 * the header line is metadata only and not part of the tree.
 *
 * <p>JSONL (de)serialization goes through {@link SessionEntryCodec}, which writes pi's exact
 * field names so Java-written sessions are readable by pi and vice versa.</p>
 */
public interface SessionEntry {

    /** Wire type discriminator. */
    String type();

    /** Entry id (8-char hex); {@code null} for the header, which is not part of the tree. */
    String id();

    /** Parent entry id; {@code null} for root entries and the header. */
    String parentId();

    /** ISO 8601 timestamp. */
    String timestamp();

    /** First line of a session file: metadata, not part of the tree. */
    final class Header implements SessionEntry {
        public int version = 3;
        public String id;
        public String timestamp;
        public String cwd;
        /** Path of the original session when created via fork/clone. */
        public String parentSession;

        @Override
        public String type() {
            return "session";
        }

        @Override
        public String id() {
            return id;
        }

        @Override
        public String parentId() {
            return null;
        }

        @Override
        public String timestamp() {
            return timestamp;
        }
    }

    /** A conversation message. System messages carry the prompt and tool loadout. */
    final class MessageEntry implements SessionEntry {
        public String id;
        public String parentId;
        public String timestamp;
        public Message message;

        public MessageEntry() {
        }

        public MessageEntry(String id, String parentId, String timestamp, Message message) {
            this.id = id;
            this.parentId = parentId;
            this.timestamp = timestamp;
            this.message = message;
        }

        @Override
        public String type() {
            return "message";
        }

        @Override
        public String id() {
            return id;
        }

        @Override
        public String parentId() {
            return parentId;
        }

        @Override
        public String timestamp() {
            return timestamp;
        }
    }

    /** Records a model switch on the current branch. */
    final class ModelChangeEntry implements SessionEntry {
        public String id;
        public String parentId;
        public String timestamp;
        public String provider;
        public String modelId;

        @Override
        public String type() {
            return "model_change";
        }

        @Override
        public String id() {
            return id;
        }

        @Override
        public String parentId() {
            return parentId;
        }

        @Override
        public String timestamp() {
            return timestamp;
        }
    }

    /** Records a thinking-level change on the current branch. */
    final class ThinkingLevelChangeEntry implements SessionEntry {
        public String id;
        public String parentId;
        public String timestamp;
        public String thinkingLevel;

        @Override
        public String type() {
            return "thinking_level_change";
        }

        @Override
        public String id() {
            return id;
        }

        @Override
        public String parentId() {
            return parentId;
        }

        @Override
        public String timestamp() {
            return timestamp;
        }
    }

    /** Model-attributed usage that is not an assistant message (does not join LLM context). */
    final class UsageEntry implements SessionEntry {
        public String id;
        public String parentId;
        public String timestamp;
        /** Arbitrary usage category, such as {@code "cache_warm"}. */
        public String kind;
        public String provider;
        public String model;
        public Usage usage;
        public String note;

        @Override
        public String type() {
            return "usage";
        }

        @Override
        public String id() {
            return id;
        }

        @Override
        public String parentId() {
            return parentId;
        }

        @Override
        public String timestamp() {
            return timestamp;
        }
    }

    /** Created when context is compacted: summary plus a complete prompt/tool checkpoint. */
    final class CompactionEntry implements SessionEntry {
        public String id;
        public String parentId;
        public String timestamp;
        public String summary;
        /** First entry retained from before the compaction; a retain-none compaction stores its own id. */
        public String firstKeptEntryId;
        public long tokensBefore;
        public JsonNode details;
        public Usage usage;
        /** True if generated by an extension. */
        public Boolean fromHook;
        /** Complete prompt and tool state at the compaction boundary. */
        public Message.SystemMessage systemMessage;

        @Override
        public String type() {
            return "compaction";
        }

        @Override
        public String id() {
            return id;
        }

        @Override
        public String parentId() {
            return parentId;
        }

        @Override
        public String timestamp() {
            return timestamp;
        }
    }

    /** Summary of an abandoned branch captured when switching branches. */
    final class BranchSummaryEntry implements SessionEntry {
        public String id;
        public String parentId;
        public String timestamp;
        /** Previous leaf whose abandoned path was summarized. */
        public String fromId;
        public String summary;
        public JsonNode details;
        public Usage usage;
        public Boolean fromHook;

        @Override
        public String type() {
            return "branch_summary";
        }

        @Override
        public String id() {
            return id;
        }

        @Override
        public String parentId() {
            return parentId;
        }

        @Override
        public String timestamp() {
            return timestamp;
        }
    }

    /** Extension state persistence; does NOT participate in LLM context. */
    final class CustomEntry implements SessionEntry {
        public String id;
        public String parentId;
        public String timestamp;
        public String customType;
        public JsonNode data;

        @Override
        public String type() {
            return "custom";
        }

        @Override
        public String id() {
            return id;
        }

        @Override
        public String parentId() {
            return parentId;
        }

        @Override
        public String timestamp() {
            return timestamp;
        }
    }

    /** Extension-injected message that DOES participate in LLM context. */
    final class CustomMessageEntry implements SessionEntry {
        public String id;
        public String parentId;
        public String timestamp;
        public String customType;
        /** String or (TextContent | ImageContent)[] — same shape as UserMessage content. */
        public Object content;
        public JsonNode details;
        public boolean display;

        @Override
        public String type() {
            return "custom_message";
        }

        @Override
        public String id() {
            return id;
        }

        @Override
        public String parentId() {
            return parentId;
        }

        @Override
        public String timestamp() {
            return timestamp;
        }
    }

    /** User-defined bookmark/marker on an entry. */
    final class LabelEntry implements SessionEntry {
        public String id;
        public String parentId;
        public String timestamp;
        public String targetId;
        /** {@code null} clears the label. */
        public String label;

        @Override
        public String type() {
            return "label";
        }

        @Override
        public String id() {
            return id;
        }

        @Override
        public String parentId() {
            return parentId;
        }

        @Override
        public String timestamp() {
            return timestamp;
        }
    }

    /** Session metadata, such as a user-defined display name. */
    final class SessionInfoEntry implements SessionEntry {
        public String id;
        public String parentId;
        public String timestamp;
        public String name;

        @Override
        public String type() {
            return "session_info";
        }

        @Override
        public String id() {
            return id;
        }

        @Override
        public String parentId() {
            return parentId;
        }

        @Override
        public String timestamp() {
            return timestamp;
        }
    }

    /** Append-only edit of one earlier entry's contribution to model context. */
    final class ContextEditEntry implements SessionEntry {
        public String id;
        public String parentId;
        public String timestamp;
        public String targetId;
        /** {@code null} omits the target from model context. */
        public JsonNode replacement;

        @Override
        public String type() {
            return "context_edit";
        }

        @Override
        public String id() {
            return id;
        }

        @Override
        public String parentId() {
            return parentId;
        }

        @Override
        public String timestamp() {
            return timestamp;
        }
    }

    /** JSONL (de)serialization matching pi's session file contract. */
    final class SessionEntryCodec {

        private SessionEntryCodec() {
        }

        /** Serialize one entry to its JSONL line object. */
        public static ObjectNode toJson(SessionEntry entry) {
            ObjectNode node = Json.MAPPER.createObjectNode();
            node.put("type", entry.type());
            if (entry instanceof Header header) {
                node.put("version", header.version);
                node.put("id", header.id);
                node.put("timestamp", header.timestamp);
                node.put("cwd", header.cwd);
                if (header.parentSession != null) {
                    node.put("parentSession", header.parentSession);
                }
                return node;
            }
            node.put("id", entry.id());
            node.put("parentId", entry.parentId());
            node.put("timestamp", entry.timestamp());
            if (entry instanceof MessageEntry message) {
                node.set("message", (JsonNode) Json.MAPPER.valueToTree(message.message));
            } else if (entry instanceof ModelChangeEntry change) {
                node.put("provider", change.provider);
                node.put("modelId", change.modelId);
            } else if (entry instanceof ThinkingLevelChangeEntry change) {
                node.put("thinkingLevel", change.thinkingLevel);
            } else if (entry instanceof UsageEntry usage) {
                node.put("kind", usage.kind);
                node.put("provider", usage.provider);
                node.put("model", usage.model);
                node.set("usage", (JsonNode) Json.MAPPER.valueToTree(usage.usage));
                if (usage.note != null) {
                    node.put("note", usage.note);
                }
            } else if (entry instanceof CompactionEntry compaction) {
                node.put("summary", compaction.summary);
                node.put("firstKeptEntryId", compaction.firstKeptEntryId);
                node.put("tokensBefore", compaction.tokensBefore);
                if (compaction.details != null) {
                    node.set("details", compaction.details);
                }
                if (compaction.usage != null) {
                    node.set("usage", (JsonNode) Json.MAPPER.valueToTree(compaction.usage));
                }
                if (Boolean.TRUE.equals(compaction.fromHook)) {
                    node.put("fromHook", true);
                }
                if (compaction.systemMessage != null) {
                    node.set("systemMessage", (JsonNode) Json.MAPPER.valueToTree(compaction.systemMessage));
                }
            } else if (entry instanceof BranchSummaryEntry branch) {
                node.put("fromId", branch.fromId);
                node.put("summary", branch.summary);
                if (branch.details != null) {
                    node.set("details", branch.details);
                }
                if (branch.usage != null) {
                    node.set("usage", (JsonNode) Json.MAPPER.valueToTree(branch.usage));
                }
                if (Boolean.TRUE.equals(branch.fromHook)) {
                    node.put("fromHook", true);
                }
            } else if (entry instanceof CustomEntry custom) {
                node.put("customType", custom.customType);
                if (custom.data != null) {
                    node.set("data", custom.data);
                }
            } else if (entry instanceof CustomMessageEntry customMessage) {
                node.put("customType", customMessage.customType);
                node.set("content", Json.MAPPER.valueToTree(customMessage.content));
                node.put("display", customMessage.display);
                if (customMessage.details != null) {
                    node.set("details", customMessage.details);
                }
            } else if (entry instanceof LabelEntry label) {
                node.put("targetId", label.targetId);
                if (label.label != null) {
                    node.put("label", label.label);
                }
            } else if (entry instanceof SessionInfoEntry info) {
                if (info.name != null) {
                    node.put("name", info.name);
                }
            } else if (entry instanceof ContextEditEntry edit) {
                node.put("targetId", edit.targetId);
                if (edit.replacement == null) {
                    node.putNull("replacement");
                } else {
                    node.set("replacement", edit.replacement);
                }
            }
            return node;
        }

        /** Deserialize one JSONL line object; returns {@code null} for unknown or malformed types. */
        public static SessionEntry fromJson(JsonNode node) {
            String type = node.path("type").asText("");
            switch (type) {
                case "session": {
                    Header header = new Header();
                    header.version = node.path("version").asInt(1);
                    header.id = node.path("id").asText(null);
                    header.timestamp = node.path("timestamp").asText(null);
                    header.cwd = node.path("cwd").asText(null);
                    header.parentSession = node.path("parentSession").asText(null);
                    return header;
                }
                case "message": {
                    MessageEntry entry = new MessageEntry();
                    fillBase(entry, node);
                    entry.message = Message.MessageDeserializer.messageFrom(node.get("message"));
                    return entry;
                }
                case "model_change": {
                    ModelChangeEntry entry = new ModelChangeEntry();
                    fillBase(entry, node);
                    entry.provider = node.path("provider").asText(null);
                    entry.modelId = node.path("modelId").asText(null);
                    return entry;
                }
                case "thinking_level_change": {
                    ThinkingLevelChangeEntry entry = new ThinkingLevelChangeEntry();
                    fillBase(entry, node);
                    entry.thinkingLevel = node.path("thinkingLevel").asText("off");
                    return entry;
                }
                case "usage": {
                    UsageEntry entry = new UsageEntry();
                    fillBase(entry, node);
                    entry.kind = node.path("kind").asText("unknown");
                    entry.provider = node.path("provider").asText(null);
                    entry.model = node.path("model").asText(null);
                    JsonNode usageNode = node.get("usage");
                    if (usageNode != null) {
                        entry.usage = Json.MAPPER.convertValue(usageNode, Usage.class);
                    }
                    entry.note = node.path("note").asText(null);
                    return entry;
                }
                case "compaction": {
                    CompactionEntry entry = new CompactionEntry();
                    fillBase(entry, node);
                    entry.summary = node.path("summary").asText("");
                    entry.firstKeptEntryId = node.path("firstKeptEntryId").asText(null);
                    entry.tokensBefore = node.path("tokensBefore").asLong(0);
                    entry.details = node.get("details");
                    JsonNode usageNode = node.get("usage");
                    if (usageNode != null) {
                        entry.usage = Json.MAPPER.convertValue(usageNode, Usage.class);
                    }
                    entry.fromHook = node.path("fromHook").asBoolean(false);
                    JsonNode systemMessage = node.get("systemMessage");
                    if (systemMessage != null && !systemMessage.isNull()) {
                        entry.systemMessage = (Message.SystemMessage) Message.MessageDeserializer.messageFrom(systemMessage);
                    }
                    return entry;
                }
                case "branch_summary": {
                    BranchSummaryEntry entry = new BranchSummaryEntry();
                    fillBase(entry, node);
                    entry.fromId = node.path("fromId").asText(null);
                    entry.summary = node.path("summary").asText("");
                    entry.details = node.get("details");
                    JsonNode usageNode = node.get("usage");
                    if (usageNode != null) {
                        entry.usage = Json.MAPPER.convertValue(usageNode, Usage.class);
                    }
                    entry.fromHook = node.path("fromHook").asBoolean(false);
                    return entry;
                }
                case "custom": {
                    CustomEntry entry = new CustomEntry();
                    fillBase(entry, node);
                    entry.customType = node.path("customType").asText("");
                    entry.data = node.get("data");
                    return entry;
                }
                case "custom_message": {
                    CustomMessageEntry entry = new CustomMessageEntry();
                    fillBase(entry, node);
                    entry.customType = node.path("customType").asText("");
                    JsonNode content = node.get("content");
                    entry.content = content == null || content.isNull() ? "" : plainContent(content);
                    entry.display = node.path("display").asBoolean(false);
                    entry.details = node.get("details");
                    return entry;
                }
                case "label": {
                    LabelEntry entry = new LabelEntry();
                    fillBase(entry, node);
                    entry.targetId = node.path("targetId").asText(null);
                    entry.label = node.path("label").isTextual() ? node.get("label").asText() : null;
                    return entry;
                }
                case "session_info": {
                    SessionInfoEntry entry = new SessionInfoEntry();
                    fillBase(entry, node);
                    entry.name = node.path("name").asText(null);
                    return entry;
                }
                case "context_edit": {
                    ContextEditEntry entry = new ContextEditEntry();
                    fillBase(entry, node);
                    entry.targetId = node.path("targetId").asText(null);
                    JsonNode replacement = node.get("replacement");
                    entry.replacement = replacement == null || replacement.isNull() ? null : replacement;
                    return entry;
                }
                default:
                    return null;
            }
        }

        private static void fillBase(Object entry, JsonNode node) {
            if (entry instanceof MessageEntry target) {
                target.id = node.path("id").asText(null);
                target.parentId = node.path("parentId").isNull() ? null : node.path("parentId").asText(null);
                target.timestamp = node.path("timestamp").asText(null);
            } else if (entry instanceof ModelChangeEntry target) {
                target.id = node.path("id").asText(null);
                target.parentId = node.path("parentId").isNull() ? null : node.path("parentId").asText(null);
                target.timestamp = node.path("timestamp").asText(null);
            } else if (entry instanceof ThinkingLevelChangeEntry target) {
                target.id = node.path("id").asText(null);
                target.parentId = node.path("parentId").isNull() ? null : node.path("parentId").asText(null);
                target.timestamp = node.path("timestamp").asText(null);
            } else if (entry instanceof UsageEntry target) {
                target.id = node.path("id").asText(null);
                target.parentId = node.path("parentId").isNull() ? null : node.path("parentId").asText(null);
                target.timestamp = node.path("timestamp").asText(null);
            } else if (entry instanceof CompactionEntry target) {
                target.id = node.path("id").asText(null);
                target.parentId = node.path("parentId").isNull() ? null : node.path("parentId").asText(null);
                target.timestamp = node.path("timestamp").asText(null);
            } else if (entry instanceof BranchSummaryEntry target) {
                target.id = node.path("id").asText(null);
                target.parentId = node.path("parentId").isNull() ? null : node.path("parentId").asText(null);
                target.timestamp = node.path("timestamp").asText(null);
            } else if (entry instanceof CustomEntry target) {
                target.id = node.path("id").asText(null);
                target.parentId = node.path("parentId").isNull() ? null : node.path("parentId").asText(null);
                target.timestamp = node.path("timestamp").asText(null);
            } else if (entry instanceof CustomMessageEntry target) {
                target.id = node.path("id").asText(null);
                target.parentId = node.path("parentId").isNull() ? null : node.path("parentId").asText(null);
                target.timestamp = node.path("timestamp").asText(null);
            } else if (entry instanceof LabelEntry target) {
                target.id = node.path("id").asText(null);
                target.parentId = node.path("parentId").isNull() ? null : node.path("parentId").asText(null);
                target.timestamp = node.path("timestamp").asText(null);
            } else if (entry instanceof SessionInfoEntry target) {
                target.id = node.path("id").asText(null);
                target.parentId = node.path("parentId").isNull() ? null : node.path("parentId").asText(null);
                target.timestamp = node.path("timestamp").asText(null);
            } else if (entry instanceof ContextEditEntry target) {
                target.id = node.path("id").asText(null);
                target.parentId = node.path("parentId").isNull() ? null : node.path("parentId").asText(null);
                target.timestamp = node.path("timestamp").asText(null);
            }
        }

        /** Custom message content: keep strings as strings, convert block arrays to typed content. */
        private static Object plainContent(JsonNode content) {
            if (content.isTextual()) {
                return content.asText();
            }
            List<welsione.pi.sdk.ai.Content> blocks = new ArrayList<>();
            if (content.isArray()) {
                for (JsonNode block : content) {
                    blocks.add((welsione.pi.sdk.ai.Content) Json.MAPPER.convertValue(block, welsione.pi.sdk.ai.Content.class));
                }
            }
            return blocks;
        }
    }
}