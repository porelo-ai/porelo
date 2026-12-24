package org.fuin.porelo.runtime;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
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

    private final Path files;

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
        this.files = directory.resolve("stand-in-files");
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
                        "if [ \"$1\" = cp ]; then",
                        "  [ \"$#\" -eq 3 ] || exit 125",
                        "  case \"$2\" in",
                        "    " + quoted(target + ":") + "/*) source=${2#*:};;",
                        "    *) exit 125;;",
                        "  esac",
                        "  exec cp -R -- " + quoted(files.toString()) + "\"$source\" \"$3\"",
                        "fi",
                        "found=no; word=; i=0; wrapped=no",
                        "for a in \"$@\"; do",
                        "  if [ \"$found\" = yes ]; then",
                        "    i=$((i + 1))",
                        "    if [ $i = 1 ]; then word=$a; fi",
                        // The word behind the shell an agent's start goes through first.
                        "    if [ $i = 3 ] && [ \"$a\" = "
                                + quoted(Podman.FIRST_TO_GO)
                                + " ]; then wrapped=yes; fi",
                        "    if [ $i = 5 ] && [ $wrapped = yes ]; then word=$a; fi",
                        "    continue",
                        "  fi",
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

    /** Returns the program for calls that go through a command runner. */
    String executable() {
        return program.toString();
    }

    /** Returns the directory standing in for the container's filesystem. */
    Path files() {
        return files;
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
}
