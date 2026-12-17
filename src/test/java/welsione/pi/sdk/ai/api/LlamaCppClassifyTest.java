package welsione.pi.sdk.ai.api;

import com.sun.net.httpserver.HttpServer;
import welsione.pi.sdk.ai.ClassifierApis;
import welsione.pi.sdk.ai.ClassifierContext;
import welsione.pi.sdk.ai.ClassifierOptions;
import welsione.pi.sdk.ai.ClassifierResult;
import welsione.pi.sdk.ai.Model;
import welsione.pi.sdk.util.Json;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class LlamaCppClassifyTest {
    private HttpServer server;
    private String baseUrl;

    @BeforeEach
    void setUp() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            var request = Json.parse(body);
            String response;
            if (path.endsWith("/tokenize")) {
                String content = request.path("content").asText();
                String tokens;
                if (content.equals("\n")) tokens = "10";
                else if (content.equals("\nA")) tokens = "10,101";
                else if (content.equals("\nB")) tokens = "10,102";
                else if (content.equals("\nYes")) tokens = "10,201";
                else if (content.equals("\nNo")) tokens = "10,202";
                else tokens = "999";
                response = "{\"tokens\":[" + tokens + "]}";
            } else if (path.endsWith("/apply-template")) {
                String content = request.path("messages").path(1).path("content").asText();
                String prompt = "<|im_start|>system\n...<|im_end|>\n<|im_start|>user\n"
                        + content + "<|im_end|>\n<|im_start|>assistant\n";
                response = "{\"prompt\":" + Json.stringify(prompt) + "}";
            } else if (path.endsWith("/completion")) {
                String prompt = request.path("prompt").asText();
                if (prompt.contains("Answer Yes or No.")) {
                    response = "{\"completion_probabilities\":[{\"top_logprobs\":["
                            + "{\"id\":201,\"logprob\":-0.1},{\"id\":202,\"logprob\":-1.2}]}]}";
                } else {
                    response = "{\"completion_probabilities\":[{\"top_logprobs\":["
                            + "{\"id\":101,\"logprob\":-0.2},{\"id\":102,\"logprob\":-1.5}]}]}";
                }
            } else {
                response = "{}";
            }
            byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    @Test
    void rootAndProbabilityHelpers() {
        assertEquals("http://127.0.0.1:9931", LlamaCppClassifyApi.llamaServerRoot("http://127.0.0.1:9931/v1/"));
        List<Double> probabilities = LlamaCppClassifyApi.labelProbabilities(List.of(-0.2, -1.5), 1.0);
        assertEquals(1.0, probabilities.get(0) + probabilities.get(1), 1e-9);
        assertTrue(probabilities.get(0) > probabilities.get(1));
        assertEquals((2 * probabilities.get(0) - 1), LlamaCppClassifyApi.peakConfidence(probabilities), 1e-9);
        List<Double> equal = LlamaCppClassifyApi.labelProbabilities(List.of(0.0, 0.0), 1.0);
        assertEquals(0.0, LlamaCppClassifyApi.peakConfidence(equal), 1e-9);
        Map<String, Object> bool = LlamaCppClassifyApi.answerFromProbabilities(
                Map.of("type", "bool"), List.of("true", "false"), List.of(0.7, 0.3));
        assertEquals(0.7, bool.get("probability"));
        Map<String, Object> score = LlamaCppClassifyApi.answerFromProbabilities(
                Map.of("type", "score"), List.of("0", "1", "2"), List.of(0.5, 0.3, 0.2));
        assertEquals("score", score.get("type"));
        assertEquals(0.7, (double) score.get("score"), 1e-9);
        assertNotNull(ClassifierApis.get("llama-cpp-classify"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void classifiesChoiceAndBoolViaLogprobs() {
        Model model = new Model();
        model.id = "local-chat";
        model.provider = "llama.cpp";
        model.api = "llama-cpp-classify";
        model.baseUrl = baseUrl + "/v1";
        ClassifierContext context = new ClassifierContext();
        context.state = Map.of("text", "hello");
        Map<String, Map<String, Object>> questions = new LinkedHashMap<>();
        Map<String, Object> choice = new LinkedHashMap<>();
        choice.put("type", "choice");
        choice.put("instructions", "pick one");
        Map<String, Object> criteria = new LinkedHashMap<>();
        criteria.put("A", "alpha");
        criteria.put("B", "beta");
        choice.put("criteria", criteria);
        questions.put("q1", choice);
        Map<String, Object> bool = new LinkedHashMap<>();
        bool.put("type", "bool");
        bool.put("instructions", "is it?");
        bool.put("criteria", Map.of("true", "yes", "false", "no"));
        questions.put("q2", bool);
        context.questions = questions;
        ClassifierOptions options = new ClassifierOptions();
        options.apiKey = "k";
        options.temperature = 1.0;
        ClassifierResult result = new LlamaCppClassifyApi().classify(model, context, options);
        assertEquals("stop", result.stopReason, result.errorMessage);
        Map<String, Object> q1 = (Map<String, Object>) result.answers.get("q1");
        assertEquals("choice", q1.get("type"));
        assertEquals("A", q1.get("choice"));
        Map<String, Object> probs = (Map<String, Object>) q1.get("probabilities");
        assertTrue((double) probs.get("A") > (double) probs.get("B"));
        assertTrue((double) q1.get("confidence") > 0);
        Map<String, Object> q2 = (Map<String, Object>) result.answers.get("q2");
        assertEquals("bool", q2.get("type"));
        assertTrue((double) q2.get("probability") > 0.5);
        // Image input is rejected.
        context.images = List.of(new welsione.pi.sdk.ai.Content.ImageContent("NQ==", "image/png"));
        ClassifierResult rejected = new LlamaCppClassifyApi().classify(model, context, options);
        assertEquals("error", rejected.stopReason);
        assertTrue(rejected.errorMessage.contains("does not support image input"));
    }

    @Test
    void malformedQuestionValidationAndErrorResult() {
        Model model = new Model();
        model.id = "m";
        model.provider = "llama.cpp";
        model.api = "llama-cpp-classify";
        model.baseUrl = baseUrl;
        ClassifierContext ctx = new ClassifierContext();
        ctx.state = "s";
        Map<String, Object> bad = new LinkedHashMap<>();
        bad.put("type", "choice");
        bad.put("instructions", "choose");
        bad.put("criteria", Map.of("ONLY", "one"));
        ctx.questions = new LinkedHashMap<>(Map.of("q", bad));
        ClassifierOptions opts = new ClassifierOptions();
        opts.apiKey = "k";
        opts.temperature = 0.0;
        ClassifierResult result = new LlamaCppClassifyApi().classify(model, ctx, opts);
        assertEquals("error", result.stopReason);
        assertTrue(result.answers.isEmpty());
        assertNotNull(result.errorMessage);
    }
}
