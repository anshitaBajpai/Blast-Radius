package com.sia.analyzer.incident;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.sia.analyzer.ai.AiClient.AiException;
import com.sia.analyzer.ai.ClaudeClient;
import com.sia.analyzer.eval.DemoRepo;
import com.sia.analyzer.eval.EvalReport;
import com.sia.analyzer.impact.GitSnapshots;
import com.sia.analyzer.impact.GitSnapshots.Commit;
import com.sia.analyzer.knowledge.KnowledgeBase;
import com.sia.analyzer.scan.DependencyScanner;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

/**
 * Scores how well the incident assistant finds the commit behind an alert, on evals/incidents.json.
 * Each case has a harmless commit as well, and some have no guilty commit at all. The knowledge base is
 * left out, because its sample incidents describe some of these failures and would give them away.
 */
class IncidentEvalTests {

    /** cause: message of the guilty commit, or null if no commit is to blame. */
    record Case(String name, Alert alert, List<CaseCommit> commits, String cause, String origin) {
    }

    record CaseCommit(String message, List<DemoRepo.Edit> edits) {
    }

    @TempDir
    Path folder;

    /** Free and always runs: Claude can only find a cause that was collected. */
    @Test
    void theEvidenceContainsTheGuiltyCommit() throws Exception {
        evidence().forEach((test, evidence) -> {
            assertThat(evidence.service()).as(test.name()).isEqualTo(test.alert().service());
            if (test.cause() != null) {
                assertThat(evidence.commits()).as(test.name()).extracting(Commit::subject).contains(test.cause());
                assertThat(evidence.related()).as(test.name()).contains(test.origin());
            }
        });
    }

    /** Costs money: mvn test -Dtest=IncidentEvalTests -Dsia.liveClaude=true */
    @Test
    @EnabledIfSystemProperty(named = "sia.liveClaude", matches = "true")
    void claudeFindsTheGuiltyCommit() throws Exception {
        SimpleMeterRegistry metrics = new SimpleMeterRegistry();
        RootCauseNote note = new RootCauseNote(new ClaudeClient("claude-opus-5-5", metrics), true);
        StringBuilder rows = new StringBuilder();
        StringBuilder details = new StringBuilder();
        List<String> errors = new ArrayList<>();
        int right = 0;
        int scored = 0;
        for (var entry : evidence().entrySet()) {
            Case test = entry.getKey();
            RootCause cause;
            try {
                cause = note.findCause(entry.getValue());
            } catch (AiException e) {
                errors.add(test.name() + ": " + e.getMessage());
                continue;
            }
            String blamed = entry.getValue().commits().stream().filter(c -> c.hash().equals(cause.commit()))
                    .map(Commit::subject).findFirst().orElse(null);
            boolean commitRight = Objects.equals(blamed, test.cause());
            boolean originRight = test.origin() == null || test.origin().equals(cause.originService());
            scored++;
            right += commitRight && originRight ? 1 : 0;
            rows.append("| ").append(test.name()).append(" | ").append(commitRight && originRight ? "yes" : "**no**")
                    .append(" | ").append(blamed == null ? "none" : blamed).append(" | ")
                    .append(cause.originService()).append(" | ").append(cause.confidence()).append(" |\n");
            details.append("### ").append(test.name()).append("\n\n").append(cause.likelyCause()).append("\n\n");
            cause.nextSteps().forEach(step -> details.append("- ").append(step).append('\n'));
            details.append('\n');
        }
        StringBuilder md = new StringBuilder("# Incident eval\n\n").append(right).append(" of ").append(scored)
                .append(" right\n\n| Case | Right | Blamed commit | Where | Confidence |\n|---|---|---|---|---|\n")
                .append(rows).append('\n');
        errors.forEach(error -> md.append("- NOT SCORED, ").append(error).append('\n'));
        md.append(EvalReport.cost(metrics)).append("\n\n## Details\n\n").append(details);
        EvalReport.write("incidents-claude", md.toString());

        assertThat(errors).as("calls that failed, so were not scored").isEmpty();
        assertThat((double) right / scored).as("share of cases right").isGreaterThanOrEqualTo(0.75);
    }

    /** Every case in its own repository, collected by the same code as a real alert. */
    private Map<Case, Evidence> evidence() throws Exception {
        KnowledgeBase empty = mock(KnowledgeBase.class);
        when(empty.search(any(), any(), any(), anyInt())).thenReturn(List.of());
        Map<Case, Evidence> all = new LinkedHashMap<>();
        for (Case test : new JsonMapper().readValue(
                getClass().getResourceAsStream("/evals/incidents.json"), Case[].class)) {
            DemoRepo repo = new DemoRepo(Files.createDirectory(folder.resolve("case" + all.size())));
            for (CaseCommit commit : test.commits()) {
                repo.apply(commit.edits());
                repo.commit(commit.message());
            }
            all.put(test, new EvidenceCollector(new DependencyScanner(), new GitSnapshots(), empty, null,
                    repo.services(), Duration.ofDays(7)).collect(test.alert()));
        }
        return all;
    }
}
