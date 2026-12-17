package welsione.pi.sdk.ai;

/** A reference to a tool by name, used in {@code SystemMessage.toolsRemoved}. */
public final class ToolReference {

    public String name;

    public ToolReference() {
    }

    public ToolReference(String name) {
        this.name = name;
    }
}