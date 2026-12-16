package com.sia.analyzer.incident;

import static org.assertj.core.api.Assertions.assertThat;

import com.sia.analyzer.ai.ClaudeClient;
import com.sia.analyzer.eval.DemoRepo;
import com.sia.analyzer.impact.GitSnapshots;
import com.sia.analyzer.scan.DependencyMap;
import com.sia.analyzer.scan.DependencyScanner;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

/**
 * Calls the real Claude API, so it costs money and needs credentials. Skipped unless asked for:
 * mvn test -Dtest=RootCauseLiveTests -Dsia.liveClaude=true
 */
@EnabledIfSystemProperty(named = "sia.liveClaude", matches = "true")
class RootCauseLiveTests {

    @TempDir
    Path folder;

    /** No past incident is given, so Claude has to work it out from the commits and the dependency map. */
    @Test
    void blamesTheRightCommitInAnotherService() throws Exception {
        DemoRepo repo = new DemoRepo(folder);
        repo.replace("payment-service/src/main/java/com/demo/payment/domain/PaymentStatus.java", "SUCCEEDED", "SUCCESS");
        repo.replace("payment-service/src/main/java/com/demo/payment/service/PaymentService.java",
                "PaymentStatus.SUCCEEDED", "PaymentStatus.SUCCESS");
        repo.commit("Tidy up payment status names");
        repo.replace("order-service/src/main/java/com/demo/order/service/OrderService.java",
                "Not enough stock for ", "Out of stock: ");
        repo.commit("Reword the out-of-stock message"); // newer, but harmless
        DependencyMap map = new DependencyScanner().scan(repo.services());
        Alert alert = new Alert("Paid orders shown as failed", "order-service",
                "count: 57\n_raw: INFO PaymentEventListener : Order 42 is now PAYMENT_FAILED", null);
        var commits = new GitSnapshots().recentCommits(repo.services(), List.of(),
                Instant.now().minus(Duration.ofDays(7)), 10);

        var claude = new ClaudeClient("claude-opus-5-5", new SimpleMeterRegistry());
        String note = new RootCauseNote(claude, true).write(new Evidence(alert,
                "order-service", map, map.withNeighbours("order-service"), commits, List.of(), Map.of(), List.of()));
        System.out.println(note);

        assertThat(note).contains("- **Where:** payment-service").containsPattern("\\*\\*Commit:\\*\\* `\\w+` Tidy up");
    }
}
