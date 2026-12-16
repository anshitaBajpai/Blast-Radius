package com.sia.analyzer.incident;

import com.sia.analyzer.impact.GitSnapshots;
import com.sia.analyzer.impact.GitSnapshots.Commit;
import com.sia.analyzer.knowledge.KnowledgeBase;
import com.sia.analyzer.knowledge.KnowledgeBase.Hit;
import com.sia.analyzer.knowledge.KnowledgeRepository;
import com.sia.analyzer.scan.DependencyMap;
import com.sia.analyzer.scan.DependencyScanner;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Gathers what an engineer would look at first: the service's links, recent changes and similar incidents. */
@Component
public class EvidenceCollector {

    private static final Logger log = LoggerFactory.getLogger(EvidenceCollector.class);
    private static final int MAX_COMMITS = 10;
    private static final int MAX_DOCUMENTS = 4;
    /** A long stack trace would drown out the alert's name in the search. */
    private static final int MAX_QUESTION = 600;

    private final DependencyScanner scanner;
    private final GitSnapshots git;
    private final KnowledgeBase knowledge;
    private final KnowledgeRepository documents;
    private final Path root;
    private final Duration lookback;

    public EvidenceCollector(DependencyScanner scanner, GitSnapshots git, KnowledgeBase knowledge,
                             KnowledgeRepository documents, @Value("${analyzer.scan.root}") Path root,
                             @Value("${analyzer.incident.lookback}") Duration lookback) {
        this.scanner = scanner;
        this.git = git;
        this.knowledge = knowledge;
        this.documents = documents;
        this.root = root;
        this.lookback = lookback;
    }

    /** A source that fails is listed as a gap: a note with less evidence is better than no note. */
    Evidence collect(Alert alert) {
        List<String> gaps = new ArrayList<>();
        DependencyMap map = scanner.scan(root);
        String service = affectedService(alert, map.services());
        if (service == null) {
            gaps.add("The alert does not name a known service, so all services were considered.");
        }
        Set<String> related = service == null ? new TreeSet<>(map.services()) : map.withNeighbours(service);

        List<Commit> commits = List.of();
        try {
            // Excluding by name, not including, keeps a folder that is named differently from its service
            List<String> unrelated = map.services().stream().filter(s -> !related.contains(s)).toList();
            commits = git.recentCommits(root, unrelated, Instant.now().minus(lookback), MAX_COMMITS);
        } catch (RuntimeException e) {
            log.warn("Could not read recent commits", e);
            gaps.add("Recent commits could not be read.");
        }

        List<Hit> similar = List.of();
        Map<String, String> texts = new HashMap<>();
        try {
            String question = alert.name() + "\n" + alert.details();
            similar = knowledge.search(question.substring(0, Math.min(question.length(), MAX_QUESTION)),
                    service, null, MAX_DOCUMENTS);
            similar.forEach(hit -> texts.put(hit.id(), documents.text(hit.id())));
        } catch (KnowledgeBase.NotIndexedException e) {
            gaps.add("The knowledge base is not indexed, so similar incidents are missing.");
        } catch (RuntimeException e) {
            log.warn("Could not search the knowledge base", e);
            gaps.add("The knowledge base could not be searched.");
        }
        return new Evidence(alert, service, map, related, commits, similar, texts, gaps);
    }

    /** The service the alert names in a field, or else the first one mentioned in its name or details. */
    static String affectedService(Alert alert, List<String> known) {
        if (alert.service() != null && known.contains(alert.service())) {
            return alert.service();
        }
        if (known.isEmpty()) {
            return null;
        }
        List<String> longestFirst = known.stream()
                .sorted(Comparator.comparingInt(String::length).reversed()).map(Pattern::quote).toList();
        // Not part of a longer name, so "order-service" is not found in "reorder-service"
        Matcher mention = Pattern.compile("(?<![\\w-])(" + String.join("|", longestFirst) + ")(?![\\w-])")
                .matcher(alert.name() + "\n" + alert.details());
        return mention.find() ? mention.group(1) : null;
    }
}
