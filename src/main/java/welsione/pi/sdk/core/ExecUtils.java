package welsione.pi.sdk.core;

import welsione.pi.sdk.util.CancellationToken;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** Shared command execution helper (pi's {@code core/exec.ts}). */
public final class ExecUtils {
    private static final long DEFAULT_MAX_BUFFER = 256L * 1024 * 1024;

    private ExecUtils() {
    }

    public static CompletableFuture<ExecResult> execCommand(String command, List<String> args, String cwd,
                                                            ExecOptions options) {
        return CompletableFuture.supplyAsync(() -> execCommandSync(command, args, cwd, options));
    }

    public static ExecResult execCommandSync(String command, List<String> args, String cwd, ExecOptions options) {
        ExecOptions opts = options == null ? new ExecOptions() : options;
        long maxBuffer = opts.maxBuffer == null ? DEFAULT_MAX_BUFFER : opts.maxBuffer;
        if (maxBuffer < 0) throw new IllegalArgumentException("maxBuffer must be a nonnegative integer");
        ExecResult result = new ExecResult();
        if (opts.signal != null && opts.signal.isCancelled()) {
            result.killed = true;
            result.code = 143;
            return result;
        }
        try {
            List<String> cmd = new ArrayList<>();
            cmd.add(command);
            if (args != null) cmd.addAll(args);
            ProcessBuilder builder = new ProcessBuilder(cmd);
            if (cwd != null && !cwd.isBlank()) builder.directory(new java.io.File(cwd));
            else if (opts.cwd != null && !opts.cwd.isBlank()) builder.directory(new java.io.File(opts.cwd));
            if (opts.env != null) builder.environment().putAll(opts.env);
            Process process = builder.start();
            process.getOutputStream().close();
            ByteArrayOutputStream stdout = new ByteArrayOutputStream();
            ByteArrayOutputStream stderr = new ByteArrayOutputStream();
            long[] total = {0};
            boolean[] truncated = {false};
            boolean[] killed = {false};
            Thread outReader = streamReader(process.getInputStream(), stdout, maxBuffer, total, truncated, () -> {
                if (!killed[0]) {
                    killed[0] = true;
                    process.destroy();
                }
            });
            Thread errReader = streamReader(process.getErrorStream(), stderr, maxBuffer, total, truncated, () -> {
                if (!killed[0]) {
                    killed[0] = true;
                    process.destroy();
                }
            });
            CancellationToken signal = opts.signal;
            Runnable onCancel = () -> {
                if (!killed[0]) {
                    killed[0] = true;
                    process.destroy();
                    try {
                        if (!process.waitFor(200, TimeUnit.MILLISECONDS)) process.destroyForcibly();
                    } catch (InterruptedException ignored) {
                        process.destroyForcibly();
                    }
                }
            };
            if (signal != null) signal.onCancel(onCancel);
            long timeout = opts.timeout == null ? 0 : opts.timeout;
            boolean finished;
            if (timeout > 0) finished = process.waitFor(timeout, TimeUnit.MILLISECONDS);
            else {
                process.waitFor();
                finished = true;
            }
            if (!finished) {
                if (!killed[0]) {
                    killed[0] = true;
                    process.destroy();
                    if (!process.waitFor(300, TimeUnit.MILLISECONDS)) process.destroyForcibly();
                }
            }
            outReader.join(1000);
            errReader.join(1000);
            int code;
            if (finished) code = process.exitValue();
            else code = 128 + 15;
            result.stdout = stdout.toString(StandardCharsets.UTF_8);
            result.stderr = stderr.toString(StandardCharsets.UTF_8);
            result.killed = killed[0];
            result.truncated = truncated[0];
            if (result.truncated && code == 0) code = 1;
            result.code = code;
        } catch (Exception e) {
            result.code = 1;
            result.stderr = e.getMessage() == null ? e.toString() : e.getMessage();
        }
        return result;
    }

    private static Thread streamReader(InputStream stream, ByteArrayOutputStream sink, long maxBuffer,
                                       long[] total, boolean[] truncated, Runnable onOverflow) {
        Thread thread = new Thread(() -> {
            byte[] buffer = new byte[8192];
            try (InputStream in = stream) {
                int read;
                while ((read = in.read(buffer)) != -1) {
                    long remaining = maxBuffer - total[0];
                    if (remaining <= 0) {
                        truncated[0] = true;
                        onOverflow.run();
                        break;
                    }
                    int take = (int) Math.min(read, remaining);
                    sink.write(buffer, 0, take);
                    total[0] += take;
                    if (take < read) {
                        truncated[0] = true;
                        onOverflow.run();
                        break;
                    }
                }
            } catch (Exception ignored) {
            }
        }, "pi-exec-stream");
        thread.setDaemon(true);
        thread.start();
        return thread;
    }
}
