package com.example.rag.retrievalpost.search;

import com.example.rag.retrievalpost.search.SearchResponse.Citation;
import com.example.rag.retrievalpost.search.SearchResponse.Hit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The search against a real PostgreSQL + pgvector database, in its own table. Only the embedding
 * model is a fake (word hashing), so Ollama is not needed. Same database rules as ingest-static:
 * IT_DB_URL / IT_DB_USER / IT_DB_PASSWORD if set, otherwise a Docker container, otherwise skipped.
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = {
                "eureka.client.enabled=false",
                "spring.cloud.discovery.enabled=false",
                "spring.ai.model.embedding=none",
                "spring.ai.model.chat=none",
                "spring.ai.vectorstore.pgvector.initialize-schema=true",
                // Forces the HNSW index, as in a large library (PostgreSQL would scan a small table).
                "spring.datasource.hikari.data-source-properties.options=-c enable_seqscan=off",
                "spring.ai.vectorstore.pgvector.table-name=search_it_store",
                "spring.ai.vectorstore.pgvector.dimensions=" + KnowledgeSearchIntegrationTest.DIMENSIONS
        })
@EnabledIf("databaseAvailable")
class KnowledgeSearchIntegrationTest {

    static final int DIMENSIONS = 256;
    private static final String POLICY = "doc-aaaaaaaaaaaaaaaa";
    private static final String LAPTOPS = "doc-bbbbbbbbbbbbbbbb";
    private static PostgreSQLContainer container;

    @Autowired
    KnowledgeSearchService service;
    @Autowired
    VectorStore vectorStore;
    @Autowired
    JdbcTemplate jdbc;

    @TestConfiguration
    static class FakeEmbeddingConfig {
        @Bean
        EmbeddingModel wordHashEmbeddingModel() {
            return new WordHashEmbeddingModel();
        }
    }

    static boolean databaseAvailable() {
        return System.getenv("IT_DB_URL") != null || DockerClientFactory.instance().isDockerAvailable();
    }

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        if (System.getenv("IT_DB_URL") != null) {
            registry.add("spring.datasource.url", () -> System.getenv("IT_DB_URL"));
            registry.add("spring.datasource.username", () -> System.getenv("IT_DB_USER"));
            registry.add("spring.datasource.password", () -> System.getenv("IT_DB_PASSWORD"));
            return;
        }
        container = new PostgreSQLContainer(
                DockerImageName.parse("pgvector/pgvector:pg16").asCompatibleSubstituteFor("postgres"));
        container.start();
        registry.add("spring.datasource.url", container::getJdbcUrl);
        registry.add("spring.datasource.username", container::getUsername);
        registry.add("spring.datasource.password", container::getPassword);
    }

    @AfterAll
    static void stop() {
        if (container != null) {
            container.stop();
        }
    }

    @BeforeEach
    void threeChunks() {
        jdbc.update("DELETE FROM search_it_store");
        vectorStore.add(List.of(
                chunk(POLICY, "policy.pdf", 1, 0, "Data retention lasts five years"),
                chunk(POLICY, "policy.pdf", 2, 1, "Report a security incident within one hour"),
                chunk(LAPTOPS, "it's laptops.pdf", 2, 0, "Report a lost laptop within four hours")));
    }

    @Test
    void theClosestChunkComesFirstWithItsFullCitation() {
        SearchResponse response = search("report lost laptop", null, 2);

        assertThat(response.count()).isEqualTo(2);
        assertThat(response.results()).extracting(Hit::rank).containsExactly(1, 2);
        assertThat(response.results().get(0).score()).isGreaterThan(response.results().get(1).score());
        Hit first = response.results().get(0);
        assertThat(first.text()).isEqualTo("Report a lost laptop within four hours");
        assertThat(first.citation()).isEqualTo(new Citation("it's laptops.pdf, p. 2", LAPTOPS, "it's laptops.pdf",
                1, 2, "Section 0", 0, first.citation().chunkId(), "checksum-" + LAPTOPS));
        assertThat(UUID.fromString(first.citation().chunkId())).isNotNull();
    }

    @Test
    void everyFilterFieldRestrictsTheResults() {
        assertThat(sources(new SearchFilter(POLICY, null, null, null))).containsOnly("policy.pdf").hasSize(2);
        assertThat(sources(new SearchFilter(null, "it's laptops.pdf", null, null))).containsExactly("it's laptops.pdf");
        assertThat(sources(new SearchFilter(null, null, null, 2))).hasSize(2);
        assertThat(sources(new SearchFilter(POLICY, null, 1, 2))).containsExactly("policy.pdf");
        assertThat(sources(new SearchFilter(null, null, 9, null))).isEmpty();
        assertThat(sources(new SearchFilter(null, null, null, null))).hasSize(3);
    }

    @Test
    void aFilterValueCannotChangeTheQuery() {
        assertThat(sources(new SearchFilter(null, "x\" || $.page == 2 || $.source == \"x", null, null))).isEmpty();
        assertThat(sources(new SearchFilter(null, "x' OR '1'='1", null, null))).isEmpty();
        assertThat(sources(new SearchFilter(null, "x\\", null, null))).isEmpty();
    }

    @Test
    void aFilteredSearchStillFillsTopKInALargerLibrary() {
        // 1500 chunks that are all closer to the query than the 10 wanted ones.
        vectorStore.add(IntStream.range(0, 1500)
                .mapToObj(i -> chunk("doc-cccccccccccccccc", "noise.pdf", 1, i, "report lost laptop item" + i)).toList());
        vectorStore.add(IntStream.range(0, 10)
                .mapToObj(i -> chunk("doc-dddddddddddddddd", "rare.pdf", 1, i, "laptop colour catalogue part" + i)).toList());
        jdbc.execute("ANALYZE search_it_store");

        SearchResponse response = search("report lost laptop", new SearchFilter(null, "rare.pdf", null, null), 10);

        assertThat(response.results()).hasSize(10).allMatch(hit -> hit.citation().source().equals("rare.pdf"));
    }

    private SearchResponse search(String query, SearchFilter filter, int topK) {
        return service.search(new SearchQuery(query, filter, topK));
    }

    /** The query shares a word with every chunk: Spring AI never returns chunks with similarity 0. */
    private List<String> sources(SearchFilter filter) {
        return search("report data", filter, 20).results().stream().map(hit -> hit.citation().source()).toList();
    }

    private static Document chunk(String docId, String source, int page, int index, String text) {
        return Document.builder().id(UUID.randomUUID().toString()).text(text)
                .metadata(Map.of("doc_id", docId, "version", 1, "source", source, "page", page,
                        "chunk_index", index, "checksum", "checksum-" + docId, "section", "Section " + index))
                .build();
    }

    /** Texts that share words get similar vectors, so the ranking is meaningful without Ollama. */
    static class WordHashEmbeddingModel implements EmbeddingModel {
        @Override
        public EmbeddingResponse call(EmbeddingRequest request) {
            List<Embedding> embeddings = new ArrayList<>();
            for (String text : request.getInstructions()) {
                embeddings.add(new Embedding(vector(text), embeddings.size()));
            }
            return new EmbeddingResponse(embeddings);
        }

        @Override
        public float[] embed(Document document) {
            return vector(document.getText());
        }

        @Override
        public int dimensions() {
            return DIMENSIONS;
        }

        private static float[] vector(String text) {
            float[] v = new float[DIMENSIONS];
            for (String word : text.toLowerCase(Locale.ROOT).split("\\W+")) {
                v[Math.floorMod(word.hashCode(), DIMENSIONS)] += 1;
            }
            return v;
        }
    }
}
