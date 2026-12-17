package welsione.pi.sdk.ai;

import java.util.List;

/** Native custom model provider contract (pi-ai's {@code Provider}). */
public interface Provider {
    String id();

    default String name() {
        return id();
    }

    /** Optional auth metadata/auth implementation (opaque for the Java collection). */
    default Object auth() {
        return null;
    }

    default String baseUrl() {
        return null;
    }

    default java.util.Map<String, String> headers() {
        return null;
    }

    default List<Model> getModels() {
        return getAllModels();
    }

    default List<Model> getAllModels() {
        return List.of();
    }

    default AssistantMessageEventStream stream(Model model, List<Message> context, StreamOptions options) {
        return streamSimple(model, context, options);
    }

    default AssistantMessageEventStream streamSimple(Model model, List<Message> context, StreamOptions options) {
        AssistantMessageEventStream stream = new AssistantMessageEventStream();
        Message.AssistantMessage output = new Message.AssistantMessage(model.api, model.provider, model.id,
                System.currentTimeMillis());
        output.stopReason = StopReason.ERROR;
        output.errorMessage = "Provider " + id() + " does not implement streamSimple";
        stream.push(new AssistantMessageEvent.Error(StopReason.ERROR, output));
        stream.end(output);
        return stream;
    }

    default AssistantMessageEventStream fetchDeferred(Model model, DeferredHandle handle, StreamOptions options) {
        AssistantMessageEventStream stream = new AssistantMessageEventStream();
        Message.AssistantMessage output = new Message.AssistantMessage(model.api, model.provider, model.id,
                System.currentTimeMillis());
        output.stopReason = StopReason.ERROR;
        output.errorMessage = "Provider " + id() + " does not support deferred responses";
        stream.push(new AssistantMessageEvent.Error(StopReason.ERROR, output));
        stream.end(output);
        return stream;
    }

    default void cancelDeferred(Model model, DeferredHandle handle, StreamOptions options) throws Exception {
        throw new UnsupportedOperationException("Provider " + id() + " cannot cancel deferred responses");
    }

    default AssistantImages generateImages(Model model, ImagesContext context, ImagesOptions options) {
        AssistantImages output = new AssistantImages();
        output.api = model.api;
        output.provider = model.provider;
        output.model = model.id;
        output.stopReason = "error";
        output.errorMessage = "Provider " + id() + " does not support image generation";
        return output;
    }

    default ClassifierResult classify(Model model, ClassifierContext context, ClassifierOptions options) {
        ClassifierResult output = new ClassifierResult();
        output.api = model.api;
        output.provider = model.provider;
        output.model = model.id;
        output.stopReason = "error";
        output.errorMessage = "Provider " + id() + " does not classify";
        return output;
    }
}
