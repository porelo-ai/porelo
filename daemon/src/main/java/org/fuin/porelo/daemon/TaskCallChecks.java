package org.fuin.porelo.daemon;

import java.util.TreeSet;
import org.fuin.porelo.app.taskstate.TaskResult;
import org.fuin.porelo.contracts.base.WireRecord;
import org.fuin.porelo.contracts.http.Call;
import org.fuin.porelo.contracts.http.ContractOperation;
import org.fuin.porelo.contracts.http.InvalidParameter;
import org.jspecify.annotations.Nullable;

/**
 * What a task's calls are held to beyond their contract's types, each refused as the member's
 * InvalidParameter.
 */
final class TaskCallChecks {

    /** The most lines a page back answers. */
    static final int MOST_LINES = 1000;

    private TaskCallChecks() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Refuses a call that sends a member the contract does not have, one sent as {@code null}
     * included, before any other fault of it.
     *
     * @param call The call, not read yet.
     * @param operation Which call it is.
     * @throws InvalidParameter Naming the alphabetically first.
     */
    static void onlyKnown(
            final Call<? extends WireRecord> call, final ContractOperation operation) {
        final TreeSet<String> sent = new TreeSet<>(call.sent());
        sent.removeAll(operation.members());
        if (!sent.isEmpty()) {
            throw new InvalidParameter(sent.first());
        }
    }

    /**
     * Returns the task a call for its own or a removed task's reports or pictures names; never one
     * with a directory part.
     *
     * @param task What was sent.
     * @return The same.
     * @throws InvalidParameter Naming {@code task} for what is no task's name.
     */
    static String taskNamed(final String task) {
        if (!TaskResult.named(task)) {
            throw new InvalidParameter("task");
        }
        return task;
    }

    /**
     * Returns a position or number that starts at 0.
     *
     * @param member The member's name.
     * @param sent What was sent, or {@code null} when it was left out.
     * @return It, 0 when it was left out.
     * @throws InvalidParameter For one below 0.
     */
    static long fromZero(final String member, final @Nullable Long sent) {
        if (sent == null) {
            return 0;
        }
        if (sent < 0) {
            throw new InvalidParameter(member);
        }
        return sent;
    }

    /**
     * Returns a number the machine counts with, refused rather than cut when it is too large.
     *
     * @param member The member's name.
     * @param sent What was sent.
     * @return It.
     * @throws InvalidParameter For one no int holds.
     */
    static int whole(final String member, final long sent) {
        if (sent < Integer.MIN_VALUE || sent > Integer.MAX_VALUE) {
            throw new InvalidParameter(member);
        }
        return (int) sent;
    }

    /**
     * Returns how many lines a page back holds at most.
     *
     * @param sent What was sent.
     * @return It.
     * @throws InvalidParameter Naming {@code lines} for one that is not from 1 to {@link
     *     #MOST_LINES}.
     */
    static int lines(final long sent) {
        if (sent < 1 || sent > MOST_LINES) {
            throw new InvalidParameter("lines");
        }
        return (int) sent;
    }
}
