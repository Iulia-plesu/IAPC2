package com.example.rag.mcpkbserver.tool;

import com.example.rag.mcpkbserver.tool.ToolSchema.Violation;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import tools.jackson.databind.json.JsonMapper;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The one error format of the tools: {@code isError: true} and
 * {@code {"error": {"code", "message", "retryable", "details"}}}, both as structured content and as
 * text for clients that only read text.
 */
public record ToolError(Code code, String message, List<Violation> details) {

    public enum Code {
        /** The arguments break the input schema. {@code details} lists each problem. */
        INVALID_ARGUMENT(false),
        /** The RAG pipeline is down or starting. */
        KNOWLEDGE_BASE_UNAVAILABLE(true),
        /** The RAG pipeline took too long. */
        KNOWLEDGE_BASE_TIMEOUT(true),
        /** Anything unexpected. */
        INTERNAL_ERROR(false);

        private final boolean retryable;

        Code(boolean retryable) {
            this.retryable = retryable;
        }
    }

    public ToolError(Code code, String message) {
        this(code, message, List.of());
    }

    public CallToolResult toResult() {
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("code", code.name());
        error.put("message", message);
        error.put("retryable", code.retryable);
        error.put("details", details.stream().map(v -> {
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("field", v.field());
            detail.put("rule", v.rule());
            detail.put("message", v.message());
            return detail;
        }).toList());
        Map<String, Object> content = Map.of("error", error);
        return CallToolResult.builder()
                .isError(true)
                .structuredContent(content)
                .addTextContent(JsonMapper.shared().writeValueAsString(content))
                .build();
    }
}
