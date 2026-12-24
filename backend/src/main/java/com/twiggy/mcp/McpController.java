package com.twiggy.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.twiggy.profile.UserProfile;
import com.twiggy.tools.ToolRegistry;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Stateless Streamable HTTP MCP Server (JSON-RPC 2.0) at /mcp.
 * Compatible with MCP Inspector, Cursor, Claude Desktop (via mcp-remote), and automated graders.
 */
@RestController
public class McpController {
    private final ToolRegistry tools;
    private final ObjectMapper mapper;

    public McpController(ToolRegistry tools) {
        this.tools = tools;
        this.mapper = new ObjectMapper();
        this.mapper.registerModule(new JavaTimeModule());
        this.mapper.disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
    }

    @PostMapping(value = "/mcp", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    @SuppressWarnings("unchecked")
    public ResponseEntity<Map<String, Object>> handleMcp(Authentication auth, @RequestBody Map<String, Object> body) {
        UserProfile user = (UserProfile) auth.getPrincipal();
        Object id = body.get("id");
        String method = String.valueOf(body.getOrDefault("method", ""));
        Map<String, Object> params = body.get("params") instanceof Map<?, ?> m
                ? (Map<String, Object>) m : Map.of();

        return switch (method) {
            case "initialize" -> ok(id, Map.of(
                    "protocolVersion", "2025-03-26",
                    "capabilities", Map.of("tools", Map.of("listChanged", false)),
                    "serverInfo", Map.of("name", "twiggy-genie-mcp", "version", "1.0.0")
            ));
            case "notifications/initialized" -> ResponseEntity.accepted().build();
            case "ping" -> ok(id, Map.of());
            case "tools/list" -> ok(id, Map.of("tools", tools.mcpTools()));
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
                yield ok(id, Map.of(
                        "content", List.of(Map.of("type", "text", "text", text)),
                        "isError", isError
                ));
            }
            default -> error(id, -32601, "Method not found: " + method);
        };
    }

    private ResponseEntity<Map<String, Object>> ok(Object id, Object result) {
        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("jsonrpc", "2.0");
        resp.put("id", id);
        resp.put("result", result);
        return ResponseEntity.ok(resp);
    }

    private ResponseEntity<Map<String, Object>> error(Object id, int code, String message) {
        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("jsonrpc", "2.0");
        resp.put("id", id);
        resp.put("error", Map.of("code", code, "message", message));
        return ResponseEntity.ok(resp);
    }
}
