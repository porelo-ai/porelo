package org.fuin.porelo.acceptance;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.fuin.porelo.contracts.base.Contract;
import org.fuin.porelo.contracts.base.Function;
import org.fuin.porelo.contracts.base.Reading;
import org.fuin.porelo.contracts.base.WireRecord;
import org.fuin.porelo.contracts.http.Allowed;
import org.fuin.porelo.contracts.http.ContractOperation;
import org.fuin.porelo.contracts.http.Guard;
import org.fuin.porelo.contracts.http.Handler;
import org.fuin.porelo.contracts.http.HttpServer;
import org.fuin.porelo.contracts.http.OperationRoutes;
import org.jspecify.annotations.Nullable;

/** The contracts' HTTP server on a unix socket, with one call answered by the test's handler. */
public final class AnsweringServer implements AutoCloseable {

    private final HttpServer server;

    /**
     * Starts it.
     *
     * @param socket Where it listens.
     * @param handler What answers {@code Stub/Call}.
     * @throws IOException If the socket cannot be made.
     */
    public AnsweringServer(final Path socket, final Handler handler) throws IOException {
        final Contract contract =
                new Contract(
                        "answers",
                        "Stub",
                        1,
                        0,
                        List.of(new Function("Stub", true, 0, List.of("Call"))));
        server =
                HttpServer.bind(
                        HttpServer.Settings.of(
                                socket,
                                List.of(
                                        OperationRoutes.of(
                                                contract,
                                                Operation.class,
                                                operation -> Allowed.OWNER,
                                                Guard.none(),
                                                operation ->
                                                        OperationRoutes.Binding.of(
                                                                AnsweringServer::read, handler)))));
        Thread.ofVirtual().start(server);
    }

    /** Reads any object as a record of its members. */
    public static Reading<Document> read(final @Nullable Object given) {
        if (!(given instanceof Map<?, ?> members)) {
            throw new IllegalArgumentException("no object: " + given);
        }
        final Map<String, @Nullable Object> document = new java.util.LinkedHashMap<>();
        members.forEach((name, value) -> document.put(String.valueOf(name), value));
        return new Reading<>(new Document(document), List.of(), List.of(), List.of());
    }

    @Override
    public void close() {
        server.close();
    }

    /** A request or an answer whose members the test names. */
    public record Document(Map<String, @Nullable Object> toDocument) implements WireRecord {}

    /** The one call. */
    public enum Operation implements ContractOperation {
        /** {@code Stub/Call}. */
        CALL;

        @Override
        public String contract() {
            return "Stub";
        }

        @Override
        public String call() {
            return "Call";
        }

        @Override
        public String function() {
            return "Stub";
        }

        @Override
        public boolean streams() {
            return true;
        }

        @Override
        public Set<String> members() {
            return Set.of();
        }
    }
}
