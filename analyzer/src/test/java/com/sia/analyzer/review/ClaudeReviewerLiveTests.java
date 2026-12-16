package com.sia.analyzer.review;

import static org.assertj.core.api.Assertions.assertThat;

import com.sia.analyzer.ai.ClaudeClient;
import com.sia.analyzer.impact.ImpactReport;
import com.sia.analyzer.impact.ImpactReport.Risk;
import com.sia.analyzer.scan.DependencyMap;
import com.sia.analyzer.scan.DependencyScanner;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/**
 * Calls the real Claude API, so it costs money and needs credentials. Skipped unless asked for:
 * mvn test -Dtest=ClaudeReviewerLiveTests -Dsia.liveClaude=true
 */
@EnabledIfSystemProperty(named = "sia.liveClaude", matches = "true")
class ClaudeReviewerLiveTests {

    /** Renaming an enum value is invisible to the contract rules: the payload field stays a String. */
    private static final String ENUM_RENAME = """
            diff --git a/demo-services/payment-service/src/main/java/com/demo/payment/domain/PaymentStatus.java b/demo-services/payment-service/src/main/java/com/demo/payment/domain/PaymentStatus.java
            --- a/demo-services/payment-service/src/main/java/com/demo/payment/domain/PaymentStatus.java
            +++ b/demo-services/payment-service/src/main/java/com/demo/payment/domain/PaymentStatus.java
            @@ -1,6 +1,6 @@
             package com.demo.payment.domain;

             public enum PaymentStatus {
            -    SUCCEEDED,
            +    SUCCESS,
                 FAILED
             }
            """;

    @Test
    void findsTheEnumRenameTheRulesCannotSee() {
        DependencyMap map = new DependencyScanner().scan(Path.of("../demo-services"));
        ImpactReport rules = new ImpactReport(Risk.NONE, List.of(), List.of(), List.of());
        ClaudeClient claude = new ClaudeClient("claude-opus-5-5", new SimpleMeterRegistry());

        PrComment comment = new PrCommentService(claude, true).write(rules, map, ENUM_RENAME);
        System.out.println(comment.markdown());

        assertThat(comment.aiNote()).isNull();
        assertThat(comment.risk()).isIn(Risk.MEDIUM, Risk.HIGH);
        assertThat(comment.ai().concerns()).extracting(AiReview.Concern::service)
                .contains("order-service", "notification-service");
    }
}
