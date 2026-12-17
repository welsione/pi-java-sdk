package welsione.pi.sdk.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import welsione.pi.sdk.ai.Content;
import welsione.pi.sdk.ai.PiHttp;
import welsione.pi.sdk.util.Json;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * MCP client over Streamable HTTP (JSON or SSE responses), ported from pi's MCP extension
 * transport behavior. Uses the shared OkHttp client; retains the {@code Mcp-Session-Id}.
 */
public final class HttpMcpClient implements McpClient {

    private final McpConfig.ServerConfig config;
    private final OkHttpClient client;
    private final AtomicInteger nextId = new AtomicInteger(1);
    private String sessionId;

    public HttpMcpClient(McpConfig.ServerConfig config) {
        this.config = config;
        this.client = PiHttp.client().newBuilder()
                .callTimeout(60, TimeUnit.SECONDS)
                .readTimeout(60, TimeUnit.SECONDS)
                .build();
    }

    @Override
    public void initialize() throws IOException {
        ObjectNode params = Json.MAPPER.createObjectNode();
        params.put("protocolVersion", "2025-03-26");
        params.putObject("capabilities");
        ObjectNode clientInfo = params.putObject("clientInfo");
        clientInfo.put("name", "pi-java-sdk");
        clientInfo.put("version", "0.1.0");
        request("initialize", params);
        notification("notifications/initialized", null);
    }

    @Override
    public List<McpTool> listTools() throws IOException {
        List<McpTool> tools = new ArrayList<>();
        String cursor = null;
        do {
            ObjectNode params = Json.MAPPER.createObjectNode();
            if (cursor != null) {
                params.put("cursor", cursor);
            }
            JsonNode result = request("tools/list", params);
            JsonNode toolsNode = result.path("tools");
            if (toolsNode.isArray()) {
                for (JsonNode tool : toolsNode) {
                    tools.add(new McpTool(tool.path("name").asText(""), tool.path("description").asText(""),
                            tool.has("inputSchema") ? tool.get("inputSchema") : Json.MAPPER.createObjectNode()));
                }
            }
            JsonNode next = result.path("nextCursor");
            cursor = next.isTextual() && !next.asText().isBlank() ? next.asText() : null;
        } while (cursor != null);
        return tools;
    }

    @Override
    public McpCallResult callTool(String name, JsonNode arguments) throws IOException {
        ObjectNode params = Json.MAPPER.createObjectNode();
        params.put("name", name);
        params.set("arguments", arguments == null ? Json.MAPPER.createObjectNode() : arguments);
        JsonNode result = request("tools/call", params);
        return toCallResult(result);
    }

    static McpCallResult toCallResult(JsonNode result) {
        List<Content> content = new ArrayList<>();
        JsonNode contentNode = result.path("content");
        if (contentNode.isArray()) {
            for (JsonNode item : contentNode) {
                String type = item.path("type").asText("");
                if ("text".equals(type)) {
                    content.add(new Content.TextContent(item.path("text").asText("")));
                } else if ("image".equals(type)) {
                    content.add(new Content.ImageContent(item.path("data").asText(""), item.path("mimeType").asText("image/png")));
                } else {
                    // Other MCP block types (audio/resource) are surfaced as text so they stay visible in context.
                    content.add(new Content.TextContent(item.toString()));
                }
            }
        }
        if (content.isEmpty() && result.has("structuredContent")) {
            content.add(new Content.TextContent(result.get("structuredContent").toString()));
        }
        boolean isError = result.path("isError").asBoolean(false);
        return new McpCallResult(content, isError);
    }

    private void notification(String method, JsonNode params) throws IOException {
        ObjectNode message = Json.MAPPER.createObjectNode();
        message.put("jsonrpc", "2.0");
        message.put("method", method);
        if (params != null) {
            message.set("params", params);
        }
        send(message);
    }

    private JsonNode request(String method, JsonNode params) throws IOException {
        int id = nextId.getAndIncrement();
        ObjectNode message = Json.MAPPER.createObjectNode();
        message.put("jsonrpc", "2.0");
        message.put("id", id);
        message.put("method", method);
        if (params != null) {
            message.set("params", params);
        }
        JsonNode response = send(message);
        if (response == null) {
            throw new IOException("MCP server returned no response for " + method);
        }
        if (response.has("error") && !response.get("error").isNull()) {
            throw new IOException("MCP error: " + response.get("error").toString());
        }
        return response.path("result");
    }

    private JsonNode send(ObjectNode message) throws IOException {
        Request.Builder builder = new Request.Builder()
                .url(config.url)
                .post(RequestBody.create(message.toString(), MediaType.parse("application/json; charset=utf-8")))
                .header("Accept", "application/json, text/event-stream");
        if (config.headers != null) {
            for (Map.Entry<String, String> header : config.headers.entrySet()) {
                if (header.getKey() != null && header.getValue() != null) {
                    builder.header(header.getKey(), header.getValue());
                }
            }
        }
        if (sessionId != null) {
            builder.header("Mcp-Session-Id", sessionId);
        }
        try (Response response = client.newCall(builder.build()).execute()) {
            String newSessionId = response.header("Mcp-Session-Id");
            if (newSessionId != null && !newSessionId.isBlank()) {
                sessionId = newSessionId;
            }
            if (!response.isSuccessful()) {
                String body = response.body() == null ? "" : response.body().string();
                throw new IOException("MCP HTTP " + response.code() + ": " + body);
            }
            if (response.code() == 202 || response.code() == 204 || response.body() == null) {
                return null;
            }
            String contentType = response.header("Content-Type", "");
            if (contentType != null && contentType.toLowerCase().contains("text/event-stream")) {
                return readSse(response);
            }
            String body = response.body().string();
            if (body.isBlank()) {
                return null;
            }
            return Json.parse(body);
        }
    }

    private JsonNode readSse(Response response) throws IOException {
        BufferedReader reader = new BufferedReader(new InputStreamReader(response.body().byteStream(), StandardCharsets.UTF_8));
        StringBuilder data = new StringBuilder();
        JsonNode firstMessage = null;
        String line;
        while ((line = reader.readLine()) != null) {
            if (line.isEmpty()) {
                if (data.length() > 0) {
                    JsonNode parsed = Json.parse(data.toString());
                    data.setLength(0);
                    if (parsed.has("id") && parsed.has("result") || parsed.has("error")) {
                        return parsed;
                    }
                    if (firstMessage == null) {
                        firstMessage = parsed;
                    }
                }
                continue;
            }
            if (line.startsWith("data:")) {
                if (data.length() > 0) {
                    data.append('\n');
                }
                data.append(line.substring(5).trim());
            }
        }
        if (data.length() > 0) {
            JsonNode parsed = Json.parse(data.toString());
            if (parsed.has("result") || parsed.has("error")) {
                return parsed;
            }
            if (firstMessage == null) {
                firstMessage = parsed;
            }
        }
        return firstMessage;
    }

    @Override
    public void close() {
        if (sessionId != null) {
            try {
                Request.Builder builder = new Request.Builder().url(config.url).delete();
                if (config.headers != null) {
                    for (Map.Entry<String, String> header : config.headers.entrySet()) {
                        if (header.getKey() != null && header.getValue() != null) {
                            builder.header(header.getKey(), header.getValue());
                        }
                    }
                }
                builder.header("Mcp-Session-Id", sessionId);
                try (Response ignored = client.newCall(builder.build()).execute()) {
                    // Best-effort session termination.
                }
            } catch (IOException ignored) {
                // Server may not support DELETE.
            }
            sessionId = null;
        }
    }
}
