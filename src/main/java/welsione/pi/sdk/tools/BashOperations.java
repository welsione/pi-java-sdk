package welsione.pi.sdk.tools;

import welsione.pi.sdk.util.CancellationToken;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/** Pluggable operations for the bash/powershell tools (pi's {@code BashOperations}). */
public interface BashOperations {
    final class ExecOptions {
        public Consumer<byte[]> onData;
        public CancellationToken signal;
        public Long timeout;
        public Map<String, String> env;
    }

    final class ExecOutcome {
        public Integer exitCode;
        public boolean timedOut;
    }

    ExecOutcome exec(String command, String cwd, ExecOptions options) throws Exception;

    static BashOperations local(String shellPath) {
        return (command, cwd, options) -> {
            welsione.pi.sdk.core.ShellConfig.Config shell = welsione.pi.sdk.core.ShellConfig.getShellConfig(shellPath);
            List<String> args = new ArrayList<>();
            args.add(shell.shell());
            args.addAll(shell.args());
            args.add(command);
            ProcessBuilder builder = new ProcessBuilder(args);
            if (cwd != null && !cwd.isBlank()) builder.directory(new java.io.File(cwd));
            if (options != null && options.env != null) builder.environment().putAll(options.env);
            builder.redirectErrorStream(true);
            ExecOutcome outcome = new ExecOutcome();
            Process process = builder.start();
            boolean[] killed = {false};
            Runnable cancel = () -> {
                if (!killed[0]) {
                    killed[0] = true;
                    process.destroy();
                }
            };
            if (options != null && options.signal != null) {
                if (options.signal.isCancelled()) cancel.run();
                else options.signal.onCancel(cancel);
            }
            Thread reader = new Thread(() -> {
                byte[] buffer = new byte[8192];
                try (InputStream in = process.getInputStream()) {
                    int read;
                    while ((read = in.read(buffer)) != -1) {
                        if (options != null && options.onData != null) {
                            byte[] chunk = new byte[read];
                            System.arraycopy(buffer, 0, chunk, 0, read);
                            options.onData.accept(chunk);
                        }
                    }
                } catch (IOException ignored) {
                }
            }, "pi-bash-ops-reader");
            reader.setDaemon(true);
            reader.start();
            long timeout = options != null && options.timeout != null ? options.timeout : 0;
            boolean finished;
            if (timeout > 0) finished = process.waitFor(timeout, TimeUnit.MILLISECONDS);
            else {
                process.waitFor();
                finished = true;
            }
            if (!finished) {
                outcome.timedOut = true;
                process.destroyForcibly();
                process.waitFor(2, TimeUnit.SECONDS);
            }
            reader.join(1000);
            outcome.exitCode = finished ? process.exitValue() : 143;
            return outcome;
        };
    }
}
