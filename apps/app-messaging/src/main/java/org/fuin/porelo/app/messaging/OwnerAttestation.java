package org.fuin.porelo.app.messaging;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.fuin.porelo.app.mailbox.Mailbox;
import org.fuin.porelo.core.project.Mail;

/**
 * Checks what a transport says about who owned an arriving message.
 *
 * <p>Most transports carry bytes and know nothing about their sender; those attest nothing and this
 * has nothing to say about them. A transport that carries between Unix users on one machine is
 * different: the kernel told it who wrote the file, and that is a fact the host cannot recover
 * afterwards, because moving the message out of a spool directory loses the ownership with it.
 *
 * <p><strong>It is a second, independent fact about one message.</strong> The signature says who
 * wrote the bytes; the owner says who put them where the recipient would find them. Somebody who
 * copies a validly signed message of another peer's into a drop still owns the file they wrote, so
 * the two facts disagree and the message is held. Neither check replaces the other.
 *
 * <p><strong>Fail closed, in both directions.</strong> A transport that promised {@code owner} and
 * handed over a message without one has its message held - a promise nobody kept is worse than
 * none.
 *
 * <p><strong>An attestation that is there is read, whoever left it.</strong> It was once ignored
 * unless promised, so that nobody could gain trust by volunteering a file; but reading it can only
 * hold a message and never admit one, so there is nothing to gain and one thing to lose. Measured
 * on the VM on 2026-09-18: a message fetched in an earlier pass reached an agent with its owner
 * file lying unread beside it, because the pass that delivered it had watched no transport fetch
 * it.
 */
public final class OwnerAttestation {
    private static final String MISSING_OWNER =
            "the transport that carried it says it attests who owned it, and it did not";
    private static final String UNREADABLE_OWNER =
            "what the transport said about its owner cannot be read: '%s'";
    private static final String UNKNOWN_OWNER =
            "it is signed for '%s', which this project does not list, so there is nothing to check its owner against";
    private static final String WRONG_OWNER =
            "it was written by the user '%s' (uid %s), and '%s' is registered as the user '%s'";

    static boolean legacyRefusal(final String detail) {
        return MISSING_OWNER.equals(detail)
                || java.util.List.of(UNREADABLE_OWNER, UNKNOWN_OWNER, WRONG_OWNER).stream()
                        .anyMatch(t -> MessageRead.matches(detail, t));
    }

    /** What a transport writes beside a message whose owner it saw. */
    public static final String SUFFIX = ".owner";

    /** What such a transport lists in {@code describe}'s {@code attests}. */
    public static final String ATTESTS = "owner";

    private OwnerAttestation() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Says whether an arriving message may be delivered, as far as ownership goes.
     *
     * @param mailbox The task's mailbox.
     * @param message The message, still in {@code inbound}.
     * @param peer The peer whose key signed it.
     * @param mail The project's peers, which is where an address names a Unix user.
     * @param attesting Whether the transport that brought it promised {@link #ATTESTS}.
     * @return An empty string when it may go on, otherwise why it may not.
     * @throws IOException Reading failed.
     */
    public static String refuse(
            final Mailbox mailbox,
            final Path message,
            final String peer,
            final Mail mail,
            final boolean attesting)
            throws IOException {
        final Path attestation =
                mailbox.inbound().resolve(message.getFileName().toString() + SUFFIX);
        if (!Files.isRegularFile(attestation)) {
            // Absent is a fault only where it was promised. A transport that promised nothing owes
            // nothing, and a message it carried is judged by its signature alone.
            return attesting ? MISSING_OWNER : "";
        }
        // Present, so read - whoever put it there and whatever was promised. Checking it can only
        // ever hold a message, never admit one, so there is no way to gain trust by volunteering a
        // file; and a message that was fetched in an earlier pass, or by something the host did not
        // watch, is judged by the evidence lying beside it rather than by nobody.
        final String said = Files.readString(attestation, StandardCharsets.UTF_8).strip();
        final String[] parts = said.split("\\s+");
        if (parts.length != 2 || parts[0].isBlank() || parts[1].isBlank()) {
            return UNREADABLE_OWNER.formatted(said);
        }
        final Mail.Peer known = mail.peer(peer);
        if (known == null) {
            // Attribution let it through because a key vouched for it; the project still has to say
            // who that peer is before an owner can be compared with anything.
            return UNKNOWN_OWNER.formatted(peer);
        }
        final String expected = known.destination();
        if (!expected.equals(parts[1])) {
            return WRONG_OWNER.formatted(parts[1], parts[0], peer, expected);
        }
        return "";
    }
}
