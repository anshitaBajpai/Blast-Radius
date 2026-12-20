package com.sia.analyzer.impact;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.springframework.stereotype.Component;
import org.springframework.util.FileSystemUtils;

/** Exports a folder as it was at a git commit, so it can be scanned and compared with another version. */
@Component
public class GitSnapshots {

    /** Branch names, tags, hashes and HEAD~2 style refs. Never starts with '-', so it cannot be a git option. */
    private static final Pattern SAFE_REF = Pattern.compile("[A-Za-z0-9._/~^@{}][A-Za-z0-9._/~^@{}-]*");

    /** A temporary copy; close it to delete. */
    public record Snapshot(Path root, Path folder) implements AutoCloseable {

        @Override
        public void close() {
            try {
                FileSystemUtils.deleteRecursively(root);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
    }

    /**
     * folder must be inside a git working tree. The returned folder holds its contents at ref; it is
     * empty if the folder did not exist yet at that commit.
     */
    public Snapshot export(Path folder, String ref) {
        if (ref == null || !SAFE_REF.matcher(ref).matches()) {
            throw new IllegalArgumentException("Not a valid git ref: " + ref);
        }
        try {
            Path dir = folder.toRealPath();
            Result top = git(dir, "rev-parse", "--show-toplevel");
            if (top.exit() != 0) {
                throw new IllegalStateException("Not inside a git repository: " + dir);
            }
            Path repo = Path.of(top.output().trim()).toRealPath();
            if (git(repo, "rev-parse", "--verify", "--quiet", ref + "^{commit}").exit() != 0) {
                throw new IllegalArgumentException("Unknown git ref: " + ref);
            }
            String relative = repo.relativize(dir).toString().replace('\\', '/');
            Path target = Files.createTempDirectory("sia-snapshot-");
            try {
                Path result = Files.createDirectories(target.resolve(relative));
                boolean existed = relative.isEmpty()
                        || git(repo, "cat-file", "-e", ref + ":" + relative).exit() == 0;
                if (existed) {
                    unzip(repo, target, List.of("git", "archive", "--format=zip", ref, "--",
                            relative.isEmpty() ? "." : relative));
                }
                return new Snapshot(target, result);
            } catch (IOException | RuntimeException e) {
                FileSystemUtils.deleteRecursively(target);
                throw e;
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Unified diff of folder from base to head, or to the files on disk when head is null. Files that
     * git does not track yet are not included.
     */
    public String diff(Path folder, String base, String head) {
        for (String ref : head == null ? List.of(base) : List.of(base, head)) {
            if (!SAFE_REF.matcher(ref).matches()) {
                throw new IllegalArgumentException("Not a valid git ref: " + ref);
            }
        }
        try {
            Path dir = folder.toRealPath();
            Path repo = Path.of(git(dir, "rev-parse", "--show-toplevel").output().trim()).toRealPath();
            String relative = repo.relativize(dir).toString().replace('\\', '/');
            List<String> args = new ArrayList<>(List.of("-c", "core.quotepath=false", "diff", "--no-color",
                    "--no-ext-diff", "--no-textconv", base));
            if (head != null) {
                args.add(head);
            }
            args.add("--");
            args.add(relative.isEmpty() ? "." : relative);
            Result result = git(repo, args.toArray(String[]::new));
            if (result.exit() != 0) {
                throw new IllegalArgumentException("git diff failed for " + base + (head == null ? "" : ".." + head));
            }
            return result.output();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * A commit on the current branch.
     *
     * @param when       committer date, such as 2026-03-04T10:15:00+01:00
     * @param diff       only the files that were asked for
     * @param repository the repository's name when services come from several; otherwise empty
     */
    public record Commit(String hash, String when, String subject, String diff, String repository) {

        public Commit withRepository(String name) {
            return new Commit(hash, when, subject, diff, name);
        }
    }

    /**
     * The newest commits since a moment that changed folder, newest first. A merged branch counts as one
     * commit, dated when it was merged, because that is when its changes arrived on this branch.
     *
     * @param exclude subfolders to ignore
     */
    public List<Commit> recentCommits(Path folder, Collection<String> exclude, Instant since, int max) {
        try {
            Path dir = folder.toRealPath();
            List<String> paths = new ArrayList<>(List.of("--", "."));
            exclude.forEach(name -> paths.add(":(exclude,literal)" + name));
            List<String> log = new ArrayList<>(List.of("log", "--first-parent", "--since=" + since,
                    "--max-count=" + max, "--abbrev=10", "--format=%h%x1f%cI%x1f%s"));
            log.addAll(paths);
            Result result = git(dir, log.toArray(String[]::new));
            if (result.exit() != 0) {
                throw new IllegalStateException("Cannot read the git history of " + dir);
            }
            List<Commit> commits = new ArrayList<>();
            for (String line : result.output().lines().toList()) {
                String[] parts = line.split("\u001f", 3);
                List<String> show = new ArrayList<>(List.of("-c", "core.quotepath=false", "show", "-m",
                        "--first-parent", "--format=", "--no-color", "--no-ext-diff", "--no-textconv", parts[0]));
                show.addAll(paths);
                Result diff = git(dir, show.toArray(String[]::new));
                if (diff.exit() != 0) {
                    throw new IllegalStateException("Cannot read commit " + parts[0]);
                }
                commits.add(new Commit(parts[0], parts[1], parts[2], diff.output(), ""));
            }
            return commits;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Where the repository around folder was cloned from; empty if it has no remote called origin. */
    public String originUrl(Path folder) {
        try {
            Result result = git(folder.toRealPath(), "remote", "get-url", "origin");
            return result.exit() == 0 ? result.output().strip() : "";
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Downloads commits and their history from origin. Leaves branches and files alone, so it is safe in
     * a clone that someone is working in. Uses git's saved login, and never asks for one.
     */
    public void fetch(Path folder, String... commits) {
        fetch(folder, Map.of(), commits);
    }

    /** @param environment extra settings for git, such as a login */
    public void fetch(Path folder, Map<String, String> environment, String... commits) {
        List<String> args = new ArrayList<>(List.of("fetch", "--quiet", "--no-tags", "--no-write-fetch-head",
                "--recurse-submodules=no", "origin"));
        for (String commit : commits) {
            args.add(safe(commit));
        }
        network(folder, environment, args);
    }

    /** Brings origin's branches up to date, as origin/NAME. */
    public void fetchBranches(Path folder, Map<String, String> environment) {
        network(folder, environment, List.of("fetch", "--quiet", "--prune", "--no-tags",
                "--recurse-submodules=no", "origin"));
    }

    /** Clones without checking out files. target must not exist yet. */
    public void cloneInto(String url, Path target, Map<String, String> environment) {
        if (url.startsWith("-")) {
            throw new IllegalArgumentException("Not a repository address: " + url);
        }
        try {
            Files.createDirectories(target.getParent());
            network(target.getParent(), environment, List.of("clone", "--quiet", "--no-checkout",
                    "--no-tags", "--", url, target.getFileName().toString()));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Replaces the files in a clone with those of ref, discarding any edits. Only for clones that the
     * analyzer owns.
     */
    public void checkout(Path clone, String ref) {
        try {
            Result result = git(clone.toRealPath(), "-c", "advice.detachedHead=false", "checkout", "--quiet",
                    "--force", "--detach", safe(ref) + "^{commit}", "--");
            if (result.exit() != 0) {
                throw new IllegalStateException("Cannot check out " + ref + ". Does the branch exist?");
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The commit that ref points to, shortened. */
    public String shortHash(Path folder, String ref) {
        try {
            Result result = git(folder.toRealPath(), "rev-parse", "--short=10", "--verify", "--quiet",
                    safe(ref) + "^{commit}");
            if (result.exit() != 0) {
                throw new IllegalArgumentException("Unknown git ref: " + ref);
            }
            return result.output().strip();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String safe(String ref) {
        if (ref == null || !SAFE_REF.matcher(ref).matches()) {
            throw new IllegalArgumentException("Not a valid git ref: " + ref);
        }
        return ref;
    }

    /** A git command that talks to another machine: it may take long, and must never wait for a password. */
    private static void network(Path workingDir, Map<String, String> environment, List<String> args) {
        // Give up on a connection that has stalled for 30 seconds
        List<String> command = new ArrayList<>(List.of("git", "-c", "http.lowSpeedLimit=1000",
                "-c", "http.lowSpeedTime=30"));
        command.addAll(args);
        try {
            Path messages = Files.createTempFile("sia-git-", ".log");
            try {
                ProcessBuilder builder = new ProcessBuilder(command).directory(workingDir.toRealPath().toFile())
                        .redirectErrorStream(true).redirectOutput(messages.toFile());
                builder.environment().put("GIT_TERMINAL_PROMPT", "0");
                builder.environment().put("GCM_INTERACTIVE", "never");
                builder.environment().putAll(environment);
                if (waitFor(builder.start(), command, 600) != 0) {
                    throw new IllegalStateException("git " + args.getFirst() + " failed: "
                            + new String(Files.readAllBytes(messages), StandardCharsets.UTF_8).strip());
                }
            } finally {
                Files.deleteIfExists(messages);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The commit where two lines of work split. */
    public String mergeBase(Path folder, String one, String other) {
        if (!SAFE_REF.matcher(one).matches() || !SAFE_REF.matcher(other).matches()) {
            throw new IllegalArgumentException("Not a valid git ref: " + one + " or " + other);
        }
        try {
            Result result = git(folder.toRealPath(), "merge-base", one, other);
            if (result.exit() != 0) {
                throw new IllegalStateException("No common commit of " + one + " and " + other);
            }
            return result.output().strip();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void unzip(Path workingDir, Path target, List<String> command) throws IOException {
        Process process = new ProcessBuilder(command).directory(workingDir.toFile())
                .redirectError(ProcessBuilder.Redirect.DISCARD).start();
        try (ZipInputStream zip = new ZipInputStream(process.getInputStream())) {
            for (ZipEntry entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                Path out = target.resolve(entry.getName()).normalize();
                if (!out.startsWith(target)) {
                    throw new IOException("Archive entry outside the target folder: " + entry.getName());
                }
                if (entry.isDirectory()) {
                    Files.createDirectories(out);
                } else {
                    Files.createDirectories(out.getParent());
                    Files.copy(zip, out);
                }
            }
            // Read to the end, or git is killed writing the zip's trailer and exits with an error
            process.getInputStream().transferTo(OutputStream.nullOutputStream());
        }
        if (waitFor(process, command) != 0) {
            throw new IOException("git archive failed with exit code " + process.exitValue());
        }
    }

    private record Result(int exit, String output) {
    }

    private static Result git(Path workingDir, String... args) throws IOException {
        List<String> command = new ArrayList<>(List.of("git"));
        command.addAll(List.of(args));
        Process process = new ProcessBuilder(command).directory(workingDir.toFile())
                .redirectError(ProcessBuilder.Redirect.DISCARD).start();
        String output;
        try (InputStream in = process.getInputStream()) {
            output = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        return new Result(waitFor(process, command), output);
    }

    private static int waitFor(Process process, List<String> command) throws IOException {
        return waitFor(process, command, 60);
    }

    private static int waitFor(Process process, List<String> command, int seconds) throws IOException {
        try {
            if (!process.waitFor(seconds, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                throw new IOException("Timed out: " + String.join(" ", command));
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted: " + String.join(" ", command), e);
        }
        return process.exitValue();
    }
}
