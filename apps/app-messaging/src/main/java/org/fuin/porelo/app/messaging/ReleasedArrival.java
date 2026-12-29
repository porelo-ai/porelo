package org.fuin.porelo.app.messaging;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HexFormat;
import org.fuin.porelo.app.mailbox.Mailbox;

/**
 * A person's release of an arrival the filter had stopped, kept for exactly the bytes they
 * released.
 *
 * <p>It lies in the record's folder and never in {@code inbound}, which transports and other tasks
 * write to: a sender could otherwise release its own message.
 */
final class ReleasedArrival {

    private ReleasedArrival() {}

    private static Path marker(final Mailbox mailbox, final String name) {
        return mailbox.record().resolve(name + ".let-in");
    }

    /** Keeps that a person released this message. */
    static void keep(final Mailbox mailbox, final String name, final byte[] message)
            throws IOException {
        mailbox.ensure(mailbox.record());
        Files.writeString(marker(mailbox, name), digest(message), StandardCharsets.UTF_8);
    }

    /** Returns whether a person released a message of this name, whatever it holds. */
    static boolean any(final Mailbox mailbox, final String name) {
        return Files.isRegularFile(marker(mailbox, name));
    }

    /** Returns whether a person released exactly this message. */
    static boolean holds(final Mailbox mailbox, final String name, final byte[] message)
            throws IOException {
        return any(mailbox, name)
                && digest(message)
                        .equals(Files.readString(marker(mailbox, name), StandardCharsets.UTF_8));
    }

    /** Ends a release: it counts for one arrival. */
    static void forget(final Mailbox mailbox, final String name) throws IOException {
        Files.deleteIfExists(marker(mailbox, name));
    }

    private static String digest(final byte[] message) {
        try {
            return HexFormat.of()
                    .formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(message));
        } catch (final java.security.NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is missing", ex);
        }
    }
}
