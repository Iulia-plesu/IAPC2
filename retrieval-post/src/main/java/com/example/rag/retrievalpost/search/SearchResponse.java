package com.example.rag.retrievalpost.search;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;

/** Chunks for a query, best match first. An empty list means nothing matched the filter. */
public record SearchResponse(
        @JsonProperty("query") String query,
        @JsonProperty("top_k") int topK,
        @JsonProperty("count") int count,
        @JsonProperty("results") List<Hit> results) {

    /** @param score cosine similarity, higher is closer */
    public record Hit(
            @JsonProperty("rank") int rank,
            @JsonProperty("score") double score,
            @JsonProperty("text") String text,
            @JsonProperty("citation") Citation citation) {
    }

    /** Everything needed to point back at the exact passage. */
    public record Citation(
            @JsonProperty("label") String label,
            @JsonProperty("doc_id") String docId,
            @JsonProperty("source") String source,
            @JsonProperty("version") int version,
            @JsonProperty("page") int page,
            @JsonProperty("section") String section,
            @JsonProperty("chunk_index") int chunkIndex,
            @JsonProperty("chunk_id") String chunkId,
            @JsonProperty("checksum") String checksum) {
    }
}
