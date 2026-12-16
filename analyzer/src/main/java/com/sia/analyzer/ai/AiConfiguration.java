package com.sia.analyzer.ai;

import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class AiConfiguration {

    @Bean
    AiClient aiClient(@Value("${analyzer.ai.model}") String model, @Value("${analyzer.ai.cache-ttl}") Duration cacheTtl,
                      MeterRegistry metrics) {
        return new CachedAiClient(new ClaudeClient(model, metrics), cacheTtl, metrics);
    }
}
