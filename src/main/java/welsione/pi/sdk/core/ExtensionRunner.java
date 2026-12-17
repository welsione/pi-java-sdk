package welsione.pi.sdk.core;

import java.util.List;

/** Dispatches events to loaded Java extension factories (counterpart of pi's ExtensionRunner). */
public final class ExtensionRunner {

    private final List<ExtensionAPI> extensions;

    ExtensionRunner(List<ExtensionAPI> extensions) {
        this.extensions = extensions;
    }

    public boolean hasHandlers(String eventType) {
        return extensions.stream().anyMatch(api -> api.hasHandler(eventType));
    }

    public ExtensionEvent emit(ExtensionEvent event) {
        for (ExtensionAPI api : extensions) {
            if (api.hasHandler(event.type)) {
                api.dispatch(event);
            }
        }
        return event;
    }

    public List<ExtensionAPI> getExtensionApis() {
        return List.copyOf(extensions);
    }

    /** Find a registered command handler by name, or null. */
    public java.util.function.Consumer<ExtensionCommandContext> getCommand(String name) {
        for (ExtensionAPI api : extensions) {
            java.util.function.Consumer<ExtensionCommandContext> handler = api.getCommands().get(name);
            if (handler != null) {
                return handler;
            }
        }
        return null;
    }

    /** Adapt a registered extension tool for the runner (Java AgentTool already carries the contract). */
    public static welsione.pi.sdk.agent.AgentTool wrapRegisteredTool(welsione.pi.sdk.agent.AgentTool tool, ExtensionRunner runner) {
        return tool;
    }

    public static List<welsione.pi.sdk.agent.AgentTool> wrapRegisteredTools(List<?> tools, ExtensionRunner runner) {
        List<welsione.pi.sdk.agent.AgentTool> result = new java.util.ArrayList<>();
        if (tools != null) {
            for (Object tool : tools) {
                if (tool instanceof welsione.pi.sdk.agent.AgentTool agentTool) result.add(wrapRegisteredTool(agentTool, runner));
            }
        }
        return result;
    }
}
