package com.example.rag.retrievalpost;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/** Knowledge search with citations. Reranking, stitching and evaluation come in a later story. */
@SpringBootApplication
public class RetrievalPostApplication {
    public static void main(String[] args) {
        SpringApplication.run(RetrievalPostApplication.class, args);
    }
}
