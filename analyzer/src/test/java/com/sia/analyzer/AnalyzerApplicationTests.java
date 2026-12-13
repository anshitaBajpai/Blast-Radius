package com.sia.analyzer;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

/** Checks the Spring context wires up. Real Neo4j tests (Testcontainers) arrive in Phase 1. */
@SpringBootTest(properties = "analyzer.neo4j.startup-check=false")
class AnalyzerApplicationTests {

    @Test
    void contextLoads() {
    }
}
