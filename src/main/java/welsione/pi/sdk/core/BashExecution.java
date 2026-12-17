package welsione.pi.sdk.core;

import welsione.pi.sdk.tools.Truncate;
import welsione.pi.sdk.util.CancellationToken;

import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/** Session-level bash execution with streaming chunks and cancellation (pi's bash-executor.js). */
public final class BashExecution {

    public record Result(String output, Integer exitCode, boolean cancelled, boolean truncated,
                         String fullOutputPath, String fullOutputError) {
    }

    private static final Pattern ANSI = Pattern.compile("\u001B\\[[0-?]*[ -/]*[@-~]");

    private BashExecution() {
    }

    /** Execute {@code command} in {@code cwd}, streaming cleaned output chunks to {@code onChunk}. */
    public static Result run(String command, Path cwd, Consumer<String> onChunk,
                             CancellationToken signal, String shell) {
        String effectiveShell = shell == null || shell.isBlank()
                ? System.getenv().getOrDefault("SHELL", "/bin/bash") : shell;
        ProcessBuilder builder = new ProcessBuilder(effectiveShell, "-c", command);
        if (cwd != null) {
            builder.directory(cwd.toFile());
        }
        builder.redirectErrorStream(true);
        Process process;
        try {
            process = builder.start();
        } catch (IOException e) {
            return new Result("", null, false, false, null, "Could not start command: " + e.getMessage());
        }
        StringBuilder collected = new StringBuilder();
        Thread reader = new Thread(() -> {
            char[] buffer = new char[4096];
            StringBuilder pendingCr = new StringBuilder();
            try (Reader in = new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8)) {
                int read;
                while ((read = in.read(buffer)) != -1) {
                    String chunk = new String(buffer, 0, read);
                    chunk = ANSI.matcher(chunk).replaceAll("").replace("\r", "");
                    if (chunk.isEmpty()) {
                        continue;
                    }
                    synchronized (collected) {
                        collected.append(chunk);
                    }
                    if (onChunk != null) {
                        try {
                            onChunk.accept(chunk);
                        } catch (RuntimeException ignored) {
                            // A failing progress callback must not break the command.
                        }
                    }
                }
            } catch (IOException ignored) {
                // Process ended or stream closed.
            }
        }, "pi-bash-session-reader");
        reader.setDaemon(true);
        reader.start();

        boolean cancelled = false;
        while (true) {
            if (signal != null && signal.isCancelled()) {
                cancelled = true;
                process.destroy();
                try {
                    if (!process.waitFor(1, java.util.concurrent.TimeUnit.SECONDS)) {
                        process.destroyForcibly();
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    process.destroyForcibly();
                }
                break;
            }
            try {
                if (process.waitFor(50, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                    break;
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                process.destroyForcibly();
                break;
            }
        }
        try {
            reader.join(1000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        Integer exitCode = cancelled ? null : process.exitValue();
        String full;
        synchronized (collected) {
            full = collected.toString();
        }
        Truncate.TruncationResult truncation = Truncate.truncateTail(full,
                Truncate.DEFAULT_MAX_LINES, Truncate.DEFAULT_MAX_BYTES);
        boolean truncated = truncation.truncated;
        String fullPath = null;
        String fullError = null;
        if (truncated) {
            try {
                Path temp = Files.createTempFile("pi-bash-", ".log");
                Files.writeString(temp, full, StandardCharsets.UTF_8);
                temp.toFile().deleteOnExit();
                fullPath = temp.toString();
            } catch (IOException e) {
                fullError = e.getMessage();
            }
        }
        return new Result(truncation.content, exitCode, cancelled, truncated, fullPath, fullError);
    }
}
