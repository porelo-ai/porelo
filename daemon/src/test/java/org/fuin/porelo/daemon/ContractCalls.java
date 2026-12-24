package org.fuin.porelo.daemon;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.contracts.base.Reading;
import org.fuin.porelo.contracts.base.WireRecord;
import org.fuin.porelo.contracts.http.Answers;
import org.fuin.porelo.contracts.http.Call;
import org.fuin.porelo.contracts.http.Caller;
import org.fuin.porelo.contracts.http.ContractRoutes;
import org.fuin.porelo.contracts.http.InvalidParameter;
import org.fuin.porelo.contracts.http.RecordReader;
import org.jspecify.annotations.Nullable;

/** Calls handed to the functions themselves, read as a socket reads them, with no socket. */
final class ContractCalls {

    private ContractCalls() {}

    /** Reads a call's fields; the first fault is refused naming its place, as a socket does. */
    static <R extends WireRecord> R read(
            final RecordReader<R> reader, final Map<String, ?> fields) {
        final Reading<R> reading = reader.read(fields);
        final R read = reading.value();
        if (read == null) {
            throw new InvalidParameter(reading.faults().getFirst().place());
        }
        return read;
    }

    /** Answers an area's refusal of a member as the daemon does around every call. */
    static <T> T refusing(final Supplier<T> asked) {
        try {
            return asked.get();
        } catch (final BadRequest bad) {
            throw new InvalidParameter(bad.field());
        }
    }

    /** A call with these fields. */
    static <R extends WireRecord> Call<R> call(
            final Caller caller, final RecordReader<R> reader, final Map<String, ?> fields) {
        return new Asked<>(
                caller,
                read(reader, fields),
                Set.copyOf(fields.keySet()),
                reader.read(fields).unknown(),
                new ArrayList<>());
    }

    /** Does what a function left to do once its call is answered. */
    static void answered(final Call<?> call) {
        ((Asked<?>) call).after().forEach(Runnable::run);
    }

    /** Asks a function by the name of its call; returns what it answered, as written. */
    static List<Map<String, Object>> ask(
            final DaemonContracts contracts,
            final String name,
            final Caller caller,
            final Map<String, ?> fields,
            final boolean streaming)
            throws IOException {
        for (final ContractRoutes contract : contracts.routes()) {
            final ContractRoutes.Route route = contract.route(name).orElse(null);
            if (route != null) {
                final Sent<WireRecord> sent = new Sent<>(streaming);
                final Call<? extends WireRecord> call = call(caller, route.reader(), fields);
                route.handler().handle(call, sent);
                answered(call);
                return sent.documents();
            }
        }
        throw new AssertionError("no contract has " + name);
    }

    /** Keeps what is answered. */
    static class Sent<A extends WireRecord> implements Answers<A> {

        private final List<A> records = new ArrayList<>();

        private final boolean streaming;

        volatile boolean open = true;

        Sent(final boolean streaming) {
            this.streaming = streaming;
        }

        List<A> records() {
            return records;
        }

        List<Map<String, Object>> documents() {
            return records.stream().map(ContractCalls::document).toList();
        }

        @Override
        public boolean streaming() {
            return streaming;
        }

        @Override
        public void more(final A answer) {
            records.add(answer);
        }

        @Override
        public void last(final A answer) {
            more(answer);
        }

        @Override
        public boolean open() {
            return open;
        }
    }

    /** An answer as a client reads it from what is written: a whole number is a Long. */
    @SuppressWarnings("unchecked")
    static Map<String, Object> document(final WireRecord answer) {
        return (Map<String, Object>)
                java.util.Objects.requireNonNull(Json.parseExact(Json.write(answer.toDocument())));
    }

    private record Asked<R extends WireRecord>(
            Caller caller, R request, Set<String> sent, List<String> unknown, List<Runnable> after)
            implements Call<R> {

        @Override
        public org.fuin.porelo.contracts.http.@Nullable TraceContext trace() {
            return null;
        }

        @Override
        public @Nullable String text(final String member) {
            return request.toDocument().get(member) instanceof final String text ? text : null;
        }

        @Override
        public Call<R> with(final R changed) {
            return new Asked<>(caller, changed, sent, unknown, after);
        }

        @Override
        public <Q extends WireRecord> Call<Q> as(final Class<Q> type) {
            if (!type.isInstance(request)) {
                throw new IllegalStateException("the call is no " + type.getSimpleName());
            }
            return new Asked<>(caller, type.cast(request), sent, unknown, after);
        }

        @Override
        public void afterAnswer(final Runnable action) {
            after.add(action);
        }
    }
}
