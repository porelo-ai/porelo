package org.fuin.porelo.testing;

import java.io.IOException;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.CommandRunner;

/**
 * A {@link CommandRunner} that records what it was asked to run and answers from a script.
 *
 * <p>Lets the modules that drive {@code podman}, {@code nft} and {@code git} be tested for the
 * commands they build, which is where their behavior actually lives.
 */
public class FakeCommandRunner implements CommandRunner {

    private final Map<String, CommandResult> answers = new LinkedHashMap<>();

    /** Asked from several threads at once by what runs its commands side by side. */
    private final List<Command> invocations = new CopyOnWriteArrayList<>();

    private final java.util.Set<String> missing = new HashSet<>();

    private final java.util.Set<String> timingOut = new HashSet<>();

    private CommandResult fallback(Command command) {
        // podman always says what an image is made for: this machine, unless a test says otherwise.
        final boolean processor = command.describe().contains("{{.Architecture}}");
        // And which runtime a container was made for: podman's own.
        final boolean runtime = command.arguments().contains("{{.OCIRuntime}}");
        return new CommandResult(command, 0, processor ? HERE + "\n" : runtime ? "crun\n" : "", "");
    }

    /** This machine's architecture as podman names it. */
    private static final String HERE =
            switch (System.getProperty("os.arch")) {
                case "x86_64" -> "amd64";
                case "aarch64" -> "arm64";
                case final String other -> other;
            };

    /**
     * Answers any command containing the given text with a successful result.
     *
     * @param match Text that must appear in the command line.
     * @param standardOutput Output to return.
     * @return This instance.
     */
    public FakeCommandRunner answering(String match, String standardOutput) {
        answers.put(match, new CommandResult(Command.of("placeholder"), 0, standardOutput, ""));
        return this;
    }

    /**
     * As {@link #answering(String, String)}, unless the text has an answer already.
     *
     * @param match Text that must appear in the command line.
     * @param standardOutput Output to return.
     * @return This instance.
     */
    public FakeCommandRunner answeringOtherwise(String match, String standardOutput) {
        answers.putIfAbsent(
                match, new CommandResult(Command.of("placeholder"), 0, standardOutput, ""));
        return this;
    }

    /**
     * Answers any command containing the given text with a successful result that also says
     * something on its error.
     *
     * @param match Text that must appear in the command line.
     * @param standardOutput Output to return.
     * @param standardError Error output to return.
     * @return This instance.
     */
    public FakeCommandRunner answering(String match, String standardOutput, String standardError) {
        answers.put(
                match,
                new CommandResult(Command.of("placeholder"), 0, standardOutput, standardError));
        return this;
    }

    /**
     * Answers any command containing the given text with a failure.
     *
     * @param match Text that must appear in the command line.
     * @param exitCode Exit code to return.
     * @param standardError Error output to return.
     * @return This instance.
     */
    public FakeCommandRunner failing(String match, int exitCode, String standardError) {
        answers.put(
                match, new CommandResult(Command.of("placeholder"), exitCode, "", standardError));
        return this;
    }

    /**
     * Answers any command containing the given text with a failure that printed something first.
     *
     * @param match Text that must appear in the command line.
     * @param exitCode Exit code to return.
     * @param standardOutput Output to return.
     * @param standardError Error output to return.
     * @return This instance.
     */
    public FakeCommandRunner failing(
            String match, int exitCode, String standardOutput, String standardError) {
        answers.put(
                match,
                new CommandResult(
                        Command.of("placeholder"), exitCode, standardOutput, standardError));
        return this;
    }

    /**
     * Times out any command containing the given text, as the real runner does when one never ends.
     *
     * @param match Text that must appear in the command line.
     * @return This instance.
     */
    public FakeCommandRunner timingOut(String match) {
        timingOut.add(match);
        return this;
    }

    /**
     * Writes an answer where git's {@code --output=<file>} names, as git does, leaving standard
     * output empty; any other command answers on standard output.
     *
     * @param command The command asked.
     * @param output The answer given for it.
     * @return What the command prints on standard output.
     */
    private static String writtenTo(Command command, String output) {
        for (final String argument : command.arguments()) {
            if (argument.startsWith("--output=")) {
                try {
                    java.nio.file.Files.writeString(
                            java.nio.file.Path.of(argument.substring("--output=".length())),
                            output);
                } catch (IOException ex) {
                    throw new java.io.UncheckedIOException(ex);
                }
                return "";
            }
        }
        return output;
    }

    /**
     * Refuses to run the given program, as the real runner does on a machine that has none.
     *
     * @param program The program's name, the command's first word.
     * @return This instance.
     */
    public FakeCommandRunner missing(String program) {
        missing.add(program);
        return this;
    }

    @Override
    public CommandResult run(Command command) {
        invocations.add(command);
        final String line = command.describe();
        final String program = line.split(" ", 2)[0];
        for (final String match : timingOut) {
            if (line.contains(match)) {
                // At the command's own limit when it has one, as the real runner's is longer.
                throw CommandException.timedOut(
                        command,
                        java.util.Objects.requireNonNullElse(
                                command.timeout(), java.time.Duration.ofSeconds(60)),
                        "");
            }
        }
        if (missing.contains(program)) {
            throw new CommandException(
                    command,
                    new IOException(
                            "Cannot run program \""
                                    + program
                                    + "\": error=2, No such file or directory"));
        }
        for (final Map.Entry<String, CommandResult> entry : answers.entrySet()) {
            if (line.contains(entry.getKey())) {
                final CommandResult answer = entry.getValue();
                return new CommandResult(
                        command,
                        answer.exitCode(),
                        named(command, writtenTo(command, answer.standardOutput())),
                        answer.standardError());
            }
        }
        return fallback(command);
    }

    /** The name a transport placeholder describe carries until a command names the program. */
    private static final String PLACEHOLDER = "\"adapter\":\"example\"";

    /**
     * Gives a transport's describe the name its directory has, as a real one carries (the name of
     * its directory): a stand-in answer is written once for every transport, and the program run is
     * the one it speaks for.
     */
    private static String named(final Command command, final String output) {
        if (!output.contains(PLACEHOLDER)) {
            return output;
        }
        for (final String argument : command.arguments()) {
            final java.nio.file.Path file = java.nio.file.Path.of(argument);
            final java.nio.file.Path directory = file.getParent();
            if (directory != null && "adapter".equals(String.valueOf(file.getFileName()))) {
                return output.replace(
                        PLACEHOLDER, "\"adapter\":\"" + directory.getFileName() + "\"");
            }
        }
        return output;
    }

    /**
     * Returns every command that was run, in order.
     *
     * @return Invocations.
     */
    public List<Command> invocations() {
        return List.copyOf(invocations);
    }

    /**
     * Returns every command that was run, as single lines.
     *
     * @return Readable invocations.
     */
    public List<String> lines() {
        return invocations.stream().map(Command::describe).toList();
    }

    /**
     * Returns the single command containing the given text.
     *
     * @param match Text that must appear in the command line.
     * @return The matching command.
     * @throws IllegalStateException If no command or more than one matches.
     */
    public Command only(String match) {
        final List<Command> found =
                invocations.stream().filter(command -> command.describe().contains(match)).toList();
        if (found.size() != 1) {
            throw new IllegalStateException(
                    "Expected exactly one command containing '"
                            + match
                            + "' but found "
                            + found.size()
                            + " in "
                            + lines());
        }
        return found.getFirst();
    }
}
