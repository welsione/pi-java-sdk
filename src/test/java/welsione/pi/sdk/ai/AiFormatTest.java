package welsione.pi.sdk.ai;

import welsione.pi.sdk.session.SessionEntry;
import welsione.pi.sdk.util.Json;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * AI-layer format tests: message JSON round-trips (pi wire compatibility), SSE decoding,
 * and the token estimator.
 */
class AiFormatTest {

    @Test
    void userMessageRoundTrips() {
        Message.UserMessage message = new Message.UserMessage(
                List.of(new Content.TextContent("hello")), System.currentTimeMillis());
        String json = Json.stringify(message);
        Message decoded = MessageDeserializerTestHelpers.decode(json);
        assertTrue(decoded instanceof Message.UserMessage);
        assertEquals("hello", Content.contentText(((Message.UserMessage) decoded).content));
    }

    @Test
    void assistantMessageRoundTrips() {
        Message.AssistantMessage message = new Message.AssistantMessage(
                "anthropic-messages", "anthropic", "claude-sonnet-4-5", System.currentTimeMillis());
        message.content = List.of(new Content.TextContent("hi"), new Content.ToolCall("call-1", "read",
                Json.parse("{\"path\":\"a.txt\"}")));
        message.stopReason = StopReason.TOOL_USE;
        message.usage = new Usage(10, 20, 5, 2);

        String json = Json.stringify(message);
        Message decoded = MessageDeserializerTestHelpers.decode(json);
        assertTrue(decoded instanceof Message.AssistantMessage);
        Message.AssistantMessage assistant = (Message.AssistantMessage) decoded;
        assertEquals(StopReason.TOOL_USE, assistant.stopReason);
        assertEquals(2, assistant.content.size());
        Content.ToolCall toolCall = (Content.ToolCall) assistant.content.get(1);
        assertEquals("call-1", toolCall.id);
        assertEquals("read", toolCall.name);
        assertEquals("a.txt", toolCall.arguments.path("path").asText());
        assertNotNull(assistant.usage);
        assertEquals(10, assistant.usage.input);
    }

    @Test
    void toolResultMessageRoundTrips() {
        Message.ToolResultMessage message = new Message.ToolResultMessage(
                "call-1", "read", List.of(new Content.TextContent("file contents")), false, System.currentTimeMillis());
        String json = Json.stringify(message);
        Message decoded = MessageDeserializerTestHelpers.decode(json);
        assertTrue(decoded instanceof Message.ToolResultMessage);
        Message.ToolResultMessage toolResult = (Message.ToolResultMessage) decoded;
        assertEquals("call-1", toolResult.toolCallId);
        assertEquals("read", toolResult.toolName);
        assertFalse(toolResult.isError);
    }

    @Test
    void sessionEntryMessageRoundTrips() {
        SessionEntry.MessageEntry entry = new SessionEntry.MessageEntry(
                "abcd1234", "ffff0000", "2025-01-01T00:00:00.000Z",
                new Message.UserMessage(List.of(new Content.TextContent("tree node")), System.currentTimeMillis()));
        String json = Json.stringify(SessionEntry.SessionEntryCodec.toJson(entry));
        SessionEntry decoded = SessionEntry.SessionEntryCodec.fromJson(Json.parse(json));
        assertTrue(decoded instanceof SessionEntry.MessageEntry);
        SessionEntry.MessageEntry messageEntry = (SessionEntry.MessageEntry) decoded;
        assertEquals("abcd1234", messageEntry.id);
        assertEquals("ffff0000", messageEntry.parentId);
        assertTrue(messageEntry.message instanceof Message.UserMessage);
    }

    @Test
    void tokenEstimatorRoughlyThreeCharsPerToken() {
        assertEquals(0, TokenEstimator.estimateTextTokens(""));
        long estimate = TokenEstimator.estimateTextTokens("a".repeat(350));
        assertTrue(estimate > 80 && estimate < 120, "350 chars should estimate near 100 tokens, got " + estimate);
    }

    @Test
    void stopReasonWireValuesMatchPi() {
        assertEquals("stop", StopReason.STOP.wire());
        assertEquals("length", StopReason.LENGTH.wire());
        assertEquals("toolUse", StopReason.TOOL_USE.wire());
        assertEquals("error", StopReason.ERROR.wire());
        assertEquals("aborted", StopReason.ABORTED.wire());
        assertEquals(StopReason.TOOL_USE, StopReason.fromWire("toolUse"));
        assertEquals(StopReason.STOP, StopReason.fromWire("stop"));
    }

    /** Small helper to decode message JSON in tests. */
    static final class MessageDeserializerTestHelpers {
        static Message decode(String json) {
            return Message.MessageDeserializer.messageFrom(Json.parse(json));
        }
    }
}