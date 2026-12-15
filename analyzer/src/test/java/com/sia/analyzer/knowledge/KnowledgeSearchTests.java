package com.sia.analyzer.knowledge;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sia.analyzer.graph.GraphRepository;
import com.sia.analyzer.knowledge.KnowledgeBase.Hit;
import com.sia.analyzer.knowledge.KnowledgeDoc.Type;
import com.sia.analyzer.knowledge.KnowledgeRepository.Filter;
import com.sia.analyzer.scan.DependencyScanner;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Function;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.data.neo4j.core.Neo4jClient;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.neo4j.Neo4jContainer;
import tools.jackson.databind.json.JsonMapper;

/** Runs the real embedding model against a real Neo4j in Docker; skipped when Docker is not running. */
@SpringBootTest(properties = "analyzer.knowledge.root=../knowledge-base")
@Testcontainers(disabledWithoutDocker = true)
class KnowledgeSearchTests {

    record Question(String question, String expected) {
    }

    @Container
    @ServiceConnection
    static Neo4jContainer neo4j = new Neo4jContainer("neo4j:2026.11-community");

    @Autowired
    KnowledgeBase knowledge;

    @Autowired
    KnowledgeRepository repository;

    @Autowired
    Embedder embedder;

    @Autowired
    GraphRepository graph;

    @Autowired
    DependencyScanner scanner;

    @Autowired
    Neo4jClient client;

    @BeforeEach
    void index() {
        graph.replace(scanner.scan(Path.of("../demo-services")));
        knowledge.index();
    }

    @Test
    void findsTheRightDocumentForQuestionsInEverydayWords() throws Exception {
        List<Question> questions = List.of(new JsonMapper().readValue(
                getClass().getResourceAsStream("/knowledge-questions.json"), Question[].class));
        Filter all = new Filter(List.of(), null);

        report("keyword", questions, q -> ids(KnowledgeBase.merge(repository.byKeyword(q, all), List.of())));
        report("meaning", questions,
                q -> ids(KnowledgeBase.merge(List.of(), repository.byMeaning(embedder.question(q), all))));
        double hybrid = report("hybrid", questions, q -> ids(knowledge.search(q, null, null, 50)));

        assertThat(hybrid).as("share of questions with the right document in the top 3").isGreaterThanOrEqualTo(0.9);
    }

    @Test
    void indexingAgainAddsNoDuplicatesAndADependencyScanKeepsTheDocuments() {
        long before = count();
        knowledge.index();
        graph.replace(scanner.scan(Path.of("../demo-services")));

        assertThat(count()).isEqualTo(before).isPositive();
        assertThat(knowledge.search("declined payments", null, null, 5)).isNotEmpty();
    }

    @Test
    void serviceFilterIncludesWhatTheServiceDependsOn() {
        assertThat(repository.withDependencies("notification-service"))
                .containsExactlyInAnyOrder("notification-service", "order-service", "payment-service");
        assertThat(repository.withDependencies("inventory-service"))
                .containsExactlyInAnyOrder("inventory-service", "order-service");

        // Not about notification-service itself, but about order-service, which it reads events from.
        assertThat(ids(knowledge.search("orders gone after restart", "notification-service", null, 50)))
                .contains("inc-005-orders-lost-on-restart");
        assertThat(ids(knowledge.search("orders gone after restart", "payment-service", null, 50)))
                .doesNotContain("inc-005-orders-lost-on-restart");
        assertThat(knowledge.search("orders gone after restart", "no-such-service", null, 50)).isEmpty();
    }

    @Test
    void typeFilterAndLimitApply() {
        List<Hit> hits = knowledge.search("payment failed", null, Type.INCIDENT, 3);

        assertThat(hits).hasSize(3).allSatisfy(hit -> assertThat(hit.type()).isEqualTo(Type.INCIDENT));
    }

    @Test
    void exactIdentifiersAreFoundByKeyword() {
        assertThat(repository.byKeyword("orders.created.v2", new Filter(List.of(), null)))
                .extracting(match -> match.id()).containsExactly("inc-004-topic-renamed-in-config");
    }

    @Test
    void oddInputIsSearchedAsPlainText() {
        String log = String.join(" ", IntStream.range(0, 3000).mapToObj(i -> "at-com.demo.Line" + i).toList());
        for (String question : List.of("???", "payment AND (", "title:* \"unclosed", "a/b/{c} ~^!", log)) {
            assertThat(knowledge.search(question, null, null, 5)).hasSizeLessThanOrEqualTo(5);
        }
    }

    @Test
    void searchingBeforeIndexingSaysWhatToDo() {
        repository.replace(List.of(), List.of());

        assertThatThrownBy(() -> knowledge.search("anything", null, null, 5))
                .isInstanceOf(KnowledgeBase.NotIndexedException.class);
    }

    private static double report(String name, List<Question> questions, Function<String, List<String>> search) {
        int first = 0;
        int topThree = 0;
        StringBuilder misses = new StringBuilder();
        for (Question question : questions) {
            int position = search.apply(question.question()).indexOf(question.expected()) + 1;
            first += position == 1 ? 1 : 0;
            topThree += position >= 1 && position <= 3 ? 1 : 0;
            if (position != 1) {
                misses.append("%n    position %d: %s".formatted(position, question.question()));
            }
        }
        System.out.printf("%s: first %d/%d, top three %d/%d%s%n", name, first, questions.size(), topThree,
                questions.size(), misses);
        return (double) topThree / questions.size();
    }

    private static List<String> ids(List<Hit> hits) {
        return hits.stream().map(Hit::id).toList();
    }

    private long count() {
        return client.query("MATCH (n) WHERE n:KnowledgeDoc OR n:KnowledgeSection RETURN count(n)")
                .fetchAs(Long.class).one().orElseThrow();
    }
}
