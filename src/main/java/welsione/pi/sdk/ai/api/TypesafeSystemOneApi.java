package welsione.pi.sdk.ai.api;

import welsione.pi.sdk.ai.ClassifierApi;
import welsione.pi.sdk.ai.ClassifierContext;
import welsione.pi.sdk.ai.ClassifierOptions;
import welsione.pi.sdk.ai.ClassifierResult;
import welsione.pi.sdk.ai.Model;

/** TypeSafe System One classification ({@code POST <baseUrl>/systemone}). */
public final class TypesafeSystemOneApi implements ClassifierApi {
    @Override
    public ClassifierResult classify(Model model, ClassifierContext context, ClassifierOptions options) {
        return SystemOneSupport.classify("System One API", "typesafe-system-one", false, model, context, options);
    }
}
