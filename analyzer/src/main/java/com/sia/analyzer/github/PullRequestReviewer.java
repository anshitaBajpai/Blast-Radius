package com.sia.analyzer.github;

import com.sia.analyzer.impact.GitSnapshots;
import com.sia.analyzer.impact.ImpactService;
import com.sia.analyzer.review.PrComment;
import com.sia.analyzer.workspace.Workspace;
import com.sia.analyzer.workspace.Workspace.Repo;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.Executor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

/** Reviews pull requests in the background and keeps one comment per pull request up to date. */
@Service
public class PullRequestReviewer {

    private static final Logger log = LoggerFactory.getLogger(PullRequestReviewer.class);

    private final GitSnapshots git;
    private final ImpactService impact;
    private final GitHubClient github;
    private final Executor executor;
    private final Workspace workspace;
    private final MeterRegistry metrics;
    /** The newest version of each pull request that is being reviewed, by owner/name#number. */
    private final Map<String, PullRequest> newest = new HashMap<>();

    public PullRequestReviewer(GitSnapshots git, ImpactService impact, GitHubClient github,
                               @Qualifier("applicationTaskExecutor") Executor executor,
                               Workspace workspace, MeterRegistry metrics) {
        this.git = git;
        this.impact = impact;
        this.github = github;
        this.executor = executor;
        this.workspace = workspace;
        this.metrics = metrics;
    }

    /** Whether the analyzer scans this repository (owner/name). */
    public boolean covers(String repository) {
        return workspace.forGitHub(repository).isPresent();
    }

    private static String key(PullRequest pr) {
        return pr.repository().toLowerCase(java.util.Locale.ROOT) + "#" + pr.number();
    }

    /**
     * Starts a review. If this pull request is already being reviewed, the new version follows when that
     * review ends, so an older result can never replace a newer one.
     */
    public synchronized void review(PullRequest pr) {
        if (newest.put(key(pr), pr) != null) {
            return;
        }
        try {
            executor.execute(() -> reviewUntilNewest(pr));
        } catch (RuntimeException e) {
            newest.remove(key(pr));
            throw e;
        }
    }

    private void reviewUntilNewest(PullRequest first) {
        for (PullRequest pr = first; pr != null; pr = next(pr)) {
            Timer.Sample time = Timer.start(metrics);
            String outcome = "error";
            try {
                outcome = reviewOnce(pr) ? "success" : "outdated";
            } catch (RuntimeException | Error e) { // an Error too, or this pull request would be stuck as running
                log.error("Review of pull request {} at {} failed", pr.number(), pr.head(), e);
            }
            time.stop(metrics.timer("analyzer.github.review", "outcome", outcome));
        }
    }

    /** The version that arrived while done was being reviewed, or null. */
    private synchronized PullRequest next(PullRequest done) {
        return newest.remove(key(done), done) ? null : newest.get(key(done));
    }

    private synchronized boolean isNewest(PullRequest pr) {
        return newest.get(key(pr)).equals(pr);
    }

    /** False if a newer version arrived meanwhile, so nothing was posted. */
    private boolean reviewOnce(PullRequest pr) {
        Repo repo = workspace.forGitHub(pr.repository()).orElseThrow(
                () -> new IllegalStateException("No longer scanned: " + pr.repository()));
        workspace.fetch(repo, pr.base(), pr.head());
        // Not base itself: what others merged since the branch was made is not this pull request's doing
        String start = git.mergeBase(repo.gitFolder(), pr.base(), pr.head());
        PrComment comment = impact.comment(repo, start, pr.head());
        if (!isNewest(pr)) {
            return false;
        }
        github.comment(pr.repository(), pr.number(), comment.markdown()
                + "\n<sub>Checked commit " + pr.head().substring(0, 10) + ".</sub>\n");
        log.info("Commented on {}#{}: {} risk", pr.repository(), pr.number(), comment.risk());
        return true;
    }
}
