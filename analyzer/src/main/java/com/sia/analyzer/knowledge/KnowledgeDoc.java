package com.sia.analyzer.knowledge;

import java.util.List;

/**
 * One runbook or past incident.
 *
 * @param id       file name without .md
 * @param services services the document is about
 * @param date     when it happened, as yyyy-MM-dd; empty for runbooks
 * @param severity empty for runbooks
 */
public record KnowledgeDoc(String id, Type type, String title, List<String> services, String date,
                           String severity, List<Section> sections) {

    public enum Type { RUNBOOK, INCIDENT }

    /** The text under one "##" heading. Sections are what gets searched. */
    public record Section(String heading, String text) {
    }
}
