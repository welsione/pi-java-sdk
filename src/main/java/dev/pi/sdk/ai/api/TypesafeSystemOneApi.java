package dev.pi.sdk.ai.api;

import dev.pi.sdk.ai.ClassifierApi;
import dev.pi.sdk.ai.ClassifierContext;
import dev.pi.sdk.ai.ClassifierOptions;
import dev.pi.sdk.ai.ClassifierResult;
import dev.pi.sdk.ai.Model;

/** TypeSafe System One classification ({@code POST <baseUrl>/systemone}). */
public final class TypesafeSystemOneApi implements ClassifierApi {
    @Override
    public ClassifierResult classify(Model model, ClassifierContext context, ClassifierOptions options) {
        return SystemOneSupport.classify("System One API", "typesafe-system-one", false, model, context, options);
    }
}
