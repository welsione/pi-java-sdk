package welsione.pi.sdk.tools;

/** Options for {@code createPowerShellTool} (pi's {@code PowerShellToolOptions}). */
public final class PowerShellToolOptions extends BashToolOptions {
    public PowerShellToolOptions operations(BashOperations value) { operations = value; return this; }
    public PowerShellToolOptions exposeSessionEnvironment(boolean value) { exposeSessionEnvironment = value; return this; }
    public PowerShellToolOptions spawnHook(BashSpawnHook value) { spawnHook = value; return this; }
}
