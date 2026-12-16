package com.sia.analyzer.ai;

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
import com.anthropic.models.beta.messages.BetaUsage;
import com.anthropic.models.beta.messages.MessageCreateParams;
import com.anthropic.models.beta.messages.StructuredMessage;
import com.anthropic.models.beta.messages.StructuredMessageCreateParams;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Calls Claude through the official SDK. Credentials come from the ANTHROPIC_API_KEY environment
 * variable; the client is created on first use so the app starts without them.
 */
public class ClaudeClient implements AiClient {

    private static final Logger log = LoggerFactory.getLogger(ClaudeClient.class);

    private final String model;
    private final MeterRegistry metrics;
    private volatile AnthropicClient client;

    public ClaudeClient(String model, MeterRegistry metrics) {
        this.model = model;
        this.metrics = metrics;
    }

    @Override
    public String model() {
        return model;
    }

    /** Measures every call: how long it took, whether it worked and how many tokens it used. */
    @Override
    public <T> T ask(Class<T> answerType, String systemPrompt, String userPrompt) {
        String task = answerType.getSimpleName();
        Timer.Sample time = Timer.start(metrics);
        String outcome = "error";
        try {
            T answer = send(task, answerType, systemPrompt, userPrompt);
            outcome = "success";
            return answer;
        } finally {
            time.stop(metrics.timer("analyzer.ai.request", "task", task, "outcome", outcome));
        }
    }

    private <T> T send(String task, Class<T> answerType, String systemPrompt, String userPrompt) {
        StructuredMessageCreateParams<T> params = MessageCreateParams.builder()
                .model(model)
                .maxTokens(16000L)
                // Thinking is always on for this model; effort sets how hard it looks.
                .outputConfig(answerType, BetaOutputConfig.Effort.HIGH, JsonSchemaLocalValidation.YES)
                // The system prompt never changes, so it is cached across requests once it is long enough.
                .systemOfBetaTextBlockParams(List.of(BetaTextBlockParam.builder()
                        .text(systemPrompt)
                        .cacheControl(BetaCacheControlEphemeral.builder().build())
                        .build()))
                // If a safety classifier declines, retry on a fallback model instead of failing.
                .addBeta(AnthropicBeta.SERVER_SIDE_FALLBACK_2026_07_01)
                .fallbacksDefault()
                .addUserMessage(userPrompt)
                .build();
        StructuredMessage<T> response;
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
        countTokens(task, response.usage()); // before anything can fail: these are billed either way
        BetaStopReason stop = response.stopReason().orElse(null);
        if (stop != null && !stop.equals(BetaStopReason.END_TURN)) {
            throw new AiException("Claude stopped early (" + stop + ")", null);
        }
        return response.content().stream()
                .flatMap(block -> block.text().stream())
                .map(text -> text.text())
                .findFirst()
                .orElseThrow(() -> new AiException("Claude returned no answer", null));
    }

    /** The four types have different prices. "input" does not include the two cache types. */
    private void countTokens(String task, BetaUsage usage) {
        count(task, "input", usage.inputTokens());
        count(task, "output", usage.outputTokens());
        count(task, "cache_read", usage.cacheReadInputTokens().orElse(0L));
        count(task, "cache_write", usage.cacheCreationInputTokens().orElse(0L));
    }

    private void count(String task, String type, long tokens) {
        metrics.counter("analyzer.ai.tokens", "task", task, "type", type).increment(tokens);
    }

    /** The short message is shown to users; the details, such as request ids, only to the log. */
    private static AiException failed(String message, AnthropicException e) {
        log.warn("{}: {}", message, e.getMessage());
        return new AiException(message, e);
    }

    private AnthropicClient client() {
        if (client == null) {
            synchronized (this) {
                if (client == null) {
                    try {
                        client = AnthropicOkHttpClient.fromEnv();
                    } catch (RuntimeException e) {
                        throw new AiException("No Claude credentials: set ANTHROPIC_API_KEY", e);
                    }
                }
            }
        }
        return client;
    }
}
