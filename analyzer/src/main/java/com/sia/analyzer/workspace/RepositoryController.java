package com.sia.analyzer.workspace;

import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class RepositoryController {

    private final Workspace workspace;

    public RepositoryController(Workspace workspace) {
        this.workspace = workspace;
    }

    /** Which repositories are scanned, at which commit, and why an update failed. */
    @GetMapping("/api/repositories")
    public List<Workspace.Status> repositories() {
        return workspace.status();
    }
}
