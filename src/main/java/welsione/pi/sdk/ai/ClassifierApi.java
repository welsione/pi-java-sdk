package welsione.pi.sdk.ai;

@FunctionalInterface
public interface ClassifierApi {
    ClassifierResult classify(Model model, ClassifierContext context, ClassifierOptions options);
}
