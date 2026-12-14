package com.sia.analyzer.impact;

import com.sia.analyzer.impact.ContractChange.Part;
import com.sia.analyzer.impact.ImpactReport.Impact;
import com.sia.analyzer.impact.ImpactReport.Risk;
import com.sia.analyzer.impact.ImpactReport.Severity;
import com.sia.analyzer.scan.Contracts;
import com.sia.analyzer.scan.DependencyMap;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * Works out which services a change breaks. Dependents come from the head (after) version, so a PR that
 * also updates the consumer does not count as breaking it.
 */
@Component
public class ImpactAnalyzer {

    /** A service that uses the changed contract, and which of its fields. */
    private record Dependent(String service, String via, List<String> sends, List<String> reads) {
    }

    public ImpactReport analyze(DependencyMap base, DependencyMap head) {
        List<ContractChange> changes = ContractDiff.compare(base.contracts(), head.contracts());
        List<Impact> impacts = new ArrayList<>();
        for (ContractChange change : changes) {
            for (Dependent dependent : dependentsOf(change, head)) {
                assess(change, dependent, impacts);
            }
        }
        return new ImpactReport(risk(changes, impacts), changes, impacts, head.unresolved());
    }

    private static List<Dependent> dependentsOf(ContractChange change, DependencyMap head) {
        if (change.isRest()) {
            String method = change.contract().substring(0, change.contract().indexOf(' '));
            String key = Contracts.pathKey(method, change.contract().substring(method.length() + 1));
            return head.calls().stream()
                    .filter(c -> c.to().equals(change.service()) && Contracts.pathKey(c.method(), c.path()).equals(key))
                    .map(c -> new Dependent(c.from(), "REST " + change.contract(), c.sends(), c.reads()))
                    .toList();
        }
        return head.consumes().stream()
                .filter(c -> c.topic().equals(change.contract()))
                .map(c -> new Dependent(c.service(), "KAFKA " + c.topic(), List.of(), c.fields()))
                .toList();
    }

    private static void assess(ContractChange change, Dependent dependent, List<Impact> impacts) {
        boolean request = change.part() == Part.REQUEST;
        // Request fields matter if the caller sends them; response and payload fields if it reads them.
        boolean uses = change.field() == null
                || (request ? dependent.sends() : dependent.reads()).contains(change.field());
        String field = "'" + change.field() + "'";
        String verb = request ? "sends " : "reads ";
        switch (change.kind()) {
            case ENDPOINT_REMOVED -> add(impacts, dependent, change, Severity.BREAKING,
                    "calls " + change.contract() + ", which no longer exists");
            case TOPIC_REMOVED -> add(impacts, dependent, change, Severity.BREAKING,
                    "consumes " + change.contract() + ", which is no longer produced");
            case FIELD_REMOVED -> {
                if (uses && !request) {
                    add(impacts, dependent, change, Severity.BREAKING, "reads " + field + ", which was removed");
                }
            }
            case FIELD_TYPE_CHANGED -> {
                if (uses) {
                    add(impacts, dependent, change, Severity.BREAKING, verb + field + ", whose type changed from "
                            + change.before() + " to " + change.after());
                }
            }
            case FIELD_NOW_NULLABLE -> {
                if (uses && !request) {
                    add(impacts, dependent, change, Severity.RISKY, "reads " + field + ", which can now be null");
                }
            }
            case FIELD_ADDED -> {
                if (request && !dependent.sends().contains(change.field())) {
                    add(impacts, dependent, change, Severity.RISKY, "does not send " + field
                            + ", which the endpoint now takes; it will arrive empty");
                }
            }
            case DOC_CHANGED -> {
                if (uses) {
                    add(impacts, dependent, change, Severity.REVIEW, change.field() == null
                            ? "uses " + change.contract() + ", whose documentation changed"
                            : verb + field + ", whose documented meaning changed; check units and format");
                }
            }
            case ENDPOINT_ADDED, TOPIC_ADDED -> {
            }
        }
    }

    private static void add(List<Impact> impacts, Dependent dependent, ContractChange change, Severity severity,
                            String reason) {
        impacts.add(new Impact(dependent.service(), severity, dependent.via(), reason, change));
    }

    private static Risk risk(List<ContractChange> changes, List<Impact> impacts) {
        if (impacts.stream().anyMatch(i -> i.severity() == Severity.BREAKING)) {
            return Risk.HIGH;
        }
        if (!impacts.isEmpty()) {
            return Risk.MEDIUM;
        }
        return changes.isEmpty() ? Risk.NONE : Risk.LOW;
    }
}
