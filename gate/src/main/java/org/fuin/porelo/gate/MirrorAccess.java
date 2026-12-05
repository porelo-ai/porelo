package org.fuin.porelo.gate;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.CommandRunner;

/**
 * Runs git against one mirror, with the argument order every call keeps and the way each helper
 * words a failure.
 */
final class MirrorAccess {

    private final CommandRunner runner;

    private final Path mirror;

    MirrorAccess(CommandRunner runner, Path mirror) {
        this.runner = runner;
        this.mirror = mirror;
    }

    CommandRunner runner() {
        return runner;
    }

    Path mirror() {
        return mirror;
    }

    /** Returns the same access to another mirror, which is how a sibling is made. */
    MirrorAccess withMirror(final Path other) {
        return new MirrorAccess(runner, other);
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
