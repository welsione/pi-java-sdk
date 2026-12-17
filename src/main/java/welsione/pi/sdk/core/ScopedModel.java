package welsione.pi.sdk.core;

import welsione.pi.sdk.ai.Model;
import welsione.pi.sdk.ai.ThinkingLevel;

/** A model in the session's scoped cycle list. */
public record ScopedModel(Model model, ThinkingLevel thinkingLevel) {
    public ScopedModel(Model model) {
        this(model, null);
    }
}
