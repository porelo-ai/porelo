package org.fuin.porelo.testing;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import java.util.stream.Stream;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.contracts.http.CallFailedException;
import org.fuin.porelo.contracts.http.ContractException;
import org.fuin.porelo.contracts.http.ContractOperation;
import org.fuin.porelo.contracts.http.HttpClient;
import org.fuin.porelo.contracts.http.Limits;
import org.jspecify.annotations.Nullable;

/**
 * Asks a daemon by a call's name and its members, exactly as they are given: a test can so send
 * what no generated request holds, and read an answer's members as they came.
 */
public final class DaemonClient implements AutoCloseable {

    /** Every call of the daemon's contracts, by its name. */
    private static final Map<String, ContractOperation> CALLS = calls();

    private static final Duration WITHIN = Duration.ofSeconds(30);

    private final HttpClient client;

    /**
     * Constructor; connects at once.
     *
     * @param socket The daemon's socket.
     * @throws CallFailedException If nothing answers there.
     */
    public DaemonClient(final Path socket) throws CallFailedException {
        this.client = HttpClient.of(new HttpClient.Settings(socket, WITHIN, null)).connect();
    }

    /**
     * Returns a call's path as an error names it.
     *
     * @param call The call.
     * @return {@code <contract>/<call>}; the name itself for one no contract has.
     */
    public static String path(final String call) {
        final ContractOperation operation = CALLS.get(call);
        return operation == null ? call : operation.contract() + "/" + call;
    }

    /**
     * Says what a call was refused with.
     *
     * @param refused The refusal.
     * @return Its name, a blank, and its parameters by name, such as {@code InvalidParameter
     *     {parameter=scope}}; another failure's text.
     */
    public static String refusal(final Throwable refused) {
        return refused instanceof ContractException said
                ? said.error() + " " + new TreeMap<>(said.parameters())
                : String.valueOf(refused);
    }

    /**
     * Returns the calls whose request has a member.
     *
     * @param member The member's name.
     * @return Their names.
     */
    public static Set<String> naming(final String member) {
        final Set<String> naming = new TreeSet<>();
        CALLS.forEach(
                (name, operation) -> {
                    if (operation.members().contains(member)) {
                        naming.add(name);
                    }
                });
        return naming;
    }

    /**
     * Asks once.
     *
     * @param call The call's name, or a path of its own.
     * @param members The request's members.
     * @return The answer's members.
     * @throws ContractException If the daemon answers an error.
     * @throws CallFailedException If no whole answer came.
     */
    public Map<String, Object> call(final String call, final Map<String, ?> members)
            throws CallFailedException {
        final HttpClient.PlainAnswer answer =
                client.plain(request(call, members, "application/json"), Limits.within(WITHIN));
        return answered(answer);
    }

    /**
     * Asks once, with the trace a caller sends.
     *
     * @param call The call's name.
     * @param members The request's members.
     * @param traceparent The {@code traceparent}.
     * @param tracestate The {@code tracestate}.
     * @return The answer's members.
     * @throws ContractException If the daemon answers an error.
     * @throws CallFailedException If no whole answer came.
     */
    public Map<String, Object> traced(
            final String call,
            final Map<String, ?> members,
            final String traceparent,
            final String tracestate)
            throws CallFailedException {
        final HttpClient.PlainRequest plain = request(call, members, "application/json");
        final List<HttpClient.Header> headers = new java.util.ArrayList<>(plain.headers());
        headers.add(new HttpClient.Header("traceparent", traceparent));
        headers.add(new HttpClient.Header("tracestate", tracestate));
        return answered(
                client.plain(
                        new HttpClient.PlainRequest(
                                plain.method(), plain.target(), headers, plain.body()),
                        Limits.within(WITHIN)));
    }

    /**
     * Asks once, within a time.
     *
     * @param call The call's name.
     * @param members The request's members.
     * @param within How long the answer may take.
     * @return The answer's members.
     * @throws ContractException If the daemon answers an error.
     * @throws CallFailedException If no whole answer came in time.
     */
    public Map<String, Object> call(
            final String call, final Map<String, ?> members, final Duration within)
            throws CallFailedException {
        return answered(
                client.plain(request(call, members, "application/json"), Limits.within(within)));
    }

    /**
     * Asks once, where a test's helper cannot declare that no answer came.
     *
     * @param call The call's name, or a path of its own.
     * @param members The request's members.
     * @return The answer's members.
     * @throws ContractException If the daemon answers an error.
     * @throws AssertionError If no whole answer came.
     */
    public Map<String, Object> answer(final String call, final Map<String, ?> members) {
        return answer(call, members, WITHIN);
    }

    /**
     * Asks once, within a time, where a test's helper cannot declare that no answer came.
     *
     * @param call The call's name.
     * @param members The request's members.
     * @param within How long the answer may take.
     * @return The answer's members.
     * @throws ContractException If the daemon answers an error.
     * @throws AssertionError If no whole answer came in time.
     */
    public Map<String, Object> answer(
            final String call, final Map<String, ?> members, final Duration within) {
        try {
            return call(call, members, within);
        } catch (final CallFailedException ex) {
            throw new AssertionError(call + " got no answer", ex);
        }
    }

    /**
     * Asks for a stream.
     *
     * @param call The call's name.
     * @param members The request's members.
     * @param consumer Takes each answer, the last one too, and says whether to go on.
     * @throws ContractException If the daemon answers an error.
     * @throws CallFailedException If the stream broke off.
     */
    public void callMore(
            final String call,
            final Map<String, ?> members,
            final Predicate<Map<String, Object>> consumer)
            throws CallFailedException {
        callMore(call, members, consumer, Limits.none());
    }

    /**
     * Asks for a stream, within a time.
     *
     * @param call The call's name.
     * @param members The request's members.
     * @param consumer Takes each answer, the last one too, and says whether to go on.
     * @param within How long the whole stream may take.
     * @throws ContractException If the daemon answers an error.
     * @throws CallFailedException If the stream broke off, or its time was over.
     */
    public void callMore(
            final String call,
            final Map<String, ?> members,
            final Predicate<Map<String, Object>> consumer,
            final Duration within)
            throws CallFailedException {
        callMore(call, members, consumer, Limits.within(within));
    }

    private void callMore(
            final String call,
            final Map<String, ?> members,
            final Predicate<Map<String, Object>> consumer,
            final Limits limits)
            throws CallFailedException {
        final AtomicReference<@Nullable ContractException> error = new AtomicReference<>();
        final HttpClient.PlainAnswer refused =
                client.plainStream(
                        request(call, members, "text/event-stream"),
                        limits,
                        event -> {
                            final Map<String, Object> values =
                                    members(Json.parseExact(event.data()));
                            if ("error".equals(event.name())) {
                                error.set(error(200, values));
                                return false;
                            }
                            return consumer.test(values);
                        });
        final ContractException said = error.get();
        if (said != null) {
            throw said;
        }
        if (refused != null) {
            consumer.test(answered(refused));
        }
    }

    /**
     * Reads the document the socket describes itself with.
     *
     * @return The names of the calls in it.
     * @throws CallFailedException If no whole answer came.
     */
    public Set<String> described() throws CallFailedException {
        final Set<String> names = new TreeSet<>();
        members(document().get("paths"))
                .keySet()
                .forEach(path -> names.add(path.substring(path.lastIndexOf('/') + 1)));
        names.remove("openapi");
        return names;
    }

    /**
     * Reads the document the socket describes itself with.
     *
     * @return It.
     * @throws CallFailedException If no whole answer came.
     */
    public Map<String, Object> document() throws CallFailedException {
        return answered(
                client.plain(
                        new HttpClient.PlainRequest("GET", "/openapi", List.of(), null),
                        Limits.within(WITHIN)));
    }

    @Override
    public void close() {
        client.close();
    }

    private static HttpClient.PlainRequest request(
            final String call, final Map<String, ?> members, final String accept) {
        return new HttpClient.PlainRequest(
                "POST",
                "/" + path(call),
                List.of(
                        new HttpClient.Header("Content-Type", "application/json"),
                        new HttpClient.Header("Accept", accept)),
                Json.write(members).getBytes(StandardCharsets.UTF_8));
    }

    private static Map<String, Object> answered(final HttpClient.PlainAnswer answer) {
        final Map<String, Object> values =
                members(Json.parseExact(new String(answer.body(), StandardCharsets.UTF_8)));
        if (answer.status() != 200) {
            throw error(answer.status(), values);
        }
        return values;
    }

    private static ContractException error(final int status, final Map<String, Object> values) {
        return new ContractException(
                String.valueOf(values.get("error")), status, nullable(values.get("parameters")));
    }

    @SuppressWarnings("unchecked") // a JSON object's names are texts
    private static Map<String, @Nullable Object> nullable(final @Nullable Object value) {
        return value instanceof Map<?, ?> map ? (Map<String, @Nullable Object>) map : Map.of();
    }

    @SuppressWarnings("unchecked") // as a test reads it: a null member is its own to expect
    private static Map<String, Object> members(final @Nullable Object value) {
        return value instanceof Map<?, ?> map
                ? new LinkedHashMap<>((Map<String, Object>) map)
                : Map.of();
    }

    private static Map<String, ContractOperation> calls() {
        final Map<String, ContractOperation> calls = new TreeMap<>();
        Stream.<ContractOperation[]>of(
                        org.fuin.porelo.contracts.daemon.agents.Operation.values(),
                        org.fuin.porelo.contracts.daemon.egress.Operation.values(),
                        org.fuin.porelo.contracts.daemon.events.Operation.values(),
                        org.fuin.porelo.contracts.daemon.gate.Operation.values(),
                        org.fuin.porelo.contracts.daemon.machine.Operation.values(),
                        org.fuin.porelo.contracts.daemon.messaging.Operation.values(),
                        org.fuin.porelo.contracts.daemon.projects.Operation.values(),
                        org.fuin.porelo.contracts.daemon.taskcare.Operation.values(),
                        org.fuin.porelo.contracts.daemon.taskcertificates.Operation.values(),
                        org.fuin.porelo.contracts.daemon.taskcontrol.Operation.values(),
                        org.fuin.porelo.contracts.daemon.taskfiles.Operation.values(),
                        org.fuin.porelo.contracts.daemon.taskhistory.Operation.values(),
                        org.fuin.porelo.contracts.daemon.taskreports.Operation.values(),
                        org.fuin.porelo.contracts.daemon.vault.Operation.values())
                .flatMap(Stream::of)
                .forEach(operation -> calls.put(operation.call(), operation));
        return Map.copyOf(calls);
    }
}
