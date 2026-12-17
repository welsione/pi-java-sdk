package welsione.pi.sdk.core;

import java.util.List;

/** Result returned by runtime creation, extending {@link CreateAgentSessionResult}. */
public final class CreateAgentSessionRuntimeResult extends CreateAgentSessionResult {
    public final AgentSessionServices services;
    public final List<ResourceDiagnostic> diagnostics;

    public CreateAgentSessionRuntimeResult(AgentSession session, LoadExtensionsResult extensionsResult,
                                           String modelFallbackMessage, AgentSessionServices services,
                                           List<ResourceDiagnostic> diagnostics) {
        super(session, extensionsResult, modelFallbackMessage);
        this.services = services;
        this.diagnostics = diagnostics == null ? List.of() : List.copyOf(diagnostics);
    }
}
