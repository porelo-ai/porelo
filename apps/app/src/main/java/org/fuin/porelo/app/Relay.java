package org.fuin.porelo.app;

import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.io.PrintWriter;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.ClosedChannelException;
import java.nio.channels.SocketChannel;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import org.fuin.porelo.core.process.OutputWatch;

/**
 * Carries bytes between this process's standard input and output and a service's socket, for ssh.
 *
 * <p>It ends when the service ends or when nobody reads the output any more, never for silence: a
 * stream may be silent for minutes.
 */
final class Relay {

    /** Enough for a whole answer in one read, and small enough not to matter if it is not. */
    private static final int BUFFER = 64 * 1024;

    /** How long the last send may take to end once the service has. */
    private static final long SENT_WITHIN_MILLIS = 1000;

    private Relay() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Copies bytes both ways: the input's end half-closes the socket, so a service waiting for the
     * rest of a request sees its end, and the service's end ends the relay. A failure on either way
     * ends it too, as a failure: a request cut short is not a request ended.
     *
     * @param channel The connection to the service, closed when the output has no reader left.
     * @param in What goes to the service.
     * @param out Where the service's bytes go; only this process's own standard output is watched.
     * @param err Where it is said that the output cannot be watched.
     * @throws IOException If a way failed or nobody reads the output any more.
     */
    static void carry(
            final SocketChannel channel,
            final InputStream in,
            final OutputStream out,
            final PrintWriter err)
            throws IOException {
        if (out != System.out) {
            copy(channel, in, out);
            return;
        }
        final AtomicBoolean unread = new AtomicBoolean();
        final OutputWatch watch =
                OutputWatch.start(
                        () -> {
                            unread.set(true);
                            close(channel);
                        },
                        why -> {
                            err.println(
                                    "porelo: standard output cannot be watched, so this may go on"
                                            + " after its client is gone: "
                                            + why);
                            err.flush();
                        });
        try {
            copy(channel, in, out);
        } catch (final ClosedChannelException ex) {
            if (unread.get()) throw new IOException("nobody reads standard output any more", ex);
            throw ex;
        } finally {
            watch.close();
        }
    }

    private static void close(final SocketChannel channel) {
        try {
            channel.close();
        } catch (final IOException ex) {
            // Its reader finds it closed either way.
        }
    }

    private static void copy(
            final SocketChannel channel, final InputStream in, final OutputStream out)
            throws IOException {
        final OutputStream toService = Channels.newOutputStream(channel);
        final AtomicReference<String> failed = new AtomicReference<>();
        final ReentrantLock sending = new ReentrantLock();
        final Thread requests =
                Thread.ofVirtual().start(() -> send(channel, in, toService, sending, failed));
        try {
            final ByteBuffer buffer = ByteBuffer.allocate(BUFFER);
            while (channel.read(buffer) >= 0) {
                buffer.flip();
                try {
                    out.write(
                            buffer.array(),
                            buffer.arrayOffset() + buffer.position(),
                            buffer.remaining());
                    // Every read: a page held back is indistinguishable from a service that
                    // stopped.
                    out.flush();
                } catch (final IOException ex) {
                    throw new IOException("writing standard output failed: " + ex.getMessage(), ex);
                }
                // System.out keeps its failures to itself.
                if (out instanceof PrintStream print && print.checkError()) {
                    throw new IOException("writing standard output failed");
                }
                buffer.clear();
            }
            // One under way as the service ended says a moment later whether it failed.
            if (sending.tryLock(SENT_WITHIN_MILLIS, TimeUnit.MILLISECONDS)) sending.unlock();
            final String failure = failed.get();
            if (failure != null) {
                throw new IOException(failure);
            }
        } catch (final InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("called off");
        } finally {
            requests.interrupt();
        }
    }

    /**
     * Sends the input to the service until its end, and keeps a failure. A request that broke off
     * ends the service's way too, so the relay does not wait for an answer to it.
     */
    private static void send(
            final SocketChannel channel,
            final InputStream in,
            final OutputStream toService,
            final ReentrantLock sending,
            final AtomicReference<String> failed) {
        final byte[] bytes = new byte[BUFFER];
        try {
            while (true) {
                final int count;
                try {
                    count = in.read(bytes);
                } catch (final IOException ex) {
                    failed.set("reading standard input failed: " + ex.getMessage());
                    // Unblocks the relay's read, which then finds the failure.
                    channel.shutdownInput();
                    return;
                }
                if (count < 0) {
                    return;
                }
                sending.lock();
                try {
                    toService.write(bytes, 0, count);
                } catch (final IOException ex) {
                    // What the service had answered before is still read to its end.
                    failed.set("sending to the service failed: " + ex.getMessage());
                    return;
                } finally {
                    sending.unlock();
                }
            }
        } catch (final IOException ex) {
            // Already closed.
        } finally {
            try {
                channel.shutdownOutput();
            } catch (final IOException ex) {
                // Already closed.
            }
        }
    }
}
