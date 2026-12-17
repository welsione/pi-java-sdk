package welsione.pi.sdk.ai;

import java.util.ArrayList;
import java.util.List;

/** Provider request context (pi-ai's {@code Context}). */
public final class Context {
    public String systemPrompt;
    public List<Tool> tools = new ArrayList<>();
    public List<Message> messages = new ArrayList<>();

    public Context() {
    }

    public Context(String systemPrompt, List<Tool> tools, List<Message> messages) {
        this.systemPrompt = systemPrompt;
        this.tools = tools == null ? new ArrayList<>() : new ArrayList<>(tools);
        this.messages = messages == null ? new ArrayList<>() : new ArrayList<>(messages);
    }

    public static Context of(List<Message> messages) {
        return new Context(null, null, messages);
    }

    public Context systemPrompt(String value) { systemPrompt = value; return this; }
    public Context tools(List<Tool> value) { tools = value == null ? new ArrayList<>() : new ArrayList<>(value); return this; }
    public Context messages(List<Message> value) { messages = value == null ? new ArrayList<>() : new ArrayList<>(value); return this; }
}
