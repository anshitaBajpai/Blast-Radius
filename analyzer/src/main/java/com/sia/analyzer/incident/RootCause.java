package com.sia.analyzer.incident;

import com.fasterxml.jackson.annotation.JsonPropertyDescription;
import java.util.List;

/** What Claude returns. The JSON schema sent to the API is derived from this record. */
public record RootCause(
        @JsonPropertyDescription("2-4 plain sentences: the most likely cause and how it leads to the alert. "
                + "If the evidence does not point to a cause, say so and say what is missing.")
        String likelyCause,
        @JsonPropertyDescription("HIGH only if the evidence shows the cause directly; LOW if it is mostly a guess.")
        Confidence confidence,
        @JsonPropertyDescription("The service where the cause is, which may differ from the one that raised the "
                + "alert. Must be in the dependency map; empty if unknown.")
        String originService,
        @JsonPropertyDescription("Hash of the commit that likely caused it, exactly as given; empty if none did.")
        String commit,
        @JsonPropertyDescription("The facts that support the cause, strongest first.")
        List<Fact> evidence,
        @JsonPropertyDescription("What the on-call engineer should do, in order. Start with checks that confirm the "
                + "cause, then the fix.")
        List<String> nextSteps) {

    public enum Confidence { HIGH, MEDIUM, LOW }

    public record Fact(
            @JsonPropertyDescription("Where the fact is from: 'alert', 'dependency map', a commit hash or a "
                    + "document id, exactly as given.")
            String source,
            @JsonPropertyDescription("One sentence: what it shows.")
            String detail) {
    }
}
