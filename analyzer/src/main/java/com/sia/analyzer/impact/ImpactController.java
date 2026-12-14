package com.sia.analyzer.impact;

import com.sia.analyzer.review.PrComment;
import com.sia.analyzer.review.PrCommentService;
import com.sia.analyzer.scan.DependencyMap;
import com.sia.analyzer.scan.DependencyScanner;
import java.nio.file.Path;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/impact")
public class ImpactController {

    private final DependencyScanner scanner;
    private final ImpactAnalyzer analyzer;
    private final GitSnapshots snapshots;
    private final PrCommentService comments;
    private final Path root;

    public ImpactController(DependencyScanner scanner, ImpactAnalyzer analyzer, GitSnapshots snapshots,
                            PrCommentService comments, @Value("${analyzer.scan.root}") Path root) {
        this.scanner = scanner;
        this.analyzer = analyzer;
        this.snapshots = snapshots;
        this.comments = comments;
        this.root = root;
    }

    /**
     * Compares the scanned services at git ref base with head: another ref, or by default the files
     * on disk, so uncommitted changes can be checked before pushing.
     */
    /**
     * Compares the scanned services at git ref base with head: another ref, or by default the files
     * on disk, so uncommitted changes can be checked before pushing.
     */
    @GetMapping
    public ImpactReport impact(@RequestParam(defaultValue = "HEAD") String base,
                               @RequestParam(required = false) String head) {
        return compare(base, head, (report, after) -> report);
    }

    /** The same comparison, plus Claude's review, written up as a pull request comment. */
    @GetMapping("/comment")
    public PrComment comment(@RequestParam(defaultValue = "HEAD") String base,
                             @RequestParam(required = false) String head) {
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

    @ExceptionHandler(IllegalArgumentException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public Map<String, String> badRequest(IllegalArgumentException e) {
        return Map.of("error", e.getMessage());
    }
}
