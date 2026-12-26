package org.fuin.porelo.app.cli;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.fuin.porelo.app.account.AccountPaths;
import org.fuin.porelo.wire.Directories;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine;
import picocli.CommandLine.IParameterExceptionHandler;
import picocli.CommandLine.ParameterException;
import picocli.CommandLine.UnmatchedArgumentException;

/**
 * What somebody sees when they type a command wrongly.
 *
 * <p><strong>The default is written for whoever wrote the parser.</strong> Typing {@code porelo
 * unlock} answered "Unmatched argument at index 0: 'unlock'" - which describes the parser's
 * position in an array - and then suggested {@code porelo doctor}, because the built-in suggestion
 * compares spellings against the commands at that one level and {@code doctor} was the nearest.
 * Both halves are unhelpful at once: the wording is about parsing, and the advice points somewhere
 * unrelated.
 *
 * <p><strong>What was actually wrong is usually knowable.</strong> {@code unlock} is not a
 * misspelling of anything; it is a real command one level down. Searching the whole tree for it
 * turns the answer into the thing somebody can act on: {@code porelo vault unlock}.
 */
public final class CliErrors {

    private CliErrors() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Returns the full command path of a subcommand with this name, wherever it is.
     *
     * <p>Breadth-first, so the shallowest match wins: a name that exists at two depths is more
     * likely meant as the shorter one.
     *
     * @param root The top-level command.
     * @param name What somebody typed.
     * @return The path a person would type, or empty when nothing has that name.
     */
    static Optional<String> pathTo(CommandLine root, String name) {
        final Deque<CommandLine> queue = new ArrayDeque<>();
        queue.add(root);
        while (!queue.isEmpty()) {
            final CommandLine here = queue.removeFirst();
            for (final var entry : here.getSubcommands().entrySet()) {
                if (entry.getKey().equals(name)) {
                    return Optional.of(entry.getValue().getCommandSpec().qualifiedName(" "));
                }
                queue.addLast(entry.getValue());
            }
        }
        return Optional.empty();
    }

    /**
     * Returns the top-level command, whichever one the parse failed in.
     *
     * <p>The search has to start there rather than where somebody was standing: the whole point is
     * to find a name that lives somewhere else.
     *
     * @param command Where the parse failed.
     * @return The root.
     */
    private static CommandLine rootOf(CommandLine command) {
        CommandLine here = command;
        while (here.getParent() != null) {
            here = here.getParent();
        }
        return here;
    }

    /**
     * Returns the closest command name to what was typed, when something is close enough.
     *
     * <p>Searched across the whole tree rather than one level, which is what the built-in
     * suggestion does: typing {@code porelo improt} should offer {@code porelo vault import}, and
     * comparing only against the top-level names cannot see it.
     *
     * <p>Two edits at most, and never for a very short word - at one or two characters almost
     * everything is within two edits of almost everything else, and a confident wrong suggestion is
     * worse than none.
     *
     * @param root The top-level command.
     * @param typed What somebody typed.
     * @return The nearest command's full path, or empty.
     */
    static Optional<String> nearestTo(CommandLine root, String typed) {
        if (typed.length() < 3) {
            return Optional.empty();
        }
        String best = null;
        int bestDistance = Integer.MAX_VALUE;
        final Deque<CommandLine> queue = new ArrayDeque<>();
        queue.add(root);
        while (!queue.isEmpty()) {
            final CommandLine here = queue.removeFirst();
            for (final var entry : here.getSubcommands().entrySet()) {
                final int distance = editDistance(typed, entry.getKey());
                if (distance < bestDistance) {
                    bestDistance = distance;
                    best = entry.getValue().getCommandSpec().qualifiedName(" ");
                }
                queue.addLast(entry.getValue());
            }
        }
        return bestDistance <= 2 ? Optional.ofNullable(best) : Optional.empty();
    }

    /**
     * Returns how many single-character edits turn one word into the other.
     *
     * @param one First word.
     * @param other Second word.
     * @return The distance.
     */
    static int editDistance(String one, String other) {
        final int[] previous = new int[other.length() + 1];
        final int[] current = new int[other.length() + 1];
        for (int j = 0; j <= other.length(); j++) {
            previous[j] = j;
        }
        for (int i = 1; i <= one.length(); i++) {
            current[0] = i;
            for (int j = 1; j <= other.length(); j++) {
                final int substitute =
                        previous[j - 1] + (one.charAt(i - 1) == other.charAt(j - 1) ? 0 : 1);
                current[j] = Math.min(substitute, Math.min(previous[j] + 1, current[j - 1] + 1));
            }
            System.arraycopy(current, 0, previous, 0, current.length);
        }
        return previous[other.length()];
    }

    /**
     * Returns the commands available where somebody was, for when nothing else can be said.
     *
     * @param command Where the parse failed.
     * @return The names, or empty.
     */
    private static List<String> available(CommandLine command) {
        return new ArrayList<>(command.getSubcommands().keySet());
    }

    /**
     * Returns the handler the CLI installs.
     *
     * @return A handler that says what was wrong and what to do instead.
     */
    public static IParameterExceptionHandler handler() {
        return (ParameterException ex, String[] args) -> {
            final CommandLine command = ex.getCommandLine();
            final PrintWriter err = command.getErr();
            final StringWriter said = new StringWriter();
            final PrintWriter sayer = new PrintWriter(said);

            if (ex instanceof UnmatchedArgumentException unmatched
                    && !unmatched.getUnmatched().isEmpty()) {

                final String first = unmatched.getUnmatched().getFirst();
                final String where = command.getCommandSpec().qualifiedName(" ");

                if (first.startsWith("-")) {
                    sayer.println("porelo: '" + first + "' is not an option of '" + where + "'");
                } else {
                    sayer.println("porelo: '" + where + "' has no command called '" + first + "'");
                    // The whole point: a name that exists elsewhere is not a typo, and telling
                    // somebody where it lives is the one thing that gets them moving.
                    final Optional<String> elsewhere = pathTo(rootOf(command), first);
                    final Optional<String> nearest = nearestTo(rootOf(command), first);
                    if (elsewhere.isPresent()) {
                        sayer.println("porelo: it is '" + elsewhere.get() + "'");
                    } else if (nearest.isPresent()) {
                        sayer.println("porelo: did you mean '" + nearest.get() + "'?");
                    } else if (!available(command).isEmpty()) {
                        sayer.println(
                                "porelo: try one of: " + String.join(", ", available(command)));
                    }
                }
            } else {
                // Everything else picocli says is already about what somebody typed rather than
                // about the parser - a missing parameter, a value of the wrong kind - so it is
                // passed through with the prefix the rest of this product uses.
                sayer.println("porelo: " + lower(ex.getMessage()));
                // And when the command knows what it would have taken, it says so here rather than
                // sending somebody to another command to read a name back.
                if (command.getCommand() instanceof Suggests suggests) {
                    Suggests.offer(sayer, suggests);
                }
            }

            sayer.flush();
            err.print(said);
            if (List.of(args).contains("--json")) {
                // A program that asked for one answer gets it for this refusal too.
                final Map<String, String> answer = new LinkedHashMap<>();
                answer.put("reason", "usage");
                answer.put(
                        "words",
                        said.toString()
                                .lines()
                                .findFirst()
                                .orElse("")
                                .replaceFirst("^porelo: ", ""));
                command.getOut().println(org.fuin.porelo.contracts.base.Json.write(answer));
                command.getOut().flush();
            }
            err.println();
            err.println(
                    "Run '"
                            + command.getCommandSpec().qualifiedName(" ")
                            + " --help' to see what it takes.");
            err.flush();
            return command.getCommandSpec().exitCodeOnInvalidInput();
        };
    }

    /**
     * Returns the handler for a command that threw.
     *
     * <p><strong>A stack trace is not a message.</strong> Every refusal this product writes is one
     * line beginning "porelo:", and then an unhandled exception put sixteen frames of picocli on
     * somebody's terminal - reported when {@code task resume} met a container podman would not
     * start. The frames say where in this code it happened, which is of no use to the person being
     * told, and they bury the one line that was.
     *
     * <p>The trace is still reachable: {@code PORELO_DEBUG} prints it. Losing it entirely would
     * trade one bad outcome for another, because the message alone is sometimes not enough to fix a
     * fault in this program.
     *
     * @return A handler that says what went wrong and nothing about how.
     */
    public static picocli.CommandLine.IExecutionExceptionHandler failures(AccountPaths paths) {
        return (Exception ex, CommandLine command, picocli.CommandLine.ParseResult parsed) -> {
            final PrintWriter err = command.getErr();
            final String message = ex.getMessage();
            err.println(
                    "porelo: "
                            + (message == null || message.isBlank()
                                    // Some exceptions carry only a type. Naming it is better than
                                    // an empty line that says something went wrong without saying
                                    // anything.
                                    ? ex.getClass().getSimpleName()
                                    : lower(message)));
            final Path written = record(paths, parsed, ex);
            if (written != null) {
                err.println("       written to " + written);
            }
            if (System.getenv("PORELO_DEBUG") != null) {
                ex.printStackTrace(err);
            }
            err.flush();
            return 70;
        };
    }

    /**
     * Appends a failure to the log, and returns where it went.
     *
     * <p><strong>Kept rather than offered behind a flag.</strong> A trace that only appears when
     * somebody re-runs with {@code PORELO_DEBUG} is a trace nobody has for the failure that
     * actually happened - the one they cannot reproduce is exactly the one worth having. This goes
     * under {@code $XDG_STATE_HOME/porelo}, which is documented as where logs and audit trails live
     * and which {@code porelo doctor} already prints.
     *
     * <p><strong>The command's name, never its arguments.</strong> An argument can carry a
     * credential - {@code --upstream https://user:token@host} is the obvious one - and a log is
     * exactly where that must not end up. The name says which command failed, which is what a trace
     * beside it needs. Owner-only, for the same reason a message can quote anything.
     *
     * @param paths Where this machine keeps things.
     * @param parsed What was being run, or {@code null}.
     * @param ex What went wrong.
     * @return The file, or {@code null} when it could not be written.
     */
    private static @org.jspecify.annotations.Nullable Path record(
            AccountPaths paths,
            picocli.CommandLine.@org.jspecify.annotations.Nullable ParseResult parsed,
            Exception ex) {
        try {
            final Path file = paths.failureLog();
            Directories.create(file.getParent());
            final StringWriter trace = new StringWriter();
            ex.printStackTrace(new PrintWriter(trace));
            final String entry =
                    java.time.Instant.now()
                            + "  "
                            + nameOf(parsed)
                            + System.lineSeparator()
                            + trace
                            + System.lineSeparator();
            Files.writeString(
                    file,
                    entry,
                    StandardCharsets.UTF_8,
                    java.nio.file.StandardOpenOption.CREATE,
                    java.nio.file.StandardOpenOption.APPEND);
            ownerOnly(file);
            return file;
        } catch (IOException | RuntimeException problem) {
            // Reporting the original failure matters more than recording it. A machine with no
            // writable state directory still gets the one line that says what went wrong.
            return null;
        }
    }

    /**
     * Returns which command was running, as somebody would have typed it.
     *
     * <p>The parse result is the root; the command that failed is at the end of the subcommand
     * chain. Taking the root instead records "porelo" for every failure, which names nothing - a
     * test caught exactly that.
     *
     * @param parsed What was being run, or {@code null}.
     * @return The command name.
     */
    private static String nameOf(
            picocli.CommandLine.@org.jspecify.annotations.Nullable ParseResult parsed) {
        if (parsed == null) {
            return "porelo";
        }
        picocli.CommandLine.ParseResult deepest = parsed;
        while (deepest.hasSubcommand()) {
            deepest = deepest.subcommand();
        }
        return deepest.commandSpec().qualifiedName(" ");
    }

    private static void ownerOnly(Path file) {
        try {
            Files.setPosixFilePermissions(
                    file, java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
        } catch (IOException | UnsupportedOperationException ex) {
            // Not every filesystem has them. The file is under the user's own state directory.
        }
    }

    /**
     * Lowers a leading capital, so a message reads as part of the sentence it is prefixed onto.
     *
     * @param message Picocli's own wording.
     * @return The same, starting lower case.
     */
    /**
     * Says why something failed, in the exception's own words when it has any.
     *
     * <p>An exception with no message would otherwise report {@code null} as its reason, which is a
     * sentence nobody can act on; its class name at least says what kind of thing went wrong.
     *
     * @param ex What was thrown.
     * @return Its message, or what it is when it carries none.
     */
    public static String reason(Throwable ex) {
        final String message = ex.getMessage();
        return message != null ? message : ex.toString();
    }

    private static String lower(@Nullable String message) {
        if (message == null || message.isEmpty() || !Character.isUpperCase(message.charAt(0))) {
            return String.valueOf(message);
        }
        // Only a leading capital, and only when the word is not an acronym or a name - "URL" and
        // "SELinux" must survive.
        final String firstWord = message.split("\\s", 2)[0];
        return firstWord.equals(firstWord.toUpperCase(Locale.ROOT)) && firstWord.length() > 1
                ? message
                : Character.toLowerCase(message.charAt(0)) + message.substring(1);
    }
}
