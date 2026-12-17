package welsione.pi.sdk.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import welsione.pi.sdk.util.Json;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;

/** Tiny stdio MCP server for tests: supports initialize, tools/list, tools/call(echo). */
public final class McpTestServerMain {
    public static void main(String[] args) throws Exception {
        BufferedReader reader = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        PrintWriter writer = new PrintWriter(new OutputStreamWriter(System.out, StandardCharsets.UTF_8), true);
        String line;
        while ((line = reader.readLine()) != null) {
            if (line.isBlank()) {
                continue;
            }
            JsonNode request = Json.parse(line);
            String method = request.path("method").asText("");
            if (!request.has("id")) {
                continue; // notification
            }
            ObjectNode response = Json.MAPPER.createObjectNode();
            response.put("jsonrpc", "2.0");
            response.set("id", request.get("id"));
            ObjectNode result = response.putObject("result");
            if ("initialize".equals(method)) {
                result.put("protocolVersion", "2025-03-26");
                result.putObject("capabilities").putObject("tools");
                result.putObject("serverInfo").put("name", "stdio-test").put("version", "0.1.0");
            } else if ("tools/list".equals(method)) {
                ArrayNode tools = result.putArray("tools");
                ObjectNode tool = tools.addObject();
                tool.put("name", "echo");
                tool.put("description", "Echo text");
                ObjectNode schema = tool.putObject("inputSchema");
                schema.put("type", "object");
                schema.putObject("properties").putObject("text").put("type", "string");
                schema.putArray("required").add("text");
            } else if ("tools/call".equals(method)) {
                String text = request.path("params").path("arguments").path("text").asText("");
                result.putArray("content").addObject().put("type", "text").put("text", "stdio:" + text);
                result.put("isError", false);
            } else {
                response.putObject("error").put("code", -32601).put("message", "Method not found");
                response.remove("result");
            }
            writer.println(response.toString());
            writer.flush();
        }
    }
}
