package com.sia.analyzer.incident;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.sia.analyzer.ai.AiClient;
import com.sia.analyzer.eval.DemoRepo;
import com.sia.analyzer.graph.GraphRepository;
import com.sia.analyzer.incident.Incident.Status;
import com.sia.analyzer.incident.RootCause.Confidence;
import com.sia.analyzer.incident.RootCause.Fact;
import com.sia.analyzer.knowledge.KnowledgeBase;
import com.sia.analyzer.scan.DependencyScanner;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.neo4j.Neo4jContainer;

/**
 * An alert from start to finish, against a real Neo4j, a real git history and the real search. Only
 * Claude is replaced. Skipped when Docker is not running.
 */
@SpringBootTest(properties = "analyzer.knowledge.root=../knowledge-base")
@Testcontainers(disabledWithoutDocker = true)
class IncidentFlowTests {

    @Container
    @ServiceConnection
    static Neo4jContainer neo4j = new Neo4jContainer("neo4j:2026.11-community");

    static DemoRepo repo;

    @TempDir
    static Path folder;

    @DynamicPropertySource
    static void demoRepo(DynamicPropertyRegistry registry) throws Exception {
        repo = new DemoRepo(folder);
        repo.replace("payment-service/src/main/java/com/demo/payment/domain/PaymentStatus.java", "SUCCEEDED", "SUCCESS");
        repo.replace("payment-service/src/main/java/com/demo/payment/service/PaymentService.java",
                "PaymentStatus.SUCCEEDED", "PaymentStatus.SUCCESS");
        repo.commit("Tidy up payment status names");
        registry.add("analyzer.scan.root", () -> repo.services().toString());
    }

    /** Blames the commit that the prompt shows, as Claude should. */
    @TestConfiguration
    static class FakeClaude {
        @Bean
        @Primary
        AiClient fakeAi() {
            return new AiClient() {
                @Override
                public <T> T ask(Class<T> answerType, String systemPrompt, String userPrompt) {
                    Matcher commit = Pattern.compile("<commit hash=\"(\\w+)\"").matcher(userPrompt);
                    assertThat(commit.find()).isTrue();
                    return answerType.cast(new RootCause("A status was renamed.", Confidence.HIGH, "payment-service",
                            commit.group(1), List.of(new Fact(commit.group(1), "Renames it.")), List.of("Roll back.")));
                }

                @Override
                public String model() {
                    return "test-model";
                }
            };
        }
    }

    @Autowired
    IncidentController controller;

    @Autowired
    IncidentService incidents;

    @Autowired
    IncidentRepository repository;

    @Autowired
    KnowledgeBase knowledge;

    @Autowired
    GraphRepository graph;

    @Autowired
    DependencyScanner scanner;

    @Test
    void turnsASplunkAlertIntoANote() throws Exception {
        graph.replace(scanner.scan(repo.services()));
        knowledge.index();
        MockMvc mvc = MockMvcBuilders.standaloneSetup(controller).build();
        String alert = """
                {"sid": "scheduler_admin_search_1", "search_name": "Paid orders shown as failed",
                 "app": "search", "owner": "jane.doe", "results_link": "http://splunk.example.com:8000/x",
                 "result": {"service": "order-service", "count": "57", "_cd": "0:1",
                            "_raw": "INFO PaymentEventListener : Order 42 is now PAYMENT_FAILED"}}
                """;

        mvc.perform(post("/api/incidents/splunk").contentType(APPLICATION_JSON).content(alert))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("INVESTIGATING"));
        mvc.perform(post("/api/incidents/splunk").contentType(APPLICATION_JSON).content(alert)) // Splunk repeats it
                .andExpect(status().isAccepted());

        await().atMost(Duration.ofMinutes(1)).until(() -> incidents.latest(1).getFirst().status() != Status.INVESTIGATING);
        Incident incident = incidents.latest(1).getFirst();
        assertThat(incident.status()).isEqualTo(Status.DONE);
        assertThat(incident.note())
                .contains("# Paid orders shown as failed", "**Service:** order-service")
                .contains("## Likely cause (high confidence)", "Tidy up payment status names")
                .contains("incidents/inc-001-payment-status-renamed.md")
                .doesNotContain("jane.doe", "Add services", "could not", "not indexed");
        assertThat(incidents.latest(20)).extracting(Incident::alert)
                .filteredOn("Paid orders shown as failed"::equals).hasSize(1);

        mvc.perform(get("/api/incidents/" + incident.id() + "/note")).andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith("text/markdown"))
                .andExpect(content().string(incident.note()));
        mvc.perform(get("/api/incidents/nope")).andExpect(status().isNotFound());
        mvc.perform(get("/api/incidents/nope/note")).andExpect(status().isNotFound());
    }

    @Test
    void anInvestigationCutOffByARestartIsReportedAndCanStartAgain() {
        Incident stuck = new Incident("stuck", "Cut off", null, Status.INVESTIGATING, Instant.now(), null);
        repository.create(stuck); // stored, but no thread in this process is working on it

        assertThat(incidents.find("stuck").orElseThrow().status()).isEqualTo(Status.FAILED);
        assertThat(incidents.find("stuck").orElseThrow().note()).contains("restarted");
        Incident again = incidents.receive(new Alert("Cut off", null, "", null));
        assertThat(again.id()).isNotEqualTo("stuck");
        await().atMost(Duration.ofMinutes(1))
                .until(() -> incidents.find(again.id()).orElseThrow().status() == Status.DONE);
    }
}
