package com.sia.analyzer.graph;

import com.sia.analyzer.scan.Contracts;
import com.sia.analyzer.scan.DependencyMap;
import java.util.List;
import java.util.Map;
import org.springframework.data.neo4j.core.Neo4jClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * Stores the dependency map as:
 * (Service)-[:EXPOSES|CALLS]->(Endpoint) and (Service)-[:PRODUCES|CONSUMES]->(Topic).
 */
@Repository
public class GraphRepository {

    /** One service that depends on another, and through what. */
    public record Dependent(String service, String via, String name, List<String> fields) {
    }

    private final Neo4jClient neo4j;

    public GraphRepository(Neo4jClient neo4j) {
        this.neo4j = neo4j;
    }

    /** Replaces the whole graph, so links removed from the code disappear too. */
    @Transactional
    public void replace(DependencyMap map) {
        neo4j.query("MATCH (n) WHERE n:Service OR n:Endpoint OR n:Topic DETACH DELETE n").run();
        for (String service : map.services()) {
            run("CREATE (:Service {name: $service})", Map.of("service", service));
        }
        for (DependencyMap.Exposes e : map.exposes()) {
            link("EXPOSES", e.service(), e.service(), e.method(), e.path(), List.of());
        }
        for (DependencyMap.Calls c : map.calls()) {
            link("CALLS", c.from(), c.to(), c.method(), c.path(), c.reads());
        }
        for (DependencyMap.Produces p : map.produces()) {
            run("""
                    MATCH (s:Service {name: $service})
                    MERGE (t:Topic {name: $topic})
                    MERGE (s)-[:PRODUCES]->(t)
                    """, Map.of("service", p.service(), "topic", p.topic()));
        }
        for (DependencyMap.Consumes c : map.consumes()) {
            run("""
                    MATCH (s:Service {name: $service})
                    MERGE (t:Topic {name: $topic})
                    MERGE (s)-[r:CONSUMES]->(t) SET r.fields = $fields
                    """, Map.of("service", c.service(), "topic", c.topic(), "fields", c.fields()));
        }
    }

    /** Direct dependents: callers of its endpoints and consumers of the topics it produces. */
    public List<Dependent> dependentsOf(String service) {
        return List.copyOf(neo4j.query("""
                        MATCH (c:Service)-[r:CALLS]->(e:Endpoint {service: $service})
                        RETURN c.name AS service, 'REST' AS via, e.method + ' ' + e.path AS name, r.fields AS fields
                        UNION
                        MATCH (:Service {name: $service})-[:PRODUCES]->(t:Topic)<-[r:CONSUMES]-(c:Service)
                        RETURN c.name AS service, 'KAFKA' AS via, t.name AS name, r.fields AS fields
                        """)
                .bind(service).to("service")
                .fetchAs(Dependent.class)
                .mappedBy((types, row) -> new Dependent(
                        row.get("service").asString(), row.get("via").asString(), row.get("name").asString(),
                        row.get("fields").asList(value -> value.asString())))
                .all());
    }

    /** fields: for CALLS, the response fields the caller reads. */
    private void link(String type, String from, String owner, String method, String path, List<String> fields) {
        String key = owner + " " + Contracts.pathKey(method, path);
        run("""
                MATCH (s:Service {name: $from})
                MERGE (e:Endpoint {key: $key})
                  ON CREATE SET e.service = $owner, e.method = $method, e.path = $path
                MERGE (s)-[r:%s]->(e) SET r.fields = $fields
                """.formatted(type),
                Map.of("from", from, "key", key, "owner", owner, "method", method, "path", path, "fields", fields));
    }

    private void run(String cypher, Map<String, Object> parameters) {
        neo4j.query(cypher).bindAll(parameters).run();
    }
}
