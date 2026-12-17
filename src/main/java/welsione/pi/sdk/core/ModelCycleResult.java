package welsione.pi.sdk.core;

import welsione.pi.sdk.ai.Model;
import welsione.pi.sdk.ai.ThinkingLevel;

/** Result of cycling the active model. */
public record ModelCycleResult(Model model, ThinkingLevel thinkingLevel, boolean isScoped) {
}
