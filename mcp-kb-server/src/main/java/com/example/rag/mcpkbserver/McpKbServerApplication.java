package com.example.rag.mcpkbserver;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/** MCP server that lets AI clients search the RAG knowledge base. */
@SpringBootApplication
@ConfigurationPropertiesScan
public class McpKbServerApplication {
    public static void main(String[] args) {
        SpringApplication.run(McpKbServerApplication.class, args);
    }
}
