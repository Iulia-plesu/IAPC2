package com.example.rag.retrievalpost.search;

/** The search request itself is wrong (HTTP 400). */
public class InvalidSearchException extends RuntimeException {
    public InvalidSearchException(String message) {
        super(message);
    }
}
