package com.sia.analyzer.scan;

import java.util.List;

/** Everything the scanner found, across all services. */
public record DependencyMap(
        List<String> services,
        List<Exposes> exposes,
        List<Calls> calls,
        List<Produces> produces,
        List<Consumes> consumes,
        List<Contracts.ServiceContract> contracts,
        List<Unresolved> unresolved) {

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
