package org.fuin.porelo.runtime;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;

/**
 * A program started in place of podman for the commands the runtime starts as processes of their
 * own, named in {@link Podman#NAMED}: it keeps every call's arguments and what it was given on
 * standard input, and answers a command in the container as a shell case of the test's says.
 */
final class StandInPodman {

    /**
     * One call as the stand-in kept it.
     *
     * @param arguments Its arguments, without the program.
     * @param input What it read on standard input, or {@code null} when it read none.
     */
    record Call(List<String> arguments, @Nullable String input) {}

    private final Path calls;

    private final Path program;

    /**
     * Writes the stand-in.
     *
     * @param directory Where it and the calls it keeps go.
     * @param target The id a task's commands name, after which the command in the container
     *     follows.
     * @param answers Shell case arms, each answering one word, such as {@code echo) printf
     *     marker;;}.
     */
    StandInPodman(final Path directory, final String target, final List<String> answers) {
        this.calls = directory.resolve("stand-in-calls");
        this.program = directory.resolve("stand-in-podman");
        final String script =
                String.join(
                        "\n",
                        "#!/bin/sh",
                        "d='" + calls + "'",
                        "mkdir -p \"$d\"",
                        "n=$(ls \"$d\" | grep -c '\\.args$')",
                        "printf '%s\\0' \"$@\" > \"$d/$n.args\"",
                        "for a in \"$@\"; do",
                        "  if [ \"$a\" = --interactive ]; then cat > \"$d/$n.input\"; fi",
                        "done",
                        "found=no; word=",
                        "for a in \"$@\"; do",
                        "  if [ \"$found\" = yes ]; then word=$a; break; fi",
                        "  if [ \"$a\" = '" + target + "' ]; then found=yes; fi",
                        "done",
                        "case \"$word\" in",
                        String.join("\n", answers),
                        "*) exit 0;;",
                        "esac",
                        "");
        try {
            Files.writeString(program, script, UTF_8);
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
        if (!program.toFile().setExecutable(true)) {
            throw new IllegalStateException("cannot make " + program + " executable");
        }
    }

    /**
     * Returns text quoted for the stand-in's shell; the tests hand it only harmless text.
     *
     * @param text The text, without a single quote.
     * @return It in single quotes.
     */
    static String quoted(final String text) {
        if (text.contains("'")) {
            throw new IllegalArgumentException("a stand-in answer holds no single quote");
        }
        return "'" + text + "'";
    }

    /** Names the stand-in as the program the runtime starts. */
    void named() {
        System.setProperty(Podman.NAMED, program.toString());
    }

    /** Names none again. */
    static void cleared() {
        System.clearProperty(Podman.NAMED);
    }

    /**
     * Returns every call the stand-in kept, in order.
     *
     * @return The calls.
     */
    List<Call> calls() {
        if (!Files.isDirectory(calls)) {
            return List.of();
        }
        try (Stream<Path> kept = Files.list(calls)) {
            final List<Path> arguments =
                    kept.filter(file -> file.getFileName().toString().endsWith(".args"))
                            .sorted(
                                    (a, b) ->
                                            Integer.compare(
                                                    number(a.getFileName().toString()),
                                                    number(b.getFileName().toString())))
                            .toList();
            final List<Call> found = new ArrayList<>();
            for (final Path file : arguments) {
                final String text = Files.readString(file, UTF_8);
                final List<String> words =
                        text.isEmpty()
                                ? List.of()
                                : Arrays.asList(
                                        text.substring(0, text.length() - 1).split("\0", -1));
                final Path input =
                        file.resolveSibling(
                                file.getFileName().toString().replace(".args", ".input"));
                found.add(
                        new Call(
                                List.copyOf(words),
                                Files.exists(input) ? Files.readString(input, UTF_8) : null));
            }
            return found;
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    private static int number(final String name) {
        return Integer.parseInt(name.substring(0, name.indexOf('.')));
    }

    /**
     * Returns the arms of a shell case that answer each word with its output and exit code.
     *
     * @param answers By word: its output and exit code.
     * @return The arms.
     */
    static List<String> arms(final Map<String, Map.Entry<String, Integer>> answers) {
        return answers.entrySet().stream()
                .map(
                        answer ->
                                quoted(answer.getKey())
                                        + ") printf '%s' "
                                        + quoted(answer.getValue().getKey())
                                        + "; exit "
                                        + answer.getValue().getValue()
                                        + ";;")
                .toList();
    }
}
