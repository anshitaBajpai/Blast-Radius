package com.sia.analyzer.review;

import com.anthropic.client.AnthropicClient;
import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.anthropic.core.JsonSchemaLocalValidation;
import com.anthropic.errors.AnthropicException;
import com.anthropic.errors.AnthropicIoException;
import com.anthropic.errors.AnthropicServiceException;
import com.anthropic.errors.RateLimitException;
import com.anthropic.errors.UnauthorizedException;
import com.anthropic.models.beta.AnthropicBeta;
import com.anthropic.models.beta.messages.BetaCacheControlEphemeral;
import com.anthropic.models.beta.messages.BetaOutputConfig;
import com.anthropic.models.beta.messages.BetaStopReason;
import com.anthropic.models.beta.messages.BetaTextBlockParam;
import com.anthropic.models.beta.messages.MessageCreateParams;
import com.anthropic.models.beta.messages.StructuredMessage;
import com.anthropic.models.beta.messages.StructuredMessageCreateParams;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Calls Claude through the official SDK. Credentials come from the ANTHROPIC_API_KEY environment
 * variable; the client is created on first use so the app starts without them.
 */
@Component
public class ClaudeReviewer implements AiReviewer {

    private static final Logger log = LoggerFactory.getLogger(ClaudeReviewer.class);

    private final String model;
    private volatile AnthropicClient client;

    public ClaudeReviewer(@Value("${analyzer.ai.model}") String model) {
        this.model = model;
    }

    @Override
    public String model() {
        return model;
    }

    @Override
    public AiReview review(String systemPrompt, String userPrompt) {
        StructuredMessageCreateParams<AiReview> params = MessageCreateParams.builder()
                .model(model)
                .maxTokens(16000L)
                // Thinking is always on for this model; effort sets how hard it looks.
                .outputConfig(AiReview.class, BetaOutputConfig.Effort.HIGH, JsonSchemaLocalValidation.YES)
                // The system prompt never changes, so it is cached across reviews once it is long enough.
                .systemOfBetaTextBlockParams(List.of(BetaTextBlockParam.builder()
                        .text(systemPrompt)
                        .cacheControl(BetaCacheControlEphemeral.builder().build())
                        .build()))
                // If a safety classifier declines, retry on a fallback model instead of failing.
                .addBeta(AnthropicBeta.SERVER_SIDE_FALLBACK_2026_07_01)
                .fallbacksDefault()
                .addUserMessage(userPrompt)
                .build();
        StructuredMessage<AiReview> response;
        try {
            response = client().beta().messages().create(params);
        } catch (UnauthorizedException e) {
            throw failed("Claude credentials are missing or invalid (set ANTHROPIC_API_KEY)", e);
        } catch (RateLimitException e) {
            throw failed("Claude rate limit reached; try again shortly", e);
        } catch (AnthropicServiceException e) {
            throw failed("Claude API error (HTTP " + e.statusCode() + ")", e);
        } catch (AnthropicIoException e) {
            throw failed("Could not reach the Claude API", e);
        } catch (AnthropicException e) {
            throw failed("Claude request failed", e);
        }
        BetaStopReason stop = response.stopReason().orElse(null);
        if (stop != null && !stop.equals(BetaStopReason.END_TURN)) {
            throw new AiReviewException("Claude stopped early (" + stop + ")", null);
        }
        return response.content().stream()
                .flatMap(block -> block.text().stream())
                .map(text -> text.text())
                .findFirst()
                .orElseThrow(() -> new AiReviewException("Claude returned no review", null));
    }

    /** The short message goes into the PR comment; the details, such as request ids, only to the log. */
    private static AiReviewException failed(String message, AnthropicException e) {
        log.warn("{}: {}", message, e.getMessage());
        return new AiReviewException(message, e);
    }

    private AnthropicClient client() {
        if (client == null) {
            synchronized (this) {
                if (client == null) {
                    try {
                        client = AnthropicOkHttpClient.fromEnv();
                    } catch (RuntimeException e) {
                        throw new AiReviewException("No Claude credentials: set ANTHROPIC_API_KEY", e);
                    }
                }
            }
        }
        return client;
    }
}
