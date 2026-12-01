package org.fuin.porelo.app;

import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.core.process.Scope;

/**
 * The lowest systemd Porelo works with, asked of the {@code systemd-run} a task scope would use.
 *
 * <p>Porelo starts what a task leaves running through {@code systemd-run}, with {@code
 * --expand-environment=no} so that every argument reaches the program as it was given. systemd 254
 * adds the option; an older {@code systemd-run} refuses it and starts nothing, so a task would fail
 * at its first scope rather than run with changed arguments.
 *
 * <p>A version that cannot be read refuses nothing: a machine without {@code systemd-run} runs what
 * a task starts without a scope, and one that words its version differently is no evidence of an
 * old one.
 */
final class SystemdFloor {

    /** What {@code porelo doctor} reports this under. */
    static final String NAME = "systemd";

    /** The lowest systemd Porelo works with. */
    static final int MINIMUM = 254;

    /**
     * The start of what {@code systemd-run --version} writes: {@code systemd 259 (259-1ubuntu1)}.
     * Only these digits ever reach a line, and their bound keeps them a number.
     */
    private static final Pattern BANNER = Pattern.compile("^systemd (\\d{1,6})(?=[\\s(.~-]|$)");

    private SystemdFloor() {}

    /** What the machine's systemd-run answered. */
    sealed interface Found permits Enough, TooOld, Unread {}

    /**
     * At the floor or above it.
     *
     * @param version The version found, such as {@code 259}.
     */
    record Enough(int version) implements Found {}

    /**
     * Below the floor.
     *
     * @param version The version found, such as {@code 252}.
     */
    record TooOld(int version) implements Found {

        /**
         * Says which version was found and which is needed.
         *
         * @return The sentence.
         */
        String refusal() {
            return "systemd "
                    + version
                    + " is not supported; task scopes need systemd "
                    + MINIMUM
                    + " or newer, because an older systemd-run cannot be told to hand a"
                    + " command's arguments on unchanged, and refuses to start it";
        }
    }

    /**
     * No version could be read.
     *
     * @param reason Why, in words of Porelo's own, never what systemd-run wrote.
     */
    record Unread(String reason) implements Found {

        /**
         * Says that the version is not known and that nothing is refused for it.
         *
         * @return The sentence.
         */
        String sentence() {
            return "could not read the systemd version ("
                    + reason
                    + "); task scopes need systemd "
                    + MINIMUM
                    + " or newer, and a start is not refused for this";
        }
    }

    /**
     * Asks the machine, through its runner.
     *
     * @param runner Runs {@code systemd-run --version}.
     * @return What it answered.
     */
    static Found ask(final CommandRunner runner) {
        return ask(runner, Scope.launcher());
    }

    /**
     * Asks the given program.
     *
     * @param runner Runs the program.
     * @param launcher The {@code systemd-run} to ask, as {@link Scope#launcher()} names it.
     * @return What it answered.
     */
    static Found ask(final CommandRunner runner, final String launcher) {
        final CommandResult result;
        try {
            result = runner.run(Command.of(launcher, "--version"));
        } catch (final RuntimeException ex) {
            return new Unread("systemd-run could not be run");
        }
        if (!result.successful()) {
            return new Unread("'systemd-run --version' exited " + result.exitCode());
        }
        return result.standardOutput()
                .lines()
                .map(BANNER::matcher)
                .filter(Matcher::find)
                .findFirst()
                .map(SystemdFloor::judged)
                .or(
                        () ->
                                Optional.of(
                                        new Unread(
                                                "'systemd-run --version' names no version Porelo"
                                                        + " knows")))
                .orElseThrow();
    }

    private static Found judged(final Matcher banner) {
        final int version = Integer.parseInt(banner.group(1));
        return version >= MINIMUM ? new Enough(version) : new TooOld(version);
    }
}
