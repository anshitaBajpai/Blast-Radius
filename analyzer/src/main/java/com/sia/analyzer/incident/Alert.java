package com.sia.analyzer.incident;

/**
 * An alert from a monitoring tool.
 *
 * @param name    the alert rule's name; empty if it has none
 * @param service the service the alert names, if it has a field for that; may be null
 * @param details the fields and log line that triggered it, as text
 * @param link    where to see it in the monitoring tool; may be null
 */
public record Alert(String name, String service, String details, String link) {
}
