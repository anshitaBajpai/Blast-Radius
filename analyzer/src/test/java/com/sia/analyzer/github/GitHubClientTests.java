package com.sia.analyzer.github;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sia.analyzer.github.FakeGitHub.Comment;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.HttpClientErrorException;

class GitHubClientTests {

    private FakeGitHub server;
    private GitHubClient client;

    @BeforeEach
    void start() throws Exception {
        server = new FakeGitHub();
        client = new GitHubClient(server.url(), FakeGitHub.TOKEN);
    }

    @AfterEach
    void stop() {
        server.close();
    }

    @Test
    void addsOneCommentAndThenKeepsReplacingIt() {
        client.comment("acme/shop", 7, "first");
        client.comment("acme/shop", 7, "second");

        assertThat(server.comments).singleElement().extracting(Comment::body)
                .isEqualTo(GitHubClient.MARKER + "second");
    }

    @Test
    void findsItsCommentBehindManyOthers() {
        for (int i = 0; i < 100; i++) {
            server.comments.add(new Comment(i, "jane", "comment " + i));
        }
        client.comment("acme/shop", 7, "first");
        client.comment("acme/shop", 7, "second");

        assertThat(server.comments).hasSize(101);
        assertThat(server.comments.getLast().body()).endsWith("second");
    }

    @Test
    void neverReplacesSomeoneElsesComment() {
        server.comments.add(new Comment(1, "mallory", GitHubClient.MARKER + "mine"));
        server.comments.add(new Comment(2, "review-bot", "> " + GitHubClient.MARKER + "a quote of the review"));
        client.comment("acme/shop", 7, "review");

        assertThat(server.comments).extracting(Comment::body).hasSize(3)
                .startsWith(GitHubClient.MARKER + "mine", "> " + GitHubClient.MARKER + "a quote of the review");
    }

    @Test
    void annotationNamesDoNotNotifyPeople() {
        client.comment("acme/shop", 7, "The @KafkaListener in OrderEvents");
        assertThat(server.comments.getFirst().body()).contains("@​KafkaListener").doesNotContain("@KafkaListener");
    }

    @Test
    void aVeryLongCommentIsCutToWhatGitHubAccepts() {
        client.comment("acme/shop", 7, "x".repeat(100_000));
        assertThat(server.comments.getFirst().body()).hasSizeLessThan(65_536).contains("has been cut off");
    }

    @Test
    void aWrongTokenIsAnError() {
        GitHubClient wrong = new GitHubClient(server.url(), "wrong");
        assertThatThrownBy(() -> wrong.comment("acme/shop", 7, "x")).isInstanceOf(HttpClientErrorException.class);
        assertThat(server.comments).isEmpty();
    }
}
