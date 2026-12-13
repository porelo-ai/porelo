package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Holds every reading of a call's fields to the strict readers of {@code RequestFields}: a method
 * that takes a call's fields - any method taking a map in a request record, and elsewhere in the
 * daemon or an area one taking them as {@code fields} or named {@code from}, {@code read} or {@code
 * of}, whatever its parameter's name - and a lambda that reads them - any in a request record, and
 * elsewhere one handed to a {@code RequestFields} reader - looks no field up itself, turns none
 * into text and tests none for its type. A {@code Credential*} class's other lambdas read the
 * vault's entries, never a call's, and are not scanned.
 *
 * <p>Harm: a field read beside the readers takes a value of another type as a default, "null" or
 * nothing, and the method acts on a call it should have refused.
 */
class StrictRequestReadingTest {

    private static final String MAIN = "/src/main/java/";

    /** The files whose reading of a call's fields is no request record's, each with why. */
    private static final Map<String, String> EXCEPTIONS =
            Map.of(
                    "apps/app-base" + MAIN + "org/fuin/porelo/app/base/RequestFields.java",
                    "the strict readers themselves",
                    "apps/app-task" + MAIN + "org/fuin/porelo/app/task/TaskCallScope.java",
                    "a task's socket's guard: a value of another type reads as none, which no"
                            + " rule holds to the caller's own, and the record refuses it after");

    /**
     * The names of a method that reads a nested object of a call, whatever its parameter's name.
     */
    private static final java.util.Set<String> READERS = java.util.Set.of("from", "read", "of");

    /** A lambda of one parameter, not part of a member's or a qualified name. */
    private static final Pattern LAMBDA = Pattern.compile("(?<![\\w.])(\\w+)\\s*->");

    /** The end of a call to one of the strict readers, up to its opening parenthesis. */
    private static final Pattern STRICT_CALL =
            Pattern.compile("\\bRequestFields\\s*\\.\\s*\\w+\\s*$");

    /** A method or constructor head taking a map of a call's fields, by its parameter's name. */
    private static final Pattern HEAD =
            Pattern.compile(
                    "(\\w+)\\s*\\(([^()]*?\\bMap<String,\\s*Object>\\s+(\\w+)[^()]*)\\)"
                            + "\\s*(?:throws[^{;]*)?\\{");

    private static final Pattern TYPE_TEST =
            Pattern.compile("\\binstanceof\\b|\\bString\\s*\\.\\s*valueOf\\s*\\(");

    @Test
    void noMethodReadingACallsFieldsReadsOneBesideTheStrictReaders() {
        final Path root = RepositoryFiles.root();
        final List<Path> read = readers(root);

        assertThat(read)
                .as("the scan reads the request records and the readers they share")
                .contains(
                        root.resolve(
                                "apps/app-task"
                                        + MAIN
                                        + "org/fuin/porelo/app/task/StartRequest.java"),
                        root.resolve(
                                "apps/app-vault"
                                        + MAIN
                                        + "org/fuin/porelo/app/vault/CredentialDeclareRequest.java"),
                        root.resolve(
                                "apps/app-task"
                                        + MAIN
                                        + "org/fuin/porelo/app/task/StartFields.java"));
        assertThat(scanned(root, read))
                .as("the nested readers, whatever their parameter's name, and a reader's lambda")
                .contains(
                        "apps/app-vault"
                                + MAIN
                                + "org/fuin/porelo/app/vault/CredentialHolder.java: read",
                        "apps/app-vault"
                                + MAIN
                                + "org/fuin/porelo/app/vault/CredentialInstance.java: read",
                        "apps/app-vault"
                                + MAIN
                                + "org/fuin/porelo/app/vault/CredentialScope.java: read",
                        "apps/app-task" + MAIN + "org/fuin/porelo/app/task/RecordsFrom.java: of",
                        "apps/app-task"
                                + MAIN
                                + "org/fuin/porelo/app/task/StartFields.java: lambda of value");
        assertThat(faults(root, read))
                .as("a call's fields read beside the strict readers")
                .isEmpty();
    }

    @Test
    void aPlantedRecordReadingAFieldItselfIsFound(@TempDir final Path root) throws IOException {
        plant(
                root,
                "apps/app-example" + MAIN + "org/example/PlantedRequest.java",
                """
                record PlantedRequest(String a, String b, boolean c, String d) {
                    static PlantedRequest from(final Map<String, Object> fields) {
                        return new PlantedRequest(
                                RequestFields.text(fields, "a"),
                                String.valueOf(fields.get("b")),
                                fields.get("c") instanceof Boolean flag && flag,
                                fields.containsKey("d") ? "" : "none");
                    }

                    static String other(final Map<String, Object> sent) {
                        return sent.getOrDefault("e", "").toString();
                    }

                    String kept(final String value) {
                        return value instanceof String ? value : "";
                    }
                }
                """);
        plant(
                root,
                "daemon" + MAIN + "org/example/PlantedMethods.java",
                """
                class PlantedMethods {
                    static String read(final Map<String, Object> fields) {
                        return RequestFields.text(fields, "a");
                    }

                    static String peek(final Map<String, Object> fields) {
                        return (String) fields.get("a");
                    }
                }
                """);

        assertThat(faults(root, readers(root)))
                .as("each read beside the readers, in a record or as a call's fields elsewhere")
                .containsExactlyInAnyOrder(
                        "apps/app-example/src/main/java/org/example/PlantedRequest.java: from",
                        "apps/app-example/src/main/java/org/example/PlantedRequest.java: other",
                        "daemon/src/main/java/org/example/PlantedMethods.java: peek");
    }

    @Test
    void aPlantedReaderOfAnotherParameterNameAndALambdaReadingAFieldItselfAreFound(
            @TempDir final Path root) throws IOException {
        plant(
                root,
                "daemon" + MAIN + "org/example/PlantedHolder.java",
                """
                class PlantedHolder {
                    static String read(final Map<String, Object> holder) {
                        return (String) holder.get("a");
                    }

                    static String of(final Map<String, Object> position) {
                        return RequestFields.text(position, "a");
                    }

                    static String peekAt(final Map<String, Object> holder) {
                        return (String) holder.get("a");
                    }

                    static Object values(final Map<String, Object> fields) {
                        return RequestFields.optionalObjects(fields, "v", value -> value.get("x"));
                    }

                    static Object nested(final Map<String, Object> fields) {
                        return RequestFields.optionalObject(
                                fields,
                                "n",
                                inner -> {
                                    return inner.containsKey("k") ? "" : "none";
                                });
                    }

                    static List<Object> kept(final List<Object> list) {
                        return list.stream().filter(each -> each instanceof String).toList();
                    }
                }
                """);
        plant(
                root,
                "apps/app-example" + MAIN + "org/example/PlantedLambdaRequest.java",
                """
                record PlantedLambdaRequest(String a) {
                    static PlantedLambdaRequest from(final Map<String, Object> fields) {
                        return new PlantedLambdaRequest(RequestFields.text(fields, "a"));
                    }

                    static Function<Map<String, Object>, String> reader() {
                        return sent -> String.valueOf(sent.get("a"));
                    }

                    String chosen(final Kind kind) {
                        return switch (kind) {
                            case A, B -> String.valueOf(kind);
                            default -> a.isEmpty() ? String.valueOf(a) : a;
                        };
                    }
                }
                """);

        assertThat(faults(root, readers(root)))
                .as(
                        "a reader by its name, whatever its parameter's, a strict reader's lambda"
                                + " and a record's lambda; no other method or lambda")
                .containsExactlyInAnyOrder(
                        "daemon/src/main/java/org/example/PlantedHolder.java: read",
                        "daemon/src/main/java/org/example/PlantedHolder.java: lambda of value",
                        "daemon/src/main/java/org/example/PlantedHolder.java: lambda of inner",
                        "apps/app-example/src/main/java/org/example/PlantedLambdaRequest.java:"
                                + " lambda of sent");
    }

    /** The daemon's and the areas' main sources, but the exceptions. */
    private static List<Path> readers(final Path root) {
        final List<Path> files = new ArrayList<>();
        try {
            for (final Path file : RepositoryFiles.of(root)) {
                final String path = root.relativize(file).toString().replace('\\', '/');
                if (path.endsWith(".java")
                        && (path.startsWith("daemon" + MAIN)
                                || path.matches("apps/[^/]+" + MAIN + ".*"))
                        && !EXCEPTIONS.containsKey(path)) {
                    files.add(file);
                }
            }
        } catch (final IOException ex) {
            throw new UncheckedIOException(ex);
        }
        return files;
    }

    /**
     * One method or lambda the scan holds to the strict readers.
     *
     * @param where The file and the method's name, or {@code lambda of} its parameter.
     * @param parameter The map's parameter.
     * @param body What it does with it.
     */
    private record Reading(String where, String parameter, String body) {}

    /** The name of each method and lambda the scan holds to the strict readers. */
    private static List<String> scanned(final Path root, final List<Path> files) {
        return readings(root, files).stream().map(Reading::where).toList();
    }

    /** Each method or lambda that reads a call's fields beside the strict readers. */
    private static List<String> faults(final Path root, final List<Path> files) {
        return readings(root, files).stream()
                .filter(reading -> readsBeside(reading.parameter(), reading.body()))
                .map(Reading::where)
                .toList();
    }

    /**
     * Each method or lambda that takes a call's fields: in a request record any method taking a
     * map, elsewhere one taking it as {@code fields} or named as a reader; any lambda of one
     * parameter in a request record, elsewhere one handed to a strict reader.
     */
    private static List<Reading> readings(final Path root, final List<Path> files) {
        final List<Reading> readings = new ArrayList<>();
        for (final Path file : files) {
            final String code = withoutLiterals(JavaSource.withoutComments(source(file)));
            final boolean record = file.getFileName().toString().endsWith("Request.java");
            final String path = root.relativize(file).toString().replace('\\', '/');
            final Matcher head = HEAD.matcher(code);
            while (head.find()) {
                final String parameter = head.group(3);
                if (!record && !"fields".equals(parameter) && !READERS.contains(head.group(1))
                        || code.substring(Math.max(0, head.start() - 7), head.start())
                                .contains("record")) {
                    continue;
                }
                readings.add(
                        new Reading(
                                path + ": " + head.group(1),
                                parameter,
                                body(code, head.end() - 1)));
            }
            final Matcher lambda = LAMBDA.matcher(code);
            while (lambda.find()) {
                if (switchLabel(code, lambda.start())
                        || !record && !handedToAStrictReader(code, lambda.start())) {
                    continue;
                }
                readings.add(
                        new Reading(
                                path + ": lambda of " + lambda.group(1),
                                lambda.group(1),
                                lambdaBody(code, lambda.end())));
            }
        }
        return readings;
    }

    /** Whether a body looks a map up by its parameter, turns a value into text or tests a type. */
    private static boolean readsBeside(final String parameter, final String body) {
        final Pattern lookUp =
                Pattern.compile(
                        "\\b"
                                + parameter
                                + "\\s*\\.\\s*(?:get|getOrDefault|containsKey|keySet"
                                + "|entrySet|values|forEach)\\s*\\(");
        return lookUp.matcher(body).find() || TYPE_TEST.matcher(body).find();
    }

    /** Whether an arrow at a place is a switch's label's, never a lambda's. */
    private static boolean switchLabel(final String code, final int at) {
        int start = at;
        while (start > 0 && ";{}".indexOf(code.charAt(start - 1)) < 0) {
            start--;
        }
        final String before = code.substring(start, at);
        final int arrow = before.lastIndexOf("->");
        final String since = arrow < 0 ? before : before.substring(arrow + 2);
        return Pattern.compile("\\bcase\\b").matcher(since).find()
                || code.startsWith("default", at);
    }

    /** Whether a lambda at a place is an argument of a call to one of the strict readers. */
    private static boolean handedToAStrictReader(final String code, final int at) {
        int depth = 0;
        for (int i = at - 1; i >= 0; i--) {
            final char c = code.charAt(i);
            if (c == ')' || c == '}' || c == ']') {
                depth++;
            } else if (c == '(' || c == '{' || c == '[') {
                if (depth == 0) {
                    return c == '(' && STRICT_CALL.matcher(code.substring(0, i)).find();
                }
                depth--;
            }
        }
        return false;
    }

    /** A lambda's body from just after its arrow: its block, or its expression to where it ends. */
    private static String lambdaBody(final String code, final int after) {
        int at = after;
        while (at < code.length() && Character.isWhitespace(code.charAt(at))) {
            at++;
        }
        if (at < code.length() && code.charAt(at) == '{') {
            return body(code, at);
        }
        int depth = 0;
        for (int i = at; i < code.length(); i++) {
            final char c = code.charAt(i);
            if (c == '(' || c == '{' || c == '[') {
                depth++;
            } else if (c == ')' || c == '}' || c == ']') {
                if (depth-- == 0) {
                    return code.substring(at, i);
                }
            } else if (depth == 0 && (c == ',' || c == ';')) {
                return code.substring(at, i);
            }
        }
        return code.substring(at);
    }

    /**
     * The code with every string, text block and character literal emptied, so that a brace in one
     * closes no block.
     */
    static String withoutLiterals(final String code) {
        final StringBuilder kept = new StringBuilder(code.length());
        int at = 0;
        while (at < code.length()) {
            final char c = code.charAt(at);
            if (c == '"' && code.startsWith("\"\"\"", at)) {
                final int end = code.indexOf("\"\"\"", at + 3);
                at = end < 0 ? code.length() : end + 3;
                kept.append("\"\"");
            } else if (c == '"' || c == '\'') {
                at++;
                while (at < code.length() && code.charAt(at) != c) {
                    at += code.charAt(at) == '\\' ? 2 : 1;
                }
                at++;
                kept.append(c).append(c);
            } else {
                kept.append(c);
                at++;
            }
        }
        return kept.toString();
    }

    /** The block that opens at the brace given, its braces matched. */
    private static String body(final String code, final int open) {
        int depth = 0;
        for (int at = open; at < code.length(); at++) {
            final char c = code.charAt(at);
            if (c == '{') {
                depth++;
            } else if (c == '}' && --depth == 0) {
                return code.substring(open, at + 1);
            }
        }
        throw new IllegalStateException("a block that never closes");
    }

    private static String source(final Path file) {
        try {
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (final IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    private static void plant(final Path root, final String path, final String text)
            throws IOException {
        Files.createDirectories(root.resolve("architecture-tests"));
        Files.writeString(root.resolve(RepositoryFiles.MARKER), "<project/>");
        final Path file = root.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, text);
    }
}
