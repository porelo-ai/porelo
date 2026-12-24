package org.fuin.porelo.core.process;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.wire.BoundedCommand;
import org.jspecify.annotations.Nullable;

/**
 * An external program to run.
 *
 * @param arguments Program and its arguments, never empty.
 * @param workingDirectory Directory to run in, or {@code null} for the current one.
 * @param environment Variables to add to the inherited environment.
 * @param binaryInput Bytes borrowed until the runner returns; the caller clears them, or null.
 * @param input Text written to standard input, or {@code null} to write nothing.
 * @param timeout How long this command may run, or {@code null} for the runner's own limit; the
 *     shorter of the two holds.
 * @param limitInstead Whether {@code timeout} holds in place of the runner's own limit, so it may
 *     be longer.
 */
public record Command(
        List<String> arguments,
        @Nullable Path workingDirectory,
        Map<String, String> environment,
        @Nullable String input,
        boolean inheritsEnvironment,
        byte @Nullable [] binaryInput,
        @Nullable Duration timeout,
        boolean limitInstead) {

    /**
     * Constructor with all data.
     *
     * @param arguments Program and its arguments, never empty.
     * @param workingDirectory Directory to run in, or {@code null} for the current one.
     * @param environment Variables to add to the inherited environment - or, when it is not
     *     inherited, the whole environment.
     * @param input Text written to standard input, or {@code null} to write nothing.
     * @param inheritsEnvironment Whether the caller's environment is inherited at all.
     * @param binaryInput Bytes borrowed until the runner returns; the caller clears them, or null.
     * @param timeout How long this command may run, or {@code null} for the runner's own limit.
     * @param limitInstead Whether {@code timeout} holds in place of the runner's own limit.
     */
    public Command {
        if (arguments.isEmpty()) {
            throw new IllegalArgumentException("A command needs at least a program name");
        }
        if (input != null && binaryInput != null) {
            throw new IllegalArgumentException("A command has either text or binary input");
        }
        if (timeout != null && (timeout.isNegative() || timeout.isZero())) {
            throw new IllegalArgumentException("A command's limit must be more than nothing");
        }
        if (limitInstead && timeout == null) {
            throw new IllegalArgumentException("A limit in place of the runner's must be named");
        }
        arguments = List.copyOf(arguments);
        environment = Map.copyOf(environment);
    }

    /**
     * Creates a command without a limit of its own.
     *
     * @param arguments Program and its arguments, never empty.
     * @param workingDirectory Directory to run in, or {@code null} for the current one.
     * @param environment Variables to add to the inherited environment - or, when it is not
     *     inherited, the whole environment.
     * @param input Text written to standard input, or {@code null} to write nothing.
     * @param inheritsEnvironment Whether the caller's environment is inherited at all.
     * @param binaryInput Bytes borrowed until the runner returns; the caller clears them, or null.
     */
    public Command(
            List<String> arguments,
            @Nullable Path workingDirectory,
            Map<String, String> environment,
            @Nullable String input,
            boolean inheritsEnvironment,
            byte @Nullable [] binaryInput) {
        this(
                arguments,
                workingDirectory,
                environment,
                input,
                inheritsEnvironment,
                binaryInput,
                null,
                false);
    }

    /** Creates a command with text input and the chosen inheritance policy. */
    public Command(
            List<String> arguments,
            @Nullable Path workingDirectory,
            Map<String, String> environment,
            @Nullable String input,
            boolean inheritsEnvironment) {
        this(arguments, workingDirectory, environment, input, inheritsEnvironment, null);
    }

    /**
     * Constructor for a command that inherits the caller's environment and adds to it.
     *
     * @param arguments Program and its arguments, never empty.
     * @param workingDirectory Directory to run in, or {@code null} for the current one.
     * @param environment Variables to add to the inherited environment.
     * @param input Text written to standard input, or {@code null} to write nothing.
     */
    public Command(
            List<String> arguments,
            @Nullable Path workingDirectory,
            Map<String, String> environment,
            @Nullable String input) {
        this(arguments, workingDirectory, environment, input, true);
    }

    /**
     * Returns a copy of this command that starts from a chosen environment instead of the caller's:
     * the base given, and this command's own variables on top. Nothing else of the caller's reaches
     * it.
     *
     * @param base What it starts from.
     * @return New command.
     */
    public Command withChosenEnvironment(Map<String, String> base) {
        final Map<String, String> chosen = new java.util.LinkedHashMap<>(base);
        chosen.putAll(environment);
        return new Command(
                arguments,
                workingDirectory,
                chosen,
                input,
                false,
                binaryInput,
                timeout,
                limitInstead);
    }

    /**
     * Returns a copy of this command without some of its own variables.
     *
     * @param unwanted Tells by its name whether a variable goes.
     * @return New command.
     */
    public Command without(java.util.function.Predicate<String> unwanted) {
        final Map<String, String> kept = new java.util.LinkedHashMap<>(environment);
        kept.keySet().removeIf(unwanted);
        return new Command(
                arguments,
                workingDirectory,
                kept,
                input,
                inheritsEnvironment,
                binaryInput,
                timeout,
                limitInstead);
    }

    /**
     * Creates a command with no working directory, environment or input.
     *
     * @param arguments Program and its arguments.
     * @return New command.
     */
    public static Command of(String... arguments) {
        return new Command(List.of(arguments), null, Map.of(), null);
    }

    /**
     * Creates a command with no working directory, environment or input.
     *
     * @param arguments Program and its arguments.
     * @return New command.
     */
    public static Command of(List<String> arguments) {
        return new Command(arguments, null, Map.of(), null);
    }

    /**
     * Returns a copy of this command that may run at most this long, or the runner's own limit
     * where that is shorter.
     *
     * @param limit How long it may run.
     * @return New command.
     */
    public Command withTimeout(Duration limit) {
        return new Command(
                arguments,
                workingDirectory,
                environment,
                input,
                inheritsEnvironment,
                binaryInput,
                limit,
                false);
    }

    /**
     * Returns a copy of this command that may run this long in place of the runner's own limit,
     * longer or shorter.
     *
     * @param limit How long it may run.
     * @return New command.
     */
    public Command withLimitInstead(Duration limit) {
        return new Command(
                arguments,
                workingDirectory,
                environment,
                input,
                inheritsEnvironment,
                binaryInput,
                limit,
                true);
    }

    /**
     * Returns a copy of this command that runs other words, everything else kept.
     *
     * @param words The program and its arguments.
     * @return New command.
     */
    public Command withArguments(List<String> words) {
        return new Command(
                words,
                workingDirectory,
                environment,
                input,
                inheritsEnvironment,
                binaryInput,
                timeout,
                limitInstead);
    }

    /** Returns a copy that writes bytes without text encoding. */
    public Command withBinaryInput(byte[] bytes) {
        return new Command(
                arguments,
                workingDirectory,
                environment,
                null,
                inheritsEnvironment,
                bytes,
                timeout,
                limitInstead);
    }

    /**
     * Returns a copy of this command that writes the given text to standard input.
     *
     * @param text Text to write.
     * @return New command.
     */
    public Command withInput(String text) {
        return new Command(
                arguments,
                workingDirectory,
                environment,
                text,
                inheritsEnvironment,
                null,
                timeout,
                limitInstead);
    }

    /**
     * Returns a copy of this command with variables added to the environment it inherits.
     *
     * <p>This is where a value goes when it must not be an argument: a child's environment is
     * readable only by its owner, and its argument list is readable by everyone on the machine.
     *
     * @param variables Variables to add.
     * @return New command.
     */
    public Command withEnvironment(Map<String, String> variables) {
        final Map<String, String> merged = new java.util.LinkedHashMap<>(environment);
        merged.putAll(variables);
        return new Command(
                arguments,
                workingDirectory,
                merged,
                input,
                inheritsEnvironment,
                binaryInput,
                timeout,
                limitInstead);
    }

    /**
     * Returns a copy of this command running in the given directory.
     *
     * @param directory Working directory.
     * @return New command.
     */
    public Command in(Path directory) {
        return new Command(
                arguments,
                directory,
                environment,
                input,
                inheritsEnvironment,
                binaryInput,
                timeout,
                limitInstead);
    }

    /**
     * Returns the program name.
     *
     * @return First argument.
     */
    public String program() {
        return arguments.getFirst();
    }

    /**
     * Returns the command as a single line, for log and error messages. Not shell-quoted, and not
     * meant to be executed. A bound of memory before the program is left out.
     *
     * @return Readable form.
     */
    public String describe() {
        return String.join(
                " ", arguments.subList(BoundedCommand.programIn(arguments), arguments.size()));
    }

    /**
     * Returns the command for a log or a debugger: its arguments, and its environment and input
     * named but never shown, since either may carry a secret.
     *
     * @return Readable form, holding no value of the environment or the input.
     */
    @Override
    public String toString() {
        return "Command["
                + describe()
                + (workingDirectory == null ? "" : ", in " + workingDirectory)
                + (environment.isEmpty()
                        ? ""
                        : ", environment " + new java.util.TreeSet<>(environment.keySet()))
                + (input == null ? "" : ", input of " + input.length() + " characters")
                + (binaryInput == null ? "" : ", input of " + binaryInput.length + " bytes")
                + (timeout == null ? "" : ", within " + timeout.toSeconds() + " s")
                + "]";
    }
}
