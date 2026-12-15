package com.sia.analyzer.knowledge;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sia.analyzer.knowledge.KnowledgeDoc.Type;
import com.sia.analyzer.scan.DependencyScanner;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class KnowledgeLoaderTests {

    @TempDir
    Path root;

    private final KnowledgeLoader loader = new KnowledgeLoader();

    @Test
    void readsTheHeaderAndSplitsTheTextByHeading() throws IOException {
        write("incidents/inc-1.md", """
                ---
                title: Checkout down
                services: [order-service, payment-service]
                date: 2026-03-27
                severity: SEV1
                ---
                Intro.
                ## Fix
                ```bash
                ## a shell comment, not a heading
                restart
                ```
                ## Empty
                """);

        KnowledgeDoc doc = loader.load(root).getFirst();

        assertThat(doc.id()).isEqualTo("inc-1");
        assertThat(doc.type()).isEqualTo(Type.INCIDENT);
        assertThat(doc.services()).containsExactly("order-service", "payment-service");
        assertThat(doc.date()).isEqualTo("2026-03-27");
        assertThat(doc.severity()).isEqualTo("SEV1");
        assertThat(doc.sections()).extracting(KnowledgeDoc.Section::heading).containsExactly("Overview", "Fix");
        assertThat(doc.sections().get(1).text()).contains("## a shell comment", "restart");
    }

    @Test
    void namesTheFileThatIsWrong() throws IOException {
        write("runbooks/bad.md", "no header");
        assertThatThrownBy(() -> loader.load(root)).hasMessageContaining("bad.md: must start with a header");

        write("runbooks/bad.md", "---\ntitle: Never closed\n");
        assertThatThrownBy(() -> loader.load(root)).hasMessageContaining("bad.md: must start with a header");

        write("runbooks/bad.md", "---\nservices: [a]\n---\ntext");
        assertThatThrownBy(() -> loader.load(root)).hasMessageContaining("bad.md: title is missing");

        write("runbooks/bad.md", "---\ntitle: T\nservices: a\n---\ntext");
        assertThatThrownBy(() -> loader.load(root)).hasMessageContaining("bad.md: services must be a list");

        write("runbooks/bad.md", "---\ntitle: [T\n---\ntext");
        assertThatThrownBy(() -> loader.load(root)).hasMessageContaining("bad.md: header is not valid YAML");

        write("runbooks/bad.md", "---\ntitle: T\nservices: [a]\n---\n");
        assertThatThrownBy(() -> loader.load(root)).hasMessageContaining("bad.md: has no text");
    }

    @Test
    void projectDocumentsOnlyNameServicesThatExist() {
        var services = new DependencyScanner().scan(Path.of("../demo-services")).services();

        var docs = loader.load(Path.of("../knowledge-base"));

        assertThat(docs).extracting(KnowledgeDoc::type).contains(Type.RUNBOOK, Type.INCIDENT);
        assertThat(docs).allSatisfy(doc -> assertThat(services).containsAll(doc.services()));
        assertThat(docs).filteredOn(doc -> doc.type() == Type.INCIDENT).allSatisfy(doc -> {
            assertThat(doc.date()).matches("\\d{4}-\\d{2}-\\d{2}");
            assertThat(doc.severity()).startsWith("SEV");
        });
    }

    private void write(String file, String text) throws IOException {
        Path path = root.resolve(file);
        Files.createDirectories(path.getParent());
        Files.writeString(path, text);
    }
}
