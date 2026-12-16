package com.sia.analyzer.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sia.analyzer.ai.AiClient.AiException;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import org.junit.jupiter.api.Test;

class CachedAiClientTests {

    /** Answers with the number of the call, or fails while down. */
    private static final class CountingAi implements AiClient {
        int calls;
        boolean down;

        @Override
        public <T> T ask(Class<T> answerType, String systemPrompt, String userPrompt) {
            calls++;
            if (down) {
                throw new AiException("down", null);
            }
            return answerType.cast("answer " + calls);
        }

        @Override
        public String model() {
            return "test-model";
        }
    }

    private final CountingAi ai = new CountingAi();
    private final SimpleMeterRegistry metrics = new SimpleMeterRegistry();
    private final CachedAiClient cached = new CachedAiClient(ai, Duration.ofHours(1), metrics);

    @Test
    void theSameQuestionIsOnlyAskedOnce() {
        assertThat(cached.ask(String.class, "system", "question")).isEqualTo("answer 1");
        assertThat(cached.ask(String.class, "system", "question")).isEqualTo("answer 1");

        assertThat(ai.calls).isEqualTo(1);
        assertThat(metrics.get("analyzer.ai.cache").tags("result", "hit", "task", "String").counter().count()).isEqualTo(1);
        assertThat(metrics.get("analyzer.ai.cache").tags("result", "miss").counter().count()).isEqualTo(1);
    }

    @Test
    void anyDifferenceIsANewQuestion() {
        cached.ask(String.class, "system", "question");
        cached.ask(String.class, "system", "question ");
        cached.ask(String.class, "systemq", "uestion");
        cached.ask(Object.class, "system", "question");

        assertThat(ai.calls).isEqualTo(4);
    }

    @Test
    void aFailureIsTriedAgain() {
        ai.down = true;
        assertThatThrownBy(() -> cached.ask(String.class, "s", "q")).isInstanceOf(AiException.class);
        ai.down = false;

        assertThat(cached.ask(String.class, "s", "q")).isEqualTo("answer 2");
    }

    @Test
    void zeroTurnsTheCacheOff() {
        CachedAiClient off = new CachedAiClient(ai, Duration.ZERO, metrics);
        off.ask(String.class, "s", "q");
        off.ask(String.class, "s", "q");

        assertThat(ai.calls).isEqualTo(2);
    }
}
