package com.sia.analyzer.github;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.sia.analyzer.ai.AiClient;
import com.sia.analyzer.eval.DemoRepo;
import com.sia.analyzer.impact.GitSnapshots;
import com.sia.analyzer.impact.ImpactAnalyzer;
import com.sia.analyzer.impact.ImpactReport.Risk;
import com.sia.analyzer.impact.ImpactService;
import com.sia.analyzer.review.AiReview;
import com.sia.analyzer.review.PrCommentService;
import com.sia.analyzer.workspace.Workspace;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.HexFormat;
import java.util.List;
import java.util.Queue;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.json.JsonMapper;

/**
 * From GitHub's request to the comment, with a real git remote. Only Claude and GitHub's API are
 * replaced. Background work waits in a queue, so the tests decide when it runs.
 */
class GitHubWebhookTests {

    private static final String SECRET = "It's a Secret to Everybody";
    private static final String PAYMENT = "payment-service/src/main/java/com/demo/payment/";

    @TempDir
    Path folder;

    private final GitSnapshots git = new GitSnapshots();
    private final SimpleMeterRegistry metrics = new SimpleMeterRegistry();
    private final Queue<Runnable> background = new ArrayDeque<>();
    private FakeGitHub github;
    private Path remote;
    private DemoRepo author;
    private Path clone;
    private MockMvc mvc;

    /** acme/shop has the demo services on main. The analyzer works on its own clone, made at that moment. */
    @BeforeEach
    void start() throws Exception {
        github = new FakeGitHub();
        remote = folder.resolve("acme/shop");
        author = new DemoRepo(Files.createDirectories(remote));
        author.git("branch", "-M", "main");
        clone = folder.resolve("clone");
        author.git("clone", "-q", remote.toString().replace('\\', '/'), clone.toString());
        mvc = mvc(SECRET, FakeGitHub.TOKEN);
    }

    @AfterEach
    void stop() {
        github.close();
    }

    private MockMvc mvc(String secret, String token) {
        Path root = clone.resolve("demo-services");
        AiClient claude = new AiClient() {
            @Override
            public <T> T ask(Class<T> answerType, String systemPrompt, String userPrompt) {
                return answerType.cast(new AiReview(Risk.LOW, "Reviewed by the stand-in.", List.of()));
            }

            @Override
            public String model() {
                return "test-model";
            }
        };
        Workspace workspace = Workspace.local(root);
        ImpactService impact = new ImpactService(workspace, new ImpactAnalyzer(), git,
                new PrCommentService(claude, true));
        PullRequestReviewer reviewer = new PullRequestReviewer(git, impact, new GitHubClient(github.url(), token),
                background::add, workspace, metrics);
        return MockMvcBuilders.standaloneSetup(
                new GitHubWebhookController(reviewer, new JsonMapper(), secret, token)).build();
    }

    private static String sign(String body) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return "sha256=" + HexFormat.of().formatHex(mac.doFinal(body.getBytes(StandardCharsets.UTF_8)));
    }

    private ResultActions send(String event, String body, String signature) throws Exception {
        return mvc.perform(post("/api/github/webhook").contentType(APPLICATION_JSON).content(body)
                .header("X-GitHub-Event", event).header("X-Hub-Signature-256", signature));
    }

    private ResultActions send(String body) throws Exception {
        return send("pull_request", body, sign(body));
    }

    private static String payload(String action, boolean draft, String base, String head) {
        return """
                {"action": "%s", "number": 7, "sender": {"login": "jane"},
                 "pull_request": {"number": 7, "draft": %s, "title": "Ünicode ✓",
                                  "base": {"ref": "main", "sha": "%s"}, "head": {"ref": "change", "sha": "%s"}},
                 "repository": {"full_name": "acme/shop"}}
                """.formatted(action, draft, base, head);
    }

    private String commit(String ref) {
        return git.mergeBase(remote, ref, ref);
    }

    /** Like GitHub, the pull request is not a branch that a normal fetch or clone would bring along. */
    private String pullRequestThatRenamesAField() throws Exception {
        author.git("checkout", "-q", "-b", "change");
        author.replace(PAYMENT + "messaging/PaymentCompletedEvent.java", "amount", "total");
        author.commit("Rename amount");
        String head = commit("change");
        author.git("update-ref", "refs/pull/7/head", head);
        author.git("checkout", "-q", "main");
        author.git("branch", "-q", "-D", "change");
        return head;
    }

    private void runBackground() {
        while (!background.isEmpty()) {
            background.remove().run();
        }
    }

    @Test
    void reviewsAPullRequestAndComments() throws Exception {
        String head = pullRequestThatRenamesAField();
        send(payload("opened", false, commit("main"), head)).andExpect(status().isAccepted());
        assertThat(github.comments).isEmpty(); // GitHub gets its answer before the work starts
        runBackground();

        assertThat(github.comments).singleElement().satisfies(comment -> assertThat(comment.body())
                .contains("## Service impact: HIGH risk", "| notification-service | BREAKING |")
                .contains("Reviewed by the stand-in.", "Checked commit " + head.substring(0, 10)));
        assertThat(metrics.timer("analyzer.github.review", "outcome", "success").count()).isEqualTo(1);
    }

    @Test
    void changesMadeOnMainSinceTheBranchStartedAreNotBlamedOnThePullRequest() throws Exception {
        author.git("checkout", "-q", "-b", "change");
        author.replace(PAYMENT + "domain/PaymentStatus.java", "{", "{ // harmless");
        author.commit("Add a comment");
        author.git("checkout", "-q", "main");
        author.replace(PAYMENT + "messaging/PaymentCompletedEvent.java", "amount", "total");
        author.commit("Someone else's breaking change");

        send(payload("opened", false, commit("main"), commit("change"))).andExpect(status().isAccepted());
        runBackground();

        assertThat(github.comments).singleElement().satisfies(comment -> assertThat(comment.body())
                .contains("LOW risk").doesNotContain("BREAKING", "total"));
    }

    @Test
    void aPushDuringAReviewIsReviewedNextAndOnlyTheNewestIsPosted() throws Exception {
        String first = pullRequestThatRenamesAField();
        author.git("checkout", "-q", "--detach", first);
        author.replace(PAYMENT + "messaging/PaymentCompletedEvent.java", "total", "amount");
        author.commit("Undo it");
        String second = commit("HEAD");

        send(payload("opened", false, commit("main"), first)).andExpect(status().isAccepted());
        send(payload("synchronize", false, commit("main"), second)).andExpect(status().isAccepted());
        assertThat(background).hasSize(1);
        runBackground();

        assertThat(github.comments).singleElement().satisfies(comment -> assertThat(comment.body())
                .contains("Checked commit " + second.substring(0, 10)).doesNotContain("HIGH"));
        assertThat(metrics.timer("analyzer.github.review", "outcome", "outdated").count()).isEqualTo(1);
    }

    @Test
    void aFailedReviewDoesNotBlockTheNextOne() throws Exception {
        String head = pullRequestThatRenamesAField();
        send(payload("opened", false, commit("main"), "0".repeat(40))).andExpect(status().isAccepted());
        runBackground();
        assertThat(github.comments).isEmpty();
        assertThat(metrics.timer("analyzer.github.review", "outcome", "error").count()).isEqualTo(1);

        send(payload("synchronize", false, commit("main"), head)).andExpect(status().isAccepted());
        runBackground();
        assertThat(github.comments).hasSize(1);
    }

    @Test
    void theCloneIsLeftAsItWas() throws Exception {
        Path file = clone.resolve("demo-services/" + PAYMENT + "messaging/PaymentCompletedEvent.java");
        Files.writeString(file, "work in progress");
        String before = git.mergeBase(clone, "HEAD", "HEAD");
        send(payload("opened", false, commit("main"), pullRequestThatRenamesAField()));
        runBackground();

        assertThat(github.comments).hasSize(1);
        assertThat(file).hasContent("work in progress");
        assertThat(git.mergeBase(clone, "HEAD", "HEAD")).isEqualTo(before);
        assertThat(clone.resolve(".git/FETCH_HEAD")).doesNotExist();
    }

    @Test
    void acceptsTheSignatureFromGitHubsDocumentation() throws Exception {
        send("ping", "Hello, World!", "sha256=757107ea0eb2509fc211221cce984b8a37570b6d7586c22c46f4379c8b043e17")
                .andExpect(status().isOk());
    }

    @Test
    void refusesWhatGitHubDidNotSign() throws Exception {
        String body = payload("opened", false, commit("main"), commit("main"));
        send("pull_request", body, "").andExpect(status().isUnauthorized());
        send("pull_request", body, sign(body + " ")).andExpect(status().isUnauthorized());
        assertThat(background).isEmpty();
    }

    @Test
    void isOffWithoutASecretOrToken() throws Exception {
        String body = payload("opened", false, commit("main"), commit("main"));
        for (MockMvc off : List.of(mvc("", FakeGitHub.TOKEN), mvc(SECRET, ""))) {
            mvc = off;
            send(body).andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.message", containsString("ANALYZER_GITHUB_WEBHOOK_SECRET")));
        }
        assertThat(background).isEmpty();
    }

    @Test
    void ignoresWhatNeedsNoReview() throws Exception {
        String main = commit("main");
        String opened = payload("opened", false, main, main);
        for (String body : List.of(payload("closed", false, main, main), payload("opened", true, main, main),
                payload("edited", false, main, main), opened.replace("acme/shop", "acme/other"),
                opened.replace("acme/shop", "evil-acme/shop"))) {
            send(body).andExpect(status().isOk()).andExpect(jsonPath("$.message", containsString("Ignored")));
        }
        send("issues", opened, sign(opened)).andExpect(status().isOk());
        assertThat(background).isEmpty();

        String newBase = payload("edited", false, main, main).replace("\"sender\"", "\"changes\": {\"base\": {}}, \"sender\"");
        send(newBase).andExpect(status().isAccepted());
    }

    @Test
    void refusesBodiesThatMakeNoSense() throws Exception {
        String main = commit("main");
        for (String body : List.of("not json", payload("opened", false, main, "--upload-pack=x"),
                "{\"action\": \"opened\"}")) {
            send(body).andExpect(status().isBadRequest());
        }
        assertThat(background).isEmpty();
    }
}
