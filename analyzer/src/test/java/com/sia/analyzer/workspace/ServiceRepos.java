package com.sia.analyzer.workspace;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Stands in for a GitHub organisation called acme in which every demo service has its own repository,
 * named after the service.
 */
public final class ServiceRepos {

    public static final List<String> SERVICES =
            List.of("inventory-service", "notification-service", "order-service", "payment-service");

    private final Path root;

    public ServiceRepos(Path root) throws IOException, InterruptedException {
        this.root = root;
        for (String service : SERVICES) {
            create(service, null, service);
        }
    }

    /**
     * A new repository with copies of demo services.
     *
     * @param subfolder where the services go; null puts the only service at the top
     */
    public void create(String repository, String subfolder, String... services) throws IOException, InterruptedException {
        Path dir = Files.createDirectories(path(repository));
        for (String service : services) {
            Path source = Path.of("../demo-services", service);
            Path target = subfolder == null ? dir : dir.resolve(subfolder).resolve(service);
            try (var files = Files.walk(source)) {
                for (Path file : files.filter(Files::isRegularFile).toList()) {
                    Path relative = source.relativize(file);
                    if (!relative.toString().contains("target")) {
                        Path copy = target.resolve(relative.toString());
                        Files.createDirectories(copy.getParent());
                        Files.writeString(copy, Files.readString(file).replace("\r\n", "\n"));
                    }
                }
            }
        }
        git(repository, "init", "-q", "-b", "main");
        git(repository, "add", ".");
        commit(repository, "Add services", "2020-01-01T00:00:00Z"); // too old to be a suspect
    }

    public Path path(String repository) {
        return root.resolve("acme").resolve(repository);
    }

    /** What git clones, with forward slashes so it looks the same on every system. */
    public String url(String repository) {
        return path(repository).toAbsolutePath().toString().replace('\\', '/');
    }

    /** Replaces text in a file, whose path starts at the top of the repository. */
    public void replace(String repository, String file, String old, String changed) throws IOException {
        Path path = path(repository).resolve(file);
        String text = Files.readString(path);
        assertThat(text).as("text to replace in " + file).contains(old);
        Files.writeString(path, text.replace(old, changed));
    }

    /** Commits every change and returns the new commit's hash. date: null for now. */
    public String commit(String repository, String message, String date) throws IOException, InterruptedException {
        run(repository, date, "-c", "user.name=test", "-c", "user.email=test@example.com",
                "commit", "-q", "-a", "-m", message);
        return git(repository, "rev-parse", "HEAD").strip();
    }

    /** Runs git in the repository and returns what it printed. */
    public String git(String repository, String... args) throws IOException, InterruptedException {
        return run(repository, null, args);
    }

    private String run(String repository, String date, String... args) throws IOException, InterruptedException {
        List<String> command = new ArrayList<>(List.of("git", "-c", "core.autocrlf=false"));
        command.addAll(List.of(args));
        ProcessBuilder builder = new ProcessBuilder(command).directory(path(repository).toFile()).redirectErrorStream(true);
        if (date != null) {
            builder.environment().put("GIT_COMMITTER_DATE", date);
            builder.environment().put("GIT_AUTHOR_DATE", date);
        }
        Process process = builder.start();
        process.getOutputStream().close();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertThat(process.waitFor()).as(String.join(" ", command) + "\n" + output).isZero();
        return output;
    }
}
