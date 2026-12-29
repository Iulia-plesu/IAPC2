package com.example.rag.mcpkbserver.tool;

import com.example.rag.mcpkbserver.retrieval.RetrievalClient;
import com.example.rag.mcpkbserver.retrieval.RetrievalException;
import com.example.rag.mcpkbserver.tool.ToolError.Code;
import com.example.rag.mcpkbserver.tool.ToolSchema.Violation;
import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import io.modelcontextprotocol.spec.McpSchema.ToolAnnotations;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.Map;

/** The MCP tool {@code search_knowledge}: validates the arguments, asks the RAG pipeline, returns cited chunks. */
@Component
public class SearchKnowledgeTool {

    public static final String NAME = "search_knowledge";

    private static final Logger log = LoggerFactory.getLogger(SearchKnowledgeTool.class);
    private static final String DESCRIPTION = """
            Searches the EduPulse compliance knowledge base (the ingested policy PDFs) and returns the passages \
            closest in meaning to the query, each with a citation (document, version, page, section). \
            Use it for any question about the content of these documents. Read-only.""";

    private final ToolSchema input = ToolSchema.load("mcp/search_knowledge.input.schema.json");
    private final ToolSchema output = ToolSchema.load("mcp/search_knowledge.output.schema.json");
    private final RetrievalClient retrieval;

    public SearchKnowledgeTool(RetrievalClient retrieval) {
        this.retrieval = retrieval;
    }

    public SyncToolSpecification specification() {
        Tool tool = Tool.builder(NAME, input.definition())
                .title("Search the knowledge base")
                .description(DESCRIPTION)
                .outputSchema(output.definition())
                .annotations(ToolAnnotations.builder()
                        .title("Search the knowledge base")
                        .readOnlyHint(true)
                        .destructiveHint(false)
                        .idempotentHint(true)
                        .openWorldHint(false)
                        .build())
                .build();
        return SyncToolSpecification.builder().tool(tool).callHandler((exchange, request) -> call(request)).build();
    }

    CallToolResult call(CallToolRequest request) {
        Map<String, Object> arguments = request.arguments() == null ? Map.of() : request.arguments();
        List<Violation> violations = input.validate(arguments);
        if (!violations.isEmpty()) {
            log.info("{}: invalid arguments {}", NAME, violations.stream().map(Violation::field).toList());
            return new ToolError(Code.INVALID_ARGUMENT,
                    "Invalid arguments for " + NAME + ". Fix the fields in details and call the tool again.",
                    violations).toResult();
        }
        long start = System.nanoTime();
        try {
            Map<String, Object> found = retrieval.search(arguments);
            if (!output.validate(found).isEmpty()) {
                log.error("{}: retrieval-post broke the output schema: {}", NAME, output.validate(found));
                return new ToolError(Code.INTERNAL_ERROR, "The knowledge base sent an unexpected answer").toResult();
            }
            log.info("{}: {} chunks in {} ms", NAME, found.get("count"), (System.nanoTime() - start) / 1_000_000);
            return CallToolResult.builder()
                    .isError(false)
                    .structuredContent(found)
                    .addTextContent(JsonMapper.shared().writeValueAsString(found))
                    .build();
        } catch (RetrievalException e) {
            log.warn("{}: {} ({})", NAME, e.getMessage(), e.reason(), e.getCause());
            Code code = switch (e.reason()) {
                case UNAVAILABLE -> Code.KNOWLEDGE_BASE_UNAVAILABLE;
                case TIMEOUT -> Code.KNOWLEDGE_BASE_TIMEOUT;
                case REJECTED, FAILED -> Code.INTERNAL_ERROR;
            };
            return new ToolError(code, e.getMessage()).toResult();
        } catch (RuntimeException e) {
            log.error("{}: unexpected failure", NAME, e);
            return new ToolError(Code.INTERNAL_ERROR, "The search failed unexpectedly").toResult();
        }
    }
}
