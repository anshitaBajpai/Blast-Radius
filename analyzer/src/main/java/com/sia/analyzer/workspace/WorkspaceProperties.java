package com.sia.analyzer.workspace;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Services kept in separate repositories, which the analyzer clones and keeps up to date. Without any,
 * the analyzer scans analyzer.scan.root instead.
 *
 * @param folder  where the clones go
 * @param refresh how often to fetch new commits; 0 fetches only at startup and before a graph scan
 */
@ConfigurationProperties("analyzer.workspace")
public record WorkspaceProperties(Path folder, Duration refresh, List<Repository> repositories) {

    /**
     * @param url    what git clones, such as https://github.com/acme/payment-service.git
     * @param name   the clone's folder and the name shown for it; by default the end of url
     * @param path   the service, or folder of services, inside the repository; by default its top
     * @param branch by default the repository's default branch
     */
    public record Repository(String url, String name, String path, String branch) {
    }

    public WorkspaceProperties {
        folder = folder == null ? Path.of("workspace") : folder;
        refresh = refresh == null ? Duration.ZERO : refresh;
        repositories = repositories == null ? List.of() : List.copyOf(repositories);
    }
}
