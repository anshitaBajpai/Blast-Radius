package com.sia.analyzer.incident;

import static org.assertj.core.api.Assertions.assertThat;

import com.sia.analyzer.eval.DemoRepo;
import com.sia.analyzer.impact.GitSnapshots;
import com.sia.analyzer.impact.GitSnapshots.Commit;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RecentCommitsTests {

    private static final String STATUS = "payment-service/src/main/java/com/demo/payment/domain/PaymentStatus.java";
    private static final String STOCK = "inventory-service/src/main/resources/application.yml";

    @TempDir
    Path folder;

    private final GitSnapshots git = new GitSnapshots();

    @Test
    void findsNewCommitsButNotOldOrExcludedOnes() throws Exception {
        DemoRepo repo = new DemoRepo(folder);
        repo.replace(STATUS, "SUCCEEDED", "SUCCESS");
        repo.commit("Rename status");
        repo.replace(STOCK, "8083", "8093");
        repo.commit("Move port");

        assertThat(recent(repo, List.of())).extracting(Commit::subject).containsExactly("Move port", "Rename status");

        List<Commit> withoutInventory = recent(repo, List.of("inventory-service"));
        assertThat(withoutInventory).extracting(Commit::subject).containsExactly("Rename status");
        assertThat(withoutInventory.getFirst().diff()).contains("-    SUCCEEDED,", "+    SUCCESS,");
    }

    @Test
    void aDiffLeavesOutExcludedServicesAndTheAuthor() throws Exception {
        DemoRepo repo = new DemoRepo(folder);
        repo.replace(STATUS, "SUCCEEDED", "SUCCESS");
        repo.replace(STOCK, "8083", "8093");
        repo.commit("Two services at once");

        Commit commit = recent(repo, List.of("inventory-service")).getFirst();

        assertThat(commit.diff()).contains("SUCCESS").doesNotContain("8093", "test@example.com");
    }

    /** The branch commit is old, but its change only reached this branch with the merge. */
    @Test
    void aMergedBranchIsOneCommitWithItsChanges() throws Exception {
        DemoRepo repo = new DemoRepo(folder);
        repo.git("branch", "-M", "main");
        repo.git("checkout", "-q", "-b", "feature");
        repo.replace(STATUS, "SUCCEEDED", "SUCCESS");
        repo.commit("Rename status");
        repo.git("checkout", "-q", "main");
        repo.git("-c", "user.name=test", "-c", "user.email=test@example.com", "merge", "-q", "--no-ff",
                "-m", "Merge feature", "feature");

        List<Commit> commits = recent(repo, List.of());

        assertThat(commits).extracting(Commit::subject).containsExactly("Merge feature");
        assertThat(commits.getFirst().diff()).contains("+    SUCCESS,");
    }

    @Test
    void theFirstCommitOfARepositoryWorksToo() throws Exception {
        DemoRepo repo = new DemoRepo(folder);

        List<Commit> all = git.recentCommits(repo.services(), List.of(), Instant.EPOCH, 10);

        assertThat(all).hasSize(1);
        assertThat(all.getFirst().diff()).contains("+++ b/demo-services/" + STATUS);
        assertThat(Files.exists(repo.services())).isTrue();
    }

    private List<Commit> recent(DemoRepo repo, List<String> exclude) {
        return git.recentCommits(repo.services(), exclude, Instant.now().minus(Duration.ofDays(7)), 10);
    }
}
