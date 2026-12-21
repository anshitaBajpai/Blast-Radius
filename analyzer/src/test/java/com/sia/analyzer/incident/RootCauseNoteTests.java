package com.sia.analyzer.incident;

import static org.assertj.core.api.Assertions.assertThat;

import com.sia.analyzer.ai.AiClient;
import com.sia.analyzer.impact.GitSnapshots.Commit;
import com.sia.analyzer.incident.RootCause.Confidence;
import com.sia.analyzer.incident.RootCause.Fact;
import com.sia.analyzer.knowledge.KnowledgeBase.Hit;
import com.sia.analyzer.knowledge.KnowledgeDoc.Section;
import com.sia.analyzer.knowledge.KnowledgeDoc.Type;
import com.sia.analyzer.scan.DependencyMap;
import com.sia.analyzer.scan.DependencyScanner;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Uses a stand-in for Claude, so no API key or network is needed. */
class RootCauseNoteTests {

    private static final DependencyMap DEMO = new DependencyScanner().scan(Path.of("../demo-services"));
    private static final Alert ALERT = new Alert("Payment failures | high", "order-service",
            "_raw: Order 42 is now PAYMENT_FAILED", "https://splunk.example.com/results?sid=1");
    private static final Commit RENAME = new Commit("abc1234567", "2026-12-14T10:00:00+01:00",
            "Tidy | payment status", "-    SUCCEEDED,\n+    SUCCESS,\n", "");
    private static final Hit PAST = new Hit("inc-001", Type.INCIDENT, "Paid orders shown as failed",
            List.of("payment-service"), "2026-02-11", "SEV1", 1, 1, new Section("Impact", "text"));
    private static final Evidence EVIDENCE = new Evidence(ALERT, "order-service", DEMO,
            DEMO.withNeighbours("order-service"), List.of(RENAME), List.of(PAST),
            Map.of("inc-001", "## Root cause\nA renamed status.\n"), List.of());

    /** Records the prompt and gives a fixed answer, or fails. */
    private static final class FakeAi implements AiClient {
        private final RootCause answer;
        String prompt;

        FakeAi(RootCause answer) {
            this.answer = answer;
        }

        @Override
        public <T> T ask(Class<T> answerType, String systemPrompt, String userPrompt) {
            prompt = userPrompt;
            if (answer == null) {
                throw new AiException("Claude API error (HTTP 529)", null);
            }
            return answerType.cast(answer);
        }

        @Override
        public String model() {
            return "test-model";
        }
    }

    @Test
    void writesTheCauseWithItsEvidenceAndSteps() {
        var ai = new FakeAi(new RootCause("payment-service renamed a status.", Confidence.HIGH, "payment-service",
                "abc1234567", List.of(new Fact("abc1234567", "Renames SUCCEEDED."), new Fact("alert", "Orders fail.")),
                List.of("Compare one order with its payment.", "Roll back\npayment-service.")));

        String note = new RootCauseNote(ai, true).write(EVIDENCE);

        assertThat(note).startsWith("# Payment failures | high\n")
                .contains("- **Service:** order-service\n")
                .contains("- **Directly linked to:** inventory-service, notification-service, payment-service\n")
                .contains("<https://splunk.example.com/results?sid=1>")
                .contains("## Likely cause (high confidence)\n\npayment-service renamed a status.")
                .contains("- **Where:** payment-service")
                .contains("- **Commit:** `abc1234567` Tidy | payment status")
                .contains("- **abc1234567:** Renames SUCCEEDED.")
                .contains("1. Compare one order with its payment.\n2. Roll back payment-service.\n")
                .contains("| `abc1234567` | 2026-12-14T10:00:00+01:00 | Tidy \\| payment status |")
                .contains("(`incidents/inc-001.md`)")
                .contains("Cause suggested by test-model");
        assertThat(ai.prompt).contains("PAYMENT_FAILED", "+    SUCCESS,", "A renamed status.",
                "order-service consumes payment.completed");
    }

    @Test
    void dropsWhatWasMadeUp() {
        var ai = new FakeAi(new RootCause("The billing gateway broke.", Confidence.HIGH, "billing-service",
                "fffffff", List.of(new Fact("inc-999", "It happened before.")), null));

        String note = new RootCauseNote(ai, true).write(EVIDENCE);

        assertThat(note).contains("## Likely cause (low confidence)") // no real evidence is left
                .doesNotContain("billing-service", "fffffff", "inc-999", "### Evidence", "### Next steps");
    }

    @Test
    void withoutAnAnswerTheNoteStillHasTheEvidence() {
        String failed = new RootCauseNote(new FakeAi(null), true).write(EVIDENCE);
        String turnedOff = new RootCauseNote(new FakeAi(null), false).write(EVIDENCE);
        String incomplete = new RootCauseNote(
                new FakeAi(new RootCause(" ", Confidence.HIGH, "", "", List.of(), List.of())), true).write(EVIDENCE);

        assertThat(List.of(failed, turnedOff, incomplete)).allSatisfy(note -> assertThat(note)
                .contains("abc1234567", "inc-001").doesNotContain("Likely cause", "test-model"));
        assertThat(failed).contains("AI analysis unavailable: Claude API error (HTTP 529).");
        assertThat(turnedOff).contains("AI analysis is turned off");
        assertThat(incomplete).contains("Claude returned an incomplete answer");
    }

    @Test
    void leavesOutDiffsThatAreTooLarge() {
        Commit huge = new Commit("huge", "now", "Huge", "x".repeat(IncidentPrompt.MAX_DIFF_CHARS + 1), "");

        String prompt = IncidentPrompt.user(new Evidence(ALERT, "order-service", DEMO, DEMO.withNeighbours("order-service"),
                List.of(huge, RENAME), List.of(), Map.of(), List.of()));

        assertThat(prompt).contains("(diff left out: too large)", "+    SUCCESS,").hasSizeLessThan(10_000);
    }

    @Test
    void linksThatAreNotWebAddressesAreLeftOut() {
        Alert alert = new Alert("a", null, "", "javascript:alert(1)");
        Evidence evidence = new Evidence(alert, null, DEMO, DEMO.withNeighbours("order-service"), List.of(), List.of(),
                Map.of(), List.of("The alert does not name a known service."));

        assertThat(new RootCauseNote(new FakeAi(null), false).write(evidence))
                .doesNotContain("javascript").contains("**Service:** unknown", "does not name a known service");
    }

    @Test
    void findsTheAffectedService() {
        List<String> known = List.of("order-service", "reorder-service", "payment-service");

        assertThat(service("x", "payment-service", "order-service failed", known)).isEqualTo("payment-service");
        assertThat(service("x", "prod-host-7", "calling payment-service failed", known)).isEqualTo("payment-service");
        assertThat(service("reorder-service is slow", null, "order-service", known)).isEqualTo("reorder-service");
        assertThat(service("disk full", null, "order-service-db", known)).isNull();
        assertThat(service("x", null, "order-service", List.of())).isNull();
    }

    @Test
    void readsSplunksFormat() {
        Map<String, Object> result = new HashMap<>(Map.of("_raw", "boom", "_bkt", "internal", "count", "8",
                "service", " order-service "));
        result.put("empty", null);

        Alert alert = new SplunkAlert("Errors", "https://splunk/x", result).toAlert();

        assertThat(alert.service()).isEqualTo("order-service");
        assertThat(alert.details()).contains("_raw: boom", "count: 8").doesNotContain("_bkt", "empty");
        assertThat(new SplunkAlert(null, null, null).toAlert()).isEqualTo(new Alert("", null, "", null));
    }

    private static String service(String name, String field, String details, List<String> known) {
        return EvidenceCollector.affectedService(new Alert(name, field, details, null), known);
    }
}
