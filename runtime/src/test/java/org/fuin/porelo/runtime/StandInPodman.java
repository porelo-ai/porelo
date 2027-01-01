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
        this(directory, target, "crun", answers);
    }

    /**
     * Writes the stand-in for a container of another runtime: under gVisor it copies nothing from
     * outside, as podman does not while the container runs.
     *
     * @param directory Where it and the calls it keeps go.
     * @param target The id a task's commands name.
     * @param runtime The program podman recorded for the container.
     * @param answers Shell case arms, as for the other.
     */
    StandInPodman(
            final Path directory,
            final String target,
            final String runtime,
            final List<String> answers) {
        this.calls = directory.resolve("stand-in-calls");
        this.program = directory.resolve("stand-in-podman");
        this.files = directory.resolve("stand-in-files");
        final String script =
                String.join(
                        "\n",
                        "#!/bin/sh",
                        // Which runtime a container was made for: a question, no act on it.
                        "if [ \"$1\" = container ]; then echo '" + runtime + "'; exit 0; fi",
                        "d='" + calls + "'",
                        "mkdir -p \"$d\"",
                        "n=$(ls \"$d\" | grep -c '\\.args$')",
                        "printf '%s\\0' \"$@\" > \"$d/$n.args\"",
                        "for a in \"$@\"; do",
                        "  if [ \"$a\" = --interactive ]; then cat > \"$d/$n.input\"; fi",
                        "done",
                        "if [ \"$1\" = cp ]; then",
                        "  [ \"$#\" -eq 3 ] || exit 125",
                        "  [ '" + runtime + "' = crun ] || exit 125",
                        "  case \"$2\" in",
                        "    " + quoted(target + ":") + "/*) source=${2#*:};;",
                        "    *) exit 125;;",
                        "  esac",
                        "  exec cp -R -- " + quoted(files.toString()) + "\"$source\" \"$3\"",
                        "fi",
                        "while [ $# -gt 0 ] && [ \"$1\" != '" + target + "' ]; do shift; done",
                        "[ $# -eq 0 ] || shift",
                        // What root runs first where an exec names no user; the command follows.
                        "if [ \"$1\" = /bin/sh ] && [ \"$4 $5\" = 'sh agent' ]; then shift 5; fi",
                        "word=$1",
                        // The word behind the shell an agent's start goes through first.
                        "if [ \"$3\" = " + quoted(Podman.FIRST_TO_GO) + " ]; then word=$5; fi",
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

    /**
     * Returns an exec as one that names its user, for a test that reads either way the same: one
     * that starts as root and gives it up becomes the exec of the user it turns into.
     *
     * @param arguments Podman's arguments, without the program.
     * @param target The id the command names.
     * @return The arguments of the exec that names the user.
     */
    static List<String> named(final List<String> arguments, final String target) {
        final int at = arguments.indexOf(target);
        final List<String> becomes = AsUser.of(Podman.AGENT_USER, List.of());
        final int first = at + 1;
        final int rest = first + becomes.size();
        if (at < 0
                || rest > arguments.size()
                || !arguments.subList(first, rest).equals(becomes)
                || !arguments.subList(0, 3).equals(List.of("exec", "--user", Podman.ROOT_USER))) {
            return arguments;
        }
        final int cleared = at - AsUser.NOTHING_OF_THE_TASKS.size();
        if (!arguments.subList(cleared, at).equals(AsUser.NOTHING_OF_THE_TASKS)) {
            throw new IllegalStateException("the step as root reads variables: " + arguments);
        }
        final List<String> all = new ArrayList<>(List.of("exec", "--user", Podman.AGENT_USER));
        all.addAll(arguments.subList(3, cleared));
        all.add(target);
        all.addAll(arguments.subList(rest, arguments.size()));
        return List.copyOf(all);
    }

    private static int number(final String name) {
        return Integer.parseInt(name.substring(0, name.indexOf('.')));
    }
}
