package welsione.pi.sdk.core;

/** Result of {@link Pi#createAgentSession}, aligned with pi's {@code CreateAgentSessionResult}. */
public class CreateAgentSessionResult {
    /** The created session. */
    public final AgentSession session;
    /** Extensions loading result (for UI context setup; empty without JS extensions). */
    public final LoadExtensionsResult extensionsResult;
    /** Warning if a stored session's model could not be restored and a fallback was chosen. */
    public final String modelFallbackMessage;

    public CreateAgentSessionResult(AgentSession session, LoadExtensionsResult extensionsResult,
                                    String modelFallbackMessage) {
        this.session = session;
        this.extensionsResult = extensionsResult;
        this.modelFallbackMessage = modelFallbackMessage;
    }

    public AgentSession session() {
        return session;
    }

    public LoadExtensionsResult extensionsResult() {
        return extensionsResult;
    }

    public String modelFallbackMessage() {
        return modelFallbackMessage;
    }
}
