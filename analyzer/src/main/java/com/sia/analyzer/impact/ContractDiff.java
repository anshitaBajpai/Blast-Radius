package com.sia.analyzer.impact;

import com.sia.analyzer.impact.ContractChange.Kind;
import com.sia.analyzer.impact.ContractChange.Part;
import com.sia.analyzer.scan.Contracts;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Compares two versions of the services' contracts. Renames show up as a removal plus an addition. */
final class ContractDiff {

    private ContractDiff() {
    }

    static List<ContractChange> compare(List<Contracts.ServiceContract> base, List<Contracts.ServiceContract> head) {
        Map<String, Contracts.ServiceContract> before = index(base, Contracts.ServiceContract::service);
        Map<String, Contracts.ServiceContract> after = index(head, Contracts.ServiceContract::service);
        Set<String> services = new LinkedHashSet<>(before.keySet());
        services.addAll(after.keySet());

        List<ContractChange> changes = new ArrayList<>();
        for (String service : services) {
            Contracts.ServiceContract empty = new Contracts.ServiceContract(service, List.of(), List.of());
            Contracts.ServiceContract old = before.getOrDefault(service, empty);
            Contracts.ServiceContract now = after.getOrDefault(service, empty);
            compareApis(service, old.apis(), now.apis(), changes);
            compareEvents(service, old.events(), now.events(), changes);
        }
        return changes;
    }

    private static void compareApis(String service, List<Contracts.Api> base, List<Contracts.Api> head,
                                    List<ContractChange> changes) {
        Map<String, Contracts.Api> before = index(base, Contracts.Api::key);
        Map<String, Contracts.Api> after = index(head, Contracts.Api::key);
        for (Contracts.Api old : before.values()) {
            String name = old.method() + " " + old.path();
            Contracts.Api now = after.get(old.key());
            if (now == null) {
                changes.add(new ContractChange(Kind.ENDPOINT_REMOVED, service, name, Part.ENDPOINT, null, name, null));
            } else {
                compareShapes(service, name, Part.REQUEST, old.request(), now.request(), changes);
                compareShapes(service, name, Part.RESPONSE, old.response(), now.response(), changes);
            }
        }
        for (Contracts.Api now : after.values()) {
            if (!before.containsKey(now.key())) {
                String name = now.method() + " " + now.path();
                changes.add(new ContractChange(Kind.ENDPOINT_ADDED, service, name, Part.ENDPOINT, null, null, name));
            }
        }
    }

    private static void compareEvents(String service, List<Contracts.Event> base, List<Contracts.Event> head,
                                      List<ContractChange> changes) {
        Map<String, Contracts.Event> before = index(base, Contracts.Event::topic);
        Map<String, Contracts.Event> after = index(head, Contracts.Event::topic);
        for (Contracts.Event old : before.values()) {
            Contracts.Event now = after.get(old.topic());
            if (now == null) {
                changes.add(new ContractChange(Kind.TOPIC_REMOVED, service, old.topic(), Part.TOPIC, null,
                        old.topic(), null));
            } else {
                compareShapes(service, old.topic(), Part.PAYLOAD, old.payload(), now.payload(), changes);
            }
        }
        for (Contracts.Event now : after.values()) {
            if (!before.containsKey(now.topic())) {
                changes.add(new ContractChange(Kind.TOPIC_ADDED, service, now.topic(), Part.TOPIC, null,
                        null, now.topic()));
            }
        }
    }

    /** A body that is unknown on either side (not in the scanned code) cannot be compared. */
    private static void compareShapes(String service, String contract, Part part, Contracts.Shape old,
                                      Contracts.Shape now, List<ContractChange> changes) {
        if (old == null || now == null) {
            return;
        }
        Set<String> fieldDocChanged = new LinkedHashSet<>();
        for (Contracts.Field before : old.fields()) {
            Contracts.Field after = now.field(before.name()).orElse(null);
            if (after == null) {
                changes.add(change(Kind.FIELD_REMOVED, service, contract, part, before.name(), before.type(), null));
                continue;
            }
            if (!before.type().equals(after.type())) {
                changes.add(change(Kind.FIELD_TYPE_CHANGED, service, contract, part, before.name(),
                        before.type(), after.type()));
            }
            if (!before.nullable() && after.nullable()) {
                changes.add(change(Kind.FIELD_NOW_NULLABLE, service, contract, part, before.name(),
                        before.type(), after.type()));
            }
            if (!before.doc().equals(after.doc())) {
                fieldDocChanged.add(before.name());
                changes.add(change(Kind.DOC_CHANGED, service, contract, part, before.name(),
                        before.doc(), after.doc()));
            }
        }
        for (Contracts.Field after : now.fields()) {
            if (old.field(after.name()).isEmpty()) {
                changes.add(change(Kind.FIELD_ADDED, service, contract, part, after.name(), null, after.type()));
            }
        }
        if (!Objects.equals(old.doc(), now.doc())) {
            // "amount is in major units" lives in the type's doc: pin the change to the fields it names
            List<String> named = old.fields().stream()
                    .map(Contracts.Field::name)
                    .filter(name -> now.field(name).isPresent() && !fieldDocChanged.contains(name))
                    .filter(name -> mentions(old.doc(), name) || mentions(now.doc(), name))
                    .toList();
            if (named.isEmpty()) {
                changes.add(change(Kind.DOC_CHANGED, service, contract, part, null, old.doc(), now.doc()));
            }
            for (String name : named) {
                changes.add(change(Kind.DOC_CHANGED, service, contract, part, name, old.doc(), now.doc()));
            }
        }
    }

    private static boolean mentions(String doc, String word) {
        return Pattern.compile("\\b" + Pattern.quote(word) + "\\b").matcher(doc).find();
    }

    private static ContractChange change(Kind kind, String service, String contract, Part part, String field,
                                         String before, String after) {
        return new ContractChange(kind, service, contract, part, field, before, after);
    }

    private static <T> Map<String, T> index(List<T> items, Function<T, String> key) {
        return items.stream().collect(Collectors.toMap(key, Function.identity(), (first, second) -> first,
                LinkedHashMap::new));
    }
}
