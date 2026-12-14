package com.sia.analyzer.scan;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Compares the scanner's output with the answer key for the demo services. */
class DependencyScannerTests {

    private static final Path DEMO = Path.of("../demo-services");

    private final DependencyMap map = new DependencyScanner().scan(DEMO);
    private final JsonNode expected = JsonMapper.shared().readTree(DEMO.resolve("expected-dependencies.json").toFile());

    @Test
    void findsEveryServiceAndLeavesNothingUnresolved() {
        assertThat(map.services()).containsExactlyInAnyOrderElementsOf(
                expected.get("services").valueStream().map(JsonNode::asString).toList());
        assertThat(map.unresolved()).isEmpty();
    }

    @Test
    void findsExposedEndpoints() {
        assertThat(map.exposes()).containsExactlyInAnyOrderElementsOf(expected.get("exposes").valueStream()
                .map(n -> new DependencyMap.Exposes(text(n, "service"), text(n, "method"), text(n, "path")))
                .toList());
    }

    @Test
    void findsRestCalls() {
        assertThat(map.calls()).containsExactlyInAnyOrderElementsOf(expected.get("calls").valueStream()
                .map(n -> new DependencyMap.Calls(text(n, "from"), text(n, "to"), text(n, "method"), text(n, "path"),
                        strings(n, "sends"), strings(n, "reads")))
                .toList());
    }

    @Test
    void findsProducersAndConsumers() {
        assertThat(map.produces()).containsExactlyInAnyOrderElementsOf(expected.get("produces").valueStream()
                .map(n -> new DependencyMap.Produces(text(n, "service"), text(n, "topic")))
                .toList());
        assertThat(map.consumes()).extracting(c -> c.service() + " " + c.topic())
                .containsExactlyInAnyOrderElementsOf(expected.get("consumes").valueStream()
                        .map(n -> text(n, "service") + " " + text(n, "topic"))
                        .toList());
    }

    @Test
    void findsWhichFieldsEachConsumerReads() {
        List<String> actual = map.consumes().stream()
                .map(c -> c.service() + " " + c.topic() + " " + c.fields().stream().sorted().toList())
                .toList();
        List<String> wanted = new ArrayList<>();
        for (JsonNode n : expected.get("fieldUsage")) {
            wanted.add(text(n, "consumer") + " " + text(n, "topic") + " "
                    + n.get("fields").valueStream().map(JsonNode::asString).sorted().toList());
        }
        assertThat(actual).containsExactlyInAnyOrderElementsOf(wanted);
    }

    @Test
    void recordsBodiesAndPayloadsWithTheirDocs() {
        Contracts.ServiceContract payment = map.contracts().stream()
                .filter(c -> c.service().equals("payment-service")).findFirst().orElseThrow();

        Contracts.Api charge = payment.apis().stream()
                .filter(a -> a.path().equals("/api/payments/charge")).findFirst().orElseThrow();
        assertThat(charge.request().type()).isEqualTo("ChargeRequest");
        assertThat(charge.request().doc()).contains("major units");
        assertThat(charge.request().field("amount").orElseThrow().type()).isEqualTo("BigDecimal");
        assertThat(charge.response().fields()).extracting(Contracts.Field::name)
                .containsExactly("paymentId", "orderId", "status");

        assertThat(payment.events()).singleElement().satisfies(event -> {
            assertThat(event.topic()).isEqualTo("payment.completed");
            assertThat(event.payload().fields()).extracting(Contracts.Field::name)
                    .containsExactly("paymentId", "orderId", "amount", "currency", "status", "completedAt");
        });
    }

    private static List<String> strings(JsonNode node, String field) {
        return node.get(field).valueStream().map(JsonNode::asString).toList();
    }

    private static String text(JsonNode node, String field) {
        return node.get(field).asString();
    }
}
