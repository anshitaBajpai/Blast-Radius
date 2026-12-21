package com.sia.analyzer.github;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.json.JsonMapper;

/** The few GitHub endpoints that the analyzer uses, on a local port. The token belongs to "review-bot". */
final class FakeGitHub implements AutoCloseable {

    record Comment(long id, String author, String body) {
    }

    static final String TOKEN = "test-token";

    /** Comments on pull request 7, oldest first, whichever repository it is in. */
    final List<Comment> comments = Collections.synchronizedList(new ArrayList<>());
    private final JsonMapper json = new JsonMapper();
    private final HttpServer server;

    FakeGitHub() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", this::handle);
        server.start();
    }

    String url() {
        return "http://localhost:" + server.getAddress().getPort();
    }

    private void handle(HttpExchange http) throws IOException {
        try (http) {
            String call = http.getRequestMethod() + " " + http.getRequestURI().getPath();
            byte[] request = http.getRequestBody().readAllBytes();
            if (!("Bearer " + TOKEN).equals(http.getRequestHeaders().getFirst("Authorization"))) {
                answer(http, 401, Map.of("message", "Bad credentials"));
            } else if (call.equals("GET /user")) {
                answer(http, 200, Map.of("login", "review-bot", "id", 1));
            } else if (call.matches("GET /repos/[\\w.-]+/[\\w.-]+/issues/7/comments")) {
                int page = Integer.parseInt(http.getRequestURI().getQuery().replaceAll(".*\\bpage=(\\d+).*", "$1"));
                answer(http, 200, comments.stream().skip((page - 1) * 100L).limit(100).map(c -> Map.of(
                        "id", c.id(), "user", Map.of("login", c.author()), "body", c.body())).toList());
            } else if (call.matches("POST /repos/[\\w.-]+/[\\w.-]+/issues/7/comments")) {
                comments.add(new Comment(1000 + comments.size(), "review-bot", body(request)));
                answer(http, 201, Map.of());
            } else if (call.matches("PATCH /repos/[\\w.-]+/[\\w.-]+/issues/comments/\\d+")) {
                long id = Long.parseLong(call.substring(call.lastIndexOf('/') + 1));
                comments.replaceAll(c -> c.id() == id ? new Comment(id, c.author(), body(request)) : c);
                answer(http, 200, Map.of());
            } else {
                answer(http, 404, Map.of("message", "Not Found: " + call));
            }
        }
    }

    private String body(byte[] request) {
        return json.readTree(request).path("body").stringValue();
    }

    private void answer(HttpExchange http, int status, Object body) throws IOException {
        byte[] bytes = json.writeValueAsBytes(body);
        http.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
        http.sendResponseHeaders(status, bytes.length);
        http.getResponseBody().write(bytes);
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
