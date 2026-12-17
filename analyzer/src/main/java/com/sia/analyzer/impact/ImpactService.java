package com.sia.analyzer.impact;

import com.sia.analyzer.review.PrComment;
import com.sia.analyzer.review.PrCommentService;
import com.sia.analyzer.scan.DependencyMap;
import com.sia.analyzer.scan.DependencyScanner;
import java.nio.file.Path;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * Compares the scanned services at git ref base with head: another ref, or the files on disk when head
 * is null, so uncommitted changes can be checked before pushing.
 */
@Service
public class ImpactService {

    private final DependencyScanner scanner;
    private final ImpactAnalyzer analyzer;
    private final GitSnapshots snapshots;
    private final PrCommentService comments;
    private final Path root;

    public ImpactService(DependencyScanner scanner, ImpactAnalyzer analyzer, GitSnapshots snapshots,
                         PrCommentService comments, @Value("${analyzer.scan.root}") Path root) {
        this.scanner = scanner;
        this.analyzer = analyzer;
        this.snapshots = snapshots;
        this.comments = comments;
        this.root = root;
    }

    public ImpactReport report(String base, String head) {
        return compare(base, head, (report, after) -> report);
    }

    /** The same comparison, plus Claude's review, written up as a pull request comment. */
    public PrComment comment(String base, String head) {
        String diff = snapshots.diff(root, base, head);
        return compare(base, head, (report, after) -> comments.write(report, after, diff));
    }

    private interface Result<T> {
        T from(ImpactReport report, DependencyMap head);
    }

    private <T> T compare(String base, String head, Result<T> result) {
        try (GitSnapshots.Snapshot before = snapshots.export(root, base)) {
            DependencyMap old = scanner.scan(before.folder());
            if (head == null) {
                DependencyMap now = scanner.scan(root);
                return result.from(analyzer.analyze(old, now), now);
            }
            try (GitSnapshots.Snapshot after = snapshots.export(root, head)) {
                DependencyMap now = scanner.scan(after.folder());
                return result.from(analyzer.analyze(old, now), now);
            }
        }
    }
}
