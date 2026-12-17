package welsione.pi.sdk.cli;

import welsione.pi.sdk.agent.AgentEvent;
import welsione.pi.sdk.core.AgentSession;
import welsione.pi.sdk.core.AgentSessionEvent;
import welsione.pi.sdk.core.Pi;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Scanner;

/**
 * Minimal CLI demo for the Java SDK: a one-shot prompt mode and an interactive REPL,
 * proving the session/agent/tools stack works end to end.
 *
 * <pre>
 *   java -cp pi-java-sdk.jar welsione.pi.sdk.cli.PiCli --model anthropic/claude-sonnet-4-5 "list the files here"
 *   java -cp pi-java-sdk.jar welsione.pi.sdk.cli.PiCli --repl
 * </pre>
 */
public final class PiCli {

    public static void main(String[] args) throws Exception {
        String model = null;
        String prompt = null;
        boolean repl = false;
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--model" -> model = args[++i];
                case "--repl" -> repl = true;
                default -> prompt = args[i];
            }
        }

        Pi.Options options = new Pi.Options();
        if (model != null) {
            options.model(model);
        }

        try (AgentSession session = Pi.createAgentSession(options).session) {
            session.subscribe(PiCli::printEvent);
            if (repl || prompt == null) {
                repl(session);
            } else {
                session.prompt(prompt);
            }
        }
    }

    private static void repl(AgentSession session) throws IOException {
        System.out.println("pi-java-sdk REPL. Type a message, /quit to exit.");
        try (Scanner scanner = new Scanner(System.in, StandardCharsets.UTF_8.name())) {
            while (true) {
                System.out.print("> ");
                if (!scanner.hasNextLine()) {
                    break;
                }
                String line = scanner.nextLine().trim();
                if (line.isEmpty()) {
                    continue;
                }
                if (line.equals("/quit") || line.equals("/exit")) {
                    break;
                }
                try {
                    session.prompt(line);
                } catch (RuntimeException e) {
                    System.err.println("error: " + e.getMessage());
                }
            }
        }
    }

    private static void printEvent(AgentSessionEvent event) {
        if (event.agentEvent instanceof AgentEvent.MessageUpdate e
                && e.message() instanceof welsione.pi.sdk.ai.Message.AssistantMessage assistant) {
            // Stream text deltas to stdout as they arrive.
            String text = assistant.content.stream()
                    .filter(c -> c instanceof welsione.pi.sdk.ai.Content.TextContent)
                    .map(c -> ((welsione.pi.sdk.ai.Content.TextContent) c).text)
                    .reduce((a, b) -> a + b)
                    .orElse("");
            System.out.print("\r" + text);
            System.out.flush();
            return;
        }
        if (event.type == AgentSessionEvent.Type.MESSAGE_END) {
            System.out.println();
        }
        if (event.type == AgentSessionEvent.Type.TOOL_EXECUTION_START) {
            System.out.println("[tool] " + event.agentEvent.getClass().getSimpleName());
        }
    }

    private PiCli() {
    }
}