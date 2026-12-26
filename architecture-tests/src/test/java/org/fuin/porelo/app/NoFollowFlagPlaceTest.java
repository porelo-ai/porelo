package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * Keeps the value of {@code O_NOFOLLOW} in core-process, which knows it for each architecture.
 * Harm: x86-64's value means {@code O_LARGEFILE} on aarch64, so a call that writes it itself opens
 * a symbolic link there without a word.
 *
 * <p>A source scan, since javac folds a constant into its use. The name counts in every main
 * source; the two values count only in a source that uses the Foreign Function API or names {@code
 * NoFollowFlag}, since elsewhere they are a file's type, a size or a protocol's bit.
 */
class NoFollowFlagPlaceTest {

    /** The one module that may write the flag. */
    private static final String PLACE = "core-process/src/main/java/";

    private static final Pattern NAME = Pattern.compile("\\bO_NOFOLLOW\\b");

    private static final Pattern STRING = Pattern.compile("\"(?:[^\"\\\\\\n]|\\\\.)*\"");

    private static final Pattern NUMBER =
            Pattern.compile("(?<![\\w.])(0[xX][0-9a-fA-F_]+|0[bB][01_]+|[0-9][0-9_]*)(?![\\w.])");

    @Test
    void noMainSourceOutsideCoreProcessWritesTheFlag() throws IOException {
        final Path root = RepositoryFiles.root();
        final List<String> found = new ArrayList<>();
        final List<String> placed = new ArrayList<>();
        for (final Path source : MainSources.of(root)) {
            final String name = MainSources.name(root, source);
            for (final String line : written(MainSources.code(source))) {
                (name.startsWith(PLACE) ? placed : found).add(name + ": " + line);
            }
        }

        assertThat(found).as("lines that write O_NOFOLLOW outside core-process").isEmpty();
        assertThat(placed)
                .as("the scan sees the one place that holds the values")
                .isNotEmpty()
                .allMatch(line -> line.contains("/NoFollowFlag.java: "));
    }

    @Test
    void theScanFindsEachWayToWriteTheFlagAndLeavesOtherNumbersAlone() {
        final String foreign = "import java.lang.foreign.Linker;\n";
        assertThat(
                        written(
                                foreign
                                        + String.join(
                                                "\n",
                                                "open(file, 0x80000 | 0x20000);",
                                                "open(file, 02000000 | 0400000);",
                                                "open(file, 0x8000);",
                                                "open(file, 131_072);",
                                                "open(file, 0x80000 | 0x800);",
                                                "fail(\"0x20000\"); // 0x20000")))
                .as("the values in a source that calls into the C library")
                .containsExactly(
                        "open(file, 0x80000 | 0x20000);",
                        "open(file, 02000000 | 0400000);",
                        "open(file, 0x8000);",
                        "open(file, 131_072);");
        assertThat(written("int O_NOFOLLOW = 1 << 17;\nboolean file = (mode & 0100000) != 0;"))
                .as("the name anywhere, a file's type nowhere")
                .containsExactly("int O_NOFOLLOW = 1 << 17;");
    }

    /** The lines of a source that write the flag, by its name or by one of its two values. */
    private static List<String> written(final String source) {
        final String code = JavaSource.withoutComments(source);
        final boolean opens = code.contains("java.lang.foreign") || code.contains("NoFollowFlag");
        final List<String> found = new ArrayList<>();
        for (final String each : code.split("\n", -1)) {
            final String line = STRING.matcher(each).replaceAll("\"\"");
            if (NAME.matcher(line).find() || opens && value(line)) {
                found.add(each.strip());
            }
        }
        return found;
    }

    private static boolean value(final String line) {
        final Matcher number = NUMBER.matcher(line);
        while (number.find()) {
            final long value = parsed(number.group(1).replace("_", ""));
            if (value == 0x20000 || value == 0x8000) {
                return true;
            }
        }
        return false;
    }

    private static long parsed(final String literal) {
        if (literal.startsWith("0x") || literal.startsWith("0X")) {
            return Long.parseUnsignedLong(literal.substring(2), 16);
        }
        if (literal.startsWith("0b") || literal.startsWith("0B")) {
            return Long.parseUnsignedLong(literal.substring(2), 2);
        }
        return literal.startsWith("0") ? Long.parseLong(literal, 8) : Long.parseLong(literal);
    }
}
