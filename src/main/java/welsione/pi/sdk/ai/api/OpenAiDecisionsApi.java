package welsione.pi.sdk.ai.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import welsione.pi.sdk.ai.ClassifierApi;
import welsione.pi.sdk.ai.ClassifierContext;
import welsione.pi.sdk.ai.ClassifierOptions;
import welsione.pi.sdk.ai.ClassifierResult;
import welsione.pi.sdk.ai.Content;
import welsione.pi.sdk.ai.Model;
import welsione.pi.sdk.util.Json;

import java.util.LinkedHashMap;
import java.util.Map;

/** OpenAI Decisions API: {@code POST <baseUrl>/decisions} with {@code {model, input, questions}}. */
public final class OpenAiDecisionsApi implements ClassifierApi {
    private static final String LABEL = "OpenAI Decisions";
    private static final int MAX_IMAGES = 128;

    @Override
    public ClassifierResult classify(Model model, ClassifierContext context, ClassifierOptions options) {
        ClassifierResult output = new ClassifierResult();
        output.api = model.api;
        output.provider = model.provider;
        output.model = model.id;
        ClassifierOptions opts = options == null ? new ClassifierOptions() : options;
        try {
            ObjectNode body = Json.MAPPER.createObjectNode();
            body.put("model", model.id);
            body.set("input", wireInput(context));
            ArrayNode questions = body.putArray("questions");
            for (Map.Entry<String, Map<String, Object>> entry : context.questions.entrySet()) {
                questions.add(wireQuestion(entry.getKey(), entry.getValue()));
            }
            JsonNode response = ClassifierSupport.post(model.baseUrl.replaceAll("/+$", "") + "/decisions", body, model, opts);
            if (!response.isObject()) throw new IllegalStateException(LABEL + " returned an unexpected response");
            output.usage = ClassifierSupport.parseSnakeUsage(response.get("usage"), model);
            output.answers = parseAnswers(response.get("answers"), context);
            return output;
        } catch (Exception e) {
            output.answers.clear();
            output.stopReason = opts.signal != null && opts.signal.isCancelled() ? "aborted" : "error";
            output.errorMessage = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            return output;
        }
    }

    private static JsonNode wireInput(ClassifierContext context) {
        String state = Json.stringify(context.state);
        java.util.List<Content.ImageContent> images = context.images == null ? java.util.List.of() : context.images;
        if (images.isEmpty()) return Json.MAPPER.getNodeFactory().textNode(state);
        if (images.size() > MAX_IMAGES) {
            throw new IllegalStateException(LABEL + " accepts at most " + MAX_IMAGES + " images, got " + images.size());
        }
        ArrayNode messages = Json.MAPPER.createArrayNode();
        ObjectNode message = messages.addObject();
        message.put("role", "user");
        ArrayNode content = message.putArray("content");
        content.addObject().put("type", "input_text").put("text", state);
        for (Content.ImageContent image : images) {
            content.addObject().put("type", "input_image")
                    .put("image_url", "data:" + image.mimeType + ";base64," + image.data);
        }
        return messages;
    }

    @SuppressWarnings("unchecked")
    private static ObjectNode wireQuestion(String name, Map<String, Object> question) {
        ObjectNode node = Json.MAPPER.createObjectNode();
        String type = String.valueOf(question.get("type"));
        String instructions = question.get("instructions") == null ? "" : String.valueOf(question.get("instructions"));
        if ("choice".equals(type)) {
            node.put("type", "choice");
            node.put("name", name);
            node.put("instructions", instructions);
            ArrayNode choices = node.putArray("choices");
            Object criteria = question.get("criteria");
            if (criteria instanceof Map<?, ?> map) {
                for (Map.Entry<?, ?> entry : map.entrySet()) {
                    ObjectNode choice = choices.addObject();
                    choice.put("value", String.valueOf(entry.getKey()));
                    if (entry.getValue() != null && !String.valueOf(entry.getValue()).isEmpty()) {
                        choice.put("description", String.valueOf(entry.getValue()));
                    }
                }
            }
            return node;
        }
        if ("score".equals(type)) {
            node.put("type", "score");
            node.put("name", name);
            node.put("instructions", instructions);
            ArrayNode levels = node.putArray("levels");
            Object criteria = question.get("criteria");
            if (criteria instanceof java.util.List<?> list) {
                for (Object label : list) levels.addObject().put("label", String.valueOf(label));
            }
            return node;
        }
        Object criteria = question.get("criteria");
        StringBuilder text = new StringBuilder(instructions);
        if (criteria instanceof Map<?, ?> map) {
            Object t = map.get("true");
            Object f = map.get("false");
            if (t != null && !String.valueOf(t).isEmpty() || f != null && !String.valueOf(f).isEmpty()) {
                text.append("\n\n");
                if (t != null && !String.valueOf(t).isEmpty()) text.append("True means: ").append(t);
                if (f != null && !String.valueOf(f).isEmpty()) {
                    if (t != null && !String.valueOf(t).isEmpty()) text.append("\n");
                    text.append("False means: ").append(f);
                }
            }
        }
        node.put("type", "predicate");
        node.put("name", name);
        node.put("instructions", text.toString());
        return node;
    }

    private static Map<String, Object> parseAnswers(JsonNode value, ClassifierContext context) {
        if (value == null || !value.isArray()) throw new IllegalStateException(LABEL + " returned an unexpected response");
        Map<String, JsonNode> byName = new LinkedHashMap<>();
        for (JsonNode answer : value) {
            String name = ClassifierSupport.stringOf(answer, "name");
            if (name != null) byName.put(name, answer);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<String, Map<String, Object>> entry : context.questions.entrySet()) {
            String id = entry.getKey();
            JsonNode answer = byName.get(id);
            if (answer == null) throw new IllegalStateException(LABEL + " did not return an answer for " + id);
            out.put(id, parseAnswer(id, entry.getValue(), answer));
        }
        return out;
    }

    private static Map<String, Object> parseAnswer(String id, Map<String, Object> question, JsonNode answer) {
        String type = String.valueOf(question.get("type"));
        Map<String, Object> result = new LinkedHashMap<>();
        if ("refusal".equals(answer.path("type").asText())) {
            throw new IllegalStateException(LABEL + " refused to answer " + id);
        }
        if ("choice".equals(type)) {
            String choice = ClassifierSupport.stringOf(answer, "choice");
            if (!"choice".equals(answer.path("type").asText()) || choice == null) {
                throw new IllegalStateException(LABEL + " did not return a choice answer for " + id);
            }
            result.put("type", "choice");
            result.put("choice", choice);
            JsonNode probs = answer.get("probabilities");
            if (probs == null || !probs.isArray()) throw new IllegalStateException(LABEL + " returned invalid probabilities for " + id);
            Map<String, Object> probabilities = new LinkedHashMap<>();
            for (JsonNode entry : probs) {
                String value = ClassifierSupport.stringOf(entry, "value");
                if (value == null) throw new IllegalStateException(LABEL + " returned invalid probabilities for " + id);
                probabilities.put(value, ClassifierSupport.requiredNumber(entry.get("probability"), "probability for " + id + "." + value));
            }
            result.put("probabilities", probabilities);
            result.put("confidence", ClassifierSupport.requiredNumber(answer.get("confidence"), "confidence for " + id));
            return result;
        }
        if ("score".equals(type)) {
            if (!"score".equals(answer.path("type").asText())) {
                throw new IllegalStateException(LABEL + " did not return a score answer for " + id);
            }
            result.put("type", "score");
            result.put("score", ClassifierSupport.requiredNumber(answer.get("score"), "score for " + id));
            result.put("confidence", ClassifierSupport.requiredNumber(answer.get("confidence"), "confidence for " + id));
            return result;
        }
        if (!"predicate".equals(answer.path("type").asText())) {
            throw new IllegalStateException(LABEL + " did not return a predicate answer for " + id);
        }
        result.put("type", "bool");
        result.put("probability", ClassifierSupport.requiredNumber(answer.get("probability"), "probability for " + id));
        return result;
    }
}
