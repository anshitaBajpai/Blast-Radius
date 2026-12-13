package com.sia.analyzer.graph;

import java.util.Map;
import org.springframework.data.neo4j.core.Neo4jClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/graph")
public class GraphStatsController {

    private final Neo4jClient neo4jClient;

    public GraphStatsController(Neo4jClient neo4jClient) {
        this.neo4jClient = neo4jClient;
    }

    @GetMapping("/stats")
    public Map<String, Long> stats() {
        long nodes = neo4jClient.query("MATCH (n) RETURN count(n)").fetchAs(Long.class).one().orElse(0L);
        long relationships = neo4jClient.query("MATCH ()-[r]->() RETURN count(r)").fetchAs(Long.class).one().orElse(0L);
        return Map.of("nodes", nodes, "relationships", relationships);
    }
}
