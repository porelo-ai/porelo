package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Keeps the wire's send and receive paths free of the copies that made a large reply cost quadratic
 * time and memory: no whole-buffer copy, no String of a whole message, and no regular expression
 * compiled per value.
 */
class WireReceivePathTest {

    private static final String VARLINK =
            "wire-varlink/src/main/java/org/fuin/porelo/wire/varlink/";

    private static final String JSON = "wire/src/main/java/org/fuin/porelo/wire/Json.java";

    /** The files of the path a message takes between the socket and its tree. */
    private static final List<String> PATH =
            List.of(VARLINK + "VarlinkConnection.java", VARLINK + "ReceiveBuffer.java");

    /**
     * What the path must not hold, split so that this file does not hold it, with why.
     *
     * <p>Each entry is looked for in the path's files with their comments taken out.
     */
    private static final Map<String, String> REFUSED_IN_PATH =
            Map.of(
                    "toByte" + "Array(", "a copy of everything read, made again for every read",
                    "ByteArray" + "OutputStream", "a buffer that can only be read by copying it",
                    "new " + "String(", "a String of a whole message before it is parsed",
                    ".getBytes" + "(", "a String of a whole message before it is written",
                    "Json." + "write(", "the String writer, in place of writing UTF-8 bytes",
                    "Json." + "parse(", "a parse of a String, in place of the buffer's bytes");

    static List<String> offenders(final Map<String, String> sources) {
        final List<String> found = new ArrayList<>();
        for (final Map.Entry<String, String> source : sources.entrySet()) {
            final String path = source.getKey();
            final String code = JavaSource.withoutComments(source.getValue());
            if (PATH.contains(path)) {
                REFUSED_IN_PATH.forEach(
                        (refused, why) -> {
                            if (code.contains(refused)) {
                                found.add(path + " holds " + refused + ": " + why);
                            }
                        });
            }
            if (path.startsWith(VARLINK) || path.equals(JSON)) {
                found.addAll(regularExpressions(path, code));
            }
        }
        return found;
    }

    /**
     * A regular expression is compiled only once, in a static final field: {@code String.matches}
     * and a {@code Pattern.compile} anywhere else compile one per value read.
     */
    private static List<String> regularExpressions(final String path, final String code) {
        final List<String> found = new ArrayList<>();
        int at = code.indexOf(".matches(");
        while (at >= 0) {
            final int argument = at + ".matches(".length();
            if (argument < code.length() && code.charAt(argument) != ')') {
                found.add(path + " calls String.matches, which compiles its pattern each time");
            }
            at = code.indexOf(".matches(", argument);
        }
        at = code.indexOf("Pattern.compile(");
        while (at >= 0) {
            final int statement =
                    Math.max(
                            code.lastIndexOf(';', at),
                            Math.max(code.lastIndexOf('{', at), code.lastIndexOf('}', at)));
            final String declaration = code.substring(statement + 1, at);
            if (!declaration.contains("static final")) {
                found.add(path + " compiles a Pattern outside a static final field");
            }
            at = code.indexOf("Pattern.compile(", at + 1);
        }
        return found;
    }

    private static Map<String, String> read(final Path root) throws IOException {
        final Map<String, String> sources = new LinkedHashMap<>();
        final List<Path> files;
        try (var walk = Files.list(root.resolve(VARLINK))) {
            files = walk.filter(each -> each.toString().endsWith(".java")).sorted().toList();
        }
        for (final Path file : files) {
            sources.put(
                    VARLINK + file.getFileName(), Files.readString(file, StandardCharsets.UTF_8));
        }
        sources.put(JSON, Files.readString(root.resolve(JSON), StandardCharsets.UTF_8));
        return sources;
    }

    // Harm: a copy of the whole pending buffer per read, a String of each message, or a pattern
    // compiled per number comes back, and the service's list of a few thousand items again takes
    // seconds and gigabytes to arrive.
    @Test
    void theWiresPathHoldsNoWholeMessageCopyAndCompilesNoPatternPerValue() throws IOException {
        final Map<String, String> sources = read(RepositoryFiles.root());

        assertThat(sources.keySet())
                .as("the files the path takes")
                .containsAll(PATH)
                .contains(JSON);
        assertThat(offenders(sources)).isEmpty();
    }

    // The scan is shown to fail on what it looks for, and to leave comments and the allowed forms.
    @Test
    void eachRefusedFormIsFoundInPlantedSources() {
        final Map<String, String> planted = new LinkedHashMap<>();
        planted.put(
                VARLINK + "VarlinkConnection.java",
                "class C { java.io.ByteArray"
                        + "OutputStream pending; byte[] all() { return pending.toByte"
                        + "Array(); } Object m(String text) { return Json."
                        + "parse(text); }"
                        + " byte[] f(java.util.Map<String, Object> m) { return Json."
                        + "write(m).getBytes"
                        + "(java.nio.charset.StandardCharsets.UTF_8); } }");
        planted.put(
                VARLINK + "ReceiveBuffer.java",
                "class B { String take(byte[] b) { return new " + "String(b, 0, 1, null); } }");
        planted.put(
                JSON,
                "class Json { private static final java.util.regex.Pattern OK ="
                        + " java.util.regex.Pattern.compile(\"a\"); boolean n(String s) {"
                        + " return s.matches(\"[0-9]+\") || java.util.regex.Pattern.compile(\"b\")"
                        + ".matcher(s).matches(); } }");
        planted.put(
                VARLINK + "Clean.java",
                "class Clean { // toByte"
                        + "Array( and new "
                        + "String( in a comment\n"
                        + " boolean ok(java.util.regex.Matcher m) { return m.matches(); } }");

        assertThat(offenders(planted))
                .containsExactlyInAnyOrder(
                        VARLINK
                                + "VarlinkConnection.java holds toByte"
                                + "Array(: a copy of everything read, made again for every read",
                        VARLINK
                                + "VarlinkConnection.java holds ByteArray"
                                + "OutputStream: a buffer that can only be read by copying it",
                        VARLINK
                                + "VarlinkConnection.java holds .getBytes"
                                + "(: a String of a whole message before it is written",
                        VARLINK
                                + "VarlinkConnection.java holds Json."
                                + "write(: the String writer, in place of writing UTF-8 bytes",
                        VARLINK
                                + "VarlinkConnection.java holds Json."
                                + "parse(: a parse of a String, in place of the buffer's bytes",
                        VARLINK
                                + "ReceiveBuffer.java holds new "
                                + "String(: a String of a whole message before it is parsed",
                        JSON + " calls String.matches, which compiles its pattern each time",
                        JSON + " compiles a Pattern outside a static final field");
    }
}
