package dev.pi.sdk.core;

import dev.pi.sdk.ai.Model;
import dev.pi.sdk.ai.ThinkingLevel;

/** A model in the session's scoped cycle list. */
public record ScopedModel(Model model, ThinkingLevel thinkingLevel) {
    public ScopedModel(Model model) {
        this(model, null);
    }
}
