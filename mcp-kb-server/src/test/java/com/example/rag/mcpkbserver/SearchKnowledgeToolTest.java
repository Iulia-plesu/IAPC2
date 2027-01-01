package com.example.rag.mcpkbserver;

import com.example.rag.mcpkbserver.tool.ToolSchema;
import com.sun.net.httpserver.HttpServer;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.TextContent;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The definition of done of Task 1, checked by a real MCP client that talks to the running server
 * over Streamable HTTP. Only retrieval-post is replaced, by a small HTTP stub.
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "eureka.client.enabled=false",
                "spring.cloud.discovery.enabled=false",
                "app.retrieval.read-timeout=500ms"
        })
class SearchKnowledgeToolTest {

    private static final JsonMapper JSON = JsonMapper.shared();
    private static final ToolSchema OUTPUT_SCHEMA = ToolSchema.load("mcp/search_knowledge.output.schema.json");
    private static final String ONE_CHUNK = """
            {"query":"breach","top_k":5,"count":1,"results":[{"rank":1,"score":0.83,"text":"Report within 72 hours.",
             "citation":{"label":"sample-policy.pdf, p. 2","doc_id":"doc-0123456789abcdef","source":"sample-policy.pdf",
             "version":1,"page":2,"section":"3. Breaches","chunk_index":4,
             "chunk_id":"7b0c1a52-0000-0000-0000-000000000000","checksum":"abc"}}]}""";

    private static final HttpServer RETRIEVAL = startStub();
    private static volatile int status;
    private static volatile String answer;
    private static volatile long delayMillis;
    private static volatile Map<String, Object> received;

    @LocalServerPort
    int port;
    private McpSyncClient client;

    private static HttpServer startStub() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
            server.setExecutor(Executors.newCachedThreadPool(r -> {
                Thread t = new Thread(r);
                t.setDaemon(true);
                return t;
            }));
            server.createContext("/retrieval/search", exchange -> {
                received = JSON.readValue(exchange.getRequestBody().readAllBytes(), new TypeReference<>() { });
                sleep(delayMillis);
                byte[] body = answer.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(status, body.length);
                exchange.getResponseBody().write(body);
                exchange.close();
            });
            server.start();
            return server;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @DynamicPropertySource
    static void retrieval(DynamicPropertyRegistry registry) {
        registry.add("app.retrieval.base-url", () -> "http://localhost:" + RETRIEVAL.getAddress().getPort());
    }

    @AfterAll
    static void stopStub() {
        RETRIEVAL.stop(0);
    }

    @BeforeEach
    void connect() {
        status = 200;
        answer = ONE_CHUNK;
        delayMillis = 0;
        received = null;
        client = McpClient.sync(HttpClientStreamableHttpTransport.builder("http://localhost:" + port).build()).build();
        client.initialize();
    }

    @AfterEach
    void disconnect() {
        client.close();
    }

    // ---------------- Schema ----------------

    @Test
    @SuppressWarnings("unchecked")
    void theToolIsListedWithADescribedSchema() {
        List<Tool> tools = client.listTools().tools();

        assertThat(tools).extracting(Tool::name).containsExactly("search_knowledge");
        Tool tool = tools.get(0);
        assertThat(tool.description()).isNotBlank();
        assertThat(tool.annotations().readOnlyHint()).isTrue();
        assertThat(tool.outputSchema()).isNotEmpty();
        assertThat(tool.inputSchema()).containsEntry("required", List.of("query"))
                .containsEntry("additionalProperties", false);
        Map<String, Map<String, Object>> properties =
                (Map<String, Map<String, Object>>) tool.inputSchema().get("properties");
        assertThat(properties).containsOnlyKeys("query", "filter", "top_k");
        assertThat(properties.get("top_k")).containsEntry("minimum", 1).containsEntry("maximum", 20)
                .containsEntry("default", 5);
        Map<String, Map<String, Object>> filter =
                (Map<String, Map<String, Object>>) properties.get("filter").get("properties");
        assertThat(filter).containsOnlyKeys("doc_id", "source", "version", "page");
        assertThat(properties.values()).allSatisfy(p -> assertThat((String) p.get("description")).isNotBlank());
        assertThat(filter.values()).allSatisfy(p -> assertThat((String) p.get("description")).isNotBlank());
    }

    // ---------------- Success ----------------

    @Test
    void aValidCallReturnsChunksWithCitations() {
        String arguments = """
                {"query":"breach","top_k":3,"filter":{"source":"sample-policy.pdf","page":2}}""";

        CallToolResult result = call(arguments);

        assertThat(result.isError()).isNotEqualTo(true);
        assertThat(received).isEqualTo(parse(arguments));
        assertThat(result.structuredContent()).isEqualTo(parse(ONE_CHUNK));
        assertThat(parse(text(result))).isEqualTo(parse(ONE_CHUNK));
    }

    @Test
    void noMatchIsAnEmptyResultNotAnError() {
        answer = "{\"query\":\"x\",\"top_k\":5,\"count\":0,\"results\":[]}";
        assertThat(call("{\"query\":\"x\"}").isError()).isNotEqualTo(true);
    }

    // ---------------- Invalid input ----------------

    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = '|', quoteCharacter = '`', textBlock = """
            {}                                                | query         | required
            {"query":""}                                      | query         | minLength
            {"query":"   "}                                   | query         | pattern
            {"query":42}                                      | query         | type
            {"query":"q","top_k":0}                           | top_k         | minimum
            {"query":"q","top_k":21}                          | top_k         | maximum
            {"query":"q","top_k":"5"}                         | top_k         | type
            {"query":"q","top_k":2.5}                         | top_k         | type
            {"query":"q","limit":5}                           | limit         | additionalProperties
            {"query":"q","filter":"sample-policy.pdf"}        | filter        | type
            {"query":"q","filter":{"author":"me"}}            | filter.author | additionalProperties
            {"query":"q","filter":{"doc_id":"1 OR 1=1"}}      | filter.doc_id | pattern
            {"query":"q","filter":{"page":0}}                 | filter.page   | minimum
            """)
    void invalidInputReturnsAStructuredError(String arguments, String field, String rule) {
        CallToolResult result = call(arguments);

        Map<String, Object> error = error(result);
        assertThat(error).containsEntry("code", "INVALID_ARGUMENT").containsEntry("retryable", false);
        assertThat(details(error)).anySatisfy(detail -> {
            assertThat(detail).containsEntry("field", field).containsEntry("rule", rule);
            assertThat((String) detail.get("message")).isNotBlank();
        });
        assertThat(received).as("the RAG pipeline must not be called").isNull();
    }

    @Test
    void aQueryOver1000CharactersIsRefused() {
        assertThat(call("{\"query\":\"" + "a".repeat(1000) + "\"}").isError()).isNotEqualTo(true);
        assertThat(details(error(call("{\"query\":\"" + "a".repeat(1001) + "\"}"))))
                .singleElement().satisfies(d -> assertThat(d).containsEntry("rule", "maxLength"));
    }

    @Test
    void everyProblemIsReportedAtOnce() {
        assertThat(details(error(call("{\"top_k\":99,\"filter\":{\"page\":\"two\"}}"))))
                .extracting(d -> d.get("field")).containsExactly("filter.page", "query", "top_k");
    }

    // ---------------- RAG pipeline failures ----------------

    @ParameterizedTest
    @CsvSource({
            "503, KNOWLEDGE_BASE_UNAVAILABLE, true",
            "404, KNOWLEDGE_BASE_UNAVAILABLE, true",
            "504, KNOWLEDGE_BASE_TIMEOUT, true",
            "500, INTERNAL_ERROR, false"})
    void aFailingPipelineReturnsAStructuredError(int httpStatus, String code, boolean retryable) {
        status = httpStatus;
        answer = "{\"error\":\"internal detail\"}";

        Map<String, Object> error = error(call("{\"query\":\"q\"}"));

        assertThat(error).containsEntry("code", code).containsEntry("retryable", retryable);
        assertThat(error.toString()).doesNotContain("internal detail");
    }

    @Test
    void aSlowPipelineIsATimeout() {
        delayMillis = 1500;
        assertThat(error(call("{\"query\":\"q\"}"))).containsEntry("code", "KNOWLEDGE_BASE_TIMEOUT");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {"not json", "{\"count\":1}"})
    void anUnexpectedAnswerIsAnInternalError(String body) {
        answer = body;
        assertThat(error(call("{\"query\":\"q\"}"))).containsEntry("code", "INTERNAL_ERROR");
    }

    // ---------------- Helpers ----------------

    private CallToolResult call(String argumentsJson) {
        return client.callTool(CallToolRequest.builder("search_knowledge").arguments(parse(argumentsJson)).build());
    }

    /** The error object, after checking that text and structured content say the same. */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> error(CallToolResult result) {
        assertThat(result.isError()).isTrue();
        assertThat(parse(text(result))).isEqualTo(result.structuredContent());
        Map<String, Object> error = (Map<String, Object>) ((Map<String, Object>) result.structuredContent()).get("error");
        assertThat(error).containsOnlyKeys("code", "message", "retryable", "details");
        assertThat((String) error.get("message")).isNotBlank();
        // Some clients (the official TypeScript SDK, so MCP Inspector too) check errors against the output schema.
        assertThat(OUTPUT_SCHEMA.validate((Map<String, Object>) result.structuredContent())).isEmpty();
        return error;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> details(Map<String, Object> error) {
        return (List<Map<String, Object>>) error.get("details");
    }

    private static String text(CallToolResult result) {
        return ((TextContent) result.content().get(0)).text();
    }

    private static Map<String, Object> parse(String json) {
        return JSON.readValue(json, new TypeReference<>() { });
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
