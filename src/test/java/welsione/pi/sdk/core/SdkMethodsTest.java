package welsione.pi.sdk.core;

import welsione.pi.sdk.ai.AssistantMessageEvent;
import welsione.pi.sdk.ai.AssistantMessageEventStream;
import welsione.pi.sdk.ai.Content;
import welsione.pi.sdk.ai.Message;
import welsione.pi.sdk.ai.StopReason;
import welsione.pi.sdk.ai.ThinkingLevel;
import welsione.pi.sdk.ai.api.ApiRouter;
import welsione.pi.sdk.session.SessionEntry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Remaining AgentSession SDK methods: custom/user messages, bash, HTML, bug-report summary, branch summary. */
class SdkMethodsTest {

    private static final AtomicReference<String> lastUserText = new AtomicReference<>();
    private static final AtomicReference<String> lastSystemText = new AtomicReference<>();

    @BeforeEach
    void registerFakeProvider() {
        lastUserText.set(null);
        lastSystemText.set(null);
        ApiRouter.register("sdk-methods-test", (model, context, options) -> {
            List<Message> llm = welsione.pi.sdk.ai.Transcript.convertToLlm(context);
            for (int i = llm.size() - 1; i >= 0; i--) {
                if (llm.get(i) instanceof Message.UserMessage user) {
                    lastUserText.set(Content.contentText(user.content));
                    break;
                }
            }
            for (Message m : llm) {
                if (m instanceof Message.SystemMessage sys) {
                    lastSystemText.set(welsione.pi.sdk.ai.Transcript.getSystemMessageText(sys));
                    break;
                }
            }
            AssistantMessageEventStream stream = new AssistantMessageEventStream();
            Message.AssistantMessage partial = new Message.AssistantMessage(
                    model.api, model.provider, model.id, System.currentTimeMillis());
            stream.push(new AssistantMessageEvent.Start(partial));
            Message.AssistantMessage finalMessage = new Message.AssistantMessage(
                    model.api, model.provider, model.id, System.currentTimeMillis());
            finalMessage.content = List.of(new Content.TextContent("pong"));
            finalMessage.stopReason = StopReason.STOP;
            stream.push(new AssistantMessageEvent.Done(StopReason.STOP, finalMessage));
            stream.end(finalMessage);
            return stream;
        });
    }

    private static final class Env {
        Path agentDir;
        Path cwd;
    }

    private Env prepare(Path tempDir) throws Exception {
        Env env = new Env();
        env.agentDir = tempDir.resolve("agent");
        env.cwd = tempDir.resolve("work");
        Files.createDirectories(env.agentDir);
        Files.createDirectories(env.cwd);
        Files.writeString(env.agentDir.resolve("models.json"), """
                {"providers":{"sdk-methods-test":{
                  "api":"sdk-methods-test","apiKey":"k","baseUrl":"http://127.0.0.1:1/v1",
                  "models":[{"id":"m1","name":"M1","reasoning":true,
                    "thinkingLevelMap":{"off":null,"low":"low","high":"high"}}]}}}
                """);
        return env;
    }

    private AgentSession session(Env env) {
        return Pi.createAgentSession(new Pi.Options()
                .cwd(env.cwd).agentDir(env.agentDir).model("sdk-methods-test/m1")
                .thinkingLevel(ThinkingLevel.OFF).tools(List.of("read"))).session;
    }

    @Test
    void sendUserMessageAndCustomMessage(@TempDir Path tempDir) throws Exception {
        Env env = prepare(tempDir);
        AgentSession session = session(env);
        session.sendUserMessage("hello user");
        assertEquals("pong", session.getLastAssistantText());
        assertEquals("hello user", lastUserText.get());

        session.sendCustomMessage("note", "custom injected text", true,
                welsione.pi.sdk.util.Json.parse("{\"k\":1}"), new SendMessageOptions().triggerTurn(false));
        List<SessionEntry> entries = session.getSessionManager().getEntries();
        SessionEntry last = entries.get(entries.size() - 1);
        assertTrue(last instanceof SessionEntry.CustomMessageEntry);
        assertEquals("note", ((SessionEntry.CustomMessageEntry) last).customType);
        assertTrue(session.getMessages().stream().anyMatch(m -> m instanceof Message.UserMessage u
                && Content.contentText(u.content).contains("custom injected text")));

        // triggerTurn=true appends the custom message and sends a turn with it as user context.
        session.sendCustomMessage("note", "please answer", true, null,
                new SendMessageOptions().triggerTurn(true));
        assertEquals("please answer", lastUserText.get());
        assertEquals("pong", session.getLastAssistantText());

        // CustomMessage converts to a user message for LLM requests.
        Message.CustomMessage custom = new Message.CustomMessage("t", "converted", true, null,
                System.currentTimeMillis());
        List<Message> llm = welsione.pi.sdk.ai.Transcript.convertToLlm(List.of(custom));
        assertTrue(llm.get(0) instanceof Message.UserMessage);
        assertEquals("converted", Content.contentText(((Message.UserMessage) llm.get(0)).content));
        session.dispose();
    }

    @Test
    void executeBashRecordsHistoryAndStreamsChunks(@TempDir Path tempDir) throws Exception {
        Env env = prepare(tempDir);
        AgentSession session = session(env);
        List<String> chunks = new ArrayList<>();
        BashExecution.Result result = session.executeBash("echo hello-bash", chunks::add, false);
        assertEquals(0, result.exitCode());
        assertFalse(result.cancelled());
        assertTrue(result.output().contains("hello-bash"), result.output());
        assertTrue(chunks.stream().anyMatch(c -> c.contains("hello-bash")));
        assertFalse(session.isBashRunning());

        List<SessionEntry> entries = session.getSessionManager().getEntries();
        SessionEntry last = entries.get(entries.size() - 1);
        assertTrue(last instanceof SessionEntry.MessageEntry);
        assertTrue(((SessionEntry.MessageEntry) last).message instanceof Message.BashExecutionMessage);
        Message.BashExecutionMessage bash = (Message.BashExecutionMessage) ((SessionEntry.MessageEntry) last).message;
        assertEquals("echo hello-bash", bash.command);

        // BashExecutionMessage converts to user context text.
        List<Message> llm = welsione.pi.sdk.ai.Transcript.convertToLlm(List.of(bash));
        assertTrue(Content.contentText(((Message.UserMessage) llm.get(0)).content).contains("Ran `echo hello-bash`"));
        session.dispose();
    }

    @Test
    void summarizeForBugReportAndExportHtml(@TempDir Path tempDir) throws Exception {
        Env env = prepare(tempDir);
        AgentSession session = session(env);
        session.prompt("do something");
        String bug = session.summarizeForBugReport("something broke");
        assertEquals("pong", bug);
        assertTrue(lastUserText.get().contains("something broke"));
        assertTrue(lastUserText.get().contains("do something"));

        Path html = session.exportToHtml(tempDir.resolve("out/session.html"));
        String content = Files.readString(html);
        assertTrue(content.startsWith("<!DOCTYPE html>"));
        assertTrue(content.contains("do something"));
        assertTrue(content.contains("pong"));
        session.dispose();
    }

    @Test
    void navigateTreeSummarizeAppendsBranchSummary(@TempDir Path tempDir) throws Exception {
        Env env = prepare(tempDir);
        AgentSession session = session(env);
        session.prompt("first");
        session.prompt("second");
        List<AgentSession.UserMessageForFork> users = session.getUserMessagesForForking();
        assertEquals(2, users.size());

        AgentSession.TreeNavigationResult nav = session.navigateTree(users.get(1).entryId(),
                new NavigateTreeOptions().summarize(true));
        assertFalse(nav.cancelled());
        assertEquals("second", nav.editorText());
        assertNotNull(nav.summary());
        List<SessionEntry> entries = session.getSessionManager().getEntries();
        SessionEntry last = entries.get(entries.size() - 1);
        assertTrue(last instanceof SessionEntry.BranchSummaryEntry);
        assertTrue(session.getMessages().stream().anyMatch(m -> m instanceof Message.UserMessage u
                && Content.contentText(u.content).contains("different conversation branch")));
        // The annotation's deprecated-style overload still works too.
        AgentSession.TreeNavigationResult nav2 = session.navigateTree(users.get(0).entryId(), false);
        assertEquals("first", nav2.editorText());
        session.dispose();
    }

    @Test
    void abortBashCancelsRunningCommand(@TempDir Path tempDir) throws Exception {
        Env env = prepare(tempDir);
        AgentSession session = session(env);
        AtomicReference<BashExecution.Result> resultRef = new AtomicReference<>();
        Thread runner = new Thread(() -> resultRef.set(session.executeBash("sleep 5", null, false)));
        runner.start();
        Thread.sleep(250);
        assertTrue(session.isBashRunning());
        session.abortBash();
        runner.join(5000);
        assertFalse(runner.isAlive());
        assertNotNull(resultRef.get());
        assertTrue(resultRef.get().cancelled());
        assertNullExit(resultRef.get());
        session.dispose();
    }

    private static void assertNullExit(BashExecution.Result result) {
        org.junit.jupiter.api.Assertions.assertNull(result.exitCode());
    }
}
