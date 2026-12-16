package com.sia.analyzer.incident;

import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/incidents")
public class IncidentController {

    private final IncidentService incidents;

    public IncidentController(IncidentService incidents) {
        this.incidents = incidents;
    }

    /** Target for Splunk's webhook alert action. Answers at once; the note is ready later. */
    @PostMapping("/splunk")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public Incident splunk(@RequestBody SplunkAlert alert) {
        return incidents.receive(alert.toAlert());
    }

    /** The 20 newest. */
    @GetMapping
    public List<Incident> latest() {
        return incidents.latest(20);
    }

    @GetMapping("/{id}")
    public ResponseEntity<Incident> incident(@PathVariable String id) {
        return ResponseEntity.of(incidents.find(id));
    }

    /** Only the note, as readable Markdown; 202 while the investigation is still running. */
    @GetMapping(path = "/{id}/note", produces = "text/markdown;charset=UTF-8")
    public ResponseEntity<String> note(@PathVariable String id) {
        return incidents.find(id)
                .map(incident -> incident.note() == null
                        ? ResponseEntity.accepted().body("Still investigating.\n")
                        : ResponseEntity.ok(incident.note()))
                .orElseGet(() -> ResponseEntity.notFound().build());
    }
}
