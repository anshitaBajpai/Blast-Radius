package com.sia.analyzer.graph;

import com.sia.analyzer.scan.DependencyMap;
import com.sia.analyzer.scan.DependencyScanner;
import java.nio.file.Path;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/graph")
public class GraphScanController {

    private final DependencyScanner scanner;
    private final GraphRepository repository;
    private final Path root;

    /** The folder comes from configuration only, so callers cannot make the app read other paths. */
    public GraphScanController(DependencyScanner scanner, GraphRepository repository,
                               @Value("${analyzer.scan.root}") Path root) {
        this.scanner = scanner;
        this.repository = repository;
        this.root = root;
    }

    @PostMapping("/scan")
    public DependencyMap scan() {
        DependencyMap map = scanner.scan(root);
        repository.replace(map);
        return map;
    }

    @GetMapping("/dependents/{service}")
    public List<GraphRepository.Dependent> dependents(@PathVariable String service) {
        return repository.dependentsOf(service);
    }
}
