package com.example.rag.mcpkbserver.tool;

import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification;
import org.springframework.ai.mcp.customizer.McpSyncServerCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;

import java.util.List;

/** Registers the tools with the MCP server that Spring AI auto-configures. */
@Configuration
public class McpToolsConfiguration {

    @Bean
    List<SyncToolSpecification> knowledgeBaseTools(SearchKnowledgeTool searchKnowledge) {
        return List.of(searchKnowledge.specification());
    }

    /**
     * Turns off the SDK's own argument check, which answers with plain text only. The tool runs the
     * same schema itself and returns a structured {@link ToolError}. This bean replaces Spring AI's
     * default customizer, so it also repeats its setting (run the tool on the request thread).
     */
    @Bean
    @Primary
    McpSyncServerCustomizer structuredValidationErrors() {
        return server -> server.immediateExecution(true).validateToolInputs(false);
    }
}
