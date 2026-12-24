package org.fuin.porelo.wire.adapter;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.fuin.porelo.contracts.adapter.adapter.AdapterRoutes;
import org.fuin.porelo.contracts.adapter.adapter.DescribeAnswer;
import org.fuin.porelo.contracts.adapter.adapter.DescribeRequest;
import org.fuin.porelo.contracts.adapter.adapter.Operation;
import org.fuin.porelo.contracts.http.Allowed;
import org.fuin.porelo.contracts.http.CallFailedException;
import org.fuin.porelo.contracts.http.ClientTracer;
import org.fuin.porelo.contracts.http.ContractRoutes;
import org.fuin.porelo.contracts.http.Guard;
import org.fuin.porelo.contracts.http.HttpClient;
import org.fuin.porelo.contracts.http.HttpServer;
import org.fuin.porelo.contracts.http.Limits;
import org.fuin.porelo.wire.SocketContext;
import org.jspecify.annotations.Nullable;

/**
 * How Porelo and an adapter speak over the adapter's socket, the same for every kind of adapter: a
 * request, an answer and one event of a stream are each at most {@link #LARGEST} bytes, and only
 * the account the adapter runs as is answered.
 */
public final class AdapterHttp {

    /** The most bytes of a request's body, of an answer and of one event of a stream: 4 MiB. */
    public static final int LARGEST = 4 * 1024 * 1024;

    private AdapterHttp() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Returns a client of an adapter, which connects at its first call.
     *
     * @param socket The adapter's socket.
     * @param connectWithin How long a connection may take.
     * @return The client.
     */
    public static HttpClient client(final Path socket, final Duration connectWithin) {
        return client(new HttpClient.Settings(socket, connectWithin, null), null);
    }

    /**
     * Returns a client of an adapter whose every call is traced, which connects at its first call.
     *
     * @param settings How it connects.
     * @param tracer Asked at each call; {@code null} for none.
     * @return The client.
     */
    public static HttpClient client(
            final HttpClient.Settings settings, final @Nullable ClientTracer tracer) {
        return tracer == null ? HttpClient.of(settings) : HttpClient.of(settings, tracer);
    }

    /**
     * Asks an adapter what it is, and refuses a describe out of shape as the {@code describe}
     * mode's is refused: by the member's name, and one in the older form by its contract and both
     * versions.
     *
     * @param http The client.
     * @param executable The adapter's program, as a refusal names it until its name is read.
     * @param limits The call's limits.
     * @return The description, not yet checked against a contract.
     * @throws CallFailedException If no whole answer came.
     * @throws AdapterRefused If the answer is out of shape.
     */
    public static AdapterDescription describe(
            final HttpClient http, final String executable, final Limits limits)
            throws CallFailedException {
        final AtomicReference<@Nullable Object> document = new AtomicReference<>();
        try {
            return AdapterRecords.description(
                    http.call(
                                    Operation.DESCRIBE,
                                    new DescribeRequest(),
                                    sent -> {
                                        document.set(sent);
                                        return DescribeAnswer.read(sent);
                                    },
                                    limits)
                            .value(),
                    executable);
        } catch (CallFailedException ex) {
            if (document.get() instanceof Map<?, ?> sent) {
                return AdapterDescription.parse(sent, executable);
            }
            throw ex;
        }
    }

    /**
     * Returns the limits of a call answered once.
     *
     * @param whole How long the answer may take.
     * @return The limits.
     */
    public static Limits within(final Duration whole) {
        return new Limits(null, whole, null, LARGEST);
    }

    /**
     * Returns the limits of a stream that may rightly be quiet: the size of one event alone.
     *
     * @return The limits.
     */
    public static Limits stream() {
        return new Limits(null, null, null, LARGEST);
    }

    /**
     * Returns the settings of an adapter's server: it describes the adapter and serves the
     * contracts.
     *
     * @param socket Where the socket is created.
     * @param description What the adapter describes, checked.
     * @param contracts The contracts it serves beside its describe.
     * @return The settings.
     */
    public static HttpServer.Settings serving(
            final Path socket,
            final AdapterDescription description,
            final List<ContractRoutes> contracts) {
        final List<ContractRoutes> routes = new ArrayList<>();
        routes.add(
                AdapterRoutes.of(
                        call -> AdapterRecords.answer(description),
                        operation -> Allowed.OWNER,
                        Guard.none()));
        routes.addAll(contracts);
        final HttpServer.Settings usual = HttpServer.Settings.of(socket, routes);
        return new HttpServer.Settings(
                socket,
                routes,
                usual.callers(),
                SocketContext::openUnixSocket,
                usual.description(),
                LARGEST,
                LARGEST,
                usual.log());
    }
}
