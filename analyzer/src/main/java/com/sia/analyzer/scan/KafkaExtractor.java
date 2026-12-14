package com.sia.analyzer.scan;

import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.Parameter;
import com.github.javaparser.ast.body.RecordDeclaration;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.expr.AnnotationExpr;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.NameExpr;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

/** Finds KafkaTemplate.send producers, @KafkaListener consumers and the payload fields they read. */
class KafkaExtractor {

    /** Topics this service sends to, with the payload type when it is a class in the service's code. */
    static List<Contracts.Event> events(ServiceSources sources) {
        Map<String, Contracts.Shape> payloads = new LinkedHashMap<>();
        for (MethodCallExpr call : sources.findAll(MethodCallExpr.class)) {
            if (!call.getNameAsString().equals("send") || call.getArguments().size() < 2 || !onKafkaTemplate(call)) {
                continue;
            }
            Optional<String> topic = sources.resolve(call.getArgument(0));
            if (topic.isEmpty()) {
                sources.unresolved(call, "cannot work out the topic being sent to");
                continue;
            }
            Expression value = call.getArgument(call.getArguments().size() - 1);
            if (value instanceof MethodCallExpr serialize && serialize.getArguments().size() == 1
                    && serialize.getNameAsString().startsWith("writeValueAs")) {
                value = serialize.getArgument(0);
            }
            Optional<String> type = sources.typeOf(value);
            if (type.isEmpty()) {
                sources.unresolved(call, "cannot work out the payload type sent to " + topic.get());
            }
            Contracts.Shape payload = type.flatMap(t -> sources.shape(t, call)).orElse(null);
            if (payloads.get(topic.get()) == null) {
                payloads.put(topic.get(), payload);
            }
        }
        return payloads.entrySet().stream().map(e -> new Contracts.Event(e.getKey(), e.getValue())).toList();
    }

    static List<DependencyMap.Consumes> consumers(ServiceSources sources) {
        Map<String, Set<String>> fieldsByTopic = new TreeMap<>();
        for (MethodDeclaration method : sources.findAll(MethodDeclaration.class)) {
            Optional<AnnotationExpr> listener = method.getAnnotationByName("KafkaListener");
            if (listener.isEmpty()) {
                continue;
            }
            Optional<Expression> topics = ServiceSources.attribute(listener.get(), "topics");
            if (topics.isEmpty()) {
                sources.unresolved(method, "@KafkaListener without a 'topics' attribute");
                continue;
            }
            Set<String> fields = fieldsRead(sources, method);
            for (Expression topic : ServiceSources.elements(topics.get())) {
                sources.resolve(topic).ifPresentOrElse(
                        name -> fieldsByTopic.computeIfAbsent(name, key -> new LinkedHashSet<>()).addAll(fields),
                        () -> sources.unresolved(method, "cannot work out the topic " + topic));
            }
        }
        return fieldsByTopic.entrySet().stream()
                .map(e -> new DependencyMap.Consumes(sources.service, e.getKey(), List.copyOf(e.getValue())))
                .toList();
    }

    private static boolean onKafkaTemplate(MethodCallExpr call) {
        String receiver = call.getScope().map(s -> s.toString().replaceFirst("^this\\.", "")).orElse("");
        return call.findAncestor(ClassOrInterfaceDeclaration.class)
                .map(type -> type.getFields().stream()
                        .flatMap(f -> f.getVariables().stream())
                        .anyMatch(v -> v.getNameAsString().equals(receiver)
                                && v.getTypeAsString().startsWith("KafkaTemplate")))
                .orElse(false);
    }

    /** Payload fields come from either `x = mapper.readValue(msg, T.class)` or a typed listener parameter. */
    private static Set<String> fieldsRead(ServiceSources sources, MethodDeclaration method) {
        Set<String> fields = new LinkedHashSet<>();
        for (VariableDeclarator variable : method.findAll(VariableDeclarator.class)) {
            variable.getInitializer()
                    .filter(Expression::isMethodCallExpr)
                    .map(Expression::asMethodCallExpr)
                    .filter(call -> call.getNameAsString().equals("readValue") && call.getArguments().size() == 2
                            && call.getArgument(1).isClassExpr())
                    .flatMap(call -> sources.findType(
                            call.getArgument(1).asClassExpr().getTypeAsString(), method))
                    .ifPresent(type -> fields.addAll(accessed(method, variable.getNameAsString(), type)));
        }
        for (Parameter parameter : method.getParameters()) {
            sources.findType(parameter.getTypeAsString(), method)
                    .ifPresent(type -> fields.addAll(accessed(method, parameter.getNameAsString(), type)));
        }
        return fields;
    }

    /** If the payload object is passed somewhere else, assume every field may be read. */
    private static Set<String> accessed(MethodDeclaration method, String variable, TypeDeclaration<?> type) {
        List<String> declared = type instanceof RecordDeclaration record
                ? record.getParameters().stream().map(p -> p.getNameAsString()).toList()
                : type.getFields().stream().flatMap(f -> f.getVariables().stream())
                        .map(VariableDeclarator::getNameAsString).toList();
        Set<String> read = new LinkedHashSet<>();
        for (NameExpr use : method.findAll(NameExpr.class)) {
            if (!use.getNameAsString().equals(variable)) {
                continue;
            }
            Optional<String> field = use.getParentNode()
                    .filter(MethodCallExpr.class::isInstance)
                    .map(MethodCallExpr.class::cast)
                    .filter(call -> call.getScope().map(s -> s == use).orElse(false))
                    .flatMap(call -> declared.stream()
                            .filter(name -> call.getNameAsString().equals(name)
                                    || call.getNameAsString().equalsIgnoreCase("get" + name)
                                    || call.getNameAsString().equalsIgnoreCase("is" + name))
                            .findFirst());
            if (field.isEmpty()) {
                return new LinkedHashSet<>(declared);
            }
            read.add(field.get());
        }
        return read;
    }
}
