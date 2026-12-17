package com.sia.analyzer.github;

import com.sia.analyzer.impact.GitSnapshots;
import com.sia.analyzer.impact.ImpactService;
import com.sia.analyzer.review.PrComment;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Executor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/** Reviews pull requests in the background and keeps one comment per pull request up to date. */
@Service
public class PullRequestReviewer {

    private static final Logger log = LoggerFactory.getLogger(PullRequestReviewer.class);

    private final GitSnapshots git;
    private final ImpactService impact;
    private final GitHubClient github;
    private final Executor executor;
    private final Path root;
    private final MeterRegistry metrics;
    /** The newest version of each pull request that is being reviewed, by number. */
    private final Map<Integer, PullRequest> newest = new HashMap<>();

    public PullRequestReviewer(GitSnapshots git, ImpactService impact, GitHubClient github,
                               @Qualifier("applicationTaskExecutor") Executor executor,
                               @Value("${analyzer.scan.root}") Path root, MeterRegistry metrics) {
        this.git = git;
        this.impact = impact;
        this.github = github;
        this.executor = executor;
        this.root = root;
        this.metrics = metrics;
    }

    /** Whether the scanned services are in a clone of this repository (owner/name). */
    public boolean covers(String repository) {
        String origin = git.originUrl(root).toLowerCase(Locale.ROOT).replaceFirst("(\\.git)?/?$", "");
        String name = repository.toLowerCase(Locale.ROOT);
        return !name.isEmpty() && (origin.endsWith("/" + name) || origin.endsWith(":" + name));
    }

    /**
     * Starts a review. If this pull request is already being reviewed, the new version follows when that
     * review ends, so an older result can never replace a newer one.
     */
    public synchronized void review(PullRequest pr) {
        if (newest.put(pr.number(), pr) != null) {
            return;
        }
        try {
            executor.execute(() -> reviewUntilNewest(pr));
        } catch (RuntimeException e) {
            newest.remove(pr.number());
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
        return newest.remove(done.number(), done) ? null : newest.get(done.number());
    }

    private synchronized boolean isNewest(PullRequest pr) {
        return newest.get(pr.number()).equals(pr);
    }

    /** False if a newer version arrived meanwhile, so nothing was posted. */
    private boolean reviewOnce(PullRequest pr) {
        git.fetch(root, pr.base(), pr.head());
        // Not base itself: what others merged since the branch was made is not this pull request's doing
        String start = git.mergeBase(root, pr.base(), pr.head());
        PrComment comment = impact.comment(start, pr.head());
        if (!isNewest(pr)) {
            return false;
        }
        github.comment(pr.repository(), pr.number(), comment.markdown()
                + "\n<sub>Checked commit " + pr.head().substring(0, 10) + ".</sub>\n");
        log.info("Commented on pull request {}: {} risk", pr.number(), comment.risk());
        return true;
    }
}
