package org.fuin.porelo.app.messaging;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.fuin.porelo.app.account.FileLocks;
import org.fuin.porelo.app.mailbox.Mailbox;
import org.fuin.porelo.wire.LimitFactors;

/**
 * Whether a message of a task is still on its way or held for a person: written by its agent and
 * not taken yet, taken and not checked, passed and not handed on, queued for a transport, or kept
 * back. What was sent, refused for good or delivered to the task is none.
 */
public final class UnsentMessages {

    private UnsentMessages() {
        throw new UnsupportedOperationException("It is not allowed to create an instance");
    }

    /**
     * Says whether no message of the task is on its way or held.
     *
     * @param mailbox The task's mailbox.
     * @return True when none is, and for a task without a mailbox.
     * @throws IOException When a folder cannot be read, which says nothing of what lies there.
     */
    public static boolean none(final Mailbox mailbox) throws IOException {
        if (Files.notExists(mailbox.root())) {
            return true;
        }
        mailbox.refuseLinks();
        for (final Path folder :
                List.of(
                        mailbox.outboxNew(),
                        mailbox.incoming(),
                        mailbox.accepted(),
                        mailbox.hold())) {
            if (holdsAMessage(folder)) {
                return false;
            }
        }
        final Path queues = mailbox.root().resolve("queue");
        if (Files.notExists(queues)) {
            return true;
        }
        try (Stream<Path> transports = Files.list(queues)) {
            for (final Path transport : (Iterable<Path>) transports::iterator) {
                final String name = transport.getFileName().toString();
                if (holdsAMessage(mailbox.queueActive(name))
                        || holdsAMessage(mailbox.queueDeferred(name))) {
                    return false;
                }
            }
        }
        return true;
    }

    private static boolean holdsAMessage(final Path folder) throws IOException {
        if (Files.notExists(folder)) {
            return false;
        }
        try (Stream<Path> files = Files.list(folder)) {
            return files.map(file -> file.getFileName().toString())
                    // Beside a held message lies what its filter said of it.
                    .anyMatch(name -> name.endsWith(".json") && !name.contains(".refusal-"));
        } catch (final java.io.UncheckedIOException ex) {
            throw ex.getCause();
        }
    }

    /**
     * Runs something while no pass moves the task's messages and none can begin, or nothing when a
     * pass runs now: it may wait for a transport, which its caller, who may hold the account's task
     * lock, must not.
     *
     * @param mailbox The task's mailbox; without one there is no pass.
     * @param limits The account's time factors.
     * @param held What runs.
     * @return Whether it ran.
     * @throws IOException Locking, reading or writing failed.
     */
    public static boolean withoutAPass(
            final Mailbox mailbox, final LimitFactors limits, final FileLocks.Locked<Boolean> held)
            throws IOException {
        if (Files.notExists(mailbox.root())) {
            held.run();
            return true;
        }
        return FileLocks.holdingIfFree(mailbox.root().resolve(MessagePass.PASS_LOCK), limits, held)
                .isPresent();
    }
}
