package com.sia.analyzer.impact;

/**
 * One difference between two versions of a service's contracts.
 *
 * @param contract "POST /api/payments/charge" for an endpoint, the topic name for an event
 * @param field    the field that changed; null for whole endpoints/topics and for type-level docs
 */
public record ContractChange(Kind kind, String service, String contract, Part part, String field,
                             String before, String after) {

    public enum Kind {
        ENDPOINT_REMOVED, ENDPOINT_ADDED, TOPIC_REMOVED, TOPIC_ADDED,
        FIELD_REMOVED, FIELD_ADDED, FIELD_TYPE_CHANGED, FIELD_NOW_NULLABLE, DOC_CHANGED
    }

    /** ENDPOINT and TOPIC: the whole thing. The others: a body or payload. */
    public enum Part {
        ENDPOINT, REQUEST, RESPONSE, TOPIC, PAYLOAD
    }

    public boolean isRest() {
        return part == Part.ENDPOINT || part == Part.REQUEST || part == Part.RESPONSE;
    }
}
