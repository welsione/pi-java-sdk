package welsione.pi.sdk.core;

import welsione.pi.sdk.ai.Content;
import welsione.pi.sdk.ai.Message;
import welsione.pi.sdk.ai.StopReason;
import welsione.pi.sdk.rpc.RpcServer;
import welsione.pi.sdk.util.Json;

import java.io.PrintStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/** Print and RPC mode entry points (pi's {@code runPrintMode} / {@code runRpcMode}). */
public final class Modes {
    private Modes() {
    }

    public static final class PrintModeOptions {
        /** "text" or "json". */
        public String mode = "text";
        public String initialMessage;
        public List<Content.ImageContent> initialImages;
        public List<String> messages = new ArrayList<>();

        public PrintModeOptions mode(String value) { mode = value; return this; }
        public PrintModeOptions initialMessage(String value) { initialMessage = value; return this; }
        public PrintModeOptions initialImages(List<Content.ImageContent> value) { initialImages = value; return this; }
        public PrintModeOptions messages(List<String> value) { messages = value; return this; }
    }

    /** Run single-shot print mode and return the process exit code. */
    public static int runPrintMode(AgentSessionRuntime runtimeHost, PrintModeOptions options) {
        return runPrintMode(runtimeHost, options, System.out, System.err);
    }

    public static int runPrintMode(AgentSessionRuntime runtimeHost, PrintModeOptions options,
                                   PrintStream out, PrintStream err) {
        PrintModeOptions opts = options == null ? new PrintModeOptions() : options;
        AgentSession session = runtimeHost.getSession();
        boolean json = "json".equals(opts.mode);
        Runnable unsubscribe = session.subscribe(event -> {
            if (!json) return;
            try {
                var node = Json.MAPPER.createObjectNode();
                node.put("type", event.type.name().toLowerCase());
                if (event.agentEvent instanceof welsione.pi.sdk.agent.AgentEvent.MessageUpdate update
                        && update.message() instanceof Message.AssistantMessage assistant) {
                    node.put("text", Content.contentText(assistant.content));
                } else if (event.agentEvent instanceof welsione.pi.sdk.agent.AgentEvent.MessageEnd end
                        && end.message() instanceof Message.AssistantMessage assistant) {
                    node.put("text", Content.contentText(assistant.content));
                }
                out.println(Json.stringify(node));
            } catch (RuntimeException ignored) {
            }
        });
        try {
            if (json && session.getSessionManager().getHeader() != null) {
                out.println(Json.stringify(session.getSessionManager().getHeader()));
            }
            session.bindExtensions();
            if (opts.initialMessage != null && !opts.initialMessage.isEmpty()) {
                session.prompt(opts.initialMessage, opts.initialImages);
            }
            if (opts.messages != null) {
                for (String message : opts.messages) session.prompt(message);
            }
            if (!json) {
                List<Message> messages = session.getMessages();
                Message last = messages.isEmpty() ? null : messages.get(messages.size() - 1);
                if (last instanceof Message.AssistantMessage assistant) {
                    if (assistant.stopReason == StopReason.ERROR || assistant.stopReason == StopReason.ABORTED) {
                        err.println(assistant.errorMessage != null ? assistant.errorMessage
                                : "Request " + assistant.stopReason.wire());
                        return 1;
                    }
                    for (Content block : assistant.content) {
                        if (block instanceof Content.TextContent text && text.text != null) {
                            out.println(text.text);
                        }
                    }
                    if (assistant.stopReason == StopReason.LENGTH) {
                        err.println("Response was truncated: the model reached its output token limit.");
                        return 1;
                    }
                }
            }
            return 0;
        } catch (RuntimeException error) {
            err.println(error.getMessage() == null ? error.toString() : error.getMessage());
            return 1;
        } finally {
            unsubscribe.run();
            runtimeHost.dispose();
        }
    }

    public static CompletableFuture<Integer> runPrintModeAsync(AgentSessionRuntime runtimeHost, PrintModeOptions options) {
        return CompletableFuture.supplyAsync(() -> runPrintMode(runtimeHost, options));
    }

    /** Run RPC mode over System.in/System.out on a daemon thread. */
    public static CompletableFuture<Void> runRpcMode(AgentSessionRuntime runtimeHost) {
        return runRpcMode(runtimeHost, System.in, System.out);
    }

    public static CompletableFuture<Void> runRpcMode(AgentSessionRuntime runtimeHost,
                                                     java.io.InputStream in, java.io.OutputStream out) {
        CompletableFuture<Void> future = new CompletableFuture<>();
        Thread thread = new Thread(() -> {
            try (RpcServer server = new RpcServer(runtimeHost, RpcServer.streamOutput(out))) {
                server.run(in);
                future.complete(null);
            } catch (Throwable error) {
                future.completeExceptionally(error);
            }
        }, "pi-rpc-mode");
        thread.setDaemon(true);
        thread.start();
        return future;
    }
}
