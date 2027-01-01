package com.example.rag.retrievalpost.search;

import com.example.rag.retrievalpost.search.SearchResponse.Citation;
import com.example.rag.retrievalpost.search.SearchResponse.Hit;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Embeds the query, finds the closest chunks in pgvector and attaches a citation to each one.
 * Reranking and stitching (RAG epic, Story 4) will slot in between the search and the citations.
 */
@Service
public class KnowledgeSearchService {

    private final VectorStore vectorStore;

    public KnowledgeSearchService(VectorStore vectorStore) {
        this.vectorStore = vectorStore;
    }

    public SearchResponse search(SearchQuery query) {
        SearchRequest.Builder request = SearchRequest.builder().query(query.query()).topK(query.topK());
        if (query.filter() != null) {
            request.filterExpression(query.filter().toExpression());
        }
        List<Hit> hits = new ArrayList<>();
        for (Document document : vectorStore.similaritySearch(request.build())) {
            double score = document.getScore() == null ? 0 : document.getScore();
            hits.add(new Hit(hits.size() + 1, score, document.getText(), citation(document)));
        }
        return new SearchResponse(query.query(), query.topK(), hits.size(), hits);
    }

    private static Citation citation(Document document) {
        Map<String, Object> m = document.getMetadata();
        String source = text(m, "source");
        int page = number(m, "page");
        return new Citation(source + ", p. " + page, text(m, "doc_id"), source, number(m, "version"), page,
                text(m, "section"), number(m, "chunk_index"), document.getId(), text(m, "checksum"));
    }

    private static String text(Map<String, Object> metadata, String key) {
        Object value = metadata.get(key);
        return value == null ? "" : value.toString();
    }

    private static int number(Map<String, Object> metadata, String key) {
        return metadata.get(key) instanceof Number n ? n.intValue() : 0;
    }
}
