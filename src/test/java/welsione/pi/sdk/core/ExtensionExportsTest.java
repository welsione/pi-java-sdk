package welsione.pi.sdk.core;

import welsione.pi.sdk.ai.Model;
import welsione.pi.sdk.ai.Models;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ExtensionExportsTest {
    @Test
    void toolResultAndToolCallGuards() {
        ExtensionEvent read = new ExtensionEvent("tool_result").put("toolName", "read");
        assertTrue(ExtensionGuards.isReadToolResult(read));
        assertFalse(ExtensionGuards.isBashToolResult(read));
        assertTrue(ExtensionGuards.isToolCallEventType("read", new ExtensionEvent("tool_call").put("toolName", "read")));
        assertFalse(ExtensionGuards.isToolCallEventType("bash", read));
        assertTrue(ExtensionGuards.isBashToolResult(new ExtensionEvent("tool_result").put("toolName", "bash")));
        assertTrue(ExtensionGuards.isPowerShellToolResult(new ExtensionEvent("tool_result").put("toolName", "powershell")));
        assertTrue(ExtensionGuards.isEditToolResult(new ExtensionEvent("tool_result").put("toolName", "edit")));
        assertTrue(ExtensionGuards.isWriteToolResult(new ExtensionEvent("tool_result").put("toolName", "write")));
        assertTrue(ExtensionGuards.isGrepToolResult(new ExtensionEvent("tool_result").put("toolName", "grep")));
        assertTrue(ExtensionGuards.isFindToolResult(new ExtensionEvent("tool_result").put("toolName", "find")));
        assertTrue(ExtensionGuards.isLsToolResult(new ExtensionEvent("tool_result").put("toolName", "ls")));
    }

    @Test
    void runtimeStubsQueueProvidersAndInvalidate() {
        ExtensionRuntime runtime = ExtensionRuntime.create();
        runtime.assertActive();
        assertThrows(IllegalStateException.class, () -> runtime.getActiveTools());
        runtime.flagValues.put("plan", true);
        assertEquals(true, runtime.flagValues.get("plan"));
        Models.ProviderConfig config = new Models.ProviderConfig();
        config.api = "openai-completions";
        config.baseUrl = "http://127.0.0.1:1/v1";
        runtime.registerProvider("runtime-test-provider", config, "<test>");
        assertEquals(1, runtime.pendingProviderRegistrations.size());
        runtime.unregisterProvider("runtime-test-provider");
        assertTrue(runtime.pendingProviderRegistrations.isEmpty());

        boolean[] unsubscribed = {false};
        Runnable tracked = runtime.trackEventBusSubscription(() -> unsubscribed[0] = true);
        runtime.invalidate("stale now");
        assertTrue(unsubscribed[0]);
        assertThrows(IllegalStateException.class, runtime::assertActive);
        assertThrows(IllegalStateException.class, () -> runtime.setSessionName("x"));
        tracked.run();
    }
}
