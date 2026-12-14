package com.sia.analyzer.impact;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GitSnapshotsTests {

    @TempDir
    Path repo;

    private final GitSnapshots snapshots = new GitSnapshots();

    @Test
    void exportsAFolderAsItWasAtACommit() throws Exception {
        Path services = Files.createDirectories(repo.resolve("services/a"));
        git("init", "-q");
        Files.writeString(services.resolve("Api.java"), "v1");
        git("add", ".");
        git("-c", "user.name=test", "-c", "user.email=test@example.com", "commit", "-q", "-m", "v1");
        Files.writeString(services.resolve("Api.java"), "v2");

        try (GitSnapshots.Snapshot snapshot = snapshots.export(repo.resolve("services"), "HEAD")) {
            assertThat(snapshot.folder().resolve("a/Api.java")).hasContent("v1");
            Path root = snapshot.root();
            snapshot.close();
            assertThat(root).doesNotExist();
        }
    }

    @Test
    void aFolderThatDidNotExistYetComesBackEmpty() throws Exception {
        git("init", "-q");
        Files.writeString(repo.resolve("README.md"), "v1");
        git("add", ".");
        git("-c", "user.name=test", "-c", "user.email=test@example.com", "commit", "-q", "-m", "v1");
        Path services = Files.createDirectories(repo.resolve("services"));

        try (GitSnapshots.Snapshot snapshot = snapshots.export(services, "HEAD")) {
            assertThat(snapshot.folder()).isEmptyDirectory();
        }
    }

    /** Big enough that git cannot write the whole archive into the pipe buffer at once. */
    @Test
    void exportsLargeFolders() throws Exception {
        Path services = Files.createDirectories(repo.resolve("services"));
        git("init", "-q");
        for (int i = 0; i < 300; i++) {
            Files.writeString(services.resolve("File" + i + ".java"), ("class File" + i + " {}\n").repeat(50));
        }
        git("add", ".");
        git("-c", "user.name=test", "-c", "user.email=test@example.com", "commit", "-q", "-m", "many");

        try (GitSnapshots.Snapshot snapshot = snapshots.export(services, "HEAD")) {
            try (var files = Files.list(snapshot.folder())) {
                assertThat(files.count()).isEqualTo(300);
            }
        }
    }

    @Test
    void diffsAFolderAgainstACommit() throws Exception {
        Path services = Files.createDirectories(repo.resolve("services"));
        Files.writeString(repo.resolve("outside.txt"), "v1");
        git("init", "-q");
        Files.writeString(services.resolve("Api.java"), "SUCCEEDED");
        git("add", ".");
        git("-c", "user.name=test", "-c", "user.email=test@example.com", "commit", "-q", "-m", "v1");
        Files.writeString(services.resolve("Api.java"), "SUCCESS");
        Files.writeString(repo.resolve("outside.txt"), "v2");

        String diff = snapshots.diff(services, "HEAD", null);

        assertThat(diff).contains("-SUCCEEDED").contains("+SUCCESS").doesNotContain("outside.txt");
    }

    @Test
    void rejectsRefsThatCouldBeGitOptions() {
        assertThatThrownBy(() -> snapshots.export(repo, "--output=/tmp/x"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> snapshots.diff(repo, "HEAD", "--output=/tmp/x"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private void git(String... args) throws IOException, InterruptedException {
        List<String> command = new java.util.ArrayList<>(List.of("git"));
        command.addAll(List.of(args));
        Process process = new ProcessBuilder(command).directory(repo.toFile())
                .redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .start();
        process.getOutputStream().close();
        assertThat(process.waitFor()).as(String.join(" ", command)).isZero();
    }
}
