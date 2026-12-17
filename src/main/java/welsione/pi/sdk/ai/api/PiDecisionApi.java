package welsione.pi.sdk.ai.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import welsione.pi.sdk.ai.ClassifierApi;
import welsione.pi.sdk.ai.ClassifierContext;
import welsione.pi.sdk.ai.ClassifierOptions;
import welsione.pi.sdk.ai.ClassifierResult;
import welsione.pi.sdk.ai.Model;
import welsione.pi.sdk.util.Json;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/** pi-decision: {@code POST <baseUrl>/decision} with pi's canonical decision protocol. */
public final class PiDecisionApi implements ClassifierApi {
    private static final String LABEL = "Pi Decision";

    @Override
    public ClassifierResult classify(Model model, ClassifierContext context, ClassifierOptions options) {
        ClassifierResult output = new ClassifierResult();
        output.api = model.api;
        output.provider = model.provider;
        output.model = model.id;
        ClassifierOptions opts = options == null ? new ClassifierOptions() : options;
        try {
            int imageCount = context.images == null ? 0 : context.images.size();
            if (imageCount > 0 && (model.input == null || !model.input.contains("image"))) {
                throw new IllegalStateException(LABEL + " model " + model.id + " does not support image input");
            }
            ObjectNode body = Json.MAPPER.createObjectNode();
            body.put("model", model.id);
            ObjectNode ctx = body.putObject("context");
            if (context.state != null) ctx.set("state", Json.MAPPER.valueToTree(context.state));
            if (imageCount > 0) ctx.set("images", Json.MAPPER.valueToTree(context.images));
            ctx.set("questions", Json.MAPPER.valueToTree(context.questions));
            if (opts.sessionId != null) body.putObject("options").put("sessionId", opts.sessionId);
            JsonNode response = ClassifierSupport.post(model.baseUrl.replaceAll("/+$", "") + "/decision", body, model, opts);
            if (!response.isObject()) throw new IllegalStateException(LABEL + " returned an unexpected response");
            String responseId = ClassifierSupport.stringOf(response, "responseId");
            if (responseId != null && !responseId.isEmpty()) output.responseId = responseId;
            output.usage = ClassifierSupport.parsePiUsage(response.get("usage"), model);
            output.answers = parseAnswers(response.get("answers"), context);
            return output;
        } catch (Exception e) {
            output.answers.clear();
            output.stopReason = opts.signal != null && opts.signal.isCancelled() ? "aborted" : "error";
            output.errorMessage = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            return output;
        }
    }

    private static Map<String, Object> parseAnswers(JsonNode answers, ClassifierContext context) {
        if (answers == null || !answers.isObject()) throw new IllegalStateException(LABEL + " returned an unexpected response");
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<String, Map<String, Object>> q : context.questions.entrySet()) {
            String id = q.getKey();
            if (!answers.has(id)) throw new IllegalStateException(LABEL + " did not return an answer for " + id);
            out.put(id, parseAnswer(id, q.getValue(), answers.get(id)));
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> parseAnswer(String id, Map<String, Object> question, JsonNode answer) {
        if (answer == null || !answer.isObject()) throw new IllegalStateException(LABEL + " returned an invalid answer for " + id);
        String type = String.valueOf(question.get("type"));
        Map<String, Object> result = new LinkedHashMap<>();
        if ("choice".equals(type)) {
            String choice = ClassifierSupport.stringOf(answer, "choice");
            if (!"choice".equals(answer.path("type").asText()) || choice == null) {
                throw new IllegalStateException(LABEL + " did not return a choice answer for " + id);
            }
            Object criteria = question.get("criteria");
            if (criteria instanceof Map<?, ?> map && !map.containsKey(choice)) {
                throw new IllegalStateException(LABEL + " returned unknown choice \"" + choice + "\" for " + id);
            }
            result.put("type", "choice");
            result.put("choice", choice);
            result.put("probabilities", ClassifierSupport.parseProbabilities(answer.get("probabilities"), id));
            result.put("confidence", ClassifierSupport.unitInterval(answer.get("confidence"), "confidence for " + id));
            return result;
        }
        if ("score".equals(type)) {
            if (!"score".equals(answer.path("type").asText())) {
                throw new IllegalStateException(LABEL + " did not return a score answer for " + id);
            }
            double score = ClassifierSupport.requiredNumber(answer.get("score"), "score for " + id);
            Object criteria = question.get("criteria");
            int criteriaSize = criteria instanceof java.util.List<?> list ? list.size() : 0;
            if (score < 0 || score > Math.max(0, criteriaSize - 1)) {
                throw new IllegalStateException(LABEL + " returned out-of-range score for " + id + ": " + score);
            }
            result.put("type", "score");
            result.put("score", score);
            result.put("confidence", ClassifierSupport.unitInterval(answer.get("confidence"), "confidence for " + id));
            return result;
        }
        if (!"bool".equals(answer.path("type").asText())) {
            throw new IllegalStateException(LABEL + " did not return a bool answer for " + id);
        }
        result.put("type", "bool");
        result.put("probability", ClassifierSupport.unitInterval(answer.get("probability"), "probability for " + id));
        return result;
    }
}
