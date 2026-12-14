package com.sia.analyzer.impact;

import static org.assertj.core.api.Assertions.assertThat;

import com.sia.analyzer.impact.ImpactReport.Risk;
import com.sia.analyzer.scan.DependencyMap;
import com.sia.analyzer.scan.DependencyScanner;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Each test edits a copy of the demo services the way a pull request would, then checks the verdict. */
class ImpactAnalyzerTests {

    private static final Path DEMO = Path.of("../demo-services");
    private static final DependencyScanner SCANNER = new DependencyScanner();
    private static final DependencyMap BASE = SCANNER.scan(DEMO);

    @TempDir
    Path tmp;

    private final ImpactAnalyzer analyzer = new ImpactAnalyzer();

    private record Edit(String file, String from, String to) {
    }

    @Test
    void noChangeMeansNoRisk() {
        ImpactReport report = analyze();
        assertThat(report.risk()).isEqualTo(Risk.NONE);
        assertThat(report.changes()).isEmpty();
    }

    @Test
    void renamingAFieldOfAnEndpointNobodyCallsIsLowRisk() {
        ImpactReport report = analyze(new Edit("inventory-service/src/main/java/com/demo/inventory/api/ReserveRequest.java",
                "String orderId", "String orderRef"));

        assertThat(report.risk()).isEqualTo(Risk.LOW);
        assertThat(report.changes()).extracting(c -> c.kind() + " " + c.field())
                .containsExactlyInAnyOrder("FIELD_REMOVED orderId", "FIELD_ADDED orderRef");
        assertThat(report.impacts()).isEmpty();
    }

    @Test
    void removingAnEventFieldNobodyReadsIsLowRisk() {
        ImpactReport report = analyze(new Edit("order-service/src/main/java/com/demo/order/messaging/OrderCreatedEvent.java",
                "String currency,\n        Instant createdAt)", "String currency)"));

        assertThat(report.risk()).isEqualTo(Risk.LOW);
        assertThat(report.impacts()).isEmpty();
    }

    @Test
    void renamingAnEventFieldBreaksOnlyTheConsumersThatReadIt() {
        ImpactReport report = analyze(new Edit("payment-service/src/main/java/com/demo/payment/messaging/PaymentCompletedEvent.java",
                "String status,", "String state,"));

        assertThat(report.risk()).isEqualTo(Risk.HIGH);
        assertThat(impacts(report)).containsExactlyInAnyOrder(
                "order-service BREAKING FIELD_REMOVED status",
                "notification-service BREAKING FIELD_REMOVED status");
    }

    @Test
    void switchingAmountToCentsIsCaughtByTypeAndDocs() {
        ImpactReport report = analyze(
                new Edit("order-service/src/main/java/com/demo/order/messaging/OrderCreatedEvent.java",
                        "BigDecimal amount,", "long amount,"),
                new Edit("order-service/src/main/java/com/demo/order/messaging/OrderCreatedEvent.java",
                        "amount is in major units (e.g. dollars)", "amount is in minor units (e.g. cents)"));

        // inventory-service consumes order.created but never reads amount, so it is not affected
        assertThat(impacts(report)).containsExactlyInAnyOrder(
                "notification-service BREAKING FIELD_TYPE_CHANGED amount",
                "notification-service REVIEW DOC_CHANGED amount");
    }

    @Test
    void aUnitChangeWrittenOnlyInTheDocsAsksForReview() {
        ImpactReport report = analyze(new Edit("payment-service/src/main/java/com/demo/payment/api/ChargeRequest.java",
                "amount is in major units (e.g. 49.99 means $49.99)", "amount is in minor units (e.g. 4999 means $49.99)"));

        assertThat(report.risk()).isEqualTo(Risk.MEDIUM);
        assertThat(impacts(report)).containsExactly("order-service REVIEW DOC_CHANGED amount");
    }

    @Test
    void aResponseFieldThatBecomesNullableIsRisky() {
        ImpactReport report = analyze(new Edit("payment-service/src/main/java/com/demo/payment/api/ChargeResponse.java",
                "String status)", "@Nullable String status)"));

        assertThat(report.risk()).isEqualTo(Risk.MEDIUM);
        assertThat(impacts(report)).containsExactly("order-service RISKY FIELD_NOW_NULLABLE status");
    }

    @Test
    void aNewRequestFieldTheCallerDoesNotSendIsRisky() {
        ImpactReport report = analyze(new Edit("payment-service/src/main/java/com/demo/payment/api/ChargeRequest.java",
                "String currency)", "String currency, String idempotencyKey)"));

        assertThat(impacts(report)).containsExactly("order-service RISKY FIELD_ADDED idempotencyKey");
    }

    @Test
    void movingAnEndpointBreaksItsCallers() {
        ImpactReport report = analyze(new Edit("inventory-service/src/main/java/com/demo/inventory/api/InventoryController.java",
                "@GetMapping(\"/{sku}\")", "@GetMapping(\"/stock/{sku}\")"));

        assertThat(report.risk()).isEqualTo(Risk.HIGH);
        assertThat(impacts(report)).containsExactly("order-service BREAKING ENDPOINT_REMOVED null");
        assertThat(report.changes()).extracting(c -> c.kind() + " " + c.contract())
                .containsExactlyInAnyOrder("ENDPOINT_REMOVED GET /api/inventory/{sku}",
                        "ENDPOINT_ADDED GET /api/inventory/stock/{sku}");
    }

    @Test
    void renamingATopicBreaksEveryConsumer() {
        ImpactReport report = analyze(new Edit("payment-service/src/main/java/com/demo/payment/messaging/PaymentEventPublisher.java",
                "TOPIC = \"payment.completed\"", "TOPIC = \"payment.completed.v2\""));

        assertThat(impacts(report)).containsExactlyInAnyOrder(
                "order-service BREAKING TOPIC_REMOVED null",
                "notification-service BREAKING TOPIC_REMOVED null");
    }

    @Test
    void aPrThatAlsoUpdatesTheConsumerIsNotBreaking() {
        ImpactReport report = analyze(
                new Edit("payment-service/src/main/java/com/demo/payment/messaging/PaymentCompletedEvent.java",
                        "String status,", "String state,"),
                new Edit("order-service/src/main/java/com/demo/order/messaging/PaymentCompletedEvent.java",
                        "String status,", "String state,"),
                new Edit("order-service/src/main/java/com/demo/order/messaging/PaymentEventListener.java",
                        "event.status()", "event.state()"));

        assertThat(impacts(report)).containsExactly("notification-service BREAKING FIELD_REMOVED status");
    }

    private static Stream<String> impactStream(ImpactReport report) {
        return report.impacts().stream()
                .map(i -> i.service() + " " + i.severity() + " " + i.change().kind() + " " + i.change().field());
    }

    private static java.util.List<String> impacts(ImpactReport report) {
        return impactStream(report).toList();
    }

    private ImpactReport analyze(Edit... edits) {
        Path head = tmp.resolve("head");
        copySources(DEMO, head);
        for (Edit edit : edits) {
            Path file = head.resolve(edit.file());
            try {
                String text = Files.readString(file).replace("\r\n", "\n");
                assertThat(text).as("text to replace in " + edit.file()).contains(edit.from());
                Files.writeString(file, text.replace(edit.from(), edit.to()));
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        }
        return analyzer.analyze(BASE, SCANNER.scan(head));
    }

    /** Copies everything except build output. */
    private static void copySources(Path from, Path to) {
        try (Stream<Path> files = Files.walk(from)) {
            for (Path source : files.filter(Files::isRegularFile).toList()) {
                Path relative = from.relativize(source);
                if (relative.toString().replace('\\', '/').contains("/target/")) {
                    continue;
                }
                Path target = to.resolve(relative);
                Files.createDirectories(target.getParent());
                Files.copy(source, target);
            }
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }
}
