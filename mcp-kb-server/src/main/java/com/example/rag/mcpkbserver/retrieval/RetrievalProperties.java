package com.example.rag.mcpkbserver.retrieval;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/** Where retrieval-post is and how long to wait for it. */
@ConfigurationProperties("app.retrieval")
public record RetrievalProperties(String baseUrl, Duration connectTimeout, Duration readTimeout) {
}
