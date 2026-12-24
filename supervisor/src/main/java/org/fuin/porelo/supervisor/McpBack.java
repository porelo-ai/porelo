package org.fuin.porelo.supervisor;

import java.io.IOException;
import java.util.concurrent.Semaphore;
import org.jspecify.annotations.Nullable;

/**
 * Sends an MCP server the gateway's own answer to a request it made in an answer or a stream, as a
 * request of its own beside that stream. One that does not arrive is a line in the journal and is
 * not tried again.
 */
final class McpBack {

    /** Most answers on their way at once, so a server cannot have the gateway send without end. */
    static final int AT_ONCE = 8;

    /** Posts a message to the server the stream comes from. */
    @FunctionalInterface
    interface Posting {

        /**
         * Posts it.
         *
         * @param message The message.
         * @return The server's status.
         * @throws IOException If the server cannot be reached or does not answer in time.
         * @throws InterruptedException If interrupted while waiting.
         */
        int post(byte[] message) throws IOException, InterruptedException;
    }

    private final Posting posting;

    private final @Nullable String server;

    private final @Nullable McpJournal journal;

    private final Semaphore free;

    /**
     * Creates the way back.
     *
     * @param posting What posts.
     * @param server The server's name.
     * @param journal The task's journal.
     * @param free The places for answers on their way, shared by all streams of the server.
     */
    McpBack(
            final Posting posting,
            final @Nullable String server,
            final @Nullable McpJournal journal,
            final Semaphore free) {
        this.free = free;
        this.posting = posting;
        this.server = server;
        this.journal = journal;
    }

    /**
     * Sends an answer without holding up the stream, whose server may wait for it.
     *
     * @param message The answer.
     * @param method The method it answers, as the journal may hold it.
     */
    void send(final byte[] message, final String method) {
        if (!free.tryAcquire()) {
            undelivered(method, null);
            return;
        }
        Thread.ofVirtual()
                .start(
                        () -> {
                            try {
                                post(message, method);
                            } finally {
                                free.release();
                            }
                        });
    }

    private void post(final byte[] message, final String method) {
        try {
            final int status = posting.post(message);
            if (status < 200 || status > 299) {
                undelivered(method, status);
            }
        } catch (final IOException ex) {
            undelivered(method, null);
        } catch (final InterruptedException ex) {
            Thread.currentThread().interrupt();
            undelivered(method, null);
        }
    }

    private void undelivered(final String method, final @Nullable Integer status) {
        if (journal != null && server != null) {
            journal.undelivered(server, method, status);
        }
    }
}
