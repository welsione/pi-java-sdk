package welsione.pi.sdk.ai;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Assistant diagnostic helpers (pi-ai's {@code utils/diagnostics.js}). */
public final class Diagnostics {
    private Diagnostics() {
    }

    public static String formatThrownValue(Object value) {
        if (value instanceof Throwable error) {
            return error.getMessage() != null && !error.getMessage().isEmpty()
                    ? error.getMessage() : error.getClass().getSimpleName();
        }
        if (value instanceof String text) return text;
        return String.valueOf(value);
    }

    public static String formatThrownValue(Throwable error) {
        return formatThrownValue((Object) error);
    }

    public static Map<String, Object> extractDiagnosticError(Object error) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (!(error instanceof Throwable thrown)) {
            out.put("name", "ThrownValue");
            out.put("message", formatThrownValue(error));
            return out;
        }
        out.put("name", thrown.getClass().getSimpleName());
        out.put("message", thrown.getMessage() != null ? thrown.getMessage() : thrown.getClass().getSimpleName());
        out.put("stack", java.util.Arrays.stream(thrown.getStackTrace()).map(StackTraceElement::toString)
                .reduce("", (a, b) -> a.isEmpty() ? b : a + "\n" + b));
        if (thrown instanceof ModelsError modelsError) out.put("code", modelsError.category);
        return out;
    }

    public static AssistantMessageDiagnostic createAssistantMessageDiagnostic(String type, Object error, Object details) {
        AssistantMessageDiagnostic diagnostic = new AssistantMessageDiagnostic();
        diagnostic.type = type;
        diagnostic.timestamp = System.currentTimeMillis();
        diagnostic.error = extractDiagnosticError(error);
        diagnostic.details = details;
        return diagnostic;
    }

    public static void appendAssistantMessageDiagnostic(Message.AssistantMessage message,
                                                        AssistantMessageDiagnostic diagnostic) {
        if (message == null || diagnostic == null) return;
        if (message.diagnostics == null) message.diagnostics = new ArrayList<>();
        message.diagnostics.add(diagnostic);
    }
}
