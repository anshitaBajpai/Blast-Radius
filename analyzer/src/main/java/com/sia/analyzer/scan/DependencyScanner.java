package com.sia.analyzer.scan;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import org.springframework.stereotype.Component;

/** Scans a folder of Spring Boot services and maps how they depend on each other. */
@Component
public class DependencyScanner {

    /**
     * A folder to scan: a service itself, or a folder whose subfolders are services.
     *
     * @param name for a folder that is a service and does not set spring.application.name
     */
    public record Source(Path folder, String name) {
    }

    /** Every direct subfolder of root that has src/main/java counts as a service. */
    public DependencyMap scan(Path root) {
        return scan(List.of(new Source(root, null)));
    }

    /** A service name that two folders use is scanned once, and the second folder is reported. */
    public DependencyMap scan(Collection<Source> folders) {
        List<DependencyMap.Unresolved> unresolved = new ArrayList<>();
        List<DependencyMap.Exposes> exposes = new ArrayList<>();
        List<DependencyMap.Produces> produces = new ArrayList<>();
        List<DependencyMap.Consumes> consumes = new ArrayList<>();
        List<Contracts.ServiceContract> contracts = new ArrayList<>();
        List<RestExtractor.RawCall> rawCalls = new ArrayList<>();
        Map<String, Optional<String>> ports = new LinkedHashMap<>();

        for (Map.Entry<Path, String> service : services(folders, unresolved).entrySet()) {
            Path dir = service.getKey();
            String name = service.getValue();
            ServiceConfig config = ServiceConfig.load(dir);
            ServiceSources sources = ServiceSources.load(name, config, dir, unresolved);
            ports.put(name, config.get("server.port"));
            List<Contracts.Api> apis = RestExtractor.endpoints(sources);
            List<Contracts.Event> events = KafkaExtractor.events(sources);
            contracts.add(new Contracts.ServiceContract(name, apis, events));
            apis.forEach(api -> exposes.add(new DependencyMap.Exposes(name, api.method(), api.path())));
            events.forEach(event -> produces.add(new DependencyMap.Produces(name, event.topic())));
            rawCalls.addAll(RestExtractor.calls(sources));
            consumes.addAll(KafkaExtractor.consumers(sources));
        }

        List<DependencyMap.Calls> calls = new ArrayList<>();
        for (RestExtractor.RawCall call : rawCalls) {
            targetOf(call.url(), ports).ifPresentOrElse(
                    to -> calls.add(new DependencyMap.Calls(call.from(), to, call.method(), call.path(),
                            call.sends(), call.reads())),
                    () -> unresolved.add(new DependencyMap.Unresolved(call.from(), call.location(),
                            "no scanned service matches " + call.url())));
        }
        return new DependencyMap(List.copyOf(ports.keySet()), exposes, calls.stream().distinct().toList(),
                produces, consumes, contracts, unresolved);
    }

    /** Matches by hostname (service discovery style), or by port for localhost URLs. */
    private static Optional<String> targetOf(String url, Map<String, Optional<String>> ports) {
        URI uri;
        try {
            uri = URI.create(url);
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
        String host = uri.getHost();
        if (host == null) {
            return Optional.empty();
        }
        if (ports.containsKey(host)) {
            return Optional.of(host);
        }
        if (!host.equals("localhost") && !host.equals("127.0.0.1")) {
            return Optional.empty();
        }
        return ports.entrySet().stream()
                .filter(e -> e.getValue().map(String.valueOf(uri.getPort())::equals).orElse(false))
                .map(Map.Entry::getKey)
                .findFirst();
    }

    /** The folder of each service, with its name. */
    public Map<Path, String> services(Collection<Source> folders) {
        return services(folders, new ArrayList<>());
    }

    private static Map<Path, String> services(Collection<Source> folders, List<DependencyMap.Unresolved> unresolved) {
        Map<Path, String> services = new LinkedHashMap<>();
        for (Source source : folders) {
            for (Path dir : serviceDirs(source.folder())) {
                String fallback = dir.equals(source.folder()) && source.name() != null
                        ? source.name() : dir.toAbsolutePath().normalize().getFileName().toString();
                String name = ServiceConfig.load(dir).get("spring.application.name").orElse(fallback);
                if (services.containsValue(name)) {
                    unresolved.add(new DependencyMap.Unresolved(name, dir.toString(),
                            "another scanned folder already has a service with this name, so this one was skipped"));
                } else {
                    services.put(dir, name);
                }
            }
        }
        return services;
    }

    /** The folder itself if it is a service, or else its direct subfolders that are. */
    private static List<Path> serviceDirs(Path folder) {
        if (Files.isDirectory(folder.resolve("src/main/java"))) {
            return List.of(folder);
        }
        try (Stream<Path> children = Files.list(folder)) {
            return children.filter(dir -> Files.isDirectory(dir.resolve("src/main/java"))).sorted().toList();
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read scan folder " + folder.toAbsolutePath(), e);
        }
    }
}
