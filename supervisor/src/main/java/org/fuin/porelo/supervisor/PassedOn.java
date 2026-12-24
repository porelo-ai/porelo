package org.fuin.porelo.supervisor;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import org.fuin.porelo.forge.http.Before;
import org.fuin.porelo.forge.http.Http;
import org.fuin.porelo.forge.http.HttpObserver;
import org.fuin.porelo.forge.http.Observed;
import org.fuin.porelo.forge.http.Route;
import org.fuin.porelo.forge.http.Sent;
import org.jspecify.annotations.Nullable;

/**
 * One request a broker passes on for a task, as the trace has it: from its send to the end of its
 * answer, however long that streams.
 *
 * <p>The task chooses its request's method, path and query, so none of them is told as it came: the
 * observer hears the destination's name, a method HTTP itself has, and that there was a path.
 */
final class PassedOn implements AutoCloseable {

    private static final String TEMPLATE = "/{path}";

    /** The methods told as they are; a task may write anything else there, a secret included. */
    private static final Set<String> METHODS =
            Set.of(
                    "GET", "HEAD", "POST", "PUT", "DELETE", "CONNECT", "OPTIONS", "TRACE", "PATCH",
                    "QUERY");

    /** Told for every other method; a trace shows it as {@code _OTHER}. */
    private static final String OTHER = "OTHER";

    private final HttpObserver observer;

    private final Route route;

    /** Ends what is open of the request: its observation, and the answer's body with it. */
    private @Nullable Runnable end;

    private boolean closed;

    private volatile @Nullable String broken;

    /**
     * Constructor.
     *
     * @param observer What is told of the request.
     * @param destination The destination's name, never its address.
     * @param method The task's method.
     */
    PassedOn(final HttpObserver observer, final String destination, final String method) {
        this.observer =
                observer == HttpObserver.NONE
                        ? observer
                        : (asked, host, port) -> new Ending(observer.begin(asked, host, port));
        this.route = new Route(destination, METHODS.contains(method) ? method : OTHER, TEMPLATE);
    }

    /**
     * Sends the request to a host.
     *
     * @param client What sends it.
     * @param request The request.
     * @return The answer, its body still to be read.
     * @throws IOException If the host cannot be reached or the exchange fails.
     * @throws InterruptedException If interrupted while waiting.
     */
    HttpResponse<InputStream> send(final HttpClient client, final HttpRequest request)
            throws IOException, InterruptedException {
        final Sent<InputStream> sent =
                new Http(client, observer)
                        .send(
                                route,
                                HttpRequest.newBuilder(request, (name, value) -> true),
                                HttpResponse.BodyHandlers.ofInputStream());
        endsWith(sent::close, sent.response().body());
        return sent.response();
    }

    /**
     * Sends the request over a socket on this host, as {@link UnixHttp#send(Path, HttpRequest,
     * byte[], Duration)} does.
     */
    HttpResponse<InputStream> send(
            final Path socket, final HttpRequest request, final byte[] body, final Duration idle)
            throws IOException {
        final Local local = new Local();
        return local.answered(
                () -> {
                    local.sent.set(body.length);
                    return UnixHttp.send(socket, local.traced(request), body, idle);
                });
    }

    /**
     * Sends the request over a socket on this host, as {@link UnixHttp#send(Path, HttpRequest,
     * InputStream, long, Duration)} does.
     */
    HttpResponse<InputStream> send(
            final Path socket,
            final HttpRequest request,
            final InputStream body,
            final long length,
            final Duration idle)
            throws IOException {
        final Local local = new Local();
        return local.answered(
                () ->
                        UnixHttp.send(
                                socket,
                                local.traced(request),
                                new Counted(body, local.sent::addAndGet, failure -> {}),
                                length,
                                idle));
    }

    /**
     * Says that the answer did not reach the task whole, such as when the task went away.
     *
     * @param error What broke it off, as the trace has it: a fixed word or an exception's class.
     */
    void brokenOff(final String error) {
        broken = error;
    }

    /**
     * Ends the observation and closes the answer's body, whether it was read to its end or not. A
     * second time it does nothing, so the broker may close it while the task's thread still does.
     */
    @Override
    public void close() {
        final Runnable open;
        synchronized (this) {
            closed = true;
            open = end;
            end = null;
        }
        if (open != null) {
            open.run();
        }
    }

    private void endsWith(final Runnable observed, final InputStream body) {
        final Runnable whole =
                () -> {
                    try {
                        observed.run();
                    } finally {
                        shut(body);
                    }
                };
        synchronized (this) {
            if (!closed) {
                end = whole;
                return;
            }
        }
        whole.run();
    }

    private static void shut(final InputStream body) {
        try {
            body.close();
        } catch (IOException ex) {
            // Its connection is over either way, and nobody reads on.
        }
    }

    /** A send over a socket, which the block's own client cannot do and so cannot observe. */
    private final class Local {

        /** The socket has no address, so the destination's name stands for the host. */
        private final Observed observed = Http.observe(observer, route, route.target(), -1);

        private final AtomicLong sent = new AtomicLong();

        private final AtomicLong received = new AtomicLong();

        private final AtomicBoolean over = new AtomicBoolean();

        private Local() {
            // From the start: a broker that closes does not wait for the answer.
            endsWith(this::close, InputStream.nullInputStream());
        }

        HttpRequest traced(final HttpRequest request) {
            final HttpRequest.Builder copy = HttpRequest.newBuilder(request, (name, value) -> true);
            observed.headers().forEach(copy::setHeader);
            return copy.build();
        }

        HttpResponse<InputStream> answered(final Sending sending) throws IOException {
            try {
                final HttpResponse<InputStream> answer = sending.send();
                observed.answered(answer.statusCode(), answer.headers());
                observed.sent(sent.get());
                endsWith(this::close, answer.body());
                return new UnixHttp.Answer(
                        answer.statusCode(),
                        answer.request(),
                        answer.headers(),
                        new Counted(answer.body(), received::addAndGet, this::failed));
            } catch (IOException | RuntimeException ex) {
                if (over.compareAndSet(false, true)) {
                    observed.sent(sent.get());
                    observed.failed(ex.getClass().getSimpleName());
                    observed.close();
                }
                throw ex;
            }
        }

        private void failed(final IOException failure) {
            observed.ended(received.get());
            observed.failed(failure.getClass().getSimpleName());
        }

        private void close() {
            if (over.compareAndSet(false, true)) {
                observed.ended(received.get());
                observed.close();
            }
        }
    }

    @FunctionalInterface
    private interface Sending {
        HttpResponse<InputStream> send() throws IOException;
    }

    /** A body whose bytes are counted as they are read. */
    private static final class Counted extends FilterInputStream {

        private final java.util.function.IntConsumer count;

        private final java.util.function.Consumer<IOException> failed;

        Counted(
                final InputStream body,
                final java.util.function.IntConsumer count,
                final java.util.function.Consumer<IOException> failed) {
            super(body);
            this.count = count;
            this.failed = failed;
        }

        @Override
        public int read() throws IOException {
            final byte[] one = new byte[1];
            return read(one, 0, 1) < 0 ? -1 : one[0] & 0xff;
        }

        @Override
        public int read(final byte[] buffer, final int offset, final int length)
                throws IOException {
            try {
                final int read = super.read(buffer, offset, length);
                count.accept(Math.max(0, read));
                return read;
            } catch (IOException ex) {
                failed.accept(ex);
                throw ex;
            }
        }
    }

    /**
     * Tells of an answer that broke off on the task's side as failed. The block sees only the
     * destination's side, where the answer was whole or merely read no further.
     */
    private final class Ending implements Observed {

        private final Observed observed;

        private volatile boolean failed;

        Ending(final Observed observed) {
            this.observed = observed;
        }

        @Override
        public Map<String, String> headers() {
            return observed.headers();
        }

        @Override
        public void before(final Before before) {
            observed.before(before);
        }

        @Override
        public void sent(final long bytes) {
            observed.sent(bytes);
        }

        @Override
        public void answered(final int status, final HttpHeaders headers) {
            observed.answered(status, headers);
        }

        @Override
        public void ended(final long bytes) {
            observed.ended(bytes);
        }

        @Override
        public void failed(final String errorType) {
            failed = true;
            observed.failed(errorType);
        }

        @Override
        public void detail(final String key, final String value) {
            observed.detail(key, value);
        }

        @Override
        public void detail(final String key, final long value) {
            observed.detail(key, value);
        }

        @Override
        public void close() {
            final String brokenOff = broken;
            try {
                if (brokenOff != null && !failed) {
                    observed.failed(brokenOff);
                }
            } finally {
                observed.close();
            }
        }
    }
}
