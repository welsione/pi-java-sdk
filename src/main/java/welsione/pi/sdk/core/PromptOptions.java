package welsione.pi.sdk.core;

import welsione.pi.sdk.ai.Content;

import java.util.List;

/** Options for {@link AgentSession#prompt(String, PromptOptions)} (pi's {@code PromptOptions}). */
public final class PromptOptions {
    /** Whether to expand prompt templates (default true). */
    public boolean expandPromptTemplates = true;
    /** Image attachments. */
    public List<Content.ImageContent> images;
    /** When streaming, how to queue: {@code "steer"} or {@code "followUp"}; required while streaming. */
    public String streamingBehavior;
    /** Input source for extension handlers (default {@code "interactive"}). */
    public String source = "interactive";

    public PromptOptions expandPromptTemplates(boolean value) {
        expandPromptTemplates = value;
        return this;
    }

    public PromptOptions images(List<Content.ImageContent> value) {
        images = value;
        return this;
    }

    public PromptOptions streamingBehavior(String value) {
        streamingBehavior = value;
        return this;
    }

    public PromptOptions source(String value) {
        source = value;
        return this;
    }
}
