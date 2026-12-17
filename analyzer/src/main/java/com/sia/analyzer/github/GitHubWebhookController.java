package com.sia.analyzer.github;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Target for a GitHub repository webhook. Only believes requests signed with the shared secret, because
 * this endpoint has to be reachable from the internet. Answers at once; the comment is posted later. The
 * answers explain what happened, because GitHub shows them under the webhook's recent deliveries.
 */
@RestController
public class GitHubWebhookController {

    /** GitHub never sends more than this. The rest of a longer body is not read, so its signature is wrong. */
    private static final int MAX_BODY_BYTES = 25 * 1024 * 1024;
    private static final Set<String> REVIEWED_ACTIONS =
            Set.of("opened", "reopened", "synchronize", "ready_for_review");
    private static final Pattern COMMIT = Pattern.compile("[0-9a-f]{40}|[0-9a-f]{64}");

    private final PullRequestReviewer reviewer;
    private final JsonMapper json;
    private final String secret;
    private final String token;

    public GitHubWebhookController(PullRequestReviewer reviewer, JsonMapper json,
                                   @Value("${analyzer.github.webhook-secret}") String secret,
                                   @Value("${analyzer.github.token}") String token) {
        this.reviewer = reviewer;
        this.json = json;
        this.secret = secret;
        this.token = token;
    }

    @PostMapping(path = "/api/github/webhook", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Map<String, String>> receive(
            @RequestHeader(name = "X-GitHub-Event", defaultValue = "") String event,
            @RequestHeader(name = "X-Hub-Signature-256", defaultValue = "") String signature,
            InputStream request) throws IOException {
        if (secret.isBlank() || token.isBlank()) {
            return answer(HttpStatus.SERVICE_UNAVAILABLE,
                    "Set ANALYZER_GITHUB_WEBHOOK_SECRET and ANALYZER_GITHUB_TOKEN to turn this on");
        }
        byte[] body = request.readNBytes(MAX_BODY_BYTES);
        if (!MessageDigest.isEqual(sign(body), signature.getBytes(StandardCharsets.UTF_8))) {
            return answer(HttpStatus.UNAUTHORIZED, "The signature does not match the webhook secret");
        }
        if (!event.equals("pull_request")) {
            return answer(HttpStatus.OK, "Ignored: not a pull request event");
        }
        JsonNode payload;
        try {
            payload = json.readTree(body);
        } catch (JacksonException e) {
            return answer(HttpStatus.BAD_REQUEST, "The body is not JSON");
        }
        return pullRequest(payload);
    }

    private ResponseEntity<Map<String, String>> pullRequest(JsonNode payload) {
        String action = payload.path("action").stringValue("");
        boolean newBase = action.equals("edited") && payload.path("changes").has("base");
        if (!newBase && !REVIEWED_ACTIONS.contains(action)) {
            return answer(HttpStatus.OK, "Ignored: nothing to review after this action");
        }
        JsonNode pr = payload.path("pull_request");
        if (pr.path("draft").booleanValue(false)) {
            return answer(HttpStatus.OK, "Ignored: drafts are reviewed when they are marked as ready");
        }
        PullRequest version = new PullRequest(payload.path("repository").path("full_name").stringValue(""),
                pr.path("number").intValue(0), pr.path("base").path("sha").stringValue(""),
                pr.path("head").path("sha").stringValue(""));
        if (version.number() <= 0 || !COMMIT.matcher(version.base()).matches()
                || !COMMIT.matcher(version.head()).matches()) {
            return answer(HttpStatus.BAD_REQUEST, "The pull request has no number or commits");
        }
        if (!reviewer.covers(version.repository())) {
            return answer(HttpStatus.OK, "Ignored: the scanned services are from another repository");
        }
        reviewer.review(version);
        return answer(HttpStatus.ACCEPTED, "Reviewing pull request " + version.number());
    }

    private byte[] sign(byte[] body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return ("sha256=" + HexFormat.of().formatHex(mac.doFinal(body))).getBytes(StandardCharsets.UTF_8);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e); // every Java has HmacSHA256
        }
    }

    private static ResponseEntity<Map<String, String>> answer(HttpStatus status, String message) {
        return ResponseEntity.status(status).body(Map.of("message", message));
    }
}
