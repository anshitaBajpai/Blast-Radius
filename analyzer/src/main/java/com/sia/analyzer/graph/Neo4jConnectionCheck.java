package com.sia.analyzer.graph;

import org.neo4j.driver.Driver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** Logs a clear message at startup saying whether Neo4j is reachable. */
@Component
@ConditionalOnProperty(name = "analyzer.neo4j.startup-check", havingValue = "true", matchIfMissing = true)
public class Neo4jConnectionCheck implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(Neo4jConnectionCheck.class);

    private final Driver driver;

    public Neo4jConnectionCheck(Driver driver) {
        this.driver = driver;
    }

    @Override
    public void run(ApplicationArguments args) {
        try {
            driver.verifyConnectivity();
            log.info("Connected to Neo4j");
        } catch (Exception e) {
            log.warn("Cannot reach Neo4j ({}). Is it running? Try: docker compose up -d", e.getMessage());
        }
    }
}
