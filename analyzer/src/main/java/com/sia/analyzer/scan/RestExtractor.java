package com.sia.analyzer.scan;

import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.expr.AnnotationExpr;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.MethodCallExpr;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Finds REST endpoints (@RestController) and outgoing calls (RestClient, WebClient, @HttpExchange).
 * RestTemplate and Feign are not supported yet.
 */
class RestExtractor {

    /** An outgoing call before we know which service the URL belongs to. */
    record RawCall(String from, String url, String method, String path, String location) {
    }

    private static final Map<String, String> MAPPINGS = Map.of(
            "GetMapping", "GET", "PostMapping", "POST", "PutMapping", "PUT",
            "DeleteMapping", "DELETE", "PatchMapping", "PATCH");
    private static final Map<String, String> EXCHANGES = Map.of(
            "GetExchange", "GET", "PostExchange", "POST", "PutExchange", "PUT",
            "DeleteExchange", "DELETE", "PatchExchange", "PATCH");
    private static final Set<String> VERBS = Set.of("get", "post", "put", "delete", "patch");

    static List<DependencyMap.Exposes> endpoints(ServiceSources sources) {
        List<DependencyMap.Exposes> found = new ArrayList<>();
        for (ClassOrInterfaceDeclaration type : sources.findAll(ClassOrInterfaceDeclaration.class)) {
            if (!type.isAnnotationPresent("RestController") && !type.isAnnotationPresent("Controller")) {
                continue;
            }
            List<String> prefixes = paths(sources, type.getAnnotationByName("RequestMapping"));
            for (MethodDeclaration method : type.getMethods()) {
                for (AnnotationExpr annotation : method.getAnnotations()) {
                    for (String verb : verbs(annotation, MAPPINGS, "RequestMapping")) {
                        for (String prefix : prefixes) {
                            for (String path : paths(sources, Optional.of(annotation))) {
                                found.add(new DependencyMap.Exposes(sources.service, verb, join(prefix, path)));
                            }
                        }
                    }
                }
            }
        }
        return found;
    }

    static List<RawCall> calls(ServiceSources sources) {
        List<RawCall> found = new ArrayList<>(fluentCalls(sources));
        found.addAll(declarativeCalls(sources));
        return found;
    }

    /** client.post().uri("/path") chains. */
    private static List<RawCall> fluentCalls(ServiceSources sources) {
        List<RawCall> found = new ArrayList<>();
        for (MethodCallExpr uri : sources.findAll(MethodCallExpr.class)) {
            if (!uri.getNameAsString().equals("uri") || uri.getArguments().isEmpty()) {
                continue;
            }
            Optional<MethodCallExpr> verb = uri.getScope()
                    .filter(Expression::isMethodCallExpr)
                    .map(Expression::asMethodCallExpr)
                    .filter(call -> VERBS.contains(call.getNameAsString()) && call.getArguments().isEmpty());
            if (verb.isEmpty()) {
                continue;
            }
            Optional<String> path = sources.resolve(uri.getArgument(0));
            if (path.isEmpty()) {
                sources.unresolved(uri, "cannot work out the request path");
                continue;
            }
            boolean absolute = path.get().startsWith("http");
            String url = absolute
                    ? path.get()
                    : uri.findAncestor(ClassOrInterfaceDeclaration.class)
                            .flatMap(type -> baseUrl(sources, type.findAll(MethodCallExpr.class)))
                            .orElse(null);
            if (url == null) {
                sources.unresolved(uri, "cannot work out the base URL");
                continue;
            }
            String requestPath = absolute ? path.get().replaceFirst("^https?://[^/]+", "") : path.get();
            found.add(new RawCall(sources.service, url, verb.get().getNameAsString().toUpperCase(Locale.ROOT),
                    join("", requestPath), ServiceSources.location(uri)));
        }
        return found;
    }

    /** @HttpExchange interfaces; the base URL comes from wherever createClient(X.class) is called. */
    private static List<RawCall> declarativeCalls(ServiceSources sources) {
        List<RawCall> found = new ArrayList<>();
        for (ClassOrInterfaceDeclaration type : sources.findAll(ClassOrInterfaceDeclaration.class)) {
            if (!type.isInterface()) {
                continue;
            }
            List<String> prefixes = paths(sources, type.getAnnotationByName("HttpExchange"));
            for (MethodDeclaration method : type.getMethods()) {
                for (AnnotationExpr annotation : method.getAnnotations()) {
                    for (String verb : verbs(annotation, EXCHANGES, "HttpExchange")) {
                        Optional<String> url = sources.findAll(MethodCallExpr.class).stream()
                                .filter(call -> call.getNameAsString().equals("createClient")
                                        && call.getArguments().size() == 1
                                        && call.getArgument(0).toString().equals(type.getNameAsString() + ".class"))
                                .findFirst()
                                .flatMap(call -> call.findAncestor(MethodDeclaration.class))
                                .flatMap(factory -> baseUrl(sources, factory.findAll(MethodCallExpr.class)));
                        if (url.isEmpty()) {
                            sources.unresolved(method, "cannot work out the base URL of " + type.getNameAsString());
                            continue;
                        }
                        for (String prefix : prefixes) {
                            for (String path : paths(sources, Optional.of(annotation))) {
                                found.add(new RawCall(sources.service, url.get(), verb, join(prefix, path),
                                        ServiceSources.location(method)));
                            }
                        }
                    }
                }
            }
        }
        return found;
    }

    private static Optional<String> baseUrl(ServiceSources sources, List<MethodCallExpr> calls) {
        return calls.stream()
                .filter(call -> call.getNameAsString().equals("baseUrl")
                        || call.getNameAsString().equals("create")
                        && call.getScope().map(s -> s.toString().endsWith("Client")).orElse(false))
                .filter(call -> call.getArguments().size() == 1)
                .findFirst()
                .flatMap(call -> sources.resolve(call.getArgument(0)));
    }

    private static List<String> verbs(AnnotationExpr annotation, Map<String, String> shortcuts, String generic) {
        String name = annotation.getNameAsString();
        if (shortcuts.containsKey(name)) {
            return List.of(shortcuts.get(name));
        }
        if (!name.equals(generic)) {
            return List.of();
        }
        return ServiceSources.attribute(annotation, "method")
                .map(value -> ServiceSources.elements(value).stream()
                        .map(e -> e.toString().replaceAll("^.*\\.|\"", "").toUpperCase(Locale.ROOT))
                        .toList())
                .orElse(List.of("ANY"));
    }

    private static List<String> paths(ServiceSources sources, Optional<AnnotationExpr> annotation) {
        List<String> paths = annotation
                .flatMap(a -> ServiceSources.attribute(a, "value")
                        .or(() -> ServiceSources.attribute(a, "path"))
                        .or(() -> ServiceSources.attribute(a, "url")))
                .map(value -> ServiceSources.elements(value).stream()
                        .flatMap(e -> sources.resolve(e).stream())
                        .toList())
                .orElse(List.of());
        return paths.isEmpty() ? List.of("") : paths;
    }

    private static String join(String prefix, String path) {
        String joined = ("/" + prefix + "/" + path).replaceAll("/{2,}", "/");
        return joined.length() > 1 && joined.endsWith("/") ? joined.substring(0, joined.length() - 1) : joined;
    }
}
