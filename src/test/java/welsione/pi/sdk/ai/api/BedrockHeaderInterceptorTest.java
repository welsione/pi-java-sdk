package welsione.pi.sdk.ai.api;

import welsione.pi.sdk.ai.Model;
import welsione.pi.sdk.ai.StreamOptions;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.core.interceptor.Context;
import software.amazon.awssdk.core.interceptor.ExecutionAttributes;
import software.amazon.awssdk.core.interceptor.ExecutionInterceptor;
import software.amazon.awssdk.http.SdkHttpMethod;
import software.amazon.awssdk.http.SdkHttpRequest;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class BedrockHeaderInterceptorTest {
    @Test
    void injectsCustomHeadersAndDropsDeletedReservedIgnored() {
        Model model = new Model("id", "n", "bedrock-converse-stream", "amazon-bedrock",
                "https://bedrock-runtime.us-east-1.amazonaws.com");
        model.headers = new LinkedHashMap<>(Map.of("X-Model", "model", "X-Amz-Reserved", "bad", "Host", "evil"));
        Map<String, String> optionHeaders = new LinkedHashMap<>();
        optionHeaders.put("X-Opt", "opt");
        optionHeaders.put("X-Amz-Bad", "no");
        optionHeaders.put("X-Drop", "remove-me");
        StreamOptions options = StreamOptions.builder().headers(optionHeaders).build();
        options.transformHeaders = headers -> {
            Map<String, String> out = new LinkedHashMap<>(headers);
            out.put("X-Hook", "hook");
            out.put("X-Opt", null);
            out.put("X-Drop", null);
            return out;
        };
        ExecutionInterceptor interceptor = BedrockConverseStreamApi.headerInterceptor(model, options);
        SdkHttpRequest request = SdkHttpRequest.builder()
                .uri(URI.create("https://bedrock-runtime.us-east-1.amazonaws.com/model/x/converse-stream"))
                .method(SdkHttpMethod.POST)
                .putHeader("Host", "real-host")
                .putHeader("X-Amz-Date", "signed")
                .putHeader("X-Drop", "remove-me")
                .build();
        Context.ModifyHttpRequest modifyContext = new Context.ModifyHttpRequest() {
            @Override public software.amazon.awssdk.core.SdkRequest request() { return null; }
            @Override public SdkHttpRequest httpRequest() { return request; }
            @Override public java.util.Optional<software.amazon.awssdk.core.sync.RequestBody> requestBody() {
                return java.util.Optional.empty();
            }
            @Override public java.util.Optional<software.amazon.awssdk.core.async.AsyncRequestBody> asyncRequestBody() {
                return java.util.Optional.empty();
            }
        };
        SdkHttpRequest result = interceptor.modifyHttpRequest(modifyContext, new ExecutionAttributes());
        assertEquals("real-host", result.firstMatchingHeader("Host").orElse(null));
        assertEquals("signed", result.firstMatchingHeader("X-Amz-Date").orElse(null));
        assertNull(result.firstMatchingHeader("X-Amz-Reserved").orElse(null));
        assertNull(result.firstMatchingHeader("X-Amz-Bad").orElse(null));
        assertEquals("model", result.firstMatchingHeader("X-Model").orElse(null));
        assertEquals("hook", result.firstMatchingHeader("X-Hook").orElse(null));
        assertNull(result.firstMatchingHeader("X-Opt").orElse(null));
        assertNull(result.firstMatchingHeader("X-Drop").orElse(null));
    }
}
