package com.sia.analyzer.scan;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParseResult;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.ConstructorDeclaration;
import com.github.javaparser.ast.body.FieldDeclaration;
import com.github.javaparser.ast.body.Parameter;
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
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr;
import com.github.javaparser.ast.expr.StringLiteralExpr;
import com.github.javaparser.ast.nodeTypes.NodeWithAnnotations;
import com.github.javaparser.ast.nodeTypes.NodeWithParameters;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

/** The parsed Java sources of one service, plus the logic to work out what a String expression holds. */
class ServiceSources {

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
