package com.sia.analyzer.scan;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParseResult;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.CallableDeclaration;
import com.github.javaparser.ast.body.ConstructorDeclaration;
import com.github.javaparser.ast.body.FieldDeclaration;
import com.github.javaparser.ast.body.Parameter;
import com.github.javaparser.ast.body.RecordDeclaration;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.expr.AnnotationExpr;
import com.github.javaparser.ast.expr.ArrayInitializerExpr;
import com.github.javaparser.ast.expr.AssignExpr;
import com.github.javaparser.ast.expr.BinaryExpr;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.FieldAccessExpr;
import com.github.javaparser.ast.expr.MemberValuePair;
import com.github.javaparser.ast.expr.NameExpr;
import com.github.javaparser.ast.expr.NormalAnnotationExpr;
import com.github.javaparser.ast.expr.ObjectCreationExpr;
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr;
import com.github.javaparser.ast.expr.StringLiteralExpr;
import com.github.javaparser.ast.nodeTypes.NodeWithAnnotations;
import com.github.javaparser.ast.nodeTypes.NodeWithJavadoc;
import com.github.javaparser.ast.nodeTypes.NodeWithParameters;
import com.github.javaparser.ast.type.Type;
import com.github.javaparser.javadoc.JavadocBlockTag;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** The parsed Java sources of one service, plus the logic to work out what a String expression holds. */
class ServiceSources {

    /** Wrappers whose type argument is the real body type, e.g. ResponseEntity<Order>. */
    private static final Pattern WRAPPER = Pattern.compile(
            "^(?:[\\w.]*\\.)?(?:ResponseEntity|HttpEntity|Optional|Mono|Flux|List|Set|Collection)<(.+)>$");

    final String service;
    final ServiceConfig config;
    final List<CompilationUnit> units;
    private final List<DependencyMap.Unresolved> unresolved;

    private ServiceSources(String service, ServiceConfig config, List<CompilationUnit> units,
                           List<DependencyMap.Unresolved> unresolved) {
        this.service = service;
        this.config = config;
        this.units = units;
        this.unresolved = unresolved;
    }

    static ServiceSources load(String service, ServiceConfig config, Path serviceDir,
                               List<DependencyMap.Unresolved> unresolved) {
        JavaParser parser = new JavaParser(
                new ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_25));
        List<CompilationUnit> units = new ArrayList<>();
        try (Stream<Path> files = Files.walk(serviceDir.resolve("src/main/java"))) {
            for (Path file : files.filter(f -> f.toString().endsWith(".java")).sorted().toList()) {
                ParseResult<CompilationUnit> result = parser.parse(file);
                if (result.isSuccessful()) {
                    units.add(result.getResult().orElseThrow());
                } else {
                    unresolved.add(new DependencyMap.Unresolved(service, file.getFileName().toString(), "could not parse"));
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return new ServiceSources(service, config, units, unresolved);
    }

    <T extends Node> List<T> findAll(Class<T> type) {
        return units.stream().flatMap(unit -> unit.findAll(type).stream()).toList();
    }

    static String location(Node node) {
        String file = node.findCompilationUnit()
                .flatMap(CompilationUnit::getStorage)
                .map(storage -> storage.getFileName())
                .orElse("?");
        return file + ":" + node.getBegin().map(position -> position.line).orElse(0);
    }

    void unresolved(Node node, String reason) {
        unresolved.add(new DependencyMap.Unresolved(service, location(node), reason));
    }

    /** Looks up a type as seen from a node: single-type import first, then the same package. */
    Optional<TypeDeclaration<?>> findType(String simpleName, Node from) {
        CompilationUnit unit = from.findCompilationUnit().orElseThrow();
        String qualified = unit.getImports().stream()
                .map(i -> i.getNameAsString())
                .filter(name -> name.endsWith("." + simpleName))
                .findFirst()
                .orElseGet(() -> unit.getPackageDeclaration()
                        .map(p -> p.getNameAsString() + "." + simpleName)
                        .orElse(simpleName));
        for (TypeDeclaration<?> type : findAll(TypeDeclaration.class)) {
            if (type.getFullyQualifiedName().map(qualified::equals).orElse(false)) {
                return Optional.of(type);
            }
        }
        return Optional.empty();
    }

    /** Declared type of a parameter, local variable, field or `new X(...)`, as written in the code. */
    Optional<String> typeOf(Expression expression) {
        if (expression instanceof ObjectCreationExpr creation) {
            return Optional.of(creation.getType().getNameAsString());
        }
        if (!(expression instanceof NameExpr nameExpr)) {
            return Optional.empty();
        }
        String name = nameExpr.getNameAsString();
        for (Node node = expression; node != null; node = node.getParentNode().orElse(null)) {
            if (node instanceof NodeWithParameters<?> callable) {
                Optional<Parameter> parameter = callable.getParameterByName(name);
                if (parameter.isPresent()) {
                    return Optional.of(parameter.get().getTypeAsString());
                }
            }
        }
        Optional<String> local = expression.findAncestor(CallableDeclaration.class).stream()
                .flatMap(callable -> callable.findAll(VariableDeclarator.class).stream())
                .filter(v -> v.getNameAsString().equals(name))
                .findFirst()
                .map(v -> v.getTypeAsString().equals("var")
                        ? v.getInitializer().flatMap(this::typeOf).orElse("var")
                        : v.getTypeAsString());
        if (local.isPresent()) {
            return local;
        }
        return expression.findAncestor(TypeDeclaration.class)
                .flatMap(type -> ((TypeDeclaration<?>) type).getFieldByName(name))
                .flatMap(field -> field.getVariables().stream()
                        .filter(v -> v.getNameAsString().equals(name))
                        .findFirst())
                .map(VariableDeclarator::getTypeAsString);
    }

    /** The fields of a body or payload type, if that type is part of this service's code. */
    Optional<Contracts.Shape> shape(String typeName, Node from) {
        return findType(unwrap(typeName), from).map(type -> {
            Map<String, String> paramDocs = type.getJavadoc().stream()
                    .flatMap(javadoc -> javadoc.getBlockTags().stream())
                    .filter(tag -> tag.getType() == JavadocBlockTag.Type.PARAM && tag.getName().isPresent())
                    .collect(Collectors.toMap(tag -> tag.getName().get(), tag -> tag.getContent().toText().trim(),
                            (first, second) -> first));
            List<Contracts.Field> fields = new ArrayList<>();
            if (type instanceof RecordDeclaration record) {
                for (Parameter p : record.getParameters()) {
                    String name = p.getNameAsString();
                    fields.add(new Contracts.Field(name, p.getType().asString(), nullable(p, p.getType()),
                            paramDocs.getOrDefault(name, comment(p))));
                }
            } else {
                for (FieldDeclaration f : type.getFields()) {
                    if (f.isStatic()) {
                        continue;
                    }
                    for (VariableDeclarator v : f.getVariables()) {
                        fields.add(new Contracts.Field(v.getNameAsString(), v.getType().asString(),
                                nullable(f, v.getType()), doc(f)));
                    }
                }
            }
            return new Contracts.Shape(type.getNameAsString(), doc(type), List.copyOf(fields));
        });
    }

    static List<String> fieldNames(Optional<Contracts.Shape> shape) {
        return shape.map(s -> s.fields().stream().map(Contracts.Field::name).toList()).orElse(List.of());
    }

    /** ResponseEntity<List<Order>> becomes Order. */
    static String unwrap(String type) {
        String result = type.replaceAll("\\s", "");
        for (Matcher m = WRAPPER.matcher(result); m.matches(); m = WRAPPER.matcher(result)) {
            result = m.group(1);
        }
        result = result.replaceAll("<.*>", "").replace("[]", "");
        return result.substring(result.lastIndexOf('.') + 1);
    }

    private static boolean nullable(NodeWithAnnotations<?> declaration, Type type) {
        return declaration.getAnnotations().stream().anyMatch(a -> a.getName().getIdentifier().equals("Nullable"))
                || type.getAnnotations().stream().anyMatch(a -> a.getName().getIdentifier().equals("Nullable"))
                || unwrapOnce(type.asString()).equals("Optional");
    }

    private static String unwrapOnce(String type) {
        String raw = type.replaceAll("<.*>", "");
        return raw.substring(raw.lastIndexOf('.') + 1);
    }

    private static String doc(NodeWithJavadoc<?> node) {
        return node.getJavadoc().map(j -> j.getDescription().toText().trim()).orElse("");
    }

    private static String comment(Node node) {
        return node.getComment().map(c -> c.getContent().replaceAll("(?m)^\\s*\\*", "").trim()).orElse("");
    }

    /** Value of a String expression: literals, constants, @Value fields/parameters and concatenations. */
    Optional<String> resolve(Expression expression) {
        return resolve(expression, 0);
    }

    private Optional<String> resolve(Expression expression, int depth) {
        if (depth > 10) {
            return Optional.empty();
        }
        if (expression instanceof StringLiteralExpr literal) {
            return config.resolve(literal.asString());
        }
        if (expression instanceof BinaryExpr binary && binary.getOperator() == BinaryExpr.Operator.PLUS) {
            return resolve(binary.getLeft(), depth + 1)
                    .flatMap(left -> resolve(binary.getRight(), depth + 1).map(right -> left + right));
        }
        if (expression instanceof NameExpr name) {
            return resolveName(name.getNameAsString(), expression, depth);
        }
        if (expression instanceof FieldAccessExpr access) {
            if (access.getScope().isThisExpr()) {
                return resolveName(access.getNameAsString(), expression, depth);
            }
            return findType(access.getScope().toString(), expression)
                    .flatMap(type -> type.getFieldByName(access.getNameAsString()))
                    .flatMap(field -> initializer(field, access.getNameAsString()))
                    .flatMap(value -> resolve(value, depth + 1));
        }
        return Optional.empty();
    }

    private Optional<String> resolveName(String name, Node from, int depth) {
        // A parameter of an enclosing method or constructor, injected with @Value
        for (Node node = from; node != null; node = node.getParentNode().orElse(null)) {
            if (node instanceof NodeWithParameters<?> callable) {
                Optional<Parameter> parameter = callable.getParameterByName(name);
                if (parameter.isPresent()) {
                    return valueAnnotation(parameter.get());
                }
            }
        }
        TypeDeclaration<?> type = (TypeDeclaration<?>) from.findAncestor(TypeDeclaration.class).orElse(null);
        if (type == null) {
            return Optional.empty();
        }
        Optional<FieldDeclaration> field = type.getFieldByName(name);
        if (field.isPresent()) {
            Optional<Expression> initial = initializer(field.get(), name);
            if (initial.isPresent()) {
                return resolve(initial.get(), depth + 1);
            }
            Optional<String> injected = valueAnnotation(field.get());
            if (injected.isPresent()) {
                return injected;
            }
            return assignedInConstructor(type, name, depth);
        }
        // A local variable
        return type.findAll(VariableDeclarator.class).stream()
                .filter(v -> v.getNameAsString().equals(name))
                .findFirst()
                .flatMap(VariableDeclarator::getInitializer)
                .flatMap(value -> resolve(value, depth + 1));
    }

    private Optional<String> assignedInConstructor(TypeDeclaration<?> type, String field, int depth) {
        for (ConstructorDeclaration constructor : type.findAll(ConstructorDeclaration.class)) {
            for (AssignExpr assign : constructor.findAll(AssignExpr.class)) {
                String target = assign.getTarget().toString();
                if (target.equals("this." + field) || target.equals(field)) {
                    return resolve(assign.getValue(), depth + 1);
                }
            }
        }
        return Optional.empty();
    }

    private static Optional<Expression> initializer(FieldDeclaration field, String name) {
        return field.getVariables().stream()
                .filter(v -> v.getNameAsString().equals(name))
                .findFirst()
                .flatMap(VariableDeclarator::getInitializer);
    }

    private Optional<String> valueAnnotation(NodeWithAnnotations<?> node) {
        return node.getAnnotationByName("Value")
                .flatMap(a -> attribute(a, "value"))
                .flatMap(e -> e.toStringLiteralExpr())
                .flatMap(e -> config.resolve(e.asString()));
    }

    /** The named annotation attribute; a single unnamed value counts as "value". */
    static Optional<Expression> attribute(AnnotationExpr annotation, String name) {
        if (annotation instanceof SingleMemberAnnotationExpr single && name.equals("value")) {
            return Optional.of(single.getMemberValue());
        }
        if (annotation instanceof NormalAnnotationExpr normal) {
            return normal.getPairs().stream()
                    .filter(pair -> pair.getNameAsString().equals(name))
                    .map(MemberValuePair::getValue)
                    .findFirst();
        }
        return Optional.empty();
    }

    /** Splits {a, b} array values; a plain value becomes a list of one. */
    static List<Expression> elements(Expression expression) {
        return expression instanceof ArrayInitializerExpr array ? array.getValues() : List.of(expression);
    }
}
