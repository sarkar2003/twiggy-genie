package com.twiggy.order;

import java.util.List;
import java.util.Map;

public class GuardrailException extends RuntimeException {
    private final String code;
    private final List<Map<String, Object>> alternatives;

    public GuardrailException(String code, String message, List<Map<String, Object>> alternatives) {
        super(message);
        this.code = code;
        this.alternatives = alternatives == null ? List.of() : alternatives;
    }

    public String code() {
        return code;
    }

    public List<Map<String, Object>> alternatives() {
        return alternatives;
    }

    public Map<String, Object> toPayload() {
        return Map.of(
                "error", true,
                "code", code,
                "message", getMessage(),
                "alternatives", alternatives
        );
    }
}
