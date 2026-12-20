package com.sia.analyzer.impact;

import com.sia.analyzer.review.PrComment;
import com.sia.analyzer.review.PrCommentService;
import com.sia.analyzer.scan.DependencyMap;
import com.sia.analyzer.workspace.Workspace;
import com.sia.analyzer.workspace.Workspace.Repo;
import org.springframework.stereotype.Service;

/**
 * Compares the services of one repository at git ref base with head: another ref, or the files on disk
 * when head is null, so uncommitted changes can be checked before pushing. The services in other
 * repositories are taken as they are now, because a change in one repository has to work with them.
 */
@Service
public class ImpactService {

    private final Workspace workspace;
    private final ImpactAnalyzer analyzer;
    private final GitSnapshots snapshots;
    private final PrCommentService comments;

    public ImpactService(Workspace workspace, ImpactAnalyzer analyzer, GitSnapshots snapshots,
                         PrCommentService comments) {
        this.workspace = workspace;
        this.analyzer = analyzer;
        this.snapshots = snapshots;
        this.comments = comments;
    }

    /** repository: its name, which may be left out when there is only one. */
    public ImpactReport report(String repository, String base, String head) {
        return compare(workspace.repository(repository), base, head, (report, after) -> report);
    }

    public PrComment comment(String repository, String base, String head) {
        return comment(workspace.repository(repository), base, head);
    }

    /** The same comparison, plus Claude's review, written up as a pull request comment. */
    public PrComment comment(Repo repo, String base, String head) {
        String diff = snapshots.diff(repo.folder(), base, head);
        return compare(repo, base, head, (report, after) -> comments.write(report, after, diff));
    }

    private interface Result<T> {
        T from(ImpactReport report, DependencyMap head);
    }

    private <T> T compare(Repo repo, String base, String head, Result<T> result) {
        return workspace.read(() -> {
            try (GitSnapshots.Snapshot before = snapshots.export(repo.folder(), base)) {
                DependencyMap old = workspace.scan(repo, before.folder());
                if (head == null) {
                    DependencyMap now = workspace.scan();
                    return result.from(analyzer.analyze(old, now), now);
                }
                try (GitSnapshots.Snapshot after = snapshots.export(repo.folder(), head)) {
                    DependencyMap now = workspace.scan(repo, after.folder());
                    return result.from(analyzer.analyze(old, now), now);
                }
            }
        });
    }
}
