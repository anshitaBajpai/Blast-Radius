package com.sia.analyzer.workspace;

import com.sia.analyzer.impact.GitSnapshots;
import com.sia.analyzer.impact.GitSnapshots.Commit;
import com.sia.analyzer.scan.DependencyMap;
import com.sia.analyzer.scan.DependencyScanner;
import com.sia.analyzer.scan.DependencyScanner.Source;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReadWriteLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

/**
 * Where the services' code is: either one folder on disk (analyzer.scan.root), or several repositories
 * that the analyzer clones and keeps on their main branch. Everything that reads the services' files
 * goes through here, so an update never happens in the middle of a scan.
 */
@Service
public class Workspace implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(Workspace.class);
    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]*");
    private static final Pattern BRANCH = Pattern.compile("[A-Za-z0-9_][A-Za-z0-9._/-]*");

    /**
     * @param url     null for the folder on disk, whose address git knows
     * @param cloneFolder the analyzer's own clone; null for the folder on disk, which is never changed
     * @param folder  what to scan: a service or a folder of services
     * @param mainRef the branch that counts as current; null when the files on disk do
     */
    public record Repo(String name, String url, Path cloneFolder, Path folder, String mainRef) {

        public boolean managed() {
            return cloneFolder != null;
        }

        /** The folder that git commands run in. */
        public Path gitFolder() {
            return managed() ? cloneFolder : folder;
        }
    }

    /**
     * @param commit the current commit, or null if there is none yet
     * @param error  why the last update failed, or null
     */
    public record Status(String name, String url, String commit, String error) {
    }

    private final List<Repo> repos;
    private final GitSnapshots git;
    private final DependencyScanner scanner;
    private final String token;
    private final WorkspaceProperties settings;
    private final ReadWriteLock files = new ReentrantReadWriteLock();
    private final Map<String, Status> status = new ConcurrentHashMap<>();
    private ScheduledExecutorService timer;

    public Workspace(WorkspaceProperties settings, @Value("${analyzer.scan.root}") Path root,
                     @Value("${analyzer.github.token:}") String token, GitSnapshots git, DependencyScanner scanner) {
        this.settings = settings;
        this.token = token;
        this.git = git;
        this.scanner = scanner;
        this.repos = settings.repositories().isEmpty()
                ? List.of(new Repo("local", null, null, root, null))
                : repositories(settings);
    }

    /** One folder on disk, as in a test. */
    public static Workspace local(Path root) {
        return new Workspace(new WorkspaceProperties(null, null, List.of()), root, "", new GitSnapshots(),
                new DependencyScanner());
    }

    private static List<Repo> repositories(WorkspaceProperties settings) {
        Path workspace = settings.folder().toAbsolutePath().normalize();
        Set<String> names = new HashSet<>();
        List<Repo> repos = new ArrayList<>();
        for (WorkspaceProperties.Repository repository : settings.repositories()) {
            String url = repository.url() == null ? "" : repository.url().strip();
            if (url.isEmpty() || url.startsWith("-")) {
                throw new IllegalArgumentException("A repository in analyzer.workspace.repositories has no url");
            }
            String name = blank(repository.name()) ? url.replaceFirst("(\\.git)?/*$", "").replaceFirst(".*[/:\\\\]", "")
                    : repository.name().strip();
            if (!NAME.matcher(name).matches() || !names.add(name.toLowerCase(Locale.ROOT))) {
                throw new IllegalArgumentException("Repository name '" + name + "' is not usable or used twice. "
                        + "Give the repository a name of letters, digits, '.', '_' and '-'");
            }
            Path clone = workspace.resolve(name);
            Path folder = clone.resolve(blank(repository.path()) ? "" : repository.path().strip()).normalize();
            if (!folder.startsWith(clone)) {
                throw new IllegalArgumentException("The path of repository " + name + " leaves the repository");
            }
            String branch = blank(repository.branch()) ? "HEAD" : repository.branch().strip();
            if (!BRANCH.matcher(branch).matches() || branch.contains("..")) {
                throw new IllegalArgumentException("Not a branch name: " + branch);
            }
            repos.add(new Repo(name, url, clone, folder, "refs/remotes/origin/" + branch));
        }
        return List.copyOf(repos);
    }

    private static boolean blank(String text) {
        return text == null || text.isBlank();
    }

    public boolean managed() {
        return repos.getFirst().managed();
    }

    public List<Repo> repositories() {
        return repos;
    }

    /** The repository by name. The name may be left out when there is only one. */
    public Repo repository(String name) {
        if (blank(name)) {
            if (repos.size() == 1) {
                return repos.getFirst();
            }
            throw new IllegalArgumentException("Several repositories are scanned, so say which one with repository="
                    + ": " + String.join(", ", repos.stream().map(Repo::name).toList()));
        }
        return repos.stream().filter(repo -> repo.name().equalsIgnoreCase(name.strip())).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Unknown repository: " + name));
    }

    /** The repository that GitHub calls owner/name, found by the address it is cloned from. */
    public Optional<Repo> forGitHub(String fullName) {
        String wanted = fullName.toLowerCase(Locale.ROOT);
        if (!wanted.matches("[a-z0-9._-]+/[a-z0-9._-]+")) {
            return Optional.empty();
        }
        return repos.stream().filter(repo -> {
            String url = (repo.managed() ? repo.url() : git.originUrl(repo.folder()))
                    .toLowerCase(Locale.ROOT).replace('\\', '/').replaceFirst("(\\.git)?/*$", "");
            return url.endsWith("/" + wanted) || url.endsWith(":" + wanted);
        }).findFirst();
    }

    /** Clones repositories that are missing and moves every clone to the newest commit of its branch. */
    public synchronized void refresh() {
        for (Repo repo : repos) {
            if (repo.managed()) {
                refresh(repo);
            }
        }
    }

    private void refresh(Repo repo) {
        Map<String, String> environment = environment(repo.url(), token);
        try {
            if (Files.isDirectory(repo.cloneFolder().resolve(".git"))) {
                git.fetchBranches(repo.cloneFolder(), environment);
            } else if (Files.exists(repo.cloneFolder())) {
                throw new IllegalStateException(repo.cloneFolder() + " exists but is not a clone. Move it away");
            } else {
                git.cloneInto(repo.url(), repo.cloneFolder(), environment);
            }
            files.writeLock().lock();
            try {
                git.checkout(repo.cloneFolder(), repo.mainRef());
            } finally {
                files.writeLock().unlock();
            }
            String commit = git.shortHash(repo.cloneFolder(), "HEAD");
            String error = Files.isDirectory(repo.folder()) ? null
                    : "The path " + repo.cloneFolder().relativize(repo.folder()) + " does not exist in the repository";
            status.put(repo.name(), new Status(repo.name(), repo.url(), commit, error));
        } catch (RuntimeException e) {
            log.warn("Could not update repository {}: {}", repo.name(), e.getMessage());
            Status before = status.get(repo.name());
            status.put(repo.name(), new Status(repo.name(), repo.url(), before == null ? null : before.commit(),
                    e.getMessage()));
        }
    }

    public List<Status> status() {
        return repos.stream().map(repo -> {
            if (repo.managed()) {
                return status.getOrDefault(repo.name(), new Status(repo.name(), repo.url(), null, "Not cloned yet"));
            }
            try {
                return new Status(repo.name(), git.originUrl(repo.folder()), git.shortHash(repo.folder(), "HEAD"), null);
            } catch (RuntimeException e) {
                return new Status(repo.name(), "", null, e.getMessage());
            }
        }).toList();
    }

    /** Downloads commits into a repository's clone, such as those of a pull request. */
    public void fetch(Repo repo, String... commits) {
        git.fetch(repo.gitFolder(), environment(repo.url(), token), commits);
    }

    /** Runs work that reads the services' files, so that no update changes them meanwhile. */
    public <T> T read(Supplier<T> work) {
        files.readLock().lock();
        try {
            return work.get();
        } finally {
            files.readLock().unlock();
        }
    }

    /** Every service as it is now. */
    public DependencyMap scan() {
        return read(() -> scanner.scan(sources(null, null)));
    }

    /** Every service as it is now, except those of one repository, which are read from another folder. */
    public DependencyMap scan(Repo replaced, Path replacement) {
        return read(() -> scanner.scan(sources(replaced, replacement)));
    }

    private List<Source> sources(Repo replaced, Path replacement) {
        List<Source> sources = new ArrayList<>();
        for (Repo repo : repos) {
            Path folder = repo.equals(replaced) ? replacement : repo.folder();
            if (Files.isDirectory(folder)) {
                sources.add(new Source(folder, repo.managed() ? repo.name() : null));
            }
        }
        return sources;
    }

    /**
     * The newest commits since a moment to these services, from every repository, newest first. A commit
     * to a repository's shared files, such as a build file, counts for all of its services.
     */
    public List<Commit> recentCommits(Set<String> services, Instant since, int max) {
        return read(() -> {
            List<Commit> commits = new ArrayList<>();
            for (Repo repo : repos) {
                if (!Files.isDirectory(repo.folder())) {
                    continue;
                }
                Map<Path, String> found = scanner.services(List.of(new Source(repo.folder(),
                        repo.managed() ? repo.name() : null)));
                if (found.values().stream().noneMatch(services::contains)) {
                    continue;
                }
                List<String> unrelated = found.entrySet().stream()
                        .filter(service -> !services.contains(service.getValue()))
                        .map(service -> repo.folder().relativize(service.getKey()).toString().replace('\\', '/'))
                        .toList();
                for (Commit commit : git.recentCommits(repo.folder(), unrelated, since, max)) {
                    commits.add(repo.managed() ? commit.withRepository(repo.name()) : commit);
                }
            }
            return commits.stream()
                    .sorted(Comparator.comparing((Commit commit) -> OffsetDateTime.parse(commit.when())).reversed())
                    .limit(max).toList();
        });
    }

    /**
     * Lets git log in to GitHub with the token, for private repositories. Only for that repository's
     * https address, so the token is never sent anywhere else.
     */
    static Map<String, String> environment(String url, String token) {
        if (url == null || blank(token) || !url.startsWith("https://")) {
            return Map.of();
        }
        String login = Base64.getEncoder().encodeToString(("x-access-token:" + token).getBytes(StandardCharsets.UTF_8));
        return Map.of("GIT_CONFIG_COUNT", "1",
                "GIT_CONFIG_KEY_0", "http." + url + ".extraheader",
                "GIT_CONFIG_VALUE_0", "Authorization: basic " + login);
    }

    /** Clones in the background, so startup does not wait for downloads, then keeps the clones fresh. */
    @EventListener(ApplicationReadyEvent.class)
    public synchronized void start() {
        if (!managed() || timer != null) {
            return;
        }
        timer = Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().name("workspace-refresh").daemon()
                .factory());
        Runnable update = () -> {
            try {
                refresh();
            } catch (RuntimeException | Error e) { // an exception would stop all later updates
                log.error("Updating the repositories failed", e);
            }
        };
        if (settings.refresh().isPositive()) {
            timer.scheduleWithFixedDelay(update, 0, settings.refresh().toMillis(), TimeUnit.MILLISECONDS);
        } else {
            timer.execute(update);
        }
    }

    @Override
    public synchronized void destroy() {
        if (timer != null) {
            timer.shutdownNow();
        }
    }
}
