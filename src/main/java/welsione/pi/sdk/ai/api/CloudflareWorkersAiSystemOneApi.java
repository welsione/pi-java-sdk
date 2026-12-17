package welsione.pi.sdk.ai.api;

import welsione.pi.sdk.ai.ClassifierApi;
import welsione.pi.sdk.ai.ClassifierContext;
import welsione.pi.sdk.ai.ClassifierOptions;
import welsione.pi.sdk.ai.ClassifierResult;
import welsione.pi.sdk.ai.Model;

/** Cloudflare Workers AI System One classification ({@code POST <baseUrl>/run}). */
public final class CloudflareWorkersAiSystemOneApi implements ClassifierApi {
    @Override
    public ClassifierResult classify(Model model, ClassifierContext context, ClassifierOptions options) {
        return SystemOneSupport.classify("Cloudflare Workers AI", "cloudflare-workers-ai-system-one", true,
                model, context, options);
    }
}
