package org.fuin.porelo.app.messaging;

import java.io.IOException;
import java.nio.file.NoSuchFileException;
import java.util.Objects;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.mailbox.Mailbox;
import org.jspecify.annotations.Nullable;

/**
 * Writes what a person says to a task's peer, or tells the task itself: one use case each for
 * {@code porelo talk say} and {@code porelo talk tell} and the daemon's {@code Say} and {@code
 * Tell}, which only map to them and from them.
 *
 * <p>A message is written, not sent: the next pass puts it through the filter like any other. A
 * mailbox removed while it was written to is not made again; the task is answered as gone.
 */
public final class Talking {

    /** What saying and telling reach outside themselves: the mailboxes, peers and the wake. */
    interface Parts {

        /**
         * Returns a task's mailbox, whether or not it exists.
         *
         * @param container The task.
         * @return Its mailbox.
         */
        Mailbox mailbox(String container);

        /**
         * Returns the task's project's peers.
         *
         * @param container The task.
         * @return Its peers and conversations.
         */
        org.fuin.porelo.core.project.Mail peersOf(String container);

        /**
         * Writes one message to a peer.
         *
         * @param mailbox The task's mailbox.
         * @param peer Who it is for.
         * @param kind What kind of message.
         * @param contextId The conversation, or {@code null} for a new one.
         * @param text What it says.
         * @return The file name written.
         * @throws IOException Writing failed.
         */
        String say(
                Mailbox mailbox, String peer, String kind, @Nullable String contextId, String text)
                throws IOException;

        /**
         * Writes one note from the person into the task's inbox.
         *
         * @param mailbox The task's mailbox.
         * @param text What the person said.
         * @return The file name written.
         * @throws IOException Writing failed.
         */
        String tell(Mailbox mailbox, String text) throws IOException;

        /**
         * Tells the task's agent at rest that a word waits.
         *
         * @param mailbox The task's mailbox.
         * @param container The task.
         * @return Whether it was woken.
         */
        boolean wake(Mailbox mailbox, String container);
    }

    /** What saying answered. */
    public sealed interface Said permits Gone, NoSuchPeer, Written {}

    /** What telling answered. */
    public sealed interface Told permits Gone, Delivered {}

    /**
     * The task has no mailbox, or it was removed while it was written to.
     *
     * @param container The task.
     */
    public record Gone(String container) implements Said, Told {}

    /**
     * Nothing would carry the message: the project has no such peer and no conversation.
     *
     * @param peer Who it was for.
     * @param detail Why, in words.
     */
    public record NoSuchPeer(String peer, String detail) implements Said {}

    /**
     * Written into the task's outbox; the next pass puts it through the filter.
     *
     * @param message The file name written.
     */
    public record Written(String message) implements Said {}

    /**
     * In the task's inbox.
     *
     * @param message The file name written.
     * @param woken Whether its agent at rest was told it is there.
     */
    public record Delivered(String message, boolean woken) implements Told {}

    private final Parts parts;

    Talking(final Parts parts) {
        this.parts = Objects.requireNonNull(parts, "parts");
    }

    /**
     * Returns the service over this machine's mailboxes.
     *
     * @param context This machine.
     * @return The service.
     */
    public static Talking of(final PoreloContext context) {
        return new Talking(
                new Parts() {
                    @Override
                    public Mailbox mailbox(final String container) {
                        return new Mailbox(context.paths().messaging().mailbox(container));
                    }

                    @Override
                    public org.fuin.porelo.core.project.Mail peersOf(final String container) {
                        return MessageRelease.peersOf(context, container);
                    }

                    @Override
                    public String say(
                            final Mailbox mailbox,
                            final String peer,
                            final String kind,
                            final @Nullable String contextId,
                            final String text)
                            throws IOException {
                        return new MessageSay().write(mailbox, peer, kind, contextId, text);
                    }

                    @Override
                    public String tell(final Mailbox mailbox, final String text)
                            throws IOException {
                        return new PersonNote().tell(mailbox, text, null);
                    }

                    @Override
                    public boolean wake(final Mailbox mailbox, final String container) {
                        return new AgentWake(context).announce(mailbox, container, null);
                    }
                });
    }

    /**
     * Returns whether a task has a mailbox to say or tell anything to.
     *
     * @param container The task.
     * @return Whether it has one.
     */
    public boolean reachable(final String container) {
        return parts.mailbox(container).exists();
    }

    /**
     * Writes a message to one of the task's peers.
     *
     * @param container The task.
     * @param peer Who it is for.
     * @param kind What kind of message.
     * @param contextId The conversation, or {@code null} for a new one.
     * @param text What it says.
     * @return What it answered.
     * @throws IOException Writing failed for another reason than the mailbox going.
     */
    public Said say(
            final String container,
            final String peer,
            final String kind,
            final @Nullable String contextId,
            final String text)
            throws IOException {
        final Mailbox mailbox = parts.mailbox(container);
        if (!mailbox.exists()) {
            return new Gone(container);
        }
        final String refused = MessageSay.refusal(parts.peersOf(container), peer);
        if (refused != null) {
            return new NoSuchPeer(peer, refused);
        }
        try {
            return new Written(parts.say(mailbox, peer, kind, contextId, text));
        } catch (final NoSuchFileException ex) {
            if (!mailbox.gone()) {
                throw ex;
            }
            // Removed since it was looked at: its mailbox is not made again for the message.
            return new Gone(container);
        }
    }

    /**
     * Writes a person's note into the task's inbox and tells its agent at rest it is there.
     *
     * @param container The task.
     * @param text What the person said.
     * @return What it answered.
     * @throws IOException Writing failed for another reason than the mailbox going.
     */
    public Told tell(final String container, final String text) throws IOException {
        final Mailbox mailbox = parts.mailbox(container);
        if (!mailbox.exists()) {
            return new Gone(container);
        }
        final String told;
        try {
            told = parts.tell(mailbox, text);
        } catch (final NoSuchFileException ex) {
            if (!mailbox.gone()) {
                throw ex;
            }
            // Removed since it was looked at: its mailbox is not made again for the note.
            return new Gone(container);
        }
        // A person's word to this one task: its agent at rest is told it is there.
        return new Delivered(told, parts.wake(mailbox, container));
    }
}
