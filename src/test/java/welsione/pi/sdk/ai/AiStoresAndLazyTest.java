package welsione.pi.sdk.ai;

import welsione.pi.sdk.util.Json;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class AiStoresAndLazyTest {
    @Test
    void stringEnumSchema() {
        var schema = StringEnum.of(List.of("a", "b"), "Option", "a");
        assertEquals("string", schema.path("type").asText());
        assertEquals(2, schema.path("enum").size());
        assertEquals("b", schema.path("enum").get(1).asText());
        assertEquals("Option", schema.path("description").asText());
        assertEquals("a", schema.path("default").asText());
        var plain = StringEnum.of(List.of("x"));
        assertFalse(plain.has("description"));
    }

    @Test
    void inMemoryStores() {
        InMemoryCredentialStore credentials = new InMemoryCredentialStore();
        assertNull(credentials.read("p"));
        credentials.modify("p", current -> Map.of("type", "api_key", "key", "k1"));
        assertEquals("k1", credentials.read("p").get("key"));
        assertEquals(List.of(new InMemoryCredentialStore.CredentialInfo("p", "api_key")), credentials.list());
        credentials.modify("p", current -> {
            assertEquals("k1", current.get("key"));
            return Map.of("type", "oauth", "access", "a");
        });
        assertEquals("oauth", credentials.read("p").get("type"));
        credentials.delete("p");
        assertNull(credentials.read("p"));
        assertTrue(credentials.list().isEmpty());

        InMemoryModelsStore models = new InMemoryModelsStore();
        assertNull(models.read("p"));
        models.write("p", Map.of("models", List.of(Map.of("id", "m1"))));
        Object read = models.read("p");
        assertTrue(read instanceof Map<?, ?>);
        Map<?, ?> map = (Map<?, ?>) read;
        ((java.util.Map<String, Object>) models.read("p")).put("mutated", true);
        assertFalse(((Map<?, ?>) models.read("p")).containsKey("mutated"));
        models.delete("p");
        assertNull(models.read("p"));
    }

    @Test
    void lazyStreamAndAuthContext(@TempDir Path dir) throws Exception {
        Model empty = new Model();
        empty.id = "m";
        empty.provider = "p";
        empty.api = "a";
        AssistantMessageEventStream success = Lazy.lazyStream(empty, () -> {
            AssistantMessageEventStream inner = new AssistantMessageEventStream();
            Message.AssistantMessage msg = new Message.AssistantMessage("a", "p", "m", 1L);
            msg.content = List.of(new Content.TextContent("lazy ok"));
            msg.stopReason = StopReason.STOP;
            inner.push(new AssistantMessageEvent.Start(msg));
            inner.push(new AssistantMessageEvent.Done(StopReason.STOP, msg));
            inner.end(msg);
            return inner;
        });
        Message.AssistantMessage result = success.awaitResult();
        assertEquals("lazy ok", ((Content.TextContent) result.content.get(0)).text);
        AssistantMessageEventStream failure = Lazy.lazyStream(empty, () -> { throw new IllegalStateException("setup boom"); });
        Message.AssistantMessage failed = failure.awaitResult();
        assertEquals(StopReason.ERROR, failed.stopReason);
        assertTrue(failed.errorMessage.contains("setup boom"));
        AssistantMessageEventStream aborted = Lazy.lazyStream(empty, () -> null,
                welsione.pi.sdk.util.CancellationToken.cancelled("stop"));
        assertEquals(StopReason.ABORTED, aborted.awaitResult().stopReason);

        java.util.concurrent.atomic.AtomicInteger loads = new java.util.concurrent.atomic.AtomicInteger();
        ProviderStreams lazy = Lazy.lazyApi(() -> {
            loads.incrementAndGet();
            return new ProviderStreams((m, c, o) -> {
                AssistantMessageEventStream inner = new AssistantMessageEventStream();
                Message.AssistantMessage msg = new Message.AssistantMessage(m.api, m.provider, m.id, 1L);
                msg.content = List.of(new Content.TextContent("lazy api"));
                msg.stopReason = StopReason.STOP;
                inner.push(new AssistantMessageEvent.Done(StopReason.STOP, msg));
                inner.end(msg);
                return inner;
            });
        });
        assertEquals(0, loads.get());
        Message.AssistantMessage lazyResult = lazy.streamSimple.stream(empty, List.of(), null).awaitResult();
        assertEquals("lazy api", ((Content.TextContent) lazyResult.content.get(0)).text);
        assertEquals(1, loads.get());

        ProviderAuthContext ctx = ProviderAuthContext.defaultContext();
        assertNotNull(ctx.env("PATH"));
        assertNull(ctx.env("PI_DEFINITELY_MISSING_ENV_XYZ"));
        Path file = dir.resolve("exists.txt");
        java.nio.file.Files.writeString(file, "x");
        assertTrue(ctx.fileExists(file.toString()));
        assertFalse(ctx.fileExists(dir.resolve("missing.txt").toString()));
    }
}
