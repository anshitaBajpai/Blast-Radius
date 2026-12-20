package com.sia.analyzer.incident;

import com.sia.analyzer.Markdown;
import com.sia.analyzer.ai.AiClient;
import com.sia.analyzer.ai.AiClient.AiException;
import com.sia.analyzer.impact.GitSnapshots.Commit;
import com.sia.analyzer.incident.RootCause.Confidence;
import com.sia.analyzer.incident.RootCause.Fact;
import com.sia.analyzer.knowledge.KnowledgeBase.Hit;
import com.sia.analyzer.knowledge.KnowledgeDoc.Type;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Asks Claude for the likely cause, checks the answer against the evidence and writes the note. */
@Component
public class RootCauseNote {

    private final AiClient ai;
    private final boolean aiEnabled;

    public RootCauseNote(AiClient ai, @Value("${analyzer.ai.enabled:true}") boolean aiEnabled) {
        this.ai = ai;
        this.aiEnabled = aiEnabled;
    }

    /** Markdown. Without an AI answer, the note still has the collected evidence. */
    String write(Evidence evidence) {
        List<String> gaps = new ArrayList<>(evidence.gaps());
        RootCause cause = null;
        if (aiEnabled) {
            try {
                cause = findCause(evidence);
            } catch (AiException e) {
                gaps.add("AI analysis unavailable: " + e.getMessage() + ".");
            }
        } else {
            gaps.add("AI analysis is turned off (analyzer.ai.enabled=false).");
        }
        return render(evidence, cause, gaps);
    }

    /** @throws AiException when Claude gave no usable answer */
    RootCause findCause(Evidence evidence) {
        return checked(ai.ask(RootCause.class, IncidentPrompt.SYSTEM, IncidentPrompt.user(evidence)), evidence);
    }

    /** Removes made-up services, commits and sources. A cause with no real evidence left is a guess. */
    private static RootCause checked(RootCause cause, Evidence evidence) {
        if (cause == null || cause.likelyCause() == null || cause.likelyCause().isBlank()
                || cause.confidence() == null) {
            throw new AiException("Claude returned an incomplete answer", null);
        }
        Set<String> commits = new HashSet<>();
        evidence.commits().forEach(commit -> commits.add(commit.hash()));
        Set<String> sources = new HashSet<>(commits);
        sources.addAll(List.of("alert", "dependency map"));
        evidence.documents().forEach(hit -> sources.add(hit.id()));

        List<Fact> facts = cause.evidence() == null ? List.of() : cause.evidence().stream()
                .filter(fact -> fact.source() != null && sources.contains(fact.source())
                        && fact.detail() != null && !fact.detail().isBlank())
                .toList();
        return new RootCause(Markdown.oneLine(cause.likelyCause()),
                facts.isEmpty() ? Confidence.LOW : cause.confidence(),
                evidence.map().services().contains(cause.originService()) ? cause.originService() : "",
                commits.contains(cause.commit()) ? cause.commit() : "",
                facts, cause.nextSteps() == null ? List.of() : cause.nextSteps());
    }

    private String render(Evidence evidence, RootCause cause, List<String> gaps) {
        StringBuilder md = new StringBuilder();
        Alert alert = evidence.alert();
        String service = evidence.service();
        md.append("# ").append(alert.name().isEmpty() ? "Unnamed alert" : Markdown.oneLine(alert.name()))
                .append("\n\n- **Service:** ").append(service == null ? "unknown" : service)
                .append(service == null ? "\n- **Services considered:** " : "\n- **Directly linked to:** ")
                .append(String.join(", ", evidence.related().stream().filter(s -> !s.equals(service)).toList()))
                .append('\n');
        if (alert.link() != null && alert.link().matches("https?://[^\\s<>]+")) {
            md.append("- **Alert:** <").append(alert.link()).append(">\n");
        }
        md.append('\n');
        if (cause != null) {
            cause(md, cause, evidence.commits());
        }

        md.append("## Recent changes\n\n");
        if (evidence.commits().isEmpty()) {
            md.append("No recent commits to these services were found.\n\n");
        } else {
            boolean several = evidence.commits().stream().anyMatch(commit -> !commit.repository().isEmpty());
            md.append(several ? "| Repository | Commit | When | What |\n|---|---|---|---|\n"
                    : "| Commit | When | What |\n|---|---|---|\n");
            for (Commit commit : evidence.commits()) {
                md.append("| ");
                if (several) {
                    md.append(Markdown.cell(commit.repository())).append(" | ");
                }
                md.append("`").append(commit.hash()).append("` | ").append(commit.when()).append(" | ")
                        .append(Markdown.cell(commit.subject())).append(" |\n");
            }
            md.append('\n');
        }
        if (!evidence.documents().isEmpty()) {
            md.append("## Closest runbooks and incidents\n\n");
            for (Hit hit : evidence.documents()) {
                md.append("- ").append(Markdown.oneLine(hit.title())).append(" (`")
                        .append(hit.type() == Type.RUNBOOK ? "runbooks/" : "incidents/").append(hit.id())
                        .append(".md`)\n");
            }
            md.append('\n');
        }

        md.append("---\n");
        if (cause != null) {
            md.append("Cause suggested by ").append(ai.model()).append(" from the evidence above. ")
                    .append("Confirm it before changing production. ");
        }
        md.append("Commit times show when code was merged, not when it was deployed.");
        gaps.forEach(gap -> md.append(' ').append(gap));
        return md.append('\n').toString();
    }

    private static void cause(StringBuilder md, RootCause cause, List<Commit> commits) {
        md.append("## Likely cause (").append(cause.confidence().name().toLowerCase(Locale.ROOT))
                .append(" confidence)\n\n").append(cause.likelyCause()).append("\n\n");
        if (!cause.originService().isEmpty()) {
            md.append("- **Where:** ").append(cause.originService()).append('\n');
        }
        commits.stream().filter(commit -> commit.hash().equals(cause.commit())).findFirst()
                .ifPresent(commit -> md.append("- **Commit:** `").append(commit.hash()).append("` ")
                        .append(Markdown.oneLine(commit.subject())).append('\n'));
        if (!cause.evidence().isEmpty()) {
            md.append("\n### Evidence\n\n");
            cause.evidence().forEach(fact -> md.append("- **").append(fact.source()).append(":** ")
                    .append(Markdown.oneLine(fact.detail())).append('\n'));
        }
        if (!cause.nextSteps().isEmpty()) {
            md.append("\n### Next steps\n\n");
            int number = 1;
            for (String step : cause.nextSteps()) {
                md.append(number++).append(". ").append(Markdown.oneLine(step)).append('\n');
            }
        }
        md.append('\n');
    }
}
