package com.sia.analyzer.github;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/** Writes the analyzer's comment on a pull request. */
@Component
public class GitHubClient {

    /** Invisible on GitHub. Every comment starts with it, so the next review can find and replace it. */
    static final String MARKER = "<!-- service-impact-analyzer -->\n";

    private static final int PAGE_SIZE = 100;
    /** GitHub refuses comments over 65,536 characters. */
    private static final int MAX_COMMENT_CHARS = 65_000;

    private record User(String login) {
    }

    private record Comment(long id, User user, String body) {
    }

    private final RestClient api;
    private volatile String login;

    public GitHubClient(@Value("${analyzer.github.api-url}") String url,
                        @Value("${analyzer.github.token}") String token) {
        var http = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build());
        http.setReadTimeout(Duration.ofSeconds(30));
        api = RestClient.builder().requestFactory(http).baseUrl(url)
                .defaultHeaders(headers -> headers.setBearerAuth(token))
                .defaultHeader("Accept", "application/vnd.github+json")
                .defaultHeader("X-GitHub-Api-Version", "2022-11-28")
                .build();
    }

    /** Replaces the comment from an earlier review, or adds one. repository: owner/name. */
    public void comment(String repository, int number, String markdown) {
        String[] name = repository.split("/", 2);
        Map<String, String> body = Map.of("body", MARKER + safe(markdown));
        Long earlier = findComment(name[0], name[1], number);
        if (earlier == null) {
            api.post().uri("/repos/{owner}/{repo}/issues/{number}/comments", name[0], name[1], number)
                    .contentType(MediaType.APPLICATION_JSON).body(body).retrieve().toBodilessEntity();
        } else {
            api.patch().uri("/repos/{owner}/{repo}/issues/comments/{id}", name[0], name[1], earlier)
                    .contentType(MediaType.APPLICATION_JSON).body(body).retrieve().toBodilessEntity();
        }
    }

    /** Only our own: anyone can write the marker, and the token may be allowed to edit their comment. */
    private Long findComment(String owner, String repo, int number) {
        for (int page = 1; ; page++) {
            List<Comment> comments = api.get()
                    .uri("/repos/{owner}/{repo}/issues/{number}/comments?per_page={size}&page={page}",
                            owner, repo, number, PAGE_SIZE, page)
                    .retrieve().body(new ParameterizedTypeReference<>() { });
            for (Comment comment : comments) {
                if (comment.body() != null && comment.body().startsWith(MARKER.strip())
                        && comment.user() != null && comment.user().login().equals(login())) {
                    return comment.id();
                }
            }
            if (comments.size() < PAGE_SIZE) {
                return null;
            }
        }
    }

    /** The account that the token belongs to. */
    private String login() {
        if (login == null) {
            login = api.get().uri("/user").retrieve().body(User.class).login();
        }
        return login;
    }

    /** "@KafkaListener" in a comment would notify a GitHub user of that name; a zero-width space prevents it. */
    private static String safe(String markdown) {
        String text = markdown.replaceAll("@(?=\\w)", "@​");
        return text.length() <= MAX_COMMENT_CHARS ? text
                : text.substring(0, MAX_COMMENT_CHARS) + "\n\nThis comment was too long and has been cut off.\n";
    }
}
