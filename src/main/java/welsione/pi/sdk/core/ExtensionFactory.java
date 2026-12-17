package welsione.pi.sdk.core;

/** Factory that registers hooks, tools, and commands on {@link ExtensionAPI} (pi's ExtensionFactory). */
@FunctionalInterface
public interface ExtensionFactory {
    void apply(ExtensionAPI api);
}
