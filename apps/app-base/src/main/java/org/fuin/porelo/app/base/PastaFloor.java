package org.fuin.porelo.app.base;

import java.nio.file.Path;
import java.util.function.Supplier;
import org.fuin.porelo.app.account.HelperEnvironment;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.wire.SystemProgram;

/**
 * Asks whether pasta supports the host loopback mapping every task and transport needs.
 *
 * <p>Unreadable help refuses nothing: failure to read an option list is no evidence that the
 * installed pasta lacks the option.
 */
public final class PastaFloor {

    /** What {@code porelo doctor} reports this under. */
    public static final String NAME = "pasta";

    /** The option every task and transport passes to pasta. */
    public static final String OPTION = "--map-host-loopback";

    /**
     * A help line that lists the option: the option opens the line, after an optional short form,
     * and ends there or before whitespace, '=' or '['.
     */
    private static final java.util.regex.Pattern LISTED =
            java.util.regex.Pattern.compile(
                    "^\\s*(?:-\\w,\\s*)?"
                            + java.util.regex.Pattern.quote(OPTION)
                            + "(?:$|[\\s=\\[])");

    /** The next action when the installed pasta lacks the option. */
    public static final String INSTALL = "install the distribution's current passt package";

    private PastaFloor() {}

    /** What the machine's pasta answered. */
    public sealed interface Found permits Enough, TooOld, Absent, Unread {}

    /**
     * The help lists the required option.
     *
     * @param detail What doctor reports: that pasta knows the option. pasta's help names no
     *     version, so none is said.
     */
    public record Enough(String detail) implements Found {}

    /**
     * The help lacks the required option.
     *
     * @param refusal The sentence shared by doctor, task start and transport start.
     */
    public record TooOld(String refusal) implements Found {}

    /**
     * The distribution's programs hold no pasta. A start is not refused for this alone: podman may
     * find one elsewhere, and a start goes by what podman answers.
     *
     * @param detail What doctor reports.
     */
    public record Absent(String detail) implements Found {}

    /**
     * No help could be read.
     *
     * @param reason Why, in Porelo's words rather than a program's diagnostics.
     */
    public record Unread(String reason) implements Found {

        /**
         * Says what could not be read and that a start is not refused for it.
         *
         * @return The sentence.
         */
        public String sentence() {
            return "could not read pasta's help ("
                    + reason
                    + "); Porelo needs "
                    + OPTION
                    + ", and a start is not refused for this";
        }
    }

    /**
     * Asks the checked distribution program for its help.
     *
     * @param runner Runs {@code pasta --help}.
     * @return What it answered.
     */
    public static Found ask(final CommandRunner runner) {
        return ask(runner, () -> SystemProgram.find(NAME));
    }

    /**
     * Asks the pasta resolved by the caller, so a transport checks the same program it will run.
     *
     * @param runner Runs the help probe.
     * @param program Supplies the checked program path; tests supply a fixed path.
     * @return What it answered; a program that is not found is absent, one that could not be run
     *     has unreadable help.
     */
    public static Found ask(final CommandRunner runner, final Supplier<Path> program) {
        final Path pasta;
        try {
            pasta = program.get();
        } catch (final RuntimeException ex) {
            return new Absent(
                    "pasta was not found among the distribution's programs; a start is refused only"
                            + " where podman does not find one either");
        }
        final CommandResult result;
        try {
            result = runner.run(HelperEnvironment.chosen(Command.of(pasta.toString(), "--help")));
        } catch (final RuntimeException ex) {
            return new Unread("pasta could not be run");
        }
        final String help = result.standardOutput() + "\n" + result.standardError();
        // Judged by its text: a pasta that prints its usage has said which options it knows,
        // whatever its exit status.
        if (help.lines().map(String::strip).noneMatch(line -> line.startsWith("Usage:"))) {
            return result.successful()
                    ? new Unread("'pasta --help' printed no usage")
                    : new Unread("'pasta --help' exited " + result.exitCode());
        }
        final boolean supported = help.lines().anyMatch(PastaFloor::lists);
        return supported
                ? new Enough("pasta knows " + OPTION)
                : new TooOld("pasta lacks " + OPTION + "; " + INSTALL);
    }

    /** Whether a line of the help lists the option ({@link #LISTED}). */
    private static boolean lists(final String line) {
        return LISTED.matcher(line).find();
    }
}
