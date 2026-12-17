package welsione.pi.sdk.core;

/** Options for navigating the session tree. */
public final class NavigateTreeOptions {
    public boolean summarize;
    public String customInstructions;
    public boolean replaceInstructions;
    public String label;

    public NavigateTreeOptions summarize(boolean value) { summarize = value; return this; }
    public NavigateTreeOptions customInstructions(String value) { customInstructions = value; return this; }
    public NavigateTreeOptions replaceInstructions(boolean value) { replaceInstructions = value; return this; }
    public NavigateTreeOptions label(String value) { label = value; return this; }
}
