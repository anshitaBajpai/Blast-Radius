package com.sia.analyzer.ai;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;

/**
 * Remembers answers, so asking about the same change or incident again is instant and free. Any
 * difference in the prompt is a new question. Failures are not remembered. Kept in memory only.
 */
public class CachedAiClient implements AiClient {

    private static final int MAX_ANSWERS = 500;

    private final AiClient ai;
    private final MeterRegistry metrics;
    private final Cache<String, Object> answers;

    /** keep: how long to remember an answer; zero turns the cache off. */
    public CachedAiClient(AiClient ai, Duration keep, MeterRegistry metrics) {
        this.ai = ai;
        this.metrics = metrics;
        this.answers = Caffeine.newBuilder().maximumSize(MAX_ANSWERS).expireAfterWrite(keep).build();
    }

    @Override
    public <T> T ask(Class<T> answerType, String systemPrompt, String userPrompt) {
        String key = key(answerType.getName(), ai.model(), systemPrompt, userPrompt);
        Object known = answers.getIfPresent(key);
        metrics.counter("analyzer.ai.cache", "task", answerType.getSimpleName(), "result", known == null ? "miss" : "hit")
                .increment();
        if (known != null) {
            return answerType.cast(known);
        }
        T answer = ai.ask(answerType, systemPrompt, userPrompt);
        answers.put(key, answer);
        return answer;
    }

    @Override
    public String model() {
        return ai.model();
    }

    /** A hash, because prompts can be hundreds of kilobytes. */
    private static String key(String... parts) {
        try {
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            for (String part : parts) {
                sha.update(part.getBytes(StandardCharsets.UTF_8));
                sha.update((byte) 0); // so "ab" + "c" differs from "a" + "bc"
            }
            return HexFormat.of().formatHex(sha.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e); // every Java has SHA-256
        }
    }
}
