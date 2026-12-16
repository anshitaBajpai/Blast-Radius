package com.sia.analyzer.scan;

import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/** Everything the scanner found, across all services. */
public record DependencyMap(
        List<String> services,
        List<Exposes> exposes,
        List<Calls> calls,
        List<Produces> produces,
        List<Consumes> consumes,
        List<Contracts.ServiceContract> contracts,
        List<Unresolved> unresolved) {

    /** The services and their links as text, for use in a prompt. */
    public String describe() {
        StringBuilder out = new StringBuilder("Services: ").append(String.join(", ", services)).append('\n');
        for (Calls c : calls) {
            out.append("- ").append(c.from()).append(" calls ").append(c.to()).append(' ').append(c.method())
                    .append(' ').append(c.path()).append("; sends ").append(c.sends())
                    .append(", reads ").append(c.reads()).append('\n');
        }
        for (Produces p : produces) {
            out.append("- ").append(p.service()).append(" produces Kafka topic ").append(p.topic()).append('\n');
        }
        for (Consumes c : consumes) {
            out.append("- ").append(c.service()).append(" consumes ").append(c.topic())
                    .append(" and reads ").append(c.fields()).append('\n');
        }
        return out.toString();
    }

    /** The service and every service directly linked to it, over REST or Kafka and in either direction. */
    public Set<String> withNeighbours(String service) {
        Set<String> result = new TreeSet<>(Set.of(service));
        for (Calls c : calls) {
            if (c.from().equals(service)) {
                result.add(c.to());
            } else if (c.to().equals(service)) {
                result.add(c.from());
            }
        }
        for (Produces p : produces) {
            for (Consumes c : consumes) {
                if (p.topic().equals(c.topic())) {
                    if (p.service().equals(service)) {
                        result.add(c.service());
                    } else if (c.service().equals(service)) {
                        result.add(p.service());
                    }
                }
            }
        }
        return result;
    }

    public record Exposes(String service, String method, String path) {
    }

    /** sends and reads: the fields of the caller's own request and response classes. */
    public record Calls(String from, String to, String method, String path, List<String> sends, List<String> reads) {
    }

    public record Produces(String service, String topic) {
    }

    /** fields: the payload fields this consumer actually reads. */
    public record Consumes(String service, String topic, List<String> fields) {
    }

    /** A link seen in code that could not be resolved. Reported so gaps are never silent. */
    public record Unresolved(String service, String location, String reason) {
    }
}
