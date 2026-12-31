package org.fuin.porelo.gate;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.core.process.FirstAnswer;
import org.jspecify.annotations.Nullable;

/**
 * Runs git against one mirror, with the argument order every call keeps and the way each helper
 * words a failure.
 */
final class MirrorAccess {

    private final CommandRunner runner;

    private final Path mirror;

    private final Supplier<Duration> firstAnswer;

    /** How long the upstream's host was asked a moment ago without an answer, once it was. */
    private final AtomicReference<@Nullable Duration> unanswered;

    MirrorAccess(CommandRunner runner, Path mirror) {
        this(runner, mirror, () -> FirstAnswer.LIMIT);
    }

    /** With how long a host may take for its first answer, read at each question. */
    MirrorAccess(
            final CommandRunner runner, final Path mirror, final Supplier<Duration> firstAnswer) {
        this(runner, mirror, firstAnswer, new AtomicReference<>());
    }

    private MirrorAccess(
            final CommandRunner runner,
            final Path mirror,
            final Supplier<Duration> firstAnswer,
            final AtomicReference<@Nullable Duration> unanswered) {
        this.runner = runner;
        this.mirror = mirror;
        this.firstAnswer = firstAnswer;
        this.unanswered = unanswered;
    }

    CommandRunner runner() {
        return runner;
    }

    Path mirror() {
        return mirror;
    }

    /** Returns the same access to another mirror, which is how a sibling is made. */
    MirrorAccess withMirror(final Path other) {
        return new MirrorAccess(runner, other, firstAnswer, unanswered);
    }

    // A call into a checkout (-C) is not one into the mirror (--git-dir), and a failure of it is
    // left as the runner raises it, whereas the helpers on the mirror word theirs: so these two are
    // not folded into the others.

    CommandResult gitAt(String directory, String... arguments) {
        final List<String> command = new java.util.ArrayList<>(List.of("git", "-C", directory));
        command.addAll(List.of(arguments));
        return runner.runOrFail(Command.of(command));
    }

    CommandResult gitAtWith(GitCredentials.Lease lease, String directory, String... arguments) {
        final List<String> all = new ArrayList<>(List.of("git"));
        all.addAll(lease.arguments());
        all.addAll(List.of("-C", directory));
        all.addAll(List.of(arguments));
        try {
            return runner.runOrFail(Command.of(all).withEnvironment(lease.environment()));
        } catch (CommandException ex) {
            throw lease.failure(ex);
        }
    }

    CommandResult git(String... arguments) {
        final List<String> all = new ArrayList<>(List.of("git"));
        all.addAll(List.of(arguments));
        try {
            return runner.runOrFail(Command.of(all));
        } catch (CommandException ex) {
            throw new GateException(ex.getMessage() == null ? "git failed" : ex.getMessage(), ex);
        }
    }

    CommandResult gitIn(String... arguments) {
        return gitWith(GitCredentials.Lease.EMPTY, arguments);
    }

    CommandResult gitWithInput(GitCredentials.Lease lease, String input, String... arguments) {
        final List<String> all = new ArrayList<>(List.of("git"));
        all.addAll(lease.arguments());
        all.addAll(List.of("--git-dir", mirror.toString()));
        all.addAll(List.of(arguments));
        try {
            return runner.runOrFail(
                    Command.of(all).withEnvironment(lease.environment()).withInput(input));
        } catch (CommandException ex) {
            throw new GateException(ex.getMessage() == null ? "git failed" : ex.getMessage(), ex);
        }
    }

    /**
     * Takes that the upstream's host left a question unanswered at its limit a moment ago: no
     * question is put to it again, and each fails as that one did.
     */
    void leftUnanswered(final Duration limit) {
        unanswered.set(limit);
    }

    /** Asks the upstream from the mirror, waiting only as long as a first answer may take. */
    CommandResult ask(final GitCredentials.Lease lease, final String... arguments) {
        final List<String> all = new ArrayList<>(List.of("git"));
        all.addAll(lease.arguments());
        all.addAll(List.of("--git-dir", mirror.toString()));
        all.addAll(List.of(arguments));
        return ask(lease, Command.of(all));
    }

    /**
     * Asks an address before there is a mirror, waiting as {@link #ask} does. At the root lies no
     * repository, so the settings of one the caller stands in are never read.
     */
    CommandResult askOutside(final GitCredentials.Lease lease, final String... arguments) {
        final List<String> all = new ArrayList<>(List.of("git"));
        all.addAll(lease.arguments());
        all.addAll(List.of(arguments));
        return ask(lease, Command.of(all).in(Path.of("/")));
    }

    private CommandResult ask(final GitCredentials.Lease lease, final Command question) {
        final Duration before = unanswered.get();
        if (before != null) {
            // Without the lease's variables, which may hold a secret.
            throw silent(CommandException.timedOut(Command.of("git", "ls-remote"), before, ""));
        }
        try {
            return runner.runOrFail(
                    question.withEnvironment(lease.environment())
                            .withLimitInstead(firstAnswer.get()));
        } catch (CommandException ex) {
            throw ex.timedOut() ? silent(ex) : lease.failure(ex);
        }
    }

    private static GateException silent(final CommandException question) {
        final Duration limit = question.limit();
        return new GateException(
                "the upstream did not answer"
                        + (limit == null ? "" : " within " + limit.toSeconds() + " s"),
                question);
    }

    CommandResult gitWith(GitCredentials.Lease lease, String... arguments) {
        final List<String> all = new ArrayList<>(List.of("git"));
        // Before the verb, which is where git takes '-c'. Never a secret: it names a vault entry.
        all.addAll(lease.arguments());
        all.addAll(List.of("--git-dir", mirror.toString()));
        all.addAll(List.of(arguments));
        try {
            return runner.runOrFail(Command.of(all).withEnvironment(lease.environment()));
        } catch (CommandException ex) {
            throw lease.failure(ex);
        }
    }
}
