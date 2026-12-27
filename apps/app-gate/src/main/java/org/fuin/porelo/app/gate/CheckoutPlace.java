package org.fuin.porelo.app.gate;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.fuin.porelo.app.account.UnattendedGit;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.TaskBase;
import org.fuin.porelo.app.model.WorkTarget;
import org.fuin.porelo.gate.GateException;
import org.fuin.porelo.gate.GitGate;
import org.jspecify.annotations.Nullable;

/**
 * What every approval asks of a repository on this machine right before it writes there, whoever
 * approves: that the checkout is still where the start took it, and that no worktree has the branch
 * checked out.
 */
final class CheckoutPlace {

    private CheckoutPlace() {}

    /**
     * Refuses a push that cannot go into the place its gate forwards to.
     *
     * @param context The machine.
     * @param gate The gate the push waits at, opened for it.
     * @param name The push.
     * @param branch The branch it would write.
     * @param commit The commit it would write there.
     * @throws GateException.BranchCheckedOut When a worktree has that branch checked out.
     * @throws GateException.MovedSinceReview When another commit waits.
     * @throws GateException When the checkout is no longer there.
     */
    static void refuse(
            final PoreloContext context,
            final GitGate gate,
            final String name,
            final String branch,
            final String commit) {
        final String address = gate.forwardsTo();
        if (address == null) {
            return;
        }
        // First: of a commit the mirror does not hold nobody can say where it grew from.
        if (gate.waiting(name) != null) {
            gate.requireReviewed(name, commit);
        }
        final WorkTarget kept = WorkTarget.waiting(gate.mirror(), name);
        if (kept != null && kept.address().equals(address)) {
            kept.requirePlace(context);
            if (kept.kind() == WorkTarget.Kind.CHECKOUT
                    && !CheckoutApproval.grewFrom(
                            UnattendedGit.runner(context),
                            Path.of(address),
                            gate.mirror(),
                            commit,
                            TaskBase.waiting(gate.mirror(), WorkTarget.taskOf(name)) == null)) {
                throw new GateException(
                        "the repository at "
                                + address
                                + " is not the one this work was started from; nothing moved, the"
                                + " work still waits at the gate");
            }
        }
        final Path place = local(address);
        if (place == null) {
            return;
        }
        final String at = CheckoutApproval.checkedOut(UnattendedGit.runner(context), place, branch);
        if (at != null) {
            throw new GateException.BranchCheckedOut(branch, at);
        }
    }

    private static @Nullable Path local(final String address) {
        final String path =
                address.startsWith("file://")
                        ? decoded(address.substring("file://".length()))
                        : address;
        if (!path.startsWith("/")) {
            return null;
        }
        final Path place = Path.of(path);
        return Files.isDirectory(place) ? place : null;
    }

    /** The path a file address names, whose percent signs git reads as a web address's. */
    private static String decoded(final String path) {
        try {
            return URLDecoder.decode(path.replace("+", "%2B"), StandardCharsets.UTF_8);
        } catch (final IllegalArgumentException ex) {
            return path;
        }
    }
}
