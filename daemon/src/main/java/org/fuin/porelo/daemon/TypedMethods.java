package org.fuin.porelo.daemon;

import java.io.IOException;
import java.util.Map;
import java.util.function.Function;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.wire.varlink.Allowed;
import org.fuin.porelo.wire.varlink.Caller;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.fuin.porelo.wire.varlink.VarlinkServer;
import org.jspecify.annotations.Nullable;

/**
 * Registers a daemon method that reads its call as a request record: the record's reading runs
 * first, and the handler gets the record, never the call's map.
 *
 * <p>A request the record cannot read ({@link BadRequest}) is answered with {@code
 * org.varlink.service.InvalidParameter} naming the field, before the handler runs.
 */
final class TypedMethods {

    /** The error a request that cannot be read is answered with. */
    static final String INVALID_PARAMETER = "org.varlink.service.InvalidParameter";

    private TypedMethods() {}

    /**
     * Handles one call, given its request already read.
     *
     * @param <R> The request record.
     */
    @FunctionalInterface
    interface Handler<R extends Record> {

        /**
         * Runs the method.
         *
         * @param caller Who makes the call, as the server established it.
         * @param request The call's fields, read.
         * @param replies Where to send replies.
         * @throws IOException If a reply cannot be sent.
         */
        void call(Caller caller, R request, VarlinkServer.Replies replies) throws IOException;
    }

    /**
     * A contract method and the record its call is read as.
     *
     * @param <R> The request record.
     * @param method The method's name in the contract.
     * @param type The record.
     * @param reader The record's reading, the only code that reads a field by name.
     */
    record RequestType<R extends Record>(
            String method, Class<R> type, Function<Map<String, Object>, R> reader) {}

    /**
     * Registers a method that reads its call as the type's record.
     *
     * @param <R> The request record.
     * @param server Where.
     * @param type The method and its record.
     * @param allowed Which callers it answers.
     * @param handler What it does with the record.
     */
    static <R extends Record> void register(
            final VarlinkServer server,
            final RequestType<R> type,
            final Allowed allowed,
            final Handler<R> handler) {
        server.method(type.method(), allowed, new Typed<>(type, handler));
    }

    /**
     * Registers a method that reads its call as the type's record and ends with its caller, as
     * {@link VarlinkServer#methodEndingWithItsCaller} does.
     *
     * @param <R> The request record.
     * @param server Where.
     * @param type The method and its record.
     * @param allowed Which callers it answers.
     * @param handler What it does with the record.
     */
    static <R extends Record> void registerEndingWithItsCaller(
            final VarlinkServer server,
            final RequestType<R> type,
            final Allowed allowed,
            final Handler<R> handler) {
        server.methodEndingWithItsCaller(type.method(), allowed, new Typed<>(type, handler));
    }

    /**
     * A method registered as its record: it reads the call and hands the record to its handler, and
     * a guard that settles a call itself hands the handler a record of its own making.
     *
     * @param <R> The request record.
     * @param type The method and its record.
     * @param handler What it does with the record.
     */
    record Typed<R extends Record>(RequestType<R> type, Handler<R> handler)
            implements Registered<R> {

        @Override
        public void call(
                final Caller caller,
                final Map<String, Object> parameters,
                final VarlinkServer.Replies replies)
                throws IOException {
            handler.call(caller, read(type, parameters), replies);
        }

        @Override
        public Decoded<R> decode(final Map<String, Object> parameters) {
            try {
                return new Decoded<>(type.reader().apply(parameters), null, parameters.keySet());
            } catch (final BadRequest bad) {
                return new Decoded<>(null, bad, parameters.keySet());
            }
        }

        @Override
        public void handle(
                final Caller caller, final Decoded<R> call, final VarlinkServer.Replies replies)
                throws IOException {
            if (call.bad() != null) {
                throw invalid(call.bad());
            }
            handler.call(caller, call.read(), replies);
        }

        /**
         * Runs the method on a request already read.
         *
         * @param caller Who makes the call.
         * @param request The request, of this method's record.
         * @param replies Where to send replies.
         * @throws IOException If a reply cannot be sent.
         * @throws ClassCastException For a request of another record.
         */
        void handleRead(
                final Caller caller, final Record request, final VarlinkServer.Replies replies)
                throws IOException {
            handler.call(caller, type.type().cast(request), replies);
        }
    }

    /**
     * Returns the handler a method was registered with as its record.
     *
     * @param <R> The request record.
     * @param method The method as registered.
     * @param type The method and its record.
     * @return Its handler, which takes a record made elsewhere.
     * @throws IllegalStateException When the method was not registered as that record.
     */
    static <R extends Record> Handler<R> handler(
            final VarlinkServer.Method method, final RequestType<R> type) {
        if (!(method instanceof Typed<?> typed) || !typed.type().equals(type)) {
            throw new IllegalStateException(type.method() + " is not registered as its record");
        }
        return (caller, request, replies) -> typed.handleRead(caller, request, replies);
    }

    /**
     * Handles one call whose malformed field is judged only after the method's own first checks.
     *
     * @param <R> The request record.
     */
    @FunctionalInterface
    interface DeferringHandler<R extends Record> {

        /**
         * Runs the method.
         *
         * @param caller Who makes the call, as the server established it.
         * @param request The call's fields, read leniently.
         * @param malformed The call's first malformed field, raised where the method judges it.
         * @param replies Where to send replies.
         * @throws IOException If a reply cannot be sent.
         */
        void call(Caller caller, R request, Malformed malformed, VarlinkServer.Replies replies)
                throws IOException;
    }

    /**
     * The first malformed field of a call, or none, held until the method judges its fields.
     *
     * @param bad The field, or {@code null} when every field could be read.
     */
    record Malformed(@Nullable BadRequest bad) {

        /**
         * Refuses the call when one of its fields is malformed, as the method does at this point.
         *
         * @throws VarlinkException {@code InvalidParameter} naming the field.
         */
        void raise() {
            if (bad != null) {
                throw invalid(bad);
            }
        }

        /**
         * Whether a field of the call is malformed, for a method that answers a malformed field
         * with a refusal of its own contract rather than {@code InvalidParameter}.
         *
         * @return {@code true} when one is.
         */
        boolean present() {
            return bad != null;
        }
    }

    /**
     * Registers a method that answers some refusals of its own before it judges a malformed field:
     * the record reads every field leniently, and the record's own check names the first malformed
     * one, which the handler raises at the point where the method judges its fields.
     *
     * @param <R> The request record.
     * @param server Where.
     * @param type The method and its record, whose reader never refuses.
     * @param malformed The record's check, naming the first malformed field or {@code null}.
     * @param allowed Which callers it answers.
     * @param handler What it does with the record.
     */
    static <R extends Record> void registerDeferring(
            final VarlinkServer server,
            final RequestType<R> type,
            final Function<Map<String, Object>, @Nullable BadRequest> malformed,
            final Allowed allowed,
            final DeferringHandler<R> handler) {
        server.method(type.method(), allowed, new Deferred<>(type, malformed, handler));
    }

    /**
     * A method registered as its record whose malformed field the handler raises where it judges
     * it: its reading never refuses, and its check is run beside it.
     *
     * @param <R> The request record.
     * @param type The method and its record, whose reader never refuses.
     * @param malformed The record's check, naming the first malformed field or {@code null}.
     * @param handler What it does with the record.
     */
    record Deferred<R extends Record>(
            RequestType<R> type,
            Function<Map<String, Object>, @Nullable BadRequest> malformed,
            DeferringHandler<R> handler)
            implements Registered<R> {

        @Override
        public void call(
                final Caller caller,
                final Map<String, Object> parameters,
                final VarlinkServer.Replies replies)
                throws IOException {
            handle(caller, decode(parameters), replies);
        }

        @Override
        public Decoded<R> decode(final Map<String, Object> parameters) {
            return new Decoded<>(
                    read(type, parameters), malformed.apply(parameters), parameters.keySet());
        }

        @Override
        public void handle(
                final Caller caller, final Decoded<R> call, final VarlinkServer.Replies replies)
                throws IOException {
            handler.call(
                    caller,
                    java.util.Objects.requireNonNull(
                            call.request(), "a deferring record reads every call"),
                    new Malformed(call.bad()),
                    replies);
        }
    }

    /**
     * A method registered as its record, in either form: a guard decodes the call once and hands
     * the handler exactly what it decoded, or a request it settled from it.
     *
     * @param <R> The request record.
     */
    sealed interface Registered<R extends Record> extends VarlinkServer.Method
            permits Typed, Deferred {

        /**
         * Returns the method and its record.
         *
         * @return It.
         */
        RequestType<R> type();

        /**
         * Reads a call once, holding a field it cannot read until the method judges it.
         *
         * @param parameters What the call carried.
         * @return The call as read.
         */
        Decoded<R> decode(Map<String, Object> parameters);

        /**
         * Runs the method on a call already read: a malformed field is refused where the method
         * refuses it, before its handler for a strict record, by its handler for a deferring one.
         *
         * @param caller Who makes the call.
         * @param call The call as read, or a request settled from it.
         * @param replies Where to send replies.
         * @throws IOException If a reply cannot be sent.
         */
        void handle(Caller caller, Decoded<R> call, VarlinkServer.Replies replies)
                throws IOException;
    }

    /**
     * One call, read once.
     *
     * @param <R> The request record.
     * @param request The record, or {@code null} when its strict reading refused a field.
     * @param bad The field the reading refused or the record's check names, or {@code null}.
     * @param sent The names of the fields the call carried, whatever their values, {@code null}
     *     among them.
     */
    record Decoded<R extends Record>(
            @Nullable R request, @Nullable BadRequest bad, java.util.Set<String> sent) {

        /** Keeps the names apart from the call's own map. */
        public Decoded {
            sent = java.util.Set.copyOf(sent);
        }

        /**
         * Returns the record of a call its reading did not refuse.
         *
         * @return It.
         * @throws VarlinkException {@code InvalidParameter} naming the field it refused.
         */
        R read() {
            if (request == null) {
                throw invalid(java.util.Objects.requireNonNull(bad, "a call read or refused"));
            }
            return request;
        }
    }

    /**
     * Reads a call as the type's record.
     *
     * @param <R> The request record.
     * @param type The method and its record.
     * @param parameters What the call carried.
     * @return The record.
     * @throws VarlinkException {@code InvalidParameter} naming the field the record cannot read.
     */
    static <R extends Record> R read(
            final RequestType<R> type, final Map<String, Object> parameters) {
        try {
            return type.reader().apply(parameters);
        } catch (final BadRequest ex) {
            throw invalid(ex);
        }
    }

    /**
     * The answer to a request that cannot be read.
     *
     * @param bad What could not be read.
     * @return {@code InvalidParameter} naming the field.
     */
    static VarlinkException invalid(final BadRequest bad) {
        return new VarlinkException(INVALID_PARAMETER, Map.of("parameter", bad.field()));
    }
}
