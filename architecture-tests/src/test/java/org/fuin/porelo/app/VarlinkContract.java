package org.fuin.porelo.app;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** The IDL subset used by the adapter contracts, with comments and ordering removed. */
record VarlinkContract(
        String name,
        Map<String, Method> methods,
        Map<String, Type> types,
        Map<String, Struct> errors) {

    VarlinkContract {
        methods = orderedCopy(methods);
        types = orderedCopy(types);
        errors = orderedCopy(errors);
    }

    static VarlinkContract read(String idl) {
        return new Reader(idl).read();
    }

    private static <T> Map<String, T> orderedCopy(Map<String, T> values) {
        return Collections.unmodifiableMap(new LinkedHashMap<>(values));
    }

    record Method(Struct request, Struct reply) {}

    sealed interface Type permits Named, OptionalType, Array, Dictionary, Struct, EnumType {}

    record Named(String name) implements Type {}

    record OptionalType(Type value) implements Type {}

    record Array(Type value) implements Type {}

    record Dictionary(Type value) implements Type {}

    record Struct(Map<String, Type> fields) implements Type {
        Struct {
            fields = orderedCopy(fields);
        }
    }

    record EnumType(Set<String> values) implements Type {
        EnumType {
            values = Collections.unmodifiableSet(new LinkedHashSet<>(values));
        }
    }

    static String spelling(Type type) {
        return switch (type) {
            case Named named -> named.name();
            case OptionalType optional -> "?" + spelling(optional.value());
            case Array array -> "[]" + spelling(array.value());
            case Dictionary dictionary -> "[string]" + spelling(dictionary.value());
            case Struct struct ->
                    struct.fields().entrySet().stream()
                            .map(field -> field.getKey() + ": " + spelling(field.getValue()))
                            .collect(Collectors.joining(", ", "(", ")"));
            case EnumType enumeration -> String.join(", ", enumeration.values());
        };
    }

    private record Token(String text, int offset) {}

    private static final class Reader {

        private static final Pattern TOKEN =
                Pattern.compile("[A-Za-z_][A-Za-z_0-9]*|->|[.():,?\\[\\]]|\\s+|#[^\\r\\n]*");
        private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z_][A-Za-z_0-9]*");
        private static final Pattern DECLARATION = Pattern.compile("[A-Z][A-Za-z_0-9]*");
        private static final Set<String> SCALARS =
                Set.of("bool", "int", "float", "string", "object");

        private final List<Token> tokens;
        private int position;

        private Reader(String idl) {
            tokens = tokenize(idl);
        }

        private static List<Token> tokenize(String idl) {
            final List<Token> result = new ArrayList<>();
            final Matcher matcher = TOKEN.matcher(idl);
            int offset = 0;
            while (offset < idl.length()) {
                matcher.region(offset, idl.length());
                if (!matcher.lookingAt()) {
                    throw new IllegalArgumentException(
                            "Unsupported varlink form '"
                                    + idl.charAt(offset)
                                    + "' at offset "
                                    + offset);
                }
                final String token = matcher.group();
                if (!token.isBlank() && !token.startsWith("#")) {
                    result.add(new Token(token, offset));
                }
                offset = matcher.end();
            }
            result.add(new Token("<end>", offset));
            return List.copyOf(result);
        }

        private VarlinkContract read() {
            expect("interface");
            final StringBuilder name = new StringBuilder(identifier());
            while (take(".")) {
                name.append('.').append(identifier());
            }
            final Map<String, Method> methods = new LinkedHashMap<>();
            final Map<String, Type> types = new LinkedHashMap<>();
            final Map<String, Struct> errors = new LinkedHashMap<>();
            final Set<String> declarations = new LinkedHashSet<>();
            while (!peek().equals("<end>")) {
                final String kind = peek();
                if (!Set.of("method", "type", "error").contains(kind)) {
                    throw invalid("expected method, type or error");
                }
                position++;
                final String declaration = identifier();
                if (!DECLARATION.matcher(declaration).matches()) {
                    throw invalid("unsupported " + kind + " name " + declaration);
                }
                if (!declarations.add(declaration)) {
                    throw invalid("duplicate declaration " + declaration);
                }
                switch (kind) {
                    case "method" -> {
                        final Struct request = fields();
                        expect("->");
                        methods.put(declaration, new Method(request, fields()));
                    }
                    case "type" -> types.put(declaration, parenthesized());
                    case "error" -> errors.put(declaration, fields());
                    default -> throw invalid("unknown declaration " + kind);
                }
            }
            final VarlinkContract result =
                    new VarlinkContract(name.toString(), methods, types, errors);
            methods.values()
                    .forEach(
                            method -> {
                                knownTypes(method.request(), types.keySet());
                                knownTypes(method.reply(), types.keySet());
                            });
            types.values().forEach(type -> knownTypes(type, types.keySet()));
            errors.values().forEach(type -> knownTypes(type, types.keySet()));
            return result;
        }

        private void knownTypes(Type type, Set<String> declared) {
            switch (type) {
                case Named named -> {
                    if (!SCALARS.contains(named.name()) && !declared.contains(named.name())) {
                        throw invalid("unknown varlink type " + named.name());
                    }
                }
                case OptionalType optional -> knownTypes(optional.value(), declared);
                case Array array -> knownTypes(array.value(), declared);
                case Dictionary dictionary -> knownTypes(dictionary.value(), declared);
                case Struct struct ->
                        struct.fields().values().forEach(field -> knownTypes(field, declared));
                case EnumType ignored -> {}
            }
        }

        private Struct fields() {
            final Type value = parenthesized();
            if (value instanceof Struct struct) {
                return struct;
            }
            throw invalid("method and error parameters must be fields, not an enum");
        }

        private Type type() {
            if (take("?")) {
                if (peek().equals("?")) {
                    throw invalid("repeated optional marker");
                }
                return new OptionalType(type());
            }
            if (take("[")) {
                if (take("]")) {
                    return new Array(type());
                }
                expect("string");
                expect("]");
                return new Dictionary(type());
            }
            if (peek().equals("(")) {
                return parenthesized();
            }
            return new Named(identifier());
        }

        private Type parenthesized() {
            expect("(");
            if (take(")")) {
                return new Struct(Map.of());
            }
            final String first = identifier();
            if (take(":")) {
                final Map<String, Type> fields = new LinkedHashMap<>();
                fields.put(first, type());
                while (take(",")) {
                    final String field = identifier();
                    expect(":");
                    if (fields.putIfAbsent(field, type()) != null) {
                        throw invalid("duplicate field " + field);
                    }
                }
                expect(")");
                return new Struct(fields);
            }
            final Set<String> values = new LinkedHashSet<>();
            values.add(first);
            while (take(",")) {
                final String value = identifier();
                if (!values.add(value)) {
                    throw invalid("duplicate enum value " + value);
                }
            }
            expect(")");
            return new EnumType(values);
        }

        private String identifier() {
            final String text = peek();
            if (!IDENTIFIER.matcher(text).matches()) {
                throw invalid("expected identifier");
            }
            position++;
            return text;
        }

        private String peek() {
            return tokens.get(position).text();
        }

        private boolean take(String token) {
            if (!peek().equals(token)) {
                return false;
            }
            position++;
            return true;
        }

        private void expect(String token) {
            if (!take(token)) {
                throw invalid("expected '" + token + "'");
            }
        }

        private IllegalArgumentException invalid(String reason) {
            final Token token = tokens.get(position);
            return new IllegalArgumentException(
                    "Unsupported varlink form '"
                            + token.text()
                            + "' at offset "
                            + token.offset()
                            + ": "
                            + reason);
        }
    }
}
