package com.sia.analyzer.knowledge;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.sia.analyzer.knowledge.KnowledgeDoc.Type;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class KnowledgeControllerTests {

    private final KnowledgeBase knowledge = mock(KnowledgeBase.class);
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new KnowledgeController(knowledge)).build();

    @Test
    void passesOnTheFilters() throws Exception {
        mvc.perform(get("/api/knowledge/search?q=x&type=incident&service=order-service&limit=3"))
                .andExpect(status().isOk());
        verify(knowledge).search("x", "order-service", Type.INCIDENT, 3);

        mvc.perform(get("/api/knowledge/search?q=x")).andExpect(status().isOk());
        verify(knowledge).search("x", null, null, 5);
    }

    @Test
    void rejectsBadParameters() throws Exception {
        mvc.perform(get("/api/knowledge/search?q=x&type=foo")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("type must be runbook or incident"));
        mvc.perform(get("/api/knowledge/search?q= ")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/knowledge/search?q=x&limit=51")).andExpect(status().isBadRequest());
    }
}
