package com.sia.analyzer.eval;

import static org.assertj.core.api.Assertions.assertThat;

import com.sia.analyzer.ai.ClaudeClient;
import com.sia.analyzer.impact.GitSnapshots;
import com.sia.analyzer.impact.ImpactAnalyzer;
import com.sia.analyzer.impact.ImpactReport;
import com.sia.analyzer.review.AiReview;
import com.sia.analyzer.review.PrComment;
import com.sia.analyzer.review.PrCommentService;
import com.sia.analyzer.scan.DependencyMap;
import com.sia.analyzer.scan.DependencyScanner;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

/**
 * Scores how well pull request analysis finds the affected services, on the changes in
 * evals/changes.json. Reports go to target/evals.
 */
class ChangeEvalTests {

    enum Kind {
        /** Changes a name, type or doc that the contract rules compare. */
        CONTRACT,
        /** Keeps the contract but changes values or when they are sent. Only Claude can find these. */
        BEHAVIOUR,
        /** Affects nobody, so any warning is a false alarm. */
        HARMLESS
    }

    /** affected: the services that use what changed, and so stop working correctly. */
    record Change(String name, Kind kind, Set<String> affected, List<DemoRepo.Edit> edits) {
    }

    private record Result(Change change, Set<String> flagged, String comment) {

        Set<String> missed() {
            return minus(change.affected(), flagged);
        }

        Set<String> falseAlarms() {
            return minus(flagged, change.affected());
        }

        private static Set<String> minus(Set<String> all, Set<String> remove) {
            Set<String> rest = new TreeSet<>(all);
            rest.removeAll(remove);
            return rest;
        }
    }

    @TempDir
    Path folder;

    private final DependencyScanner scanner = new DependencyScanner();

    /** Free and always runs. The numbers are what the rules alone can do, so a drop is a regression. */
    @Test
    void rulesOnly() throws Exception {
        List<Result> results = run(new PrCommentService(null, false), new ArrayList<>());

        EvalReport.write("changes-rules", report("Rules only", results, List.of(), ""));
        assertThat(results.stream().filter(r -> r.change().kind() != Kind.BEHAVIOUR))
                .allSatisfy(r -> {
                    assertThat(r.missed()).as(r.change().name()).isEmpty();
                    assertThat(r.falseAlarms()).as(r.change().name()).isEmpty();
                });
    }

    /** Costs money: mvn test -Dtest=ChangeEvalTests -Dsia.liveClaude=true */
    @Test
    @EnabledIfSystemProperty(named = "sia.liveClaude", matches = "true")
    void rulesAndClaude() throws Exception {
        SimpleMeterRegistry metrics = new SimpleMeterRegistry();
        List<String> errors = new ArrayList<>();
        List<Result> results = run(new PrCommentService(new ClaudeClient("claude-opus-5-5", metrics), true), errors);

        EvalReport.write("changes-claude", report("Rules and Claude", results, errors, EvalReport.cost(metrics)));
        assertThat(errors).as("calls that failed, so were not scored").isEmpty();
        assertThat(recall(results)).as("share of affected services found").isGreaterThanOrEqualTo(0.8);
    }

    /** Runs every change through the same code as a real pull request. A failed AI call is an error, not a miss. */
    private List<Result> run(PrCommentService comments, List<String> errors) throws Exception {
        List<Change> changes = List.of(new JsonMapper().readValue(
                getClass().getResourceAsStream("/evals/changes.json"), Change[].class));
        DemoRepo repo = new DemoRepo(folder);
        DependencyMap before = scanner.scan(repo.services());
        List<Result> results = new ArrayList<>();
        for (Change change : changes) {
            repo.reset();
            repo.apply(change.edits());
            DependencyMap after = scanner.scan(repo.services());
            ImpactReport rules = new ImpactAnalyzer().analyze(before, after);
            PrComment comment = comments.write(rules, after, new GitSnapshots().diff(repo.services(), "HEAD", null));
            if (comment.ai() == null && aiWasAsked(comment)) {
                errors.add(change.name() + ": " + comment.aiNote());
                continue;
            }
            Set<String> flagged = new TreeSet<>();
            rules.impacts().forEach(impact -> flagged.add(impact.service()));
            if (comment.ai() != null) {
                comment.ai().concerns().stream().filter(c -> c.severity() != AiReview.Level.INFO)
                        .forEach(c -> flagged.add(c.service()));
            }
            results.add(new Result(change, flagged, comment.markdown()));
        }
        return results;
    }

    /** False when the AI is turned off, so having no answer is expected. */
    private static boolean aiWasAsked(PrComment comment) {
        return !comment.aiNote().contains("turned off");
    }

    private static double recall(List<Result> results) {
        int affected = results.stream().mapToInt(r -> r.change().affected().size()).sum();
        int missed = results.stream().mapToInt(r -> r.missed().size()).sum();
        return (double) (affected - missed) / affected;
    }

    private static String report(String title, List<Result> results, List<String> errors, String cost) {
        StringBuilder md = new StringBuilder("# Change eval: ").append(title).append("\n\n")
                .append("| Kind of change | Changes | Affected services found | False alarms |\n|---|---|---|---|\n");
        for (Kind kind : Kind.values()) {
            List<Result> some = results.stream().filter(r -> r.change().kind() == kind).toList();
            md.append(row(kind.name().toLowerCase(), some));
        }
        md.append(row("**all**", results)).append('\n');
        results.stream().filter(r -> !r.missed().isEmpty() || !r.falseAlarms().isEmpty()).forEach(r -> md.append("- ")
                .append(r.change().name()).append(": missed ").append(r.missed())
                .append(", false alarms ").append(r.falseAlarms()).append('\n'));
        errors.forEach(error -> md.append("- NOT SCORED, ").append(error).append('\n'));
        md.append('\n').append(cost).append("\n\n## Details\n\n");
        results.forEach(r -> md.append("### ").append(r.change().name()).append("\n\nExpected ")
                .append(r.change().affected()).append(", flagged ").append(r.flagged()).append("\n\n````\n")
                .append(r.comment()).append("````\n\n"));
        return md.toString();
    }

    private static String row(String name, List<Result> results) {
        int affected = results.stream().mapToInt(r -> r.change().affected().size()).sum();
        int missed = results.stream().mapToInt(r -> r.missed().size()).sum();
        int falseAlarms = results.stream().mapToInt(r -> r.falseAlarms().size()).sum();
        return List.of(name, String.valueOf(results.size()), affected == 0 ? "-" : (affected - missed) + " of " + affected,
                String.valueOf(falseAlarms)).stream().collect(Collectors.joining(" | ", "| ", " |\n"));
    }
}
