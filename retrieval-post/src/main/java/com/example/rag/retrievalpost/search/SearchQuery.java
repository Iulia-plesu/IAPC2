package com.example.rag.retrievalpost.search;

import com.fasterxml.jackson.annotation.JsonProperty;

/** Body of POST /retrieval/search. {@code filter} and {@code top_k} are optional. */
public record SearchQuery(
        @JsonProperty("query") String query,
        @JsonProperty("filter") SearchFilter filter,
        @JsonProperty("top_k") Integer topK) {

    public static final int MAX_QUERY_LENGTH = 1000;
    public static final int DEFAULT_TOP_K = 5;
    public static final int MAX_TOP_K = 20;

    public SearchQuery {
        if (query == null || query.isBlank()) {
            throw new InvalidSearchException("query is required and must not be blank");
        }
        if (query.codePointCount(0, query.length()) > MAX_QUERY_LENGTH) {
            throw new InvalidSearchException("query must be at most " + MAX_QUERY_LENGTH + " characters");
        }
        if (topK == null) {
            topK = DEFAULT_TOP_K;
        }
        if (topK < 1 || topK > MAX_TOP_K) {
            throw new InvalidSearchException("top_k must be between 1 and " + MAX_TOP_K);
        }
    }
}
