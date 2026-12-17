package welsione.pi.sdk.ai;

import welsione.pi.sdk.ai.api.ApiRouter;
import welsione.pi.sdk.util.Ids;
import welsione.pi.sdk.util.Json;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class AiExportsTest {
    private Tool tool(String name, String schema) {
        Tool tool = new Tool();
        tool.name = name;
        tool.description = "desc " + name;
        tool.parameters = Json.parse(schema);
        return tool;
    }

    @Test
    void transcriptAndContextHelpers() {
        Tool read = tool("read", "{\"type\":\"object\",\"properties\":{\"path\":{\"type\":\"string\"}},\"required\":[\"path\"]}");
        Tool grep = tool("grep", "{\"type\":\"object\"}");
        Context context = new Context("sys", List.of(read), List.of(
                new Message.UserMessage(List.of(new Content.TextContent("hi")), 1L)));
        List<Message> normalized = Transcript.normalizeContext(context);
        assertEquals(2, normalized.size());
        assertTrue(normalized.get(0) instanceof Message.SystemMessage);
        assertEquals(2, Transcript.resolveTranscript(context, false).size());
        Message.SystemMessage mid = new Message.SystemMessage("later system", 2L);
        context.messages.add(mid);
        assertEquals(2, Transcript.resolveTranscript(context, false).size());
        assertEquals(3, Transcript.resolveTranscript(context, true).size());

        Tool copy = Transcript.toToolDeclaration(read);
        assertTrue(Transcript.declarationsEqual(read, copy));
        Message.SystemMessage sys1 = new Message.SystemMessage("s1", 1L);
        sys1.toolsAdded = List.of(read);
        Message.SystemMessage sys2 = new Message.SystemMessage("s2", 2L);
        sys2.toolsAdded = List.of(grep);
        assertEquals(2, Transcript.getDeclaredTools(List.of(sys1, sys2)).size());
        assertFalse(Transcript.hasToolRedefinitions(List.of(sys1, sys2)));
        assertFalse(Transcript.hasNonAdditiveToolChanges(List.of(sys1, sys2)));
        var none = Transcript.resolveTranscriptTools(List.of(sys1, sys2), "none");
        assertEquals(2, none.requestTools().size());
        assertEquals(2, none.foldedSystemMessages());
        var changes = Transcript.resolveTranscriptTools(List.of(sys1, sys2), "changes");
        assertTrue(changes.requestTools().isEmpty());
        assertEquals(0, changes.foldedSystemMessages());
        // redefinition and removal are non-additive
        Tool read2 = tool("read", "{\"type\":\"object\"}");
        Message.SystemMessage sys3 = new Message.SystemMessage("s3", 3L);
        sys3.toolsAdded = List.of(read2);
        assertTrue(Transcript.hasToolRedefinitions(List.of(sys1, sys3)));
        assertTrue(Transcript.hasNonAdditiveToolChanges(List.of(sys1, sys3)));
        Message.SystemMessage sysRemoved = new Message.SystemMessage("s4", 4L);
        sysRemoved.toolsRemoved = List.of(new ToolReference("read"));
        assertTrue(Transcript.hasNonAdditiveToolChanges(List.of(sys1, sysRemoved)));
        var additions = Transcript.resolveTranscriptTools(List.of(sys1, sysRemoved, sys2), "additions");
        assertEquals(2, additions.foldedSystemMessages());
        assertTrue(additions.requestTools().isEmpty());
    }

    @Test
    void validationDiagnosticsUuidAndApiRegistry() {
        Tool read = tool("read", "{\"type\":\"object\",\"properties\":{\"limit\":{\"type\":\"number\"}},\"required\":[\"limit\"]}");
        Content.ToolCall call = new Content.ToolCall("c1", "read", Json.parse("{\"limit\":\"42\"}"));
        var validated = ToolArgumentValidator.validateToolCall(List.of(read), call);
        assertEquals(42, validated.get("limit").asInt());
        assertThrows(IllegalArgumentException.class, () -> ToolArgumentValidator.validateToolCall(List.of(read),
                new Content.ToolCall("c2", "missing", Json.parse("{}"))));
        assertThrows(IllegalArgumentException.class, () -> ToolArgumentValidator.validateToolCall(List.of(read),
                new Content.ToolCall("c3", "read", Json.parse("{}"))));

        assertEquals("boom", Diagnostics.formatThrownValue(new RuntimeException("boom")));
        assertEquals("Plain", Diagnostics.formatThrownValue("Plain"));
        Map<String, Object> extracted = Diagnostics.extractDiagnosticError(new ModelsError("auth", "bad key"));
        assertEquals("ModelsError", extracted.get("name"));
        assertEquals("bad key", extracted.get("message"));
        assertEquals("auth", extracted.get("code"));
        Message.AssistantMessage message = new Message.AssistantMessage("a", "p", "m", 1L);
        AssistantMessageDiagnostic diagnostic = Diagnostics.createAssistantMessageDiagnostic("retry",
                new IllegalArgumentException("x"), Map.of("attempt", 1));
        Diagnostics.appendAssistantMessageDiagnostic(message, diagnostic);
        assertEquals(1, message.diagnostics.size());
        assertEquals("retry", message.diagnostics.get(0).type);
        assertEquals("IllegalArgumentException", message.diagnostics.get(0).error.get("name"));

        String uuid = Ids.uuidv7();
        assertEquals(36, uuid.length());
        assertEquals('7', uuid.charAt(14));
        assertTrue(Ids.uuidv7().matches("[0-9a-f]{8}-[0-9a-f]{4}-7[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}"));
        assertNotNull(AssistantMessageEventStream.create());
        assertTrue(ApiRouter.hasApi("openai-completions"));
        assertTrue(ApiRouter.hasApi("anthropic-messages"));
        assertFalse(ApiRouter.hasApi("missing-api"));
        assertEquals("auth", new ModelsError("auth", "x").category);
        assertTrue(new ModelsError("provider", "x", new RuntimeException("cause")).getCause() != null);
    }
}
