package com.sia.analyzer.incident;

import java.time.Instant;

/**
 * One alert and its investigation.
 *
 * @param service as named by the alert; null if it does not name one
 * @param note    the Markdown note once DONE, or the reason if FAILED; null until then
 */
public record Incident(String id, String alert, String service, Status status, Instant receivedAt, String note) {

    public enum Status { INVESTIGATING, DONE, FAILED }
}
