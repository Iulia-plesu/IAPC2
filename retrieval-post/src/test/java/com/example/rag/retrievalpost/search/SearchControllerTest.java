package com.example.rag.retrievalpost.search;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(SearchController.class)
class SearchControllerTest {

    @Autowired
    MockMvc mvc;
    @MockitoBean
    KnowledgeSearchService service;

    @Test
    void topKDefaultsTo5() throws Exception {
        when(service.search(any())).thenReturn(new SearchResponse("q", 5, 0, List.of()));
        mvc.perform(post("/retrieval/search").contentType(MediaType.APPLICATION_JSON).content("{\"query\":\"q\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.top_k").value(5));
        verify(service).search(new SearchQuery("q", null, 5));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{}",
            "{\"query\":\"  \"}",
            "{\"query\":\"q\",\"top_k\":0}",
            "{\"query\":\"q\",\"top_k\":21}",
            "{\"query\":\"q\",\"filter\":{\"soruce\":\"a.pdf\"}}",
            "not json"})
    void aBadRequestIsRefusedWithAMessage(String body) throws Exception {
        mvc.perform(post("/retrieval/search").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").isNotEmpty());
        verifyNoInteractions(service);
    }

    @Test
    void aFailingDatabaseOrModelIs503WithoutInternalDetails() throws Exception {
        when(service.search(any())).thenThrow(new IllegalStateException("password=secret"));
        mvc.perform(post("/retrieval/search").contentType(MediaType.APPLICATION_JSON).content("{\"query\":\"q\"}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.error").value("The vector database or the embedding model is unavailable"));
    }
}
