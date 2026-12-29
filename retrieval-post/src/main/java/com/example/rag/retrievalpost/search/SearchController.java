package com.example.rag.retrievalpost.search;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/** Through the gateway: POST /retrieval-post/retrieval/search. Called by mcp-kb-server. */
@RestController
@RequestMapping("/retrieval")
public class SearchController {

    private static final Logger log = LoggerFactory.getLogger(SearchController.class);

    private final KnowledgeSearchService service;

    public SearchController(KnowledgeSearchService service) {
        this.service = service;
    }

    @PostMapping("/search")
    public SearchResponse search(@RequestBody SearchQuery query) {
        return service.search(query);
    }

    /** Bad JSON, a wrong type, an unknown field, or a value refused by {@link SearchQuery}. */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Map<String, String>> badRequest(HttpMessageNotReadableException e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof InvalidSearchException) {
                return error(HttpStatus.BAD_REQUEST, t.getMessage());
            }
        }
        return error(HttpStatus.BAD_REQUEST, "The body must be JSON with query (string), optional top_k (integer) "
                + "and optional filter (doc_id, source, version, page)");
    }

    /** The database or Ollama failed. The cause goes to the log, not to the caller. */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String, String>> unavailable(Exception e) {
        log.error("Search failed", e);
        return error(HttpStatus.SERVICE_UNAVAILABLE, "The vector database or the embedding model is unavailable");
    }

    private static ResponseEntity<Map<String, String>> error(HttpStatus status, String message) {
        return ResponseEntity.status(status).body(Map.of("error", message));
    }
}
