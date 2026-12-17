package dev.pi.sdk.core;

/** Options for executing shell commands from extensions (pi's {@code ExecOptions}). */
public final class ExecOptions {
    public dev.pi.sdk.util.CancellationToken signal;
    public Long timeout;
    public String cwd;
    /** Combined stdout/stderr byte limit; default 256 MiB. */
    public Long maxBuffer;
    public java.util.Map<String, String> env;

    public ExecOptions signal(dev.pi.sdk.util.CancellationToken value) { signal = value; return this; }
    public ExecOptions timeout(long value) { timeout = value; return this; }
    public ExecOptions cwd(String value) { cwd = value; return this; }
    public ExecOptions maxBuffer(long value) { maxBuffer = value; return this; }
    public ExecOptions env(java.util.Map<String, String> value) { env = value; return this; }
}
