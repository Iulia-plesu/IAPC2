package com.example.rag.mcpkbserver.retrieval;

/** The RAG pipeline did not deliver a result. */
public class RetrievalException extends RuntimeException {

    public enum Reason { UNAVAILABLE, TIMEOUT, REJECTED, FAILED }

    private final Reason reason;

    public RetrievalException(Reason reason, String message, Throwable cause) {
        super(message, cause);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
