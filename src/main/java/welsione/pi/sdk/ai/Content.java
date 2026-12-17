package welsione.pi.sdk.ai;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;

import java.io.IOException;
import java.util.Base64;
import java.util.List;

/**
 * Content blocks of messages, ported from {@code @earendil-works/pi-ai} types.
 *
 * <p>Blocks are mutable during streaming: a partial {@link AssistantMessage} grows its
 * text/thinking/tool-call blocks through {@code *_delta} events, mirroring the TypeScript
 * implementation where the partial message object is mutated in place.</p>
 *
 * <p>Serialization writes the concrete class's public fields, which include pi's wire
 * discriminator ({@code "type": "text" | "thinking" | "image" | "toolCall"}). Deserialization
 * goes through {@link ContentDeserializer}, which switches on that discriminator. The
 * deserializer is registered on the shared mapper (not via an interface annotation, which
 * Jackson would inherit into every concrete class and recurse through).</p>
 */
public interface Content {

    /** A plain text block. */
    final class TextContent implements Content {
        public String type = "text";
        public String text;
        /** Provider signature for prompt-cache/verification flows (Anthropic). */
        public String textSignature;

        public TextContent() {
        }

        public TextContent(String text) {
            this.text = text;
        }

        public static TextContent of(String text) {
            return new TextContent(text);
        }
    }

    /**
     * A reasoning block. {@code redacted} marks provider-redacted thinking whose opaque
     * payload lives in {@link #thinkingSignature} and must be sent back for continuity.
     */
    final class ThinkingContent implements Content {
        public String type = "thinking";
        public String thinking;
        public String thinkingSignature;
        public Boolean redacted;

        public ThinkingContent() {
        }

        public ThinkingContent(String thinking) {
            this.thinking = thinking;
        }
    }

    /** An image block: base64 {@code data} plus MIME type. */
    final class ImageContent implements Content {
        public String type = "image";
        public String data;
        public String mimeType;

        public ImageContent() {
        }

        public ImageContent(String data, String mimeType) {
            this.data = data;
            this.mimeType = mimeType;
        }

        public static ImageContent ofBase64(byte[] bytes, String mimeType) {
            ImageContent image = new ImageContent();
            image.data = Base64.getEncoder().encodeToString(bytes);
            image.mimeType = mimeType;
            return image;
        }

        public byte[] bytes() {
            return Base64.getDecoder().decode(data);
        }
    }

    /**
     * A tool call requested by the model. {@code arguments} is the parsed argument object;
     * {@code argumentsError} is set when the model's argument text was not valid JSON, in
     * which case {@code arguments} is an empty object and validation fails with the error.
     */
    final class ToolCall implements Content {
        public String type = "toolCall";
        public String id;
        public String name;
        public JsonNode arguments;
        public String argumentsError;
        /** OpenAI Responses namespace for dynamically loaded tools. */
        public String namespace;

        public ToolCall() {
            this.arguments = welsione.pi.sdk.util.Json.MAPPER.createObjectNode();
        }

        public ToolCall(String id, String name, JsonNode arguments) {
            this.id = id;
            this.name = name;
            this.arguments = arguments == null ? welsione.pi.sdk.util.Json.MAPPER.createObjectNode() : arguments;
        }
    }

    /** Helper: extract text from message content, which may be a String or a content list. */
    public static String contentText(Object content) {
        if (content == null) {
            return "";
        }
        if (content instanceof String text) {
            return text;
        }
        if (content instanceof List<?> parts) {
            StringBuilder sb = new StringBuilder();
            for (Object part : parts) {
                if (part instanceof TextContent text) {
                    if (sb.length() > 0) {
                        sb.append('\n');
                    }
                    sb.append(text.text);
                }
            }
            return sb.toString();
        }
        return "";
    }

    /** Helper: extract and join text from a content list, like pi's {@code contentText}. */
    public static String contentText(List<Content> content) {
        return contentText(content, "\n");
    }

    /** Helper: extract and join text from a content list with a custom separator. */
    public static String contentText(List<Content> content, String separator) {
        if (content == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        boolean first = true;
        for (Content block : content) {
            if (block instanceof TextContent text) {
                if (!first) {
                    sb.append(separator);
                }
                sb.append(text.text == null ? "" : text.text);
                first = false;
            }
        }
        return sb.toString();
    }

    /** Helper: render user content that may be a string or a block list. */
    public static String userContentText(Object content) {
        if (content instanceof String s) {
            return s;
        }
        if (content instanceof com.fasterxml.jackson.databind.JsonNode node) {
            if (node.isTextual()) {
                return node.asText();
            }
            if (node.isArray()) {
                StringBuilder sb = new StringBuilder();
                boolean first = true;
                for (com.fasterxml.jackson.databind.JsonNode block : node) {
                    if ("text".equals(block.path("type").asText("")) && block.has("text")) {
                        if (!first) {
                            sb.append("\n");
                        }
                        sb.append(block.path("text").asText(""));
                        first = false;
                    }
                }
                return sb.toString();
            }
            return "";
        }
        if (content instanceof List<?> list) {
            StringBuilder sb = new StringBuilder();
            boolean first = true;
            for (Object block : list) {
                if (block instanceof TextContent text) {
                    if (!first) {
                        sb.append("\n");
                    }
                    sb.append(text.text == null ? "" : text.text);
                    first = false;
                }
            }
            return sb.toString();
        }
        return "";
    }

    /** Parsed data URL image payload. */
    public record DataUrlBlob(String mimeType, String data) {
    }

    /** Deserializer switching on the {@code type} discriminator field. */
    final class ContentDeserializer extends JsonDeserializer<Content> {
        @Override
        public Content deserialize(JsonParser p, DeserializationContext ctxt) throws IOException {
            return contentFrom(p.readValueAsTree());
        }

        /** Parse one content block node by its {@code type} discriminator. */
        public static Content contentFrom(JsonNode node) {
            String type = node.path("type").asText("");
            try {
                return switch (type) {
                    case "text" -> welsione.pi.sdk.util.Json.MAPPER.treeToValue(node, TextContent.class);
                    case "thinking" -> welsione.pi.sdk.util.Json.MAPPER.treeToValue(node, ThinkingContent.class);
                    case "image" -> welsione.pi.sdk.util.Json.MAPPER.treeToValue(node, ImageContent.class);
                    case "toolCall" -> welsione.pi.sdk.util.Json.MAPPER.treeToValue(node, ToolCall.class);
                    default -> throw new IllegalArgumentException("Unknown content block type: " + type);
                };
            } catch (IllegalArgumentException e) {
                throw e;
            } catch (Exception e) {
                throw new IllegalArgumentException("Could not parse content block: " + e.getMessage(), e);
            }
        }
    }
}