package org.fuin.porelo.supervisor;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Consumer;
import javax.net.ssl.SSLSession;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.supervisor.VaultProxy.Route;
import org.jspecify.annotations.Nullable;

/**
 * One request of a task to an MCP server and its answer: the only reader of the protocol in the
 * gateway. It reads both revisions in use, {@code 2025-11-25} with its sessions and its stream
 * opened by a GET, and {@code 2026-07-28}, which has neither.
 *
 * <p><strong>What it cannot read does not go on.</strong> A request leads to the server's declared
 * address alone, in a session the server gave this task, and holds messages every reader takes for
 * the same. Each message of either side is put to the route's {@link McpJudge}; one that is passed
 * on goes byte for byte.
 *
 * <p>The task's own endpoint is only read for its methods and names: it judges its calls itself and
 * keeps its own log.
 */
final class McpExchange implements AutoCloseable {

    private static final String SESSION = "Mcp-Session-Id";

    private static final String LAST_EVENT = "Last-Event-ID";

    /** What a request or an answer is answered with that does not go on. */
    static final class Refused extends IOException {

        private static final long serialVersionUID = 1L;

        private final int status;

        private final int code;

        private final String method;

        Refused(final int status, final int code, final String why) {
            this(status, code, why, null);
        }

        Refused(final int status, final int code, final String why, final @Nullable String method) {
            super(why);
            this.status = status;
            this.code = code;
            this.method = McpGrantJudge.known(method);
        }

        /**
         * Returns the JSON-RPC code.
         *
         * @return The code.
         */
        int code() {
            return code;
        }

        /**
         * Returns the refused message's method, as the journal may hold it.
         *
         * @return The method, or {@code unknown}.
         */
        String method() {
            return method;
        }

        /**
         * Returns the HTTP status.
         *
         * @return The status.
         */
        int status() {
            return status;
        }

        /**
         * Returns the whole answer, a JSON-RPC error that names no request.
         *
         * @return The bytes.
         */
        byte[] answer() {
            return HttpHead.response(
                    status,
                    "MCP Refused",
                    new String(
                            error(null, code, "porelo: " + getMessage()), StandardCharsets.UTF_8));
        }
    }

    private static final int PARSE_ERROR = -32700;

    private static final int INVALID_REQUEST = -32600;

    /** The protocol's own code for a header and a message that differ. */
    private static final int HEADER_MISMATCH = -32020;

    private static final int INTERNAL_ERROR = -32603;

    private final Route route;

    private final @Nullable McpMemory memory;

    private final @Nullable McpJournal journal;

    private final Consumer<String> log;

    /** What no line may repeat: the key and the task's token. */
    private final Set<String> secrets;

    /** The key in the forms no answer may carry, none for a server without one. */
    private final List<String> key;

    private final List<McpMessage> messages;

    private final byte[] body;

    private final @Nullable String deleted;

    private final McpSpans.Calls calls;

    /** The errors for messages that did not go on, each with the id it answers. */
    private final List<byte[]> refusals = new ArrayList<>();

    /** The requests that went on and have no answer yet, by id. */
    private final Map<Object, McpMessage> pending = new LinkedHashMap<>();

    /** The calls an answer was read for, until it is handed on. */
    private final Set<Object> answered = new java.util.HashSet<>();

    /** What the journal says once the answer read so far is handed on. */
    private final List<Runnable> lines = new ArrayList<>();

    private final boolean batch;

    private @Nullable Integer status;

    /** Reaches the server beside its answer, once there is one. */
    private @Nullable McpBack back;

    private McpExchange(
            final Route route,
            final @Nullable McpMemory memory,
            final @Nullable McpJournal journal,
            final Consumer<String> log,
            final Set<String> secrets,
            final List<String> key,
            final McpMessage.Body read,
            final byte[] body,
            final @Nullable String deleted,
            final McpSpans.Calls calls) {
        this.calls = calls;
        this.route = route;
        this.memory = memory;
        this.journal = journal;
        this.log = log;
        this.secrets = secrets;
        this.key = key;
        this.messages = read.messages();
        this.batch = read.batch();
        this.deleted = deleted;
        this.body = memory == null ? body : judged(body);
    }

    /**
     * Reads a request to a server outside of Porelo.
     *
     * @param route The server's route.
     * @param memory What the gateway remembers of the server for this task.
     * @param journal The task's journal.
     * @param log The gateway's log.
     * @param token The task's token.
     * @param key The server's key, or {@code null} for one that takes none.
     * @param head The request's head.
     * @param in Its body.
     * @param calls The spans of its calls.
     * @return The exchange, whose {@link #body} goes on.
     * @throws Refused If the request may not go on.
     * @throws IOException If the task's connection fails.
     */
    static McpExchange open(
            final Route route,
            final McpMemory memory,
            final McpJournal journal,
            final Consumer<String> log,
            final String token,
            final @Nullable String key,
            final HttpHead head,
            final InputStream in,
            final McpSpans.Calls calls)
            throws IOException {
        if (!head.target().equals("/")) {
            // The key would travel to an address nobody declared.
            throw new Refused(
                    404, INVALID_REQUEST, "this server has one address, without a path or a query");
        }
        if (!Set.of("POST", "GET", "DELETE").contains(head.method())) {
            throw new Refused(405, INVALID_REQUEST, "an MCP server takes POST, GET and DELETE");
        }
        final Set<String> secrets = new java.util.HashSet<>(Set.of(token));
        final List<String> forms = new ArrayList<>();
        if (key != null && !key.isEmpty()) {
            secrets.add(key);
            forms.add(key);
            forms.add(
                    java.util.Base64.getEncoder()
                            .encodeToString(key.getBytes(StandardCharsets.UTF_8)));
        }
        final String session = once(head, SESSION);
        final String event = once(head, LAST_EVENT);
        if (session != null && !memory.hasSession(session)) {
            throw new Refused(
                    404, INVALID_REQUEST, "no session of this task has that id; open a new one");
        }
        if (event != null && !memory.hasEvent(event)) {
            throw new Refused(404, INVALID_REQUEST, "no event this task received has that id");
        }
        final byte[] body = body(head, in);
        if (!head.method().equals("POST")) {
            if (body.length > 0) {
                throw new Refused(400, INVALID_REQUEST, "only a POST carries a message");
            }
            named(head, null);
            return new McpExchange(
                    route,
                    memory,
                    journal,
                    log,
                    secrets,
                    forms,
                    new McpMessage.Body(false, List.of()),
                    body,
                    head.method().equals("DELETE") ? session : null,
                    calls);
        }
        final String type = once(head, "Content-Type");
        if (!isJson(type)) {
            throw new Refused(415, INVALID_REQUEST, "a message is application/json in UTF-8");
        }
        final McpMessage.Body read;
        try {
            read = McpMessage.read(body);
        } catch (final McpMessage.Unreadable ex) {
            throw new Refused(400, PARSE_ERROR, "the message cannot be read: " + ex.getMessage());
        }
        calls.read(read.messages());
        named(head, read.batch() ? null : read.messages().getFirst());
        final Set<Object> ids = new java.util.HashSet<>();
        for (final McpMessage each : read.messages()) {
            if (each.method() != null && each.id() != null && !ids.add(each.id())) {
                throw new Refused(400, INVALID_REQUEST, "two requests of the batch have one id");
            }
        }
        return new McpExchange(
                route, memory, journal, log, secrets, forms, read, body, null, calls);
    }

    /**
     * Reads a request to the task's own endpoint, which goes on whatever it says.
     *
     * @param route The endpoint's route.
     * @param body The request's body, or what was held of it.
     * @param calls The spans of its calls.
     * @return The exchange, without messages when the body holds none that can be read.
     */
    static McpExchange own(final Route route, final byte[] body, final McpSpans.Calls calls) {
        McpMessage.Body read;
        try {
            read = McpMessage.read(body);
        } catch (final McpMessage.Unreadable ex) {
            read = new McpMessage.Body(false, List.of());
        }
        calls.read(read.messages());
        return new McpExchange(
                route, null, null, line -> {}, Set.of(), List.of(), read, body, null, calls);
    }

    private static @Nullable String once(final HttpHead head, final String name) throws Refused {
        if (head.names().stream().filter(each -> each.equalsIgnoreCase(name)).count() > 1) {
            throw new Refused(400, INVALID_REQUEST, "the request repeats its " + name + " header");
        }
        return head.value(name);
    }

    /**
     * Refuses a header that names another method or tool than the message: a server that goes by
     * these headers would run a call nobody judged. One that nothing can be compared with is
     * refused too, a missing one is not.
     *
     * @param only The request's one message, or {@code null} for a batch or none.
     */
    private static void named(final HttpHead head, final @Nullable McpMessage only) throws Refused {
        final String method = only == null ? null : only.method();
        same(once(head, "Mcp-Method"), method, method);
        same(once(head, "Mcp-Name"), only == null ? null : only.headerName(), method);
    }

    private static void same(
            final @Nullable String header,
            final @Nullable String said,
            final @Nullable String method)
            throws Refused {
        if (header != null && !decoded(header).equals(said)) {
            throw new Refused(
                    400, HEADER_MISMATCH, "a header names something else than the message", method);
        }
    }

    /** A header's text, which the protocol writes in Base64 where a header cannot hold it. */
    private static String decoded(final String header) {
        if (!header.startsWith("=?base64?") || !header.endsWith("?=") || header.length() < 11) {
            return header;
        }
        try {
            return new String(
                    java.util.Base64.getDecoder().decode(header.substring(9, header.length() - 2)),
                    StandardCharsets.UTF_8);
        } catch (final IllegalArgumentException ex) {
            return header;
        }
    }

    private static byte[] body(final HttpHead head, final InputStream in) throws IOException {
        if (head.value("Content-Encoding") != null) {
            throw new Refused(415, INVALID_REQUEST, "a message is sent without a coding");
        }
        final long length = head.contentLength();
        if (length == HttpHead.MALFORMED) {
            throw new Refused(400, INVALID_REQUEST, "the request's length is not one");
        }
        if (!head.chunked() && length > VaultProxy.WHOLE_LIMIT) {
            throw tooLarge();
        }
        if (!head.chunked()) {
            return length <= 0 ? new byte[0] : HttpHead.readExactly(in, (int) length);
        }
        try {
            return HttpHead.readChunked(in, VaultProxy.WHOLE_LIMIT);
        } catch (final HttpHead.TooLarge ex) {
            throw tooLarge();
        }
    }

    private static Refused tooLarge() {
        return new Refused(
                413,
                INVALID_REQUEST,
                "a message is at most " + VaultProxy.WHOLE_LIMIT + " bytes long");
    }

    private static boolean isJson(final @Nullable String type) {
        if (type == null) {
            return false;
        }
        final String[] parts = type.toLowerCase(Locale.ROOT).split(";");
        if (!parts[0].strip().equals("application/json")) {
            return false;
        }
        for (int at = 1; at < parts.length; at++) {
            final String parameter = parts[at].strip().replace("\"", "");
            if (parameter.startsWith("charset=") && !parameter.equals("charset=utf-8")) {
                return false;
            }
        }
        return true;
    }

    /** Puts each message of the task to the judge and returns what goes on. */
    private byte[] judged(final byte[] whole) {
        final List<byte[]> passed = new ArrayList<>();
        final McpJudge judge = route.judge().reading();
        for (final McpMessage each : messages) {
            final McpJudge.Decision decision = judge.fromTask(each);
            if (decision instanceof McpJudge.Pass) {
                passed.add(each.raw());
                if (each.method() != null && each.id() != null) {
                    pending.put(each.id(), each);
                } else if ("tools/call".equals(each.method())) {
                    call(each, "sent without an id", null);
                }
                continue;
            }
            if (decision instanceof McpJudge.Refuse refuse) {
                if (each.method() != null && each.id() != null) {
                    refusals.add(error(each.id(), refuse.code(), refuse.message()));
                }
                refused(each, refuse.code());
                calls.refused(each, refuse.code());
            }
        }
        if (passed.size() == messages.size()) {
            return whole;
        }
        return passed.isEmpty() ? new byte[0] : array(passed);
    }

    /**
     * Returns the messages of the request.
     *
     * @return The messages, for their methods and names.
     */
    List<McpMessage> messages() {
        return messages;
    }

    /**
     * Returns what goes on to the server.
     *
     * @return The body.
     */
    byte[] body() {
        return body;
    }

    /**
     * Returns the answer to a request of which nothing goes on, since every message was refused.
     *
     * @return The whole HTTP answer, or {@code null} when something goes on.
     */
    byte @Nullable [] answered() {
        if (messages.isEmpty() || body.length > 0) {
            return null;
        }
        if (refusals.isEmpty()) {
            return "HTTP/1.1 202 Accepted\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                    .getBytes(StandardCharsets.UTF_8);
        }
        return HttpHead.response(
                200,
                "OK",
                new String(batch ? array(refusals) : refusals.getFirst(), StandardCharsets.UTF_8));
    }

    /**
     * Reads the server's answer.
     *
     * @param response The answer.
     * @param answering Sends the server what the gateway answers it.
     * @return What the task gets of it; events are read as they arrive.
     * @throws Refused If it cannot be read. An answer that was an error keeps its status.
     */
    HttpResponse<InputStream> answer(
            final HttpResponse<InputStream> response, final McpBack answering) throws Refused {
        calls.status(response.statusCode());
        if (memory == null) {
            return response;
        }
        back = answering;
        status = response.statusCode();
        if (status >= 300 && status < 400) {
            // Never followed: it would take the task to an address nobody declared.
            closed(response);
            throw unreadable("it leads to another address");
        }
        for (final List<String> values : response.headers().map().values()) {
            for (final String value : values) {
                if (RepositoryProxy.carries(value.getBytes(StandardCharsets.UTF_8), key)) {
                    closed(response);
                    throw carriesKey();
                }
            }
        }
        final boolean good = status >= 200 && status < 300;
        if (good) {
            response.headers().firstValue(SESSION).ifPresent(memory::session);
            if (deleted != null) {
                memory.forget(deleted);
            }
        }
        final boolean coded =
                response.headers().allValues("content-encoding").stream()
                        .anyMatch(each -> !each.strip().equalsIgnoreCase("identity"));
        final String type = response.headers().firstValue("content-type").orElse("");
        if (good && !coded && type.split(";", 2)[0].strip().equalsIgnoreCase("text/event-stream")) {
            final ByteArrayOutputStream opening = new ByteArrayOutputStream();
            refusals.forEach(each -> opening.writeBytes(McpEvents.event(each)));
            return new Answer(
                    response,
                    status,
                    response.headers(),
                    new McpEvents(
                            response.body(),
                            opening.toByteArray(),
                            new EventReader(memory),
                            VaultProxy.WHOLE_LIMIT));
        }
        // Of what cannot be read only whether there is anything: it may be a stream without an end.
        final boolean readable = !coded && isJson(type);
        final byte[] whole;
        try (InputStream in = response.body()) {
            whole = in.readNBytes(readable ? VaultProxy.WHOLE_LIMIT + 1 : 1);
        } catch (final IOException ex) {
            throw unreadable("it ended before it was whole");
        }
        if (whole.length > VaultProxy.WHOLE_LIMIT) {
            throw unreadable("it is larger than " + VaultProxy.WHOLE_LIMIT + " bytes");
        }
        if (whole.length == 0) {
            return refusals.isEmpty()
                    ? new Answer(response, status, response.headers(), body(whole))
                    : json(response, 200, array(refusals));
        }
        if (!readable) {
            throw unreadable("it is neither JSON nor events");
        }
        if (RepositoryProxy.carries(whole, key)) {
            throw carriesKey();
        }
        final McpMessage.Body read;
        try {
            read = McpMessage.read(whole);
        } catch (final McpMessage.Unreadable ex) {
            throw unreadable(String.valueOf(ex.getMessage()));
        }
        final byte[] judged = fromServer(read, whole);
        if (judged == null) {
            return refusals.isEmpty()
                    ? new Answer(response, 202, response.headers(), body(new byte[0]))
                    : json(response, 200, array(refusals));
        }
        if (refusals.isEmpty()) {
            return new Answer(response, status, response.headers(), body(judged));
        }
        final List<byte[]> all = new ArrayList<>();
        try {
            McpMessage.read(judged).messages().forEach(each -> all.add(each.raw()));
        } catch (final McpMessage.Unreadable ex) {
            throw unreadable(String.valueOf(ex.getMessage()));
        }
        all.addAll(refusals);
        return json(response, status, array(all));
    }

    private static void closed(final HttpResponse<InputStream> response) {
        try {
            response.body().close();
        } catch (final IOException ex) {
            // Nothing of it goes on, whether the server hears of that or not.
        }
    }

    private Refused carriesKey() {
        return new Refused(
                502, INTERNAL_ERROR, "the MCP server's answer carried its key and was withheld");
    }

    private Refused unreadable(final String why) {
        final int said = status == null ? 502 : status;
        final int kept = said >= 400 ? said : 502;
        return new Refused(
                kept,
                INTERNAL_ERROR,
                "the MCP server answered " + said + " and its answer cannot be read: " + why);
    }

    /**
     * Judges what one body or event of the server holds; {@code null} when nothing of it goes on.
     */
    private byte @Nullable [] fromServer(final McpMessage.Body read, final byte[] whole)
            throws Refused {
        final List<byte[]> passed = new ArrayList<>();
        final McpJudge judge = route.judge().reading();
        boolean same = true;
        for (final McpMessage each : read.messages()) {
            final Object id = each.method() == null ? each.id() : null;
            final McpMessage asked = id != null && answered.add(id) ? pending.get(id) : null;
            final McpJudge.Decision decision = judge.fromServer(each, asked);
            if (decision instanceof McpJudge.Refuse refuse) {
                if (asked != null) {
                    lines.add(() -> call(asked, "answer refused", refuse.code()));
                }
            } else {
                seen(each, asked);
            }
            lines.add(() -> calls.answered(asked, each, decision));
            switch (decision) {
                case McpJudge.Pass pass -> passed.add(each.raw());
                case McpJudge.Replace replace -> {
                    same = false;
                    final Map<String, @Nullable Object> other = new LinkedHashMap<>();
                    each.json().forEach((name, value) -> other.put(String.valueOf(name), value));
                    other.put("result", replace.result());
                    passed.add(Json.write(other).getBytes(StandardCharsets.UTF_8));
                }
                case McpJudge.Refuse refuse -> {
                    same = false;
                    if (each.method() == null && each.id() != null) {
                        passed.add(error(each.id(), refuse.code(), refuse.message()));
                    }
                }
                case McpJudge.Drop drop -> same = false;
                case McpJudge.Answer answer -> {
                    same = false;
                    if (back != null && each.method() != null && each.id() != null) {
                        back.send(
                                error(each.id(), answer.code(), answer.message()),
                                name(each.method()));
                    }
                }
            }
        }
        if (same) {
            return whole;
        }
        if (passed.isEmpty()) {
            return null;
        }
        return read.batch() ? array(passed) : passed.getFirst();
    }

    /** Writes what was read of the answer: it was handed on, and nothing can withhold it now. */
    private void given() {
        lines.forEach(Runnable::run);
        lines.clear();
        pending.keySet().removeAll(answered);
    }

    /** A body read whole, which was handed on once its reader finds its end. */
    private InputStream body(final byte[] whole) {
        return new ByteArrayInputStream(whole) {
            @Override
            public synchronized int read(final byte[] buffer, final int offset, final int length) {
                final int read = super.read(buffer, offset, length);
                if (read < 0) {
                    given();
                }
                return read;
            }
        };
    }

    /** Keeps the lines for a list of tools and a call's end. */
    private void seen(final McpMessage answer, final @Nullable McpMessage asked) throws Refused {
        if ("tools".equals(answer.list(asked))) {
            tools(answer, asked);
        }
        if (asked == null || !"tools/call".equals(asked.method())) {
            return;
        }
        final Map<?, ?> result = answer.result();
        if (answer.json().get("error") instanceof Map<?, ?> error) {
            final Number code = error.get("code") instanceof Number number ? number : null;
            lines.add(() -> call(asked, "error", code));
        } else {
            final boolean failed = result != null && Boolean.TRUE.equals(result.get("isError"));
            lines.add(() -> call(asked, failed ? "tool error" : "answered", null));
        }
    }

    private void tools(final McpMessage answer, final @Nullable McpMessage asked) throws Refused {
        final Map<?, ?> result = answer.result();
        final McpMemory kept = memory;
        final McpJournal written = journal;
        if (kept == null || written == null || result == null) {
            return;
        }
        if (!(result.get("tools") instanceof List<?> listed)) {
            throw unreadable("its list of tools is none");
        }
        final Map<String, String> digests = new TreeMap<>();
        for (final Object each : listed) {
            if (!(each instanceof Map<?, ?> tool) || !(tool.get("name") instanceof String name)) {
                throw unreadable("its list holds a tool without a name");
            }
            digests.merge(name(name), McpMemory.digest(tool), (one, two) -> one + two);
        }
        final String cursor =
                asked != null && asked.params().get("cursor") instanceof String given
                        ? given
                        : null;
        final Object next = result.get("nextCursor");
        if (next != null && !(next instanceof String)) {
            throw unreadable("its list names no next page");
        }
        final String server =
                java.util.Objects.requireNonNull(route.name(), "an MCP route has a name");
        lines.add(
                () ->
                        written.list(
                                server,
                                kept.page(
                                        digests,
                                        answer.raw().length,
                                        asked != null,
                                        cursor,
                                        (String) next)));
    }

    /** Journals a message of the task that did not go on. */
    private void refused(final McpMessage message, final int code) {
        if ("tools/call".equals(message.method())) {
            call(message, "refused", code);
        } else if (journal != null) {
            journal.refused(
                    java.util.Objects.requireNonNull(route.name(), "an MCP route has a name"),
                    McpGrantJudge.known(message.method()),
                    code);
        }
    }

    private void call(final McpMessage call, final String outcome, final @Nullable Number code) {
        if (journal == null || !"tools/call".equals(call.method())) {
            return;
        }
        final Object arguments = call.params().get("arguments");
        final String name = call.name();
        journal.call(
                java.util.Objects.requireNonNull(route.name(), "an MCP route has a name"),
                name == null ? "" : name(name),
                arguments == null
                        ? 0
                        : Json.write(arguments).getBytes(StandardCharsets.UTF_8).length,
                outcome,
                code);
    }

    /** A tool's name as the journal holds it; one that carries a secret is not repeated. */
    private String name(final String name) {
        return secrets.stream().anyMatch(name::contains) ? "(withheld)" : McpMemory.kept(name);
    }

    /** Ends the calls still open as failed: their answer did not reach the task whole. */
    void brokenOff() {
        calls.brokenOff();
    }

    /** Journals the calls that got no answer in this exchange. */
    @Override
    public void close() {
        pending.values().forEach(each -> call(each, "no answer", status));
        pending.clear();
        calls.close();
    }

    /** Reads the events of an answer. */
    private final class EventReader implements McpEvents.Reader {

        private final McpMemory kept;

        /** Whether the task can ask for the rest of the stream by the last event's id. */
        private boolean resumable;

        EventReader(final McpMemory kept) {
            this.kept = kept;
        }

        @Override
        public void given() {
            McpExchange.this.given();
        }

        @Override
        public void id(final String id) {
            kept.event(id);
            resumable = kept.hasEvent(id);
        }

        @Override
        public void ended() {
            if (resumable) {
                calls.resumable();
            }
        }

        @Override
        public void arrived(final byte[] raw) throws IOException {
            if (RepositoryProxy.carries(raw, key)) {
                log.accept("mcp answer cut off: it carried the server's key");
                throw carriesKey();
            }
        }

        @Override
        public byte @Nullable [] message(final byte[] data) throws IOException {
            try {
                return fromServer(McpMessage.read(data), data);
            } catch (final McpMessage.Unreadable ex) {
                log.accept("mcp answer cut off: an event cannot be read");
                throw unreadable("an event of it cannot be read: " + ex.getMessage());
            }
        }
    }

    private static byte[] error(final @Nullable Object id, final int code, final String message) {
        final Map<String, @Nullable Object> error = new LinkedHashMap<>();
        error.put("jsonrpc", "2.0");
        error.put("id", id);
        error.put("error", Map.of("code", code, "message", message));
        return Json.write(error).getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] array(final List<byte[]> elements) {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (final byte[] each : elements) {
            out.write(out.size() == 0 ? '[' : ',');
            out.writeBytes(each);
        }
        out.write(']');
        return out.toByteArray();
    }

    private Answer json(
            final HttpResponse<InputStream> response, final int status, final byte[] body) {
        final Map<String, List<String>> headers = new HashMap<>(response.headers().map());
        headers.keySet().removeIf(name -> name.equalsIgnoreCase("content-type"));
        headers.put("Content-Type", List.of("application/json"));
        return new Answer(
                response, status, HttpHeaders.of(headers, (name, value) -> true), body(body));
    }

    /** The server's answer as it goes on. */
    private record Answer(
            HttpResponse<InputStream> from, int statusCode, HttpHeaders headers, InputStream body)
            implements HttpResponse<InputStream> {

        @Override
        public HttpRequest request() {
            return from.request();
        }

        @Override
        public Optional<HttpResponse<InputStream>> previousResponse() {
            return Optional.empty();
        }

        @Override
        public Optional<SSLSession> sslSession() {
            return from.sslSession();
        }

        @Override
        public URI uri() {
            return from.uri();
        }

        @Override
        public HttpClient.Version version() {
            return from.version();
        }

        /** Without the address, which may carry the key. */
        @Override
        public String toString() {
            return "Answer[" + statusCode + "]";
        }
    }
}
