package com.sia.analyzer.knowledge;

import com.sia.analyzer.knowledge.KnowledgeDoc.Section;
import com.sia.analyzer.knowledge.KnowledgeDoc.Type;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.springframework.stereotype.Component;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.error.YAMLException;

/** Reads the Markdown files in runbooks/ and incidents/. Each starts with a YAML header between --- lines. */
@Component
public class KnowledgeLoader {

    public List<KnowledgeDoc> load(Path root) {
        if (!Files.isDirectory(root)) {
            throw new IllegalArgumentException("Knowledge base folder not found: " + root);
        }
        List<KnowledgeDoc> docs = new ArrayList<>();
        docs.addAll(loadFolder(root.resolve("runbooks"), Type.RUNBOOK));
        docs.addAll(loadFolder(root.resolve("incidents"), Type.INCIDENT));
        return docs;
    }

    private static List<KnowledgeDoc> loadFolder(Path folder, Type type) {
        if (!Files.isDirectory(folder)) {
            return List.of();
        }
        try (Stream<Path> files = Files.list(folder)) {
            return files.filter(file -> file.toString().endsWith(".md")).sorted()
                    .map(file -> read(file, type))
                    .toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static KnowledgeDoc read(Path file, Type type) {
        String name = file.getFileName().toString();
        List<String> lines;
        try {
            lines = Files.readAllLines(file);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read " + name, e);
        }
        int end = lines.isEmpty() || !lines.getFirst().strip().equals("---")
                ? -1 : lines.subList(1, lines.size()).indexOf("---") + 1;
        if (end < 1) {
            throw new IllegalArgumentException(name + ": must start with a header between --- lines");
        }
        Map<?, ?> header = header(name, String.join("\n", lines.subList(1, end)));
        String title = text(header.get("title"));
        if (title.isEmpty()) {
            throw new IllegalArgumentException(name + ": title is missing");
        }
        if (!(header.get("services") instanceof List<?> services) || services.isEmpty()) {
            throw new IllegalArgumentException(name + ": services must be a list, such as [order-service]");
        }
        List<Section> sections = sections(lines.subList(end + 1, lines.size()));
        if (sections.isEmpty()) {
            throw new IllegalArgumentException(name + ": has no text");
        }
        return new KnowledgeDoc(name.substring(0, name.length() - ".md".length()), type, title,
                services.stream().map(KnowledgeLoader::text).toList(),
                text(header.get("date")), text(header.get("severity")), sections);
    }

    private static Map<?, ?> header(String name, String yaml) {
        try {
            Object parsed = new Yaml(new SafeConstructor(new LoaderOptions())).load(yaml);
            return parsed instanceof Map<?, ?> map ? map : Map.of();
        } catch (YAMLException e) {
            throw new IllegalArgumentException(name + ": header is not valid YAML", e);
        }
    }

    private static String text(Object value) {
        return switch (value) {
            case null -> "";
            case Date date -> date.toInstant().atZone(ZoneOffset.UTC).toLocalDate().toString();
            default -> value.toString().strip();
        };
    }

    private static List<Section> sections(List<String> lines) {
        List<Section> sections = new ArrayList<>();
        String heading = "Overview";
        StringBuilder text = new StringBuilder();
        boolean inCode = false; // "## " inside a code block is a shell comment, not a heading
        for (String line : lines) {
            if (line.strip().startsWith("```")) {
                inCode = !inCode;
            }
            if (!inCode && line.startsWith("## ")) {
                add(sections, heading, text);
                heading = line.substring(3).strip();
                text.setLength(0);
            } else {
                text.append(line).append('\n');
            }
        }
        add(sections, heading, text);
        return sections;
    }

    private static void add(List<Section> sections, String heading, StringBuilder text) {
        if (!text.toString().isBlank()) {
            sections.add(new Section(heading, text.toString().strip()));
        }
    }
}
