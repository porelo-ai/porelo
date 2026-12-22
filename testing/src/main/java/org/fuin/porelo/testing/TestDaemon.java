package org.fuin.porelo.testing;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.contracts.base.WireRecord;
import org.fuin.porelo.contracts.http.Answers;
import org.fuin.porelo.contracts.http.Call;
import org.fuin.porelo.contracts.http.ContractRoutes;
import org.fuin.porelo.contracts.http.HttpServer;
import org.jspecify.annotations.Nullable;

/** A daemon a test answers for itself, over a real socket. */
public final class TestDaemon implements AutoCloseable {

    private final HttpServer server;

    private TestDaemon(final HttpServer server) {
        this.server = server;
    }

    /** Answers one call as the test says. */
    @FunctionalInterface
    public interface Answering {

        /**
         * Answers a call.
         *
         * @param call The call.
         * @param answers Takes a stream's answers; {@code null} for a call answered once.
         * @return The one answer; {@code null} after a stream.
         * @throws IOException If the caller is gone.
         */
        @Nullable WireRecord answer(Call<?> call, @Nullable Answers<WireRecord> answers)
                throws IOException;
    }

    /**
     * Makes a contract's server of the calls a test expects.
     *
     * @param <S> The contract's server.
     * @param contract Its interface.
     * @param calls Each call's method by its name, with what answers it; any other fails.
     * @return The server.
     */
    public static <S> S answering(final Class<S> contract, final Map<String, Answering> calls) {
        return contract.cast(
                Proxy.newProxyInstance(
                        contract.getClassLoader(),
                        new Class<?>[] {contract},
                        (proxy, method, arguments) -> {
                            final Answering answering = calls.get(method.getName());
                            if (answering == null) {
                                throw new AssertionError(method.getName() + " was not expected");
                            }
                            return answering.answer((Call<?>) arguments[0], answers(arguments));
                        }));
    }

    @SuppressWarnings("unchecked")
    private static @Nullable Answers<WireRecord> answers(final Object[] arguments) {
        return arguments.length == 2 ? (Answers<WireRecord>) arguments[1] : null;
    }

    /**
     * Serves contracts at a socket until closed.
     *
     * @param socket Where.
     * @param routes The contracts.
     * @return The daemon, serving.
     * @throws IOException If the socket cannot be made.
     */
    public static TestDaemon serving(final Path socket, final ContractRoutes... routes)
            throws IOException {
        final HttpServer server = HttpServer.bind(HttpServer.Settings.of(socket, List.of(routes)));
        Thread.ofVirtual().start(server);
        return new TestDaemon(server);
    }

    @Override
    public void close() {
        server.close();
    }
}
