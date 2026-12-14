package com.sia.analyzer.review;

import com.fasterxml.jackson.annotation.JsonPropertyDescription;
import com.sia.analyzer.impact.ImpactReport.Risk;
import java.util.List;

/** What Claude returns. The JSON schema sent to the API is derived from this record. */
public record AiReview(
        @JsonPropertyDescription("Overall risk to other services, judged from the rule findings and your own concerns.")
        Risk risk,
        @JsonPropertyDescription("2-4 plain sentences for the PR author: what changes for other services and what to do.")
        String summary,
        @JsonPropertyDescription("Problems the rule-based findings missed, or rule findings you think are false positives.")
        List<Concern> concerns) {

    public enum Level {
        BREAKING, RISKY, REVIEW,
        /** Used for a rule finding that looks like a false positive. */
        INFO
    }

    public record Concern(
            @JsonPropertyDescription("The affected service. Must be one of the services in the dependency map.")
            String service,
            Level severity,
            @JsonPropertyDescription("One or two sentences: what changed, how this service uses it, what goes wrong.")
            String explanation,
            @JsonPropertyDescription("Path of the changed file the concern is about, as it appears in the diff.")
            String file) {
    }
}
