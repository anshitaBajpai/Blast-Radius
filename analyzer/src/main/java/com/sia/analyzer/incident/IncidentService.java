package com.sia.analyzer.incident;

import com.sia.analyzer.incident.Incident.Status;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/** Investigates alerts in the background, because it takes longer than a webhook caller waits. */
@Service
public class IncidentService {

    private static final Logger log = LoggerFactory.getLogger(IncidentService.class);

    private final EvidenceCollector collector;
    private final RootCauseNote note;
    private final IncidentRepository repository;
    private final Executor executor;
    private final Duration repeatWindow;
    private final MeterRegistry metrics;
    /** Investigations running in this process. */
    private final Set<String> running = ConcurrentHashMap.newKeySet();

    public IncidentService(EvidenceCollector collector, RootCauseNote note, IncidentRepository repository,
                           @Qualifier("applicationTaskExecutor") Executor executor,
                           @Value("${analyzer.incident.repeat-window}") Duration repeatWindow,
                           MeterRegistry metrics) {
        this.metrics = metrics;
        this.collector = collector;
        this.note = note;
        this.repository = repository;
        this.executor = executor;
        this.repeatWindow = repeatWindow;
    }

    /**
     * Starts an investigation, or returns the recent one for the same alert: monitoring tools repeat an
     * alert for as long as the problem lasts, and every investigation costs money. Synchronized so that
     * two copies arriving together start only one.
     */
    public synchronized Incident receive(Alert alert) {
        if (!alert.name().isEmpty()) {
            Optional<Incident> recent = repository
                    .findRecent(alert.name(), alert.service(), Instant.now().minus(repeatWindow))
                    .map(this::current)
                    .filter(incident -> incident.status() != Status.FAILED);
            if (recent.isPresent()) {
                metrics.counter("analyzer.incident.repeated").increment();
                return recent.get();
            }
        }
        Incident incident = new Incident(UUID.randomUUID().toString(), alert.name(), alert.service(),
                Status.INVESTIGATING, Instant.now(), null);
        running.add(incident.id());
        try {
            repository.create(incident);
            executor.execute(() -> investigate(incident.id(), alert));
        } catch (RuntimeException e) {
            running.remove(incident.id());
            throw e;
        }
        return incident;
    }

    public Optional<Incident> find(String id) {
        return repository.find(id).map(this::current);
    }

    /** Newest first. */
    public List<Incident> latest(int limit) {
        return repository.latest(limit).stream().map(this::current).toList();
    }

    private void investigate(String id, Alert alert) {
        Timer.Sample time = Timer.start(metrics);
        Status status = Status.FAILED;
        try {
            repository.finish(id, Status.DONE, note.write(collector.collect(alert)));
            status = Status.DONE;
        } catch (RuntimeException | Error e) { // an Error too, or the incident would look cut off by a restart
            log.error("Investigation {} failed", id, e);
            repository.finish(id, Status.FAILED, "The investigation failed. See the analyzer's log.");
        } finally {
            time.stop(metrics.timer("analyzer.incident.investigation", "status", status.name()));
            running.remove(id);
        }
    }

    /** An investigation that is stored as running but is not running here was cut off by a restart. */
    private Incident current(Incident incident) {
        if (incident.status() != Status.INVESTIGATING || running.contains(incident.id())) {
            return incident;
        }
        // It may have finished between reading it and checking
        Incident latest = repository.find(incident.id()).orElse(incident);
        return latest.status() != Status.INVESTIGATING ? latest
                : new Incident(incident.id(), incident.alert(), incident.service(), Status.FAILED,
                        incident.receivedAt(), "The analyzer was restarted during the investigation.");
    }
}
