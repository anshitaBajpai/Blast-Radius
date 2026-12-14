package com.sia.analyzer.review;

import com.sia.analyzer.impact.ImpactReport;
import com.sia.analyzer.impact.ImpactReport.Risk;
import com.sia.analyzer.scan.DependencyMap;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/** Combines the rule-based impact report with Claude's review into one PR comment. */
@Service
public class PrCommentService {

    private final AiReviewer reviewer;
    private final boolean aiEnabled;

    public PrCommentService(AiReviewer reviewer, @Value("${analyzer.ai.enabled:true}") boolean aiEnabled) {
        this.reviewer = reviewer;
        this.aiEnabled = aiEnabled;
    }

    /** head: the dependency map after the change. diff: the unified diff of the change. */
    public PrComment write(ImpactReport report, DependencyMap head, String diff) {
        AiReview ai = null;
        String note = null;
        if (!aiEnabled) {
            note = "AI review is turned off (analyzer.ai.enabled=false).";
        } else if (diff.isBlank() && report.changes().isEmpty()) {
            note = "Nothing changed in the scanned services, so the AI review was skipped.";
        } else {
            try {
                ai = checked(reviewer.review(ReviewPrompt.SYSTEM, ReviewPrompt.user(report, head, diff)), head);
                if (diff.length() > ReviewPrompt.MAX_DIFF_CHARS) {
                    note = "The diff was too large to send, so the AI review only saw the rule findings.";
                }
            } catch (AiReviewer.AiReviewException e) {
                note = "AI review unavailable: " + e.getMessage() + ".";
            }
        }
        Risk risk = ai == null || ai.risk().compareTo(report.risk()) <= 0 ? report.risk() : ai.risk();
        String model = ai == null ? null : reviewer.model();
        return new PrComment(risk, render(risk, report, ai, model, note), report, ai, model, note);
    }

    /** Drops concerns about services that do not exist, so a made-up name never reaches the PR. */
    private static AiReview checked(AiReview review, DependencyMap head) {
        if (review == null || review.risk() == null) {
            throw new AiReviewer.AiReviewException("Claude returned an incomplete review", null);
        }
        Set<String> known = Set.copyOf(head.services());
        List<AiReview.Concern> concerns = review.concerns() == null ? List.of() : review.concerns().stream()
                .filter(c -> c.service() != null && known.contains(c.service()) && c.severity() != null)
                .toList();
        return new AiReview(review.risk(), review.summary() == null ? "" : review.summary().strip(), concerns);
    }

    static String render(Risk risk, ImpactReport report, AiReview ai, String model, String note) {
        StringBuilder md = new StringBuilder();
        md.append("## Service impact: ").append(risk).append(" risk\n\n");
        if (ai != null && !ai.summary().isEmpty()) {
            md.append(ai.summary()).append("\n\n");
        } else if (report.impacts().isEmpty()) {
            md.append(report.changes().isEmpty()
                    ? "No API or event contract changes found.\n\n"
                    : "Contracts changed, but no other service uses what changed.\n\n");
        }

        if (!report.impacts().isEmpty()) {
            md.append("### Affected services\n\n| Service | Severity | Through | Why |\n|---|---|---|---|\n");
            for (ImpactReport.Impact i : report.impacts()) {
                md.append("| ").append(cell(i.service())).append(" | ").append(i.severity()).append(" | ")
                        .append(cell(i.via())).append(" | ").append(cell(i.reason())).append(" |\n");
            }
            md.append('\n');
        }

        List<AiReview.Concern> extra = new ArrayList<>();
        List<AiReview.Concern> overstated = new ArrayList<>();
        if (ai != null) {
            for (AiReview.Concern c : ai.concerns()) {
                (c.severity() == AiReview.Level.INFO ? overstated : extra).add(c);
            }
        }
        if (!extra.isEmpty()) {
            md.append("### Also worth checking\n\n");
            extra.forEach(c -> md.append(bullet(c)));
            md.append('\n');
        }
        if (!overstated.isEmpty()) {
            md.append("### Possibly overstated above\n\n");
            overstated.forEach(c -> md.append(bullet(c)));
            md.append('\n');
        }

        if (!report.changes().isEmpty()) {
            md.append("<details><summary>").append(report.changes().size())
                    .append(" contract change(s)</summary>\n\n");
            for (var c : report.changes()) {
                md.append("- ").append(c.kind()).append(": ").append(c.service()).append(" `")
                        .append(c.contract()).append('`');
                if (c.field() != null) {
                    md.append(" field `").append(c.field()).append('`');
                }
                md.append('\n');
            }
            md.append("\n</details>\n\n");
        }
        if (!report.unresolved().isEmpty()) {
            md.append("> Some links could not be analyzed (").append(report.unresolved().size())
                    .append("), so other dependents may be missing.\n\n");
        }

        md.append("<sub>");
        if (model != null) {
            md.append("Rule-based contract analysis plus an AI review by ").append(model)
                    .append(". The AI can raise the risk but not lower it.");
        } else {
            md.append("Rule-based contract analysis only.");
        }
        if (note != null) {
            md.append(' ').append(note);
        }
        md.append("</sub>\n");
        return md.toString();
    }

    private static String bullet(AiReview.Concern c) {
        String file = c.file() == null || c.file().isBlank() ? "" : " (`" + c.file().strip() + "`)";
        return "- **" + c.service() + "** (" + c.severity() + "): " + oneLine(c.explanation()) + file + "\n";
    }

    private static String cell(String text) {
        return oneLine(text).replace("|", "\\|");
    }

    private static String oneLine(String text) {
        return text == null ? "" : text.replaceAll("\\s+", " ").strip();
    }
}
