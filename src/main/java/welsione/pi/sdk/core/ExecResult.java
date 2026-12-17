package welsione.pi.sdk.core;

/** Result of executing a shell command (pi's {@code ExecResult}). */
public final class ExecResult {
    public String stdout = "";
    public String stderr = "";
    public int code;
    public boolean killed;
    public boolean truncated;

    public String getStdout() { return stdout; }
    public String getStderr() { return stderr; }
    public int getCode() { return code; }
    public boolean isKilled() { return killed; }
    public boolean isTruncated() { return truncated; }
}
