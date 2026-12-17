package dev.pi.sdk.core;

import dev.pi.sdk.ai.Model;
import dev.pi.sdk.ai.ThinkingLevel;

/** Result of cycling the active model. */
public record ModelCycleResult(Model model, ThinkingLevel thinkingLevel, boolean isScoped) {
}
