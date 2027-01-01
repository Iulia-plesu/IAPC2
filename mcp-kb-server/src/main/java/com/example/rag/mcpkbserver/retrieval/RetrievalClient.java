package com.example.rag.mcpkbserver.retrieval;

import com.example.rag.mcpkbserver.retrieval.RetrievalException.Reason;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpTimeoutException;
import java.util.Map;

/** Calls the RAG pipeline: POST {base-url}/retrieval/search on retrieval-post. */
@Component
public class RetrievalClient {

    private static final ParameterizedTypeReference<Map<String, Object>> JSON_OBJECT =
            new ParameterizedTypeReference<>() { };

    private final RestClient http;

    public RetrievalClient(RetrievalProperties properties) {
        JdkClientHttpRequestFactory requests = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(properties.connectTimeout())
                .build());
        requests.setReadTimeout(properties.readTimeout());
        this.http = RestClient.builder().baseUrl(properties.baseUrl()).requestFactory(requests).build();
    }

    /**
     * @param arguments query, filter and top_k, already validated against the tool's input schema
     * @return the response as JSON; the tool's output schema describes and checks its shape
     */
    public Map<String, Object> search(Map<String, Object> arguments) {
        Map<String, Object> body;
        try {
            body = http.post().uri("/retrieval/search")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(arguments)
                    .retrieve()
                    .body(JSON_OBJECT);
        } catch (RestClientResponseException e) {
            int status = e.getStatusCode().value();
            if (status == 400) {
                throw new RetrievalException(Reason.REJECTED, "The retrieval service refused the request", e);
            }
            // 404 is what the gateway answers while retrieval-post is not registered yet.
            if (status == 404 || status == 502 || status == 503) {
                throw new RetrievalException(Reason.UNAVAILABLE, "The knowledge base is not available right now", e);
            }
            if (status == 504) {
                throw new RetrievalException(Reason.TIMEOUT, "The knowledge base did not answer in time", e);
            }
            throw new RetrievalException(Reason.FAILED, "The retrieval service failed with HTTP " + status, e);
        } catch (RestClientException e) {
            if (e instanceof ResourceAccessException) {
                throw isReadTimeout(e)
                        ? new RetrievalException(Reason.TIMEOUT, "The knowledge base did not answer in time", e)
                        : new RetrievalException(Reason.UNAVAILABLE, "The knowledge base cannot be reached", e);
            }
            throw new RetrievalException(Reason.FAILED, "The retrieval service sent an unreadable answer", e);
        }
        if (body == null) {
            throw new RetrievalException(Reason.FAILED, "The retrieval service sent an empty answer", null);
        }
        return body;
    }

    private static boolean isReadTimeout(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof HttpConnectTimeoutException) {
                return false;
            }
            if (t instanceof HttpTimeoutException || t instanceof java.net.SocketTimeoutException) {
                return true;
            }
        }
        return false;
    }
}
