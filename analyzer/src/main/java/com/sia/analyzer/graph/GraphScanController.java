package com.sia.analyzer.graph;

import com.sia.analyzer.scan.DependencyMap;
import com.sia.analyzer.workspace.Workspace;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/graph")
public class GraphScanController {

    private final Workspace workspace;
    private final GraphRepository repository;

    /** The folders come from configuration only, so callers cannot make the app read other paths. */
    public GraphScanController(Workspace workspace, GraphRepository repository) {
        this.workspace = workspace;
        this.repository = repository;
    }

    /** Fetches the newest commits of the repositories first, if the analyzer manages them. */
    @PostMapping("/scan")
    public DependencyMap scan() {
        if (workspace.managed()) {
            workspace.refresh();
        }
        DependencyMap map = workspace.scan();
        repository.replace(map);
        return map;
    }

    @GetMapping("/dependents/{service}")
    public List<GraphRepository.Dependent> dependents(@PathVariable String service) {
        return repository.dependentsOf(service);
    }
}
