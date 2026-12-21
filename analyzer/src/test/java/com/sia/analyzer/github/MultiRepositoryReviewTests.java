package com.sia.analyzer.github;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.sia.analyzer.ai.AiClient;
import com.sia.analyzer.impact.GitSnapshots;
import com.sia.analyzer.impact.ImpactAnalyzer;
import com.sia.analyzer.impact.ImpactReport;
import com.sia.analyzer.impact.ImpactReport.Risk;
import com.sia.analyzer.impact.ImpactService;
import com.sia.analyzer.review.AiReview;
import com.sia.analyzer.review.PrCommentService;
import com.sia.analyzer.scan.DependencyScanner;
import com.sia.analyzer.workspace.ServiceRepos;
import com.sia.analyzer.workspace.Workspace;
import com.sia.analyzer.workspace.WorkspaceProperties;
import com.sia.analyzer.workspace.WorkspaceProperties.Repository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.charset.StandardCharsets;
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
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.json.JsonMapper;

/** A pull request in one service's repository breaks a service in another repository. */
class MultiRepositoryReviewTests {

    private static final String SECRET = "secret";
    private static final String EVENT = "src/main/java/com/demo/payment/messaging/PaymentCompletedEvent.java";

    @TempDir
    Path folder;

    private final GitSnapshots git = new GitSnapshots();
    private final Queue<Runnable> background = new ArrayDeque<>();
    private ServiceRepos github;
    private FakeGitHub api;
    private Workspace workspace;
    private ImpactService impact;
    private MockMvc mvc;

    @BeforeEach
    void start() throws Exception {
        github = new ServiceRepos(folder.resolve("github"));
        api = new FakeGitHub();
        List<Repository> repositories = ServiceRepos.SERVICES.stream()
                .map(service -> new Repository(github.url(service), null, null, null)).toList();
        workspace = new Workspace(new WorkspaceProperties(folder.resolve("workspace"), null, repositories),
                Path.of("not used"), "", git, new DependencyScanner());
        workspace.refresh();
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
        impact = new ImpactService(workspace, new ImpactAnalyzer(), git, new PrCommentService(claude, true));
        PullRequestReviewer reviewer = new PullRequestReviewer(git, impact,
                new GitHubClient(api.url(), FakeGitHub.TOKEN), background::add, workspace, new SimpleMeterRegistry());
        mvc = MockMvcBuilders.standaloneSetup(
                new GitHubWebhookController(reviewer, new JsonMapper(), SECRET, FakeGitHub.TOKEN)).build();
    }

    @AfterEach
    void stop() {
        api.close();
    }

    /** Like GitHub, the pull request is only reachable as refs/pull/7/head. */
    private String pullRequestThatRenamesAmount() throws Exception {
        github.git("payment-service", "checkout", "-q", "-b", "change");
        github.replace("payment-service", EVENT, "BigDecimal amount", "BigDecimal total");
        String head = github.commit("payment-service", "Rename amount", null);
        github.git("payment-service", "update-ref", "refs/pull/7/head", head);
        github.git("payment-service", "checkout", "-q", "main");
        github.git("payment-service", "branch", "-q", "-D", "change");
        return head;
    }

    private ResultActions send(String repository, String base, String head) throws Exception {
        String body = """
                {"action": "opened", "number": 7, "repository": {"full_name": "%s"},
                 "pull_request": {"number": 7, "draft": false, "base": {"sha": "%s"}, "head": {"sha": "%s"}}}
                """.formatted(repository, base, head);
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        String signature = "sha256=" + HexFormat.of().formatHex(mac.doFinal(body.getBytes(StandardCharsets.UTF_8)));
        return mvc.perform(post("/api/github/webhook").contentType(APPLICATION_JSON).content(body)
                .header("X-GitHub-Event", "pull_request").header("X-Hub-Signature-256", signature));
    }

    @Test
    void commentsOnTheServiceThatBreaksInAnotherRepository() throws Exception {
        String base = github.git("payment-service", "rev-parse", "main").strip();
        String head = pullRequestThatRenamesAmount();

        send("acme/payment-service", base, head).andExpect(status().isAccepted());
        while (!background.isEmpty()) {
            background.remove().run();
        }

        assertThat(api.comments).singleElement().satisfies(comment -> assertThat(comment.body())
                .contains("## Service impact: HIGH risk", "| notification-service | BREAKING |"));
    }

    @Test
    void ignoresRepositoriesThatAreNotScanned() throws Exception {
        String main = github.git("payment-service", "rev-parse", "main").strip();
        send("acme/billing-service", main, main).andExpect(status().isOk())
                .andExpect(jsonPath("$.message", containsString("Ignored")));
        assertThat(background).isEmpty();
    }

    @Test
    void theImpactEndpointComparesOneRepositoryWithAllTheOthers() throws Exception {
        String base = github.git("payment-service", "rev-parse", "main").strip();
        String head = pullRequestThatRenamesAmount();
        workspace.fetch(workspace.repository("payment-service"), head);

        ImpactReport report = impact.report("payment-service", base, head);
        assertThat(report.risk()).isEqualTo(Risk.HIGH);
        assertThat(report.impacts()).extracting(ImpactReport.Impact::service).containsExactly("notification-service");
        assertThat(impact.report("payment-service", base, null).risk()).isEqualTo(Risk.NONE);
    }
}
