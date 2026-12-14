package com.sia.analyzer.impact;

import com.sia.analyzer.scan.DependencyMap;
import java.util.List;

/**
 * What a change does to the services that depend on it.
 *
 * @param risk       HIGH: something breaks. MEDIUM: something may break or needs a human look.
 *                   LOW: contracts changed but nobody is affected. NONE: no contract changed.
 * @param unresolved links the scanner could not work out, so the report may be missing dependents
 */
public record ImpactReport(Risk risk, List<ContractChange> changes, List<Impact> impacts,
                           List<DependencyMap.Unresolved> unresolved) {

    public enum Risk {
        NONE, LOW, MEDIUM, HIGH
    }

    public enum Severity {
        /** Will fail: a missing endpoint or topic, or a field it uses is gone or changed type. */
        BREAKING,
        /** May fail: a field it uses can now be null, or a new request field it does not send. */
        RISKY,
        /** The documented meaning of a field it uses changed, such as its units. */
        REVIEW
    }

    /** via: "REST POST /api/payments/charge" or "KAFKA payment.completed". */
    public record Impact(String service, Severity severity, String via, String reason, ContractChange change) {
    }
}
