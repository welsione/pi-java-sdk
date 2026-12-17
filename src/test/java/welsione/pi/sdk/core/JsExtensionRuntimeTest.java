package welsione.pi.sdk.core;

import welsione.pi.sdk.agent.AgentContext;
import welsione.pi.sdk.agent.AgentTool;
import welsione.pi.sdk.agent.AgentToolResult;
import welsione.pi.sdk.agent.Hooks;
import welsione.pi.sdk.ai.AssistantMessageEvent;
import welsione.pi.sdk.ai.AssistantMessageEventStream;
import welsione.pi.sdk.ai.Content;
import welsione.pi.sdk.ai.Message;
import welsione.pi.sdk.ai.StopReason;
import welsione.pi.sdk.ai.ThinkingLevel;
import welsione.pi.sdk.ai.api.ApiRouter;
import welsione.pi.sdk.util.CancellationToken;
import welsione.pi.sdk.util.Json;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Loads a real TypeScript pi extension through the Node bridge. */
class JsExtensionRuntimeTest {

    @Test
    void loadsTsExtensionToolCommandAndToolCallBlock(@TempDir Path tempDir) throws Exception {
        Assumptions.assumeTrue(JsExtensionHost.isAvailable(), "Node + pi package required for JS extension bridge");
        ApiRouter.register("js-ext-test", (model, context, options) -> {
            AssistantMessageEventStream stream = new AssistantMessageEventStream();
            Message.AssistantMessage partial = new Message.AssistantMessage("js-ext-test", "js-ext-test", "m1", System.currentTimeMillis());
            stream.push(new AssistantMessageEvent.Start(partial));
            Message.AssistantMessage finalMessage = new Message.AssistantMessage("js-ext-test", "js-ext-test", "m1", System.currentTimeMillis());
            finalMessage.content = List.of(new Content.TextContent("pong"));
            finalMessage.stopReason = StopReason.STOP;
            stream.push(new AssistantMessageEvent.Done(StopReason.STOP, finalMessage));
            stream.end(finalMessage);
            return stream;
        });
        Path agentDir = tempDir.resolve("agent");
        Path cwd = tempDir.resolve("work");
        Files.createDirectories(agentDir);
        Files.createDirectories(cwd);
        Files.writeString(agentDir.resolve("models.json"), """
                {"providers":{"js-ext-test":{"api":"js-ext-test","apiKey":"k","baseUrl":"http://127.0.0.1:1/v1",
                  "models":[{"id":"m1","name":"M1"}]}}}
                """);
        Path marker = tempDir.resolve("marker.txt");
        Path extensionFile = tempDir.resolve("my-extension.ts");
        Files.writeString(extensionFile, """
                import type { ExtensionAPI } from "@earendil-works/pi-coding-agent";
                import { writeFileSync } from "node:fs";

                export default function (pi: ExtensionAPI) {
                  pi.on("tool_call", async (event: any) => {
                    if (event.toolName === "dangerous") return { block: true, reason: "js blocked" };
                    return undefined;
                  });
                  pi.registerTool({
                    name: "js_echo",
                    label: "JS Echo",
                    description: "Echo from JS",
                    parameters: { type: "object", properties: { text: { type: "string" } }, required: ["text"] } as any,
                    async execute(_id: string, params: any) {
                      return { content: [{ type: "text", text: "js:" + params.text }], details: { from: "js" } };
                    },
                  });
                  pi.registerCommand("jsping", {
                    description: "ping",
                    handler: async (args: string, ctx: any) => {
                      writeFileSync(%s, "pong:" + args);
                    },
                  });
                }
                """.formatted(Json.stringify(marker.toString())));
        DefaultResourceLoader loader = new DefaultResourceLoader(new DefaultResourceLoader.Options()
                .cwd(cwd).agentDir(agentDir)
                .additionalExtensionPaths(List.of(extensionFile.toString())));
        assertFalse(loader.getExtensions().jsExtensionPaths.isEmpty());

        CreateAgentSessionResult result = Pi.createAgentSession(new Pi.Options()
                .cwd(cwd).agentDir(agentDir).model("js-ext-test/m1")
                .thinkingLevel(ThinkingLevel.OFF)
                .resourceLoader(loader).tools(List.of("read")));
        AgentSession session = result.session;
        session.bindExtensions();
        assertTrue(loader.getExtensions().errors.stream()
                        .noneMatch(e -> e.error() != null && e.error().contains("Failed to load")),
                "extension load errors: " + loader.getExtensions().errors);
        assertTrue(session.getActiveToolNames().contains("js_echo"),
                "tools: " + session.getActiveToolNames());

        // JS extension tool executes through the bridge.
        AgentTool jsEcho = session.getTools().stream().filter(t -> t.name().equals("js_echo")).findFirst().orElseThrow();
        AgentToolResult toolResult = jsEcho.execute("call-1", Json.parse("{\"text\":\"hi\"}"),
                CancellationToken.never(), null);
        assertFalse(toolResult.isError);
        assertEquals("js:hi", Content.contentText(toolResult.content));

        // JS extension tool_call handler blocks a dangerous tool.
        Content.ToolCall call = new Content.ToolCall("c1", "dangerous", Json.parse("{}"));
        Hooks.BeforeToolCallResult block = session.getAgent().beforeToolCall.apply(new Hooks.BeforeToolCallContext(
                null, call, Json.parse("{}"), new AgentContext(session.getMessages(), session.getTools())));
        assertTrue(block.block());
        assertEquals("js blocked", block.reason());

        // JS extension slash command executes and writes its marker file.
        session.prompt("/jsping hello");
        assertEquals("pong:hello", Files.readString(marker));
        session.dispose();
    }
    @Test
    void loadsBuiltInCodemodeExtensionThroughNodeBridge(@TempDir Path tempDir) throws Exception {
        Assumptions.assumeTrue(JsExtensionHost.isAvailable(), "Node + pi package required for JS extension bridge");
        Path agentDir = tempDir.resolve("agent");
        Path cwd = tempDir.resolve("work");
        Files.createDirectories(agentDir);
        Files.createDirectories(cwd);
        welsione.pi.sdk.ai.Model model = new welsione.pi.sdk.ai.Model();
        model.id = "m1";
        model.name = "M1";
        model.provider = "js-ext-test";
        model.api = "js-ext-test";
        model.contextWindow = 100000;
        model.maxTokens = 1000;
        model.input = List.of("text");
        DefaultResourceLoader loader = new DefaultResourceLoader(new DefaultResourceLoader.Options()
                .cwd(cwd).agentDir(agentDir)
                .extensionFactory(Extensions.createCodemodeExtension()));
        try (AgentSession session = new AgentSession(new AgentSession.Options()
                .cwd(cwd).agentDir(agentDir).model(model)
                .modelRuntime(ModelRuntime.forModelWithApiKey(model, "k"))
                .sessionManager(welsione.pi.sdk.session.SessionManager.inMemory())
                .thinkingLevel(ThinkingLevel.OFF)
                .resourceLoader(loader)
                .expandPromptTemplates(false))) {
            session.bindExtensions();
            assertTrue(loader.getExtensions().errors.stream().noneMatch(e -> e.error().contains("Failed to load")),
                    "errors: " + loader.getExtensions().errors);
            assertTrue(session.getActiveToolNames().contains("codemode"),
                    "tools: " + session.getActiveToolNames());
            assertTrue(session.hasExtensionHandlers("before_agent_start"));
        }
    }

}
