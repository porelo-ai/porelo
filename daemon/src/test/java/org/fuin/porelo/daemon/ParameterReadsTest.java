package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.fuin.porelo.app.base.RequestFields;
import org.fuin.porelo.wire.varlink.VarlinkNumbers;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Keeps the daemon from reading a call's parameter by name: every call is read once, by its
 * method's request record, which the contract comparison holds to the contract. A name read beside
 * it is a field no comparison sees, and a reading that may differ from the record's.
 */
class ParameterReadsTest {

    /** A field's name as a string literal, or as a constant, qualified or not. */
    private static final String NAME =
            "(?:\"|(?:[A-Za-z_]\\w*\\s*\\.\\s*)*[A-Z][A-Z0-9_]*\\b(?!\\s*[.(]))";

    /**
     * Every static reader of {@link RequestFields} and {@link VarlinkNumbers} that takes a field's
     * name second, read off the classes so a reader added there is scanned for too.
     */
    private static final Set<String> READERS = readers(RequestFields.class, VarlinkNumbers.class);

    /**
     * A reader handed any variable and a name, or a look-up by name in the call's map; the parts
     * may stand apart by any white space, line breaks too. A reader is called through its class or
     * bare, as a static import calls it, never through another object.
     */
    private static final Pattern BY_NAME =
            Pattern.compile(
                    "(?:\\b(?:RequestFields|VarlinkNumbers)\\s*\\.\\s*|(?<![\\w.]))(?:"
                            + String.join("|", READERS)
                            + ")\\s*\\(\\s*[A-Za-z_]\\w*\\s*,\\s*"
                            + NAME
                            + "|\\bparameters\\s*\\.\\s*(?:get|getOrDefault|containsKey)\\s*\\(\\s*"
                            + NAME);

    private static final Path MAIN = Path.of("src/main/java");

    @Test
    void theReadersAreThoseThatTakeAFieldsName() {
        assertThat(READERS)
                .as("the readers scanned for, read off RequestFields and VarlinkNumbers")
                .contains(
                        "text",
                        "optionalText",
                        "optionalOneOf",
                        "gone",
                        "absent",
                        "empty",
                        "address",
                        "flag",
                        "optionalFlag",
                        "number",
                        "optionalNumber",
                        "wholeInt",
                        "optionalInt",
                        "strings",
                        "optionalStrings",
                        "optionalTexts",
                        "object",
                        "optionalObject",
                        "objects",
                        "optionalObjects",
                        "intParameter",
                        "longParameter")
                .doesNotContain("onlyKnown", "whole");
    }

    @Test
    void noMainSourceOfTheDaemonReadsAParameterByName() throws IOException {
        final List<Path> sources = sources(MAIN);

        assertThat(sources)
                .as("the scan reads the daemon's sources")
                .contains(MAIN.resolve("org/fuin/porelo/daemon/PoreloDaemon.java"));
        assertThat(found(sources)).as("parameters read by name outside a request record").isEmpty();
    }

    @Test
    void eachWayOfReadingByNameIsFound(@TempDir final Path dir) throws IOException {
        final Path root = dir.resolve("src/main/java/org/example");
        Files.createDirectories(root);
        Files.writeString(
                root.resolve("Planted.java"),
                """
                class Planted {
                    void reads(java.util.Map<String, Object> parameters, java.util.Map<String, Object> fields) {
                        text(parameters, "marker");
                        flag( parameters , "marker");
                        parameters.get("marker");
                        parameters.containsKey("marker");
                        parameters.getOrDefault("marker", "");
                        VarlinkNumbers.whole(parameters.get("marker"));
                        VarlinkNumbers.intParameter(parameters, "marker");
                        optionalText(fields, "marker");
                        RequestFields.strings(fields, MARKER);
                        RequestFields.number(fields, Names.MARKER);
                        parameters.get(MARKER);
                        RequestFields.optionalFlag(
                                fields,
                                "marker");
                        parameters
                                .containsKey(Names.MARKER);
                        branch(parameters, file);
                        MarkerRequest.from(parameters);
                        text(fields, name);
                        text(fields, Names.marker());
                        reply.get("marker");
                        view.text(fields, "marker");
                        RequestFields.onlyKnown(fields, KNOWN);
                        // text(fields, "marker");
                        /* parameters.get("marker");
                           flag(fields, "marker"); */
                        String said = "// not a comment"; flag(fields, "marker");
                    }
                }
                """);

        assertThat(found(sources(dir.resolve("src/main/java"))))
                .as(
                        "each read by name, by any variable, a constant or over two lines; a call"
                                + " that hands the map on whole, a name no constant holds, another"
                                + " map, another object's method and a comment are no read")
                .containsExactly(
                        "Planted.java:3",
                        "Planted.java:4",
                        "Planted.java:5",
                        "Planted.java:6",
                        "Planted.java:7",
                        "Planted.java:8",
                        "Planted.java:9",
                        "Planted.java:10",
                        "Planted.java:11",
                        "Planted.java:12",
                        "Planted.java:13",
                        "Planted.java:14",
                        "Planted.java:17",
                        "Planted.java:29");
    }

    private static Set<String> readers(final Class<?>... classes) {
        final Set<String> readers = new TreeSet<>();
        for (final Class<?> type : classes) {
            for (final Method method : type.getMethods()) {
                final Class<?>[] types = method.getParameterTypes();
                if (Modifier.isStatic(method.getModifiers())
                        && types.length >= 2
                        && types[1] == String.class) {
                    readers.add(method.getName());
                }
            }
        }
        return readers;
    }

    private static List<Path> sources(final Path root) throws IOException {
        try (Stream<Path> files = Files.walk(root)) {
            return files.filter(file -> file.toString().endsWith(".java")).sorted().toList();
        }
    }

    /** Each read of a parameter by name, as {@code File.java:line} of the line it starts on. */
    private static List<String> found(final List<Path> sources) throws IOException {
        final List<String> found = new ArrayList<>();
        for (final Path source : sources) {
            final String code = withoutComments(Files.readString(source));
            final Matcher matcher = BY_NAME.matcher(code);
            while (matcher.find()) {
                found.add(source.getFileName() + ":" + lineOf(code, matcher.start()));
            }
        }
        return found;
    }

    private static int lineOf(final String code, final int at) {
        int line = 1;
        for (int i = 0; i < at; i++) {
            if (code.charAt(i) == '\n') {
                line++;
            }
        }
        return line;
    }

    /**
     * The source without its comments, each line break kept so a line keeps its number; a {@code
     * //} or a {@code /*} inside a string, a character or a text block opens no comment.
     */
    private static String withoutComments(final String source) {
        final StringBuilder code = new StringBuilder(source.length());
        int at = 0;
        while (at < source.length()) {
            final int end;
            if (source.startsWith("\"\"\"", at)) {
                final int close = source.indexOf("\"\"\"", at + 3);
                end = close < 0 ? source.length() : close + 3;
                code.append(source, at, end);
            } else if (source.charAt(at) == '"' || source.charAt(at) == '\'') {
                end = literalEnd(source, at);
                code.append(source, at, end);
            } else if (source.startsWith("//", at)) {
                final int lineBreak = source.indexOf('\n', at);
                end = lineBreak < 0 ? source.length() : lineBreak;
            } else if (source.startsWith("/*", at)) {
                final int close = source.indexOf("*/", at + 2);
                end = close < 0 ? source.length() : close + 2;
                code.append(' ');
                for (int i = at; i < end; i++) {
                    if (source.charAt(i) == '\n') {
                        code.append('\n');
                    }
                }
            } else {
                end = at + 1;
                code.append(source.charAt(at));
            }
            at = end;
        }
        return code.toString();
    }

    /** Where a string or character literal ends: after its closing quote, or at its line break. */
    private static int literalEnd(final String source, final int start) {
        final char quote = source.charAt(start);
        int at = start + 1;
        while (at < source.length() && source.charAt(at) != quote && source.charAt(at) != '\n') {
            at += source.charAt(at) == '\\' && at + 1 < source.length() ? 2 : 1;
        }
        return at < source.length() && source.charAt(at) == quote ? at + 1 : at;
    }
}
