package welsione.pi.sdk.tools;

/** Options for {@code createBashTool} (pi's {@code BashToolOptions}). */
public class BashToolOptions {
    public BashOperations operations;
    public String commandPrefix;
    public String shellPath;
    public boolean exposeSessionEnvironment = true;
    public BashSpawnHook spawnHook;

    public BashToolOptions operations(BashOperations value) { operations = value; return this; }
    public BashToolOptions commandPrefix(String value) { commandPrefix = value; return this; }
    public BashToolOptions shellPath(String value) { shellPath = value; return this; }
    public BashToolOptions exposeSessionEnvironment(boolean value) { exposeSessionEnvironment = value; return this; }
    public BashToolOptions spawnHook(BashSpawnHook value) { spawnHook = value; return this; }
}
