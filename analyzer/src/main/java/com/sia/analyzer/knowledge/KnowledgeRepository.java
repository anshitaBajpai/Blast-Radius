package com.sia.analyzer.knowledge;

import com.sia.analyzer.knowledge.KnowledgeDoc.Section;
import com.sia.analyzer.knowledge.KnowledgeDoc.Type;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.data.neo4j.core.Neo4jClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * Stores documents as (KnowledgeDoc)-[:HAS_SECTION]->(KnowledgeSection).
 * Documents name their services in a property instead of linking to the Service nodes, because every
 * dependency scan deletes and recreates those nodes.
 */
@Repository
public class KnowledgeRepository {

    /** A section that matched, with the document it belongs to. */
    public record Match(String id, Type type, String title, List<String> services, String date, String severity,
                        Section section) {
    }

    /**
     * Limits a search.
     *
     * @param services only documents about one of these; empty for all
     * @param type     null for all
     */
    public record Filter(List<String> services, Type type) {
    }

    /** Lucene rejects queries with too many terms, which a pasted log could reach. */
    private static final int MAX_WORDS = 100;

    private static final int MAX_SECTIONS = 100;

    private static final String FILTER = """
            WHERE (size($services) = 0 OR any(service IN d.services WHERE service IN $services))
              AND ($type = '' OR d.type = $type)
            """;

    private static final String RETURN = """
            RETURN d.id AS id, d.type AS type, d.title AS title, d.services AS services, d.date AS date,
                   d.severity AS severity, s.heading AS heading, s.text AS text
            ORDER BY score DESC, id, heading LIMIT %d
            """.formatted(MAX_SECTIONS);

    private final Neo4jClient neo4j;

    public KnowledgeRepository(Neo4jClient neo4j) {
        this.neo4j = neo4j;
    }

    /** Call before {@link #replace}: Neo4j does not allow index and data changes in one transaction. */
    public void createIndex() {
        neo4j.query("""
                CREATE FULLTEXT INDEX knowledge_text IF NOT EXISTS
                FOR (s:KnowledgeSection) ON EACH [s.title, s.heading, s.text]
                OPTIONS {indexConfig: {`fulltext.analyzer`: 'english'}}
                """).run();
        neo4j.query("CALL db.awaitIndex('knowledge_text', 60)").run();
    }

    /** Replaces the whole knowledge base. vectors has one entry per section, in document order. */
    @Transactional
    public void replace(List<KnowledgeDoc> docs, List<float[]> vectors) {
        neo4j.query("MATCH (n) WHERE n:KnowledgeDoc OR n:KnowledgeSection DETACH DELETE n").run();
        int next = 0;
        for (KnowledgeDoc doc : docs) {
            List<Map<String, Object>> sections = new ArrayList<>();
            for (Section section : doc.sections()) {
                sections.add(Map.of("position", sections.size(), "heading", section.heading(),
                        "text", section.text(), "embedding", vectors.get(next++)));
            }
            neo4j.query("""
                    CREATE (d:KnowledgeDoc {id: $id, type: $type, title: $title, services: $services,
                                            date: $date, severity: $severity})
                    WITH d UNWIND $sections AS section
                    CREATE (d)-[:HAS_SECTION]->(:KnowledgeSection {title: $title, position: section.position, heading: section.heading,
                                                text: section.text, embedding: section.embedding})
                    """).bindAll(Map.of("id", doc.id(), "type", doc.type().name(), "title", doc.title(),
                    "services", doc.services(), "date", doc.date(), "severity", doc.severity(),
                    "sections", sections)).run();
        }
    }

    public boolean isEmpty() {
        return neo4j.query("MATCH (d:KnowledgeDoc) RETURN count(d)").fetchAs(Long.class).one().orElse(0L) == 0;
    }

    /** Sections sharing words with the question, best first. */
    public List<Match> byKeyword(String question, Filter filter) {
        String words = words(question);
        if (words.isEmpty()) {
            return List.of(); // Neo4j rejects an empty search
        }
        // SEARCH needs a limit and applies it before the filter, so it is set high enough to drop nothing.
        return find("""
                MATCH (s:KnowledgeSection)
                  SEARCH s IN (FULLTEXT INDEX knowledge_text FOR $words LIMIT 10000) SCORE AS score
                MATCH (d:KnowledgeDoc)-[:HAS_SECTION]->(s)
                """ + FILTER + RETURN, filter, Map.of("words", words));
    }

    /**
     * Sections closest in meaning, best first. This compares every section instead of using a vector
     * index: an index picks its candidates before the filter applies, so it can miss matches, and a
     * knowledge base of this size is fast to scan.
     */
    public List<Match> byMeaning(float[] question, Filter filter) {
        return find("MATCH (d:KnowledgeDoc)-[:HAS_SECTION]->(s:KnowledgeSection)\n" + FILTER
                + "WITH d, s, vector.similarity.cosine(s.embedding, $vector) AS score\n" + RETURN,
                filter, Map.of("vector", question));
    }

    /** The whole document as Markdown; empty if there is none with this id. */
    public String text(String id) {
        return String.join("\n", neo4j.query("""
                        MATCH (:KnowledgeDoc {id: $id})-[:HAS_SECTION]->(s:KnowledgeSection)
                        RETURN '## ' + s.heading + '\\n' + s.text + '\\n' AS section ORDER BY s.position
                        """).bind(id).to("id").fetchAs(String.class).all());
    }

    /** The service itself, the services it calls and the services whose events it reads. */
    public List<String> withDependencies(String service) {
        List<String> services = new ArrayList<>(List.of(service));
        services.addAll(neo4j.query("""
                        MATCH (:Service {name: $service})-[:CALLS]->(e:Endpoint) RETURN e.service AS name
                        UNION
                        MATCH (:Service {name: $service})-[:CONSUMES]->(:Topic)<-[:PRODUCES]-(p:Service)
                        RETURN p.name AS name
                        """).bind(service).to("service").fetchAs(String.class).all());
        return services.stream().distinct().toList();
    }

    /** Quotes every word, so "payment.completed:" or "AND" is searched as text and not as query syntax. */
    static String words(String question) {
        return Arrays.stream(question.split("[\\s\"\\\\]+"))
                .filter(word -> word.chars().anyMatch(Character::isLetterOrDigit))
                .distinct().limit(MAX_WORDS)
                .map(word -> '"' + word + '"')
                .collect(Collectors.joining(" "));
    }

    private List<Match> find(String cypher, Filter filter, Map<String, Object> parameters) {
        Map<String, Object> all = new HashMap<>(parameters);
        all.put("services", filter.services());
        all.put("type", filter.type() == null ? "" : filter.type().name());
        return List.copyOf(neo4j.query(cypher).bindAll(all).fetchAs(Match.class)
                .mappedBy((types, row) -> new Match(
                        row.get("id").asString(), Type.valueOf(row.get("type").asString()),
                        row.get("title").asString(), row.get("services").asList(value -> value.asString()),
                        row.get("date").asString(), row.get("severity").asString(),
                        new Section(row.get("heading").asString(), row.get("text").asString())))
                .all());
    }
}
