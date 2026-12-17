package welsione.pi.sdk.ai;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** Loopback HTTP callback server used by OAuth browser login flows (pi's callback-server.ts). */
public final class OAuthCallbackServer implements AutoCloseable {

    private final HttpServer server;
    private final CompletableFuture<Map<String, String>> callback = new CompletableFuture<>();
    private final String path;

    private OAuthCallbackServer(HttpServer server, String path) {
        this.server = server;
        this.path = path;
    }

    /** Start a loopback server on the preferred port, falling back to an ephemeral port. */
    public static OAuthCallbackServer start(String host, int preferredPort, String path) throws IOException {
        HttpServer httpServer;
        try {
            httpServer = HttpServer.create(new InetSocketAddress(host, preferredPort), 0);
        } catch (IOException e) {
            httpServer = HttpServer.create(new InetSocketAddress(host, 0), 0);
        }
        OAuthCallbackServer result = new OAuthCallbackServer(httpServer, path);
        httpServer.createContext(path, result::handle);
        httpServer.start();
        return result;
    }

    private void handle(HttpExchange exchange) throws IOException {
        Map<String, String> query = parseQuery(exchange.getRequestURI().getRawQuery());
        byte[] body = ("<!DOCTYPE html><html><body><h1>Login complete</h1>"
                + "<p>You may close this window and return to the terminal.</p></body></html>")
                .getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
        exchange.sendResponseHeaders(200, body.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(body);
        }
        callback.complete(query);
    }

    private static Map<String, String> parseQuery(String query) {
        Map<String, String> result = new LinkedHashMap<>();
        if (query == null || query.isEmpty()) {
            return result;
        }
        for (String pair : query.split("&")) {
            String[] parts = pair.split("=", 2);
            String key = URLDecoder.decode(parts[0], StandardCharsets.UTF_8);
            String value = parts.length > 1 ? URLDecoder.decode(parts[1], StandardCharsets.UTF_8) : "";
            result.put(key, value);
        }
        return result;
    }

    public int port() {
        return server.getAddress().getPort();
    }

    public String callbackUrl() {
        return "http://localhost:" + port() + path;
    }

    public Map<String, String> await(long timeoutMs) throws IOException {
        try {
            return callback.get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (java.util.concurrent.TimeoutException e) {
            throw new IOException("OAuth callback timed out after " + timeoutMs + "ms", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted waiting for OAuth callback", e);
        } catch (java.util.concurrent.ExecutionException e) {
            throw new IOException("OAuth callback failed", e.getCause());
        }
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
