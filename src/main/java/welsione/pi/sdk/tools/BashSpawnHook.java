package welsione.pi.sdk.tools;

/** Hook to adjust command, cwd, or env before bash execution (pi's {@code BashSpawnHook}). */
@FunctionalInterface
public interface BashSpawnHook {
    BashSpawnContext apply(BashSpawnContext context);
}
