package com.sia.analyzer.incident;

import com.sia.analyzer.incident.Incident.Status;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.neo4j.driver.Record;
import org.neo4j.driver.types.TypeSystem;
import org.springframework.data.neo4j.core.Neo4jClient;
import org.springframework.stereotype.Repository;

/** Stores incidents as (Incident) nodes, so notes survive a restart. */
@Repository
public class IncidentRepository {

    private static final String RETURN = """
            RETURN i.id AS id, i.alert AS alert, i.service AS service, i.status AS status,
                   i.receivedAt AS receivedAt, i.note AS note
            ORDER BY receivedAt DESC
            """;

    private final Neo4jClient neo4j;

    public IncidentRepository(Neo4jClient neo4j) {
        this.neo4j = neo4j;
    }

    void create(Incident incident) {
        neo4j.query("""
                CREATE (:Incident {id: $id, alert: $alert, service: $service, status: $status,
                                   receivedAt: $receivedAt, note: ''})
                """).bindAll(Map.of("id", incident.id(), "alert", incident.alert(),
                "service", text(incident.service()), "status", incident.status().name(),
                "receivedAt", incident.receivedAt().toEpochMilli())).run();
    }

    void finish(String id, Status status, String note) {
        neo4j.query("MATCH (i:Incident {id: $id}) SET i.status = $status, i.note = $note")
                .bindAll(Map.of("id", id, "status", status.name(), "note", note)).run();
    }

    Optional<Incident> find(String id) {
        return read("MATCH (i:Incident {id: $id})\n" + RETURN, Map.of("id", id)).stream().findFirst();
    }

    /** Newest first. */
    List<Incident> latest(int limit) {
        return read("MATCH (i:Incident)\n" + RETURN + "LIMIT $limit", Map.of("limit", limit));
    }

    /** The newest incident for this alert and service since a moment. */
    Optional<Incident> findRecent(String alert, String service, Instant since) {
        return read("MATCH (i:Incident {alert: $alert, service: $service}) WHERE i.receivedAt >= $since\n" + RETURN
                        + "LIMIT 1",
                Map.of("alert", alert, "service", text(service), "since", since.toEpochMilli()))
                .stream().findFirst();
    }

    private List<Incident> read(String cypher, Map<String, Object> parameters) {
        return List.copyOf(neo4j.query(cypher).bindAll(parameters)
                .fetchAs(Incident.class).mappedBy(IncidentRepository::incident).all());
    }

    private static Incident incident(TypeSystem types, Record row) {
        String service = row.get("service").asString();
        String note = row.get("note").asString();
        return new Incident(row.get("id").asString(), row.get("alert").asString(), service.isEmpty() ? null : service,
                Status.valueOf(row.get("status").asString()), Instant.ofEpochMilli(row.get("receivedAt").asLong()),
                note.isEmpty() ? null : note);
    }

    /** Neo4j cannot store null in a property. */
    private static String text(String value) {
        return value == null ? "" : value;
    }
}
