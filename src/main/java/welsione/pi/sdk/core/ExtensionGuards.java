package welsione.pi.sdk.core;

/** Type guards for extension tool events, matching pi's extension types helpers. */
public final class ExtensionGuards {
    private ExtensionGuards() {
    }

    private static String toolName(ExtensionEvent event) {
        return event == null ? null : String.valueOf(event.get("toolName"));
    }

    public static boolean isBashToolResult(ExtensionEvent event) {
        return "bash".equals(toolName(event));
    }

    public static boolean isPowerShellToolResult(ExtensionEvent event) {
        return "powershell".equals(toolName(event));
    }

    public static boolean isReadToolResult(ExtensionEvent event) {
        return "read".equals(toolName(event));
    }

    public static boolean isEditToolResult(ExtensionEvent event) {
        return "edit".equals(toolName(event));
    }

    public static boolean isWriteToolResult(ExtensionEvent event) {
        return "write".equals(toolName(event));
    }

    public static boolean isGrepToolResult(ExtensionEvent event) {
        return "grep".equals(toolName(event));
    }

    public static boolean isFindToolResult(ExtensionEvent event) {
        return "find".equals(toolName(event));
    }

    public static boolean isLsToolResult(ExtensionEvent event) {
        return "ls".equals(toolName(event));
    }

    public static boolean isToolCallEventType(String toolName, ExtensionEvent event) {
        return toolName != null && toolName.equals(toolName(event));
    }
}
