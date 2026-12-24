package com.twiggy.genie;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.*;

@Component
public class OpenRouterClient {
    private final RestClient restClient;
    private final ObjectMapper mapper = new ObjectMapper();
    private final String apiKey;
    private final String model;
    private final String baseUrl;

    public OpenRouterClient(
            @Value("${twiggy.openrouter.api-key:}") String apiKey,
            @Value("${twiggy.openrouter.model:nvidia/nemotron-3.5-super-vl:free}") String model,
            @Value("${twiggy.openrouter.base-url:https://openrouter.ai/api/v1}") String baseUrl
    ) {
        this.apiKey = apiKey;
        this.model = model;
        this.baseUrl = baseUrl;
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(10_000);
        factory.setReadTimeout(60_000);
        this.restClient = RestClient.builder().baseUrl(baseUrl).requestFactory(factory).build();
    }

    public record ToolCall(String id, String name, Map<String, Object> arguments) {}

    public record LlmResponse(String content, List<ToolCall> toolCalls, int promptTokens, int completionTokens, double cost) {}

    @SuppressWarnings("unchecked")
    public LlmResponse chat(List<Map<String, Object>> messages, List<Map<String, Object>> tools) {
        if (apiKey == null || apiKey.isBlank()) {
            return new LlmResponse(
                    "OPENROUTER_API_KEY is not configured on the server. Set OPENROUTER_API_KEY in .env or Space Secrets.",
                    List.of(), 0, 0, 0.0
            );
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("model", model);
        payload.put("messages", messages);
        payload.put("tools", tools);
        payload.put("tool_choice", "auto");
        payload.put("temperature", 0.2);
        payload.put("max_tokens", 1024);

        String raw = restClient.post()
                .uri("/chat/completions")
                .header("Authorization", "Bearer " + apiKey)
                .header("HTTP-Referer", "https://twiggy-genie.web.app")
                .header("X-Title", "Twiggy Genie")
                .contentType(MediaType.APPLICATION_JSON)
                .body(payload)
                .retrieve()
                .body(String.class);

        try {
            JsonNode root = mapper.readTree(raw);
            JsonNode msg = root.path("choices").path(0).path("message");
            String content = msg.path("content").isMissingNode() || msg.path("content").isNull()
                    ? "" : msg.path("content").asText("");
            List<ToolCall> calls = new ArrayList<>();
            JsonNode tcNode = msg.path("tool_calls");
            if (tcNode.isArray()) {
                for (JsonNode tc : tcNode) {
                    String id = tc.path("id").asText("call_" + UUID.randomUUID().toString().substring(0, 8));
                    String fnName = tc.path("function").path("name").asText();
                    String argStr = tc.path("function").path("arguments").asText("{}");
                    Map<String, Object> args = argStr.isBlank() ? Map.of() : mapper.readValue(argStr, Map.class);
                    calls.add(new ToolCall(id, fnName, args));
                }
            }
            JsonNode usage = root.path("usage");
            int pt = usage.path("prompt_tokens").asInt(0);
            int ct = usage.path("completion_tokens").asInt(0);
            double cost = usage.path("cost").asDouble(0.0);
            return new LlmResponse(content, calls, pt, ct, cost);
        } catch (Exception e) {
            throw new RuntimeException("Failed to parse OpenRouter response: " + e.getMessage(), e);
        }
    }
}
