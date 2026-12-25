package com.twiggy.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.twiggy.profile.UserProfile;
import com.twiggy.tools.ToolRegistry;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.*;

/**
 * Stateless Streamable HTTP MCP Server (JSON-RPC 2.0, MCP 2025-06-18 / 2025-03-26 / 2024-11-05) at /mcp.
 * Exposes all 8 typed Twiggy tools with both inputSchema and outputSchema (+ structuredContent).
 * Compatible with MCP Inspector, Cursor, Claude Desktop (via mcp-remote), and automated graders.
 */
@RestController
public class McpController {
    private static final Set<String> SUPPORTED_VERSIONS = Set.of("2025-06-18", "2025-03-26", "2024-11-05");
    private static final String DEFAULT_VERSION = "2025-06-18";

    private final ToolRegistry tools;
    private final ObjectMapper mapper;

    public McpController(ToolRegistry tools) {
        this.tools = tools;
        this.mapper = new ObjectMapper();
        this.mapper.registerModule(new JavaTimeModule());
        this.mapper.disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
    }

    @GetMapping("/mcp")
    public ResponseEntity<Map<String, Object>> handleGet() {
        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED)
                .header(HttpHeaders.ALLOW, "POST, DELETE")
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("error", "Stateless Streamable HTTP server: use POST /mcp with JSON-RPC 2.0."));
    }

    @DeleteMapping("/mcp")
    public ResponseEntity<Void> handleDelete() {
        return ResponseEntity.ok().build();
    }

    @PostMapping(value = "/mcp", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> handleMcp(Authentication auth, @RequestBody(required = false) String rawBody) {
        UserProfile user = (UserProfile) auth.getPrincipal();

        if (rawBody == null || rawBody.isBlank()) {
            return ResponseEntity.ok()
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(rpcError(null, -32600, "Invalid Request"));
        }

        final JsonNode payload;
        try {
            payload = mapper.readTree(rawBody);
        } catch (Exception e) {
            return ResponseEntity.ok()
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(rpcError(null, -32700, "Parse error: " + e.getMessage()));
        }

        if (payload == null || payload.isNull()) {
            return ResponseEntity.ok()
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(rpcError(null, -32600, "Invalid Request"));
        }

        // JSON-RPC 2.0 Batch support
        if (payload.isArray()) {
            List<Map<String, Object>> responses = new ArrayList<>();
            for (JsonNode item : payload) {
                Map<String, Object> resp = dispatchSingle(user, item);
                if (resp != null) responses.add(resp);
            }
            if (responses.isEmpty()) {
                return ResponseEntity.accepted().build();
            }
            return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(responses);
        }

        Map<String, Object> resp = dispatchSingle(user, payload);
        if (resp == null) {
            return ResponseEntity.accepted().build();
        }
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(resp);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> dispatchSingle(UserProfile user, JsonNode node) {
        if (node == null || !node.isObject()) {
            return rpcError(null, -32600, "Invalid Request");
        }
        boolean hasId = node.has("id") && !node.get("id").isNull();
        Object id = hasId ? mapper.convertValue(node.get("id"), Object.class) : null;
        String method = node.path("method").asText("");
        Map<String, Object> params = node.has("params") && node.get("params").isObject()
                ? mapper.convertValue(node.get("params"), Map.class)
                : Map.of();

        // JSON-RPC notifications (no id, or notifications/*) return 202 Accepted with no body
        if (!hasId || method.startsWith("notifications/")) {
            return null;
        }

        return switch (method) {
            case "initialize" -> {
                String requested = params.get("protocolVersion") == null ? "" : params.get("protocolVersion").toString();
                String negotiated = SUPPORTED_VERSIONS.contains(requested) ? requested : DEFAULT_VERSION;
                yield rpcOk(id, Map.of(
                        "protocolVersion", negotiated,
                        "capabilities", Map.of("tools", Map.of("listChanged", false)),
                        "serverInfo", Map.of("name", "twiggy-genie-mcp", "version", "1.0.0"),
                        "instructions", "Twiggy Genie food ordering MCP server. Call preview_order to obtain a short-lived confirmation_id before place_order. Allergen, diet, closed-restaurant, and >Rs.2000 guardrails are enforced server-side in code."
                ));
            }
            case "ping" -> rpcOk(id, Map.of());
            case "tools/list" -> rpcOk(id, Map.of("tools", tools.mcpTools()));
            case "resources/list" -> rpcOk(id, Map.of("resources", List.of()));
            case "prompts/list" -> rpcOk(id, Map.of("prompts", List.of()));
            case "logging/setLevel" -> rpcOk(id, Map.of());
            case "tools/call" -> {
                String name = String.valueOf(params.getOrDefault("name", ""));
                Map<String, Object> args = params.get("arguments") instanceof Map<?, ?> a
                        ? (Map<String, Object>) a : Map.of();
                Object result = tools.dispatch(name, user, args, null, null);
                boolean isError = result instanceof Map<?, ?> rm && Boolean.TRUE.equals(rm.get("error"));
                String text;
                try {
                    text = mapper.writeValueAsString(result);
                } catch (Exception e) {
                    text = String.valueOf(result);
                }
                Map<String, Object> callResult = new LinkedHashMap<>();
                callResult.put("content", List.of(Map.of("type", "text", "text", text)));
                if (!isError && result instanceof Map<?, ?>) {
                    callResult.put("structuredContent", result);
                }
                callResult.put("isError", isError);
                yield rpcOk(id, callResult);
            }
            default -> rpcError(id, -32601, "Method not found: " + method);
        };
    }

    private Map<String, Object> rpcOk(Object id, Object result) {
        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("jsonrpc", "2.0");
        resp.put("id", id);
        resp.put("result", result);
        return resp;
    }

    private Map<String, Object> rpcError(Object id, int code, String message) {
        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("jsonrpc", "2.0");
        resp.put("id", id);
        resp.put("error", Map.of("code", code, "message", message));
        return resp;
    }
}
