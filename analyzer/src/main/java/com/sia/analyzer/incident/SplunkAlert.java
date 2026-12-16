package com.sia.analyzer.incident;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * The JSON that Splunk's webhook alert action sends. result is the first row of the search, so its
 * fields depend on the search. The alert's owner is left out on purpose: it is a person's name.
 */
public record SplunkAlert(
        @JsonProperty("search_name") String searchName,
        @JsonProperty("results_link") String resultsLink,
        Map<String, Object> result) {

    private static final int MAX_DETAILS = 20_000;

    Alert toAlert() {
        Map<String, Object> fields = result == null ? Map.of() : result;
        String service = Stream.of("service", "service_name", "service.name", "app")
                .map(fields::get).filter(Objects::nonNull)
                .map(value -> value.toString().strip()).findFirst().orElse(null);
        String details = fields.entrySet().stream()
                // Splunk adds internal fields such as _bkt and _cd; only these two mean something
                .filter(e -> !e.getKey().startsWith("_") || e.getKey().equals("_raw") || e.getKey().equals("_time"))
                .filter(e -> e.getValue() != null && !e.getValue().toString().isBlank())
                .map(e -> e.getKey() + ": " + e.getValue())
                .collect(Collectors.joining("\n"));
        return new Alert(searchName == null ? "" : searchName.strip(), service,
                details.substring(0, Math.min(details.length(), MAX_DETAILS)), resultsLink);
    }
}
