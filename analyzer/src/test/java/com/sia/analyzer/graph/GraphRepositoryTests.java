package com.sia.analyzer.graph;

import static org.assertj.core.api.Assertions.assertThat;

import com.sia.analyzer.scan.DependencyScanner;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.neo4j.Neo4jContainer;

/** Runs against a real Neo4j in Docker; skipped when Docker is not running. */
@SpringBootTest
@Testcontainers(disabledWithoutDocker = true)
class GraphRepositoryTests {

    @Container
    @ServiceConnection
    static Neo4jContainer neo4j = new Neo4jContainer("neo4j:2026.11-community");

    @Autowired
    GraphRepository repository;

    @Autowired
    DependencyScanner scanner;

    @Test
    void storesTheGraphAndAnswersWhoDependsOnAService() {
        var map = scanner.scan(Path.of("../demo-services"));
        repository.replace(map);
        repository.replace(map); // a rescan must not duplicate anything

        assertThat(repository.dependentsOf("payment-service"))
                .extracting(d -> d.service() + " " + d.via() + " " + d.name())
                .containsExactlyInAnyOrder(
                        "order-service REST POST /api/payments/charge",
                        "order-service KAFKA payment.completed",
                        "notification-service KAFKA payment.completed");
        assertThat(repository.dependentsOf("inventory-service"))
                .extracting(d -> d.service() + " " + d.name())
                .containsExactly("order-service GET /api/inventory/{sku}");
    }
}
