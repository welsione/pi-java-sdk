package dev.pi.sdk.ai.api;

import dev.pi.sdk.ai.ClassifierApi;
import dev.pi.sdk.ai.ClassifierContext;
import dev.pi.sdk.ai.ClassifierOptions;
import dev.pi.sdk.ai.ClassifierResult;
import dev.pi.sdk.ai.Model;

/** Cloudflare Workers AI System One classification ({@code POST <baseUrl>/run}). */
public final class CloudflareWorkersAiSystemOneApi implements ClassifierApi {
    @Override
    public ClassifierResult classify(Model model, ClassifierContext context, ClassifierOptions options) {
        return SystemOneSupport.classify("Cloudflare Workers AI", "cloudflare-workers-ai-system-one", true,
                model, context, options);
    }
}
