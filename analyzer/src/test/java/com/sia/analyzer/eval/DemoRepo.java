package com.sia.analyzer.eval;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** A git repository with a copy of the demo services, in which tests can make and commit mistakes. */
public final class DemoRepo {

    /** Replaces text in a file, whose path starts at the demo-services folder. */
    public record Edit(String file, String from, String to) {
    }

    private final Path root;

    public DemoRepo(Path root) throws IOException, InterruptedException {
        this.root = root;
        Path source = Path.of("../demo-services");
        try (var files = Files.walk(source)) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                Path relative = source.relativize(file);
                if (relative.toString().contains("target")) {
                    continue;
                }
                Path copy = services().resolve(relative.toString());
                Files.createDirectories(copy.getParent());
                // The same line endings on every machine, so edits that span lines always match
                Files.writeString(copy, Files.readString(file).replace("\r\n", "\n"));
            }
        }
        git("init", "-q");
        git("add", ".");
        commit("Add services", "2020-01-01T00:00:00Z"); // too old to be a suspect
    }

    public Path services() {
        return root.resolve("demo-services");
    }

    public void apply(List<Edit> edits) throws IOException {
        for (Edit edit : edits) {
            replace(edit.file(), edit.from(), edit.to());
        }
    }

    public void replace(String file, String old, String changed) throws IOException {
        Path path = services().resolve(file);
        String text = Files.readString(path);
        assertThat(text).as("text to replace in " + file).contains(old);
        Files.writeString(path, text.replace(old, changed));
    }

    public void commit(String message) throws IOException, InterruptedException {
        commit(message, null);
    }

    /** Throws away uncommitted edits. */
    public void reset() throws IOException, InterruptedException {
        git("checkout", "-q", "--", ".");
    }

    private void commit(String message, String date) throws IOException, InterruptedException {
        run(date, "-c", "user.name=test", "-c", "user.email=test@example.com", "commit", "-q", "-a", "-m", message);
    }

    public void git(String... args) throws IOException, InterruptedException {
        run(null, args);
    }

    private void run(String date, String... args) throws IOException, InterruptedException {
        List<String> command = new ArrayList<>(List.of("git", "-c", "core.autocrlf=false"));
        command.addAll(List.of(args));
        ProcessBuilder builder = new ProcessBuilder(command).directory(root.toFile())
                .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD);
        if (date != null) {
            builder.environment().put("GIT_COMMITTER_DATE", date);
            builder.environment().put("GIT_AUTHOR_DATE", date);
        }
        Process process = builder.start();
        process.getOutputStream().close();
        assertThat(process.waitFor()).as(String.join(" ", command)).isZero();
    }
}
