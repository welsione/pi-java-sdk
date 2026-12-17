package welsione.pi.sdk.ai.api;

import com.sun.net.httpserver.HttpServer;
import welsione.pi.sdk.ai.ClassifierApis;
import welsione.pi.sdk.ai.ClassifierContext;
import welsione.pi.sdk.ai.ClassifierOptions;
import welsione.pi.sdk.ai.ClassifierResult;
import welsione.pi.sdk.ai.Content;
import welsione.pi.sdk.ai.Model;
import welsione.pi.sdk.ai.Models;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class ClassifierApisTest {
    private HttpServer server;
    private String baseUrl;
    private final AtomicReference<String> requestPath = new AtomicReference<>();
    private final AtomicReference<String> requestBody = new AtomicReference<>();

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            requestPath.set(path + "|" + exchange.getRequestHeaders().getFirst("TypeSafe-Danger-Zone-Images"));
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            requestBody.set(body);
            String response;
            if (path.endsWith("/decision")) {
                response = "{\"responseId\":\"dec_1\",\"answers\":{"
                        + "\"q1\":{\"type\":\"choice\",\"choice\":\"A\",\"probabilities\":{\"A\":0.9,\"B\":0.1},\"confidence\":0.8},"
                        + "\"q2\":{\"type\":\"score\",\"score\":1,\"confidence\":0.7},"
                        + "\"q3\":{\"type\":\"bool\",\"probability\":0.6}},"
                        + "\"usage\":{\"input\":10,\"output\":2,\"cacheRead\":1,\"cacheWrite\":0,\"totalTokens\":12}}";
            } else if (path.endsWith("/decisions")) {
                response = "{\"answers\":["
                        + "{\"type\":\"choice\",\"name\":\"q1\",\"choice\":\"A\",\"probabilities\":[{\"value\":\"A\",\"probability\":0.9},{\"value\":\"B\",\"probability\":0.1}],\"confidence\":0.8},"
                        + "{\"type\":\"score\",\"name\":\"q2\",\"score\":1,\"confidence\":0.7},"
                        + "{\"type\":\"predicate\",\"name\":\"q3\",\"probability\":0.6}],"
                        + "\"usage\":{\"input_tokens\":8,\"output_tokens\":4,\"input_tokens_details\":{\"cached_tokens\":2,\"cache_write_tokens\":1}}}";
            } else if (path.endsWith("/systemone")) {
                response = "{\"id\":\"ts_1\",\"answers\":{\"q3\":{\"type\":\"noul\",\"noul\":0.75}},"
                        + "\"usage\":{\"input_tokens\":6,\"output_tokens\":2}}";
            } else {
                response = "{\"success\":true,\"result\":{\"state\":\"Completed\",\"result\":{\"answers\":{"
                        + "\"q1\":{\"type\":\"choice\",\"choice\":\"B\",\"probabilities\":{\"A\":0.2,\"B\":0.8},\"confidence\":0.9}},"
                        + "\"usage\":{\"input_tokens\":5,\"output_tokens\":1}}}}";
            }
            byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    private Model model(String api) {
        Model model = new Model();
        model.id = "test-classifier";
        model.provider = "test";
        model.api = api;
        model.baseUrl = baseUrl;
        model.input = List.of("text", "image");
        model.output = List.of("text");
        return model;
    }

    private ClassifierContext context() {
        ClassifierContext ctx = new ClassifierContext();
        ctx.state = Map.of("text", "hello");
        Map<String, Map<String, Object>> questions = new LinkedHashMap<>();
        Map<String, Object> choice = new LinkedHashMap<>();
        choice.put("type", "choice");
        choice.put("instructions", "pick one");
        choice.put("criteria", new LinkedHashMap<>(Map.of("A", "alpha", "B", "beta")));
        questions.put("q1", choice);
        Map<String, Object> score = new LinkedHashMap<>();
        score.put("type", "score");
        score.put("instructions", "rate");
        score.put("criteria", List.of("low", "high"));
        questions.put("q2", score);
        Map<String, Object> bool = new LinkedHashMap<>();
        bool.put("type", "bool");
        bool.put("instructions", "is it?");
        bool.put("criteria", Map.of("true", "yes", "false", "no"));
        questions.put("q3", bool);
        ctx.questions = questions;
        return ctx;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> answer(ClassifierResult result, String id) {
        return (Map<String, Object>) result.answers.get(id);
    }

    @Test
    void registryHasAllClassifierApisAndCatalog() {
        assertNotNull(ClassifierApis.get("pi-decision"));
        assertNotNull(ClassifierApis.get("openai-decisions"));
        assertNotNull(ClassifierApis.get("typesafe-system-one"));
        assertNotNull(ClassifierApis.get("cloudflare-workers-ai-system-one"));
        assertNotNull(Models.getClassifierModel("openai", "gpt-6-luna"));
        assertEquals(104, Models.getAllClassifierModels().size());
    }

    @Test
    void piDecisionClassifiesWithValidation() {
        ClassifierOptions options = new ClassifierOptions();
        options.apiKey = "k";
        options.sessionId = "s1";
        ClassifierResult result = new PiDecisionApi().classify(model("pi-decision"), context(), options);
        assertEquals("stop", result.stopReason, result.errorMessage);
        assertEquals("dec_1", result.responseId);
        assertEquals("A", answer(result, "q1").get("choice"));
        assertEquals(0.9, ((Map<String, Object>) answer(result, "q1").get("probabilities")).get("A"));
        assertEquals(0.8, answer(result, "q1").get("confidence"));
        assertEquals(1.0, answer(result, "q2").get("score"));
        assertEquals(0.6, answer(result, "q3").get("probability"));
        assertEquals(10, result.usage.input);
        assertEquals(1, result.usage.cacheRead);
        assertEquals(12, result.usage.totalTokens);
        assertTrue(requestPath.get().startsWith("/v1/decision|"));
        assertTrue(requestBody.get().contains("\"sessionId\":\"s1\""));
    }

    @Test
    void openAiDecisionsMapsQuestionsAndAnswers() {
        ClassifierOptions options = new ClassifierOptions();
        options.apiKey = "k";
        ClassifierResult result = new OpenAiDecisionsApi().classify(model("openai-decisions"), context(), options);
        assertEquals("stop", result.stopReason, result.errorMessage);
        assertEquals("A", answer(result, "q1").get("choice"));
        assertEquals(1.0, answer(result, "q2").get("score"));
        assertEquals(0.6, answer(result, "q3").get("probability"));
        assertEquals(8 - 2 - 1, result.usage.input);
        assertEquals(2, result.usage.cacheRead);
        assertEquals(1, result.usage.cacheWrite);
        assertEquals(12, result.usage.totalTokens);
        assertTrue(requestPath.get().startsWith("/v1/decisions|"));
        assertTrue(requestBody.get().contains("\"type\":\"predicate\""));
        assertTrue(requestBody.get().contains("True means: yes"));
    }

    @Test
    void systemOneTypesafeWithImageAssetsAndHeader() {
        ClassifierContext ctx = new ClassifierContext();
        ctx.state = "hello";
        ctx.images = List.of(new Content.ImageContent("NQ==", "image/png"));
        Map<String, Object> bool = new LinkedHashMap<>();
        bool.put("type", "bool");
        bool.put("instructions", "is it?");
        bool.put("criteria", Map.of("true", "yes", "false", "no"));
        ctx.questions = new LinkedHashMap<>(Map.of("q3", bool));
        ClassifierOptions options = new ClassifierOptions();
        options.apiKey = "k";
        ClassifierResult result = new TypesafeSystemOneApi().classify(model("typesafe-system-one"), ctx, options);
        assertEquals("stop", result.stopReason, result.errorMessage);
        assertEquals("ts_1", result.responseId);
        assertEquals(0.75, answer(result, "q3").get("probability"));
        assertTrue(requestPath.get().startsWith("/v1/systemone|true"));
        assertTrue(requestBody.get().contains("\"type\":\"noul\""));
        assertTrue(requestBody.get().contains("\"assets\""));
        assertTrue(requestBody.get().contains("<image-1>"));
    }

    @Test
    void systemOneCloudflareUnwrapsNestedResult() {
        ClassifierContext ctx = new ClassifierContext();
        ctx.state = Map.of("x", 1);
        Map<String, Object> choice = new LinkedHashMap<>();
        choice.put("type", "choice");
        choice.put("instructions", "pick");
        choice.put("criteria", new LinkedHashMap<>(Map.of("A", "a", "B", "b")));
        ctx.questions = new LinkedHashMap<>(Map.of("q1", choice));
        ClassifierOptions options = new ClassifierOptions();
        options.apiKey = "k";
        ClassifierResult result = new CloudflareWorkersAiSystemOneApi().classify(
                model("cloudflare-workers-ai-system-one"), ctx, options);
        assertEquals("stop", result.stopReason, result.errorMessage);
        assertEquals("B", answer(result, "q1").get("choice"));
        assertEquals(5, result.usage.input);
        assertEquals(1, result.usage.output);
        assertTrue(requestPath.get().startsWith("/v1/run|"));
        assertTrue(requestBody.get().contains("\"input\""));
        assertTrue(requestBody.get().contains("\"model\":\"test-classifier\""));
    }
}
