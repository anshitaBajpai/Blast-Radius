package com.sia.analyzer.scan;

import java.util.List;
import java.util.Optional;

/** The shape of what each service offers: endpoint bodies and event payloads. */
public final class Contracts {

    private Contracts() {
    }

    public record ServiceContract(String service, List<Api> apis, List<Event> events) {
    }

    /** request and response are null when there is no body or its type is not in the scanned code. */
    public record Api(String method, String path, Shape request, Shape response) {

        public String key() {
            return pathKey(method, path);
        }
    }

    /** payload is null when the type sent is not in the scanned code (for example a raw String). */
    public record Event(String topic, Shape payload) {
    }

    /** doc: the type's Javadoc description, where meaning such as units is usually written down. */
    public record Shape(String type, String doc, List<Field> fields) {

        public Optional<Field> field(String name) {
            return fields.stream().filter(f -> f.name().equals(name)).findFirst();
        }
    }

    /** nullable: marked @Nullable or Optional. doc: the field's own Javadoc or @param text. */
    public record Field(String name, String type, boolean nullable, String doc) {
    }

    /** Endpoints match ignoring path variable names: GET /a/{id} and GET /a/{sku} are the same. */
    public static String pathKey(String method, String path) {
        return method + " " + path.replaceAll("\\{[^/]*}", "{}");
    }
}
