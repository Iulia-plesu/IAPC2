package com.example.rag.retrievalpost.search;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.ai.vectorstore.filter.Filter;
import org.springframework.ai.vectorstore.filter.FilterExpressionBuilder;
import org.springframework.ai.vectorstore.filter.FilterExpressionBuilder.Op;

import java.util.ArrayList;
import java.util.List;

/**
 * Exact-match conditions on chunk metadata, combined with AND. The fields are fixed, so a caller
 * can never filter on anything else (an unknown field is rejected with HTTP 400).
 */
public record SearchFilter(
        @JsonProperty("doc_id") String docId,
        @JsonProperty("source") String source,
        @JsonProperty("version") Integer version,
        @JsonProperty("page") Integer page) {

    /** The Spring AI filter expression, or null when no condition is set. */
    Filter.Expression toExpression() {
        FilterExpressionBuilder b = new FilterExpressionBuilder();
        List<Op> conditions = new ArrayList<>();
        if (docId != null) {
            conditions.add(b.eq("doc_id", docId));
        }
        if (source != null) {
            conditions.add(b.eq("source", source));
        }
        if (version != null) {
            conditions.add(b.eq("version", version));
        }
        if (page != null) {
            conditions.add(b.eq("page", page));
        }
        return conditions.stream().reduce(b::and).map(Op::build).orElse(null);
    }
}
