package org.fuin.porelo.supervisor;

import static org.fuin.porelo.supervisor.ProxyResponse.assess;
import static org.fuin.porelo.supervisor.ProxyResponse.coding;
import static org.fuin.porelo.supervisor.ProxyResponse.error;
import static org.fuin.porelo.supervisor.VaultProxy.BODY_LIMIT;
import static org.fuin.porelo.supervisor.VaultProxy.CREDENTIAL_HEADERS;
import static org.fuin.porelo.supervisor.VaultProxy.HOP_BY_HOP;
import static org.fuin.porelo.supervisor.VaultProxy.LOCAL;
import static org.fuin.porelo.supervisor.VaultProxy.TRACE_HEADERS;
import static org.fuin.porelo.supervisor.VaultProxy.WHOLE_LIMIT;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpRequest;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.fuin.porelo.supervisor.ProxyResponse.Reading;
import org.fuin.porelo.supervisor.VaultProxy.Route;
import org.fuin.porelo.supervisor.VaultProxy.Usage;
import org.jspecify.annotations.Nullable;

/** Reads and scans a container request before placing its credential on the upstream request. */
final class ProxyRequest {

    private final String upstream;
    private final TokenExchange exchange;
    private final String authHeader;
    private final String authPrefix;
    private final @Nullable String authQuery;
    private final Map<String, Route> routes;
    private final Map<String, String> ownHeaders;
    private final @Nullable Usage usage;
    private final Duration upstreamLimit;
    private final java.util.function.Consumer<String> log;

    /** The headers a task's request to an MCP server keeps; every other is dropped. */
    private static final java.util.Set<String> MCP_HEADERS =
            java.util.Set.of(
                    "accept",
                    "mcp-protocol-version",
                    "mcp-session-id",
                    "last-event-id",
                    "mcp-method",
                    "mcp-name",
                    "user-agent");

    private final @Nullable McpJournal journal;
    private final Map<String, McpMemory> memories;
    private final McpSpans spans;

    ProxyRequest(
            String upstream,
            TokenExchange exchange,
            String authHeader,
            String authPrefix,
            @Nullable String authQuery,
            Map<String, Route> routes,
            Map<String, String> ownHeaders,
            @Nullable Usage usage,
            Duration upstreamLimit,
            java.util.function.Consumer<String> log,
            @Nullable McpJournal journal,
            Map<String, McpMemory> memories,
            McpSpans spans) {
        this.spans = spans;
        this.upstream = upstream;
        this.exchange = exchange;
        this.authHeader = authHeader;
        this.authPrefix = authPrefix;
        this.authQuery = authQuery;
        this.routes = routes;
        this.ownHeaders = ownHeaders;
        this.usage = usage;
        this.upstreamLimit = upstreamLimit;
        this.log = log;
        this.journal = journal;
        this.memories = memories;
    }

    /**
     * Answers a refused request, saying why.
     *
     * @param out The agent's connection.
     * @param head The request.
     * @param reading Why it is refused.
     * @throws IOException If the answer cannot be written.
     */
    void refuse(final OutputStream out, final HttpHead head, final Reading reading)
            throws IOException {
        if (reading == Reading.MINTS) {
            // Refused here rather than upstream: forwarding it would attach the real credential to
            // a request whose answer is a new one, and the provider may rotate what Porelo holds as
            // a side effect of a question nobody wanted asked.
            log.accept(
                    head.method()
                            + " "
                            + Query.redacted(head.target())
                            + " -> 403 token grant refused");
            out.write(
                    HttpHead.response(
                            403,
                            "Forbidden",
                            "{\"type\":\"error\",\"error\":{\"type\":\"permission_error\",\"message\":\"porelo:"
                                    + " the broker holds this credential and buys or renews its tokens"
                                    + " itself; it cannot be renewed or exchanged for another from"
                                    + " inside the container. The token the task holds is minted per"
                                    + " task and ends with it\"}}"));
            out.flush();
            return;
        }
        // Refused, never forwarded unread: a body this cannot read is one it cannot say carries
        // no grant.
        final int status = status(reading);
        final String why =
                switch (reading) {
                    case TOO_LARGE ->
                            "the request body is larger, as sent or unpacked, than one request may"
                                    + " carry ("
                                    + BODY_LIMIT
                                    + " bytes, or "
                                    + WHOLE_LIMIT
                                    + " for a model request), or unpacks to more than "
                                    + ScannedBody.RATIO
                                    + " times what it carries";
                    case UNSUPPORTED ->
                            "the request body is coded in a way the broker does not read";
                    case BROKEN ->
                            "the request body breaks its own framing, or ends before it says it"
                                    + " does";
                    default -> "the request body says it is coded and does not decode";
                };
        log.accept(
                head.method() + " " + Query.redacted(head.target()) + " -> " + status + " " + why);
        out.write(
                HttpHead.response(
                        status,
                        status == 413
                                ? "Content Too Large"
                                : status == 415 ? "Unsupported Media Type" : "Bad Request",
                        error("invalid_request_error", "porelo: " + why)));
        out.flush();
    }

    /** The HTTP status a body is refused with. */
    private static int status(final Reading reading) {
        return switch (reading) {
            case MINTS -> 403;
            case TOO_LARGE -> 413;
            case UNSUPPORTED -> 415;
            default -> 400;
        };
    }

    /**
     * Returns the token the agent presented, from whichever credential header it used.
     *
     * <p>Every credential header is examined rather than only the one the route names: an agent may
     * follow its own convention, and a token in an unexpected header is still this task's token.
     * Any scheme prefix is stripped, so {@code Bearer x} and {@code x} both arrive as {@code x}.
     *
     * @param head The request head.
     * @return The presented token, or an empty string when none was sent.
     */
    String presented(HttpHead head) {
        // The route's own header first: a key in a header nobody else uses - x-goog-api-key - is
        // still this task's token, and refusing it said "not this task's token", which was false.
        final String declared = head.value(authHeader.toLowerCase(Locale.ROOT));
        if (declared != null && !declared.isBlank()) {
            return declared.contains(" ")
                    ? declared.substring(declared.lastIndexOf(' ') + 1)
                    : declared;
        }
        for (final Route route : routes.values()) {
            final String theirs = head.value(route.authHeader().toLowerCase(Locale.ROOT));
            if (theirs != null && !theirs.isBlank()) {
                return theirs.contains(" ")
                        ? theirs.substring(theirs.lastIndexOf(' ') + 1)
                        : theirs;
            }
        }
        for (final String parameter : queryParameters()) {
            final String inQuery = Query.value(head.target(), parameter);
            if (inQuery != null && !inQuery.isBlank()) {
                return inQuery;
            }
        }
        for (final String name : CREDENTIAL_HEADERS) {
            final String value = head.value(name);
            if (value == null || value.isBlank()) {
                continue;
            }
            return value.contains(" ") ? value.substring(value.lastIndexOf(' ') + 1) : value;
        }
        return "";
    }

    private byte[] body(HttpHead head, InputStream in) throws IOException {
        if (head.chunked()) {
            return HttpHead.readChunked(in, WHOLE_LIMIT);
        }
        final long length = head.contentLength();
        if (length == HttpHead.MALFORMED) {
            // Present and unusable. Treating it as absent forwards a request whose body the caller
            // declared and this did not send.
            throw new IOException("The request declares a Content-Length that is not a length");
        }
        if (length <= 0) {
            return new byte[0];
        }
        if (length > WHOLE_LIMIT) {
            throw new IOException("Request body exceeds " + WHOLE_LIMIT + " bytes");
        }
        return HttpHead.readExactly(in, (int) length);
    }

    /**
     * Returns the length a streamed body declares: {@code -1} for chunks, {@code 0} for none.
     *
     * @param head The request.
     * @return The length.
     * @throws IOException If the declared length is not one.
     */
    private static long declared(final HttpHead head) throws IOException {
        if (head.chunked()) {
            return -1;
        }
        final long length = head.contentLength();
        if (length == HttpHead.MALFORMED) {
            throw new IOException("The request declares a Content-Length that is not a length");
        }
        return Math.max(0, length);
    }

    /**
     * Returns the first header that frames or codes the body and stands on more than one line.
     *
     * @param head The request.
     * @return Its name, lower case, or {@code null} when each stands at most once.
     */
    static @Nullable String repeatedFraming(final HttpHead head) {
        for (final String name :
                List.of("content-encoding", "content-length", "transfer-encoding")) {
            final long lines =
                    head.names().stream().filter(each -> each.equalsIgnoreCase(name)).count();
            if (lines > 1) {
                return name;
            }
        }
        return null;
    }

    /**
     * Returns a body that the client reads as it sends it.
     *
     * <p>Handed out once: a client that asked for it again, to retry, would send a body that has
     * already gone, so a second asking gets one that fails.
     *
     * @param body The body.
     * @param length Its length, or {@code -1} to send it in chunks.
     * @return What the request carries.
     */
    private static HttpRequest.BodyPublisher streaming(final ScannedBody body, final long length) {
        final java.util.concurrent.atomic.AtomicBoolean given =
                new java.util.concurrent.atomic.AtomicBoolean();
        final HttpRequest.BodyPublisher stream =
                HttpRequest.BodyPublishers.ofInputStream(
                        () ->
                                given.getAndSet(true)
                                        ? new InputStream() {
                                            @Override
                                            public int read() throws IOException {
                                                throw new IOException(
                                                        "a streamed body is sent once");
                                            }
                                        }
                                        : body);
        return length < 0 ? stream : HttpRequest.BodyPublishers.fromPublisher(stream, length);
    }

    private HttpRequest reissue(
            HttpHead head,
            HttpRequest.BodyPublisher body,
            @Nullable String real,
            Route route,
            boolean rewritten) {

        // Every parameter any route carries a key in is taken out, so a phantom in another route's
        // parameter never travels; the real key goes back in only where this route says.
        final boolean mcp = route.kind() == Route.Kind.MCP;
        final String target = Query.without(head.target(), queryParameters());
        // A path on the upstream and nothing else: appended as it came, '@other:<port>/x' made the
        // upstream's host the user part and '.attacker.example/x' extended it, and the real key
        // went to a host the agent chose.
        if (!target.startsWith("/")) {
            throw new IllegalArgumentException("a request target that is not a path");
        }
        // A socket on this host has no address: the request names a local one, under the
        // endpoint's own path, and is sent over the socket by UnixHttp.
        final boolean local = UnixUpstream.is(route.upstream());
        final String base = local ? LOCAL : route.upstream();
        // An MCP server's address is the declared one, with nothing after it.
        final String sent = mcp ? "" : local ? UnixUpstream.target(target) : target;
        // Parsed before the key is added: a parser that refuses an address repeats it, key and all.
        final URI address = URI.create(base + sent);
        final URI upstream = URI.create(base);
        if (!java.util.Objects.equals(address.getHost(), upstream.getHost())
                || address.getPort() != upstream.getPort()
                || address.getRawUserInfo() != null) {
            throw new IllegalArgumentException("a request target that leaves the upstream");
        }
        final HttpRequest.Builder request =
                HttpRequest.newBuilder()
                        .uri(
                                URI.create(
                                        base
                                                + (route.authQuery() == null || real == null
                                                        ? sent
                                                        : Query.replace(
                                                                sent, route.authQuery(), real))))
                        .timeout(upstreamLimit)
                        .method(head.method(), body);

        final java.util.Set<String> keyHeaders = new java.util.HashSet<>(CREDENTIAL_HEADERS);
        keyHeaders.addAll(TRACE_HEADERS);
        keyHeaders.add(authHeader.toLowerCase(Locale.ROOT));
        routes.values().forEach(each -> keyHeaders.add(each.authHeader().toLowerCase(Locale.ROOT)));
        // Set from the credential below; the container's own value would otherwise travel beside
        // it.
        route.headers().keySet().forEach(name -> keyHeaders.add(name.toLowerCase(Locale.ROOT)));
        for (int i = 0; i < head.names().size(); i++) {
            final String name = head.names().get(i).toLowerCase(Locale.ROOT);
            if (keyHeaders.contains(name)
                    || HOP_BY_HOP.contains(name)
                    || name.equals("accept-encoding")
                    || mcp && !forMcp(name)
                    || rewritten && name.equals("content-encoding")) {
                continue;
            }
            request.header(head.names().get(i), head.values().get(i));
        }
        if (mcp && head.method().equals("POST")) {
            // What the message was read as, never the task's own words for it.
            request.header("Content-Type", "application/json");
        }
        // The scan reads text, so the answer is asked for uncompressed. An agent's own 'gzip,
        // deflate, br' got every answer compressed, and every one was withheld as unreadable.
        request.header("Accept-Encoding", "identity");
        if (route.authQuery() == null && real != null) {
            request.header(route.authHeader(), route.authPrefix() + real);
        }
        route.headers().forEach(request::header);
        return request.build();
    }

    /** Whether a header of the task goes on to an MCP server: what the protocol names alone. */
    private static boolean forMcp(final String name) {
        return MCP_HEADERS.contains(name) || name.startsWith("mcp-param-");
    }

    /** The agent's own route, with the headers read with its credential where it was read anew. */
    private Route own(final @Nullable Map<String, String> read) {
        return new Route(
                upstream,
                authHeader,
                authPrefix,
                authQuery,
                read == null ? ownHeaders : read,
                usage == null ? null : usage.provider());
    }

    private java.util.Set<String> queryParameters() {
        final java.util.Set<String> parameters = new java.util.LinkedHashSet<>();
        if (authQuery != null) {
            parameters.add(authQuery);
        }
        routes.values()
                .forEach(
                        route -> {
                            if (route.authQuery() != null) {
                                parameters.add(route.authQuery());
                            }
                        });
        return parameters;
    }

    /**
     * Says whether a response header may be repeated to an HTTP/1.1 client.
     *
     * <p>The upstream connection may be HTTP/2, whose pseudo-headers begin with a colon. Such a
     * name is illegal in HTTP/1.1, and a client that reads one rejects the whole response - which
     * surfaces as a connection error saying nothing about headers.
     *
     * @param name Header name from the upstream response.
     * @return {@code true} when it belongs in the response.
     */
    static boolean forwardable(String name) {
        return !name.startsWith(":") && !HOP_BY_HOP.contains(name.toLowerCase(Locale.ROOT));
    }

    /**
     * Returns the headers this proxy refuses to forward, for tests and documentation.
     *
     * @return Header names, lower case.
     */
    static List<String> strippedHeaders() {
        return List.copyOf(CREDENTIAL_HEADERS);
    }

    /** A scanned and reissued request; its text never repeats a credential or request target. */
    record Prepared(
            TokenExchange.Granted granted,
            @Nullable String real,
            Route route,
            UsageRequest request,
            HttpRequest outbound,
            @Nullable ScannedBody streamed,
            long length,
            @Nullable McpExchange mcp) {
        @Override
        public String toString() {
            return "Prepared[" + outbound.method() + "]";
        }
    }

    /** Reads and scans the request before reissue adds the credential. */
    @Nullable Prepared prepare(HttpHead head, InputStream in, OutputStream out) throws IOException {
        final String repeated = repeatedFraming(head);
        if (repeated != null) {
            // The broker reads one line and the destination may join them all (RFC 9110 5.3): a
            // body coded by the second 'Content-Encoding' line was scanned as written and decoded
            // beyond. Refused before anything is read or goes on.
            final String why = "the request repeats its " + repeated + " header";
            log.accept(head.method() + " " + Query.redacted(head.target()) + " -> 400 " + why);
            out.write(
                    HttpHead.response(
                            400, "Bad Request", error("invalid_request_error", "porelo: " + why)));
            out.flush();
            return null;
        }

        // A model request is read whole, as the usage counting needs it; every other body is passed
        // on as it arrives.
        final boolean whole =
                UsageRequest.matches(usage == null ? null : usage.declaration(), head.target());
        final byte[] body = whole ? body(head, in) : new byte[0];
        final long length = whole ? body.length : declared(head);

        final TokenExchange.Result result = exchange.exchange(presented(head));
        if (result instanceof TokenExchange.Rejected) {
            log.accept(
                    head.method()
                            + " "
                            + Query.redacted(head.target())
                            + " -> 401 token not accepted");
            // Deliberately the provider's own vocabulary: an agent that gets this should behave as
            // it would for any rejected credential rather than treat it as a transport fault.
            out.write(
                    HttpHead.response(
                            401,
                            "Unauthorized",
                            "{\"type\":\"error\",\"error\":{\"type\":\"authentication_error\",\"message\":\"porelo:"
                                    + " the presented token is not this task's token\"}}"));
            out.flush();
            return null;
        }
        if (result instanceof TokenExchange.Expired expired) {
            log.accept(
                    head.method()
                            + " "
                            + Query.redacted(head.target())
                            + " -> 401 this task's token expired at "
                            + expired.when());
            // Says what happened rather than leaving the agent to report a wrong credential: the
            // token was right, the task simply outlived it.
            out.write(
                    HttpHead.response(
                            401,
                            "Unauthorized",
                            "{\"type\":\"error\",\"error\":{\"type\":\"authentication_error\","
                                    + "\"message\":\"porelo: this task's token expired at "
                                    + expired.when()
                                    + "; resume the task to mint it again, or start tasks with a"
                                    + " longer --token-hours\"}}"));
            out.flush();
            return null;
        }
        if (result instanceof TokenExchange.Unavailable unavailable) {
            log.accept(
                    head.method()
                            + " "
                            + Query.redacted(head.target())
                            + " -> 503 "
                            + unavailable.reason());
            out.write(
                    HttpHead.response(
                            503,
                            "Service Unavailable",
                            error("api_error", "porelo: " + unavailable.reason())));
            out.flush();
            return null;
        }
        final TokenExchange.Granted granted = (TokenExchange.Granted) result;
        final String real = granted.credential();
        final Route route =
                granted.scope() == null
                        ? own(granted.headers())
                        : routes.getOrDefault(granted.scope(), own(granted.headers()));

        if (route.kind() == Route.Kind.MCP) {
            return mcp(head, in, out, granted, route);
        }
        final String writes = route.kind() == Route.Kind.READING ? ReadingOnly.refusal(head) : null;
        if (writes != null) {
            // Refused whole, never sent on without its header: the task asked for a write.
            log.accept(head.method() + " " + Query.redacted(head.target()) + " -> 403 " + writes);
            out.write(
                    HttpHead.response(
                            403, "Forbidden", error("permission_error", "porelo: " + writes)));
            out.flush();
            return null;
        }
        final McpSpans.Calls calls =
                route.kind() == Route.Kind.OWN_MCP ? spans.calls(route, head, tool -> false) : null;
        if (real == null) {
            refused(calls, 503);
            // Only an MCP server is reached without a key; here one is missing.
            log.accept(head.method() + " -> 503 no credential for this destination");
            out.write(
                    HttpHead.response(
                            503,
                            "Service Unavailable",
                            error("api_error", "porelo: no credential for this destination")));
            out.flush();
            return null;
        }

        final Reading reading =
                whole
                        ? assess(head.target(), body, head.value("content-encoding"))
                        : assess(head.target(), length, head.value("content-encoding"));
        if (reading != Reading.CLEAN) {
            refused(calls, status(reading));
            refuse(out, head, reading);
            return null;
        }
        ScannedBody streamed = null;
        byte[] sent = body;
        if (!whole) {
            final ScannedBody arriving =
                    new ScannedBody(
                            in,
                            length,
                            coding(head.value("content-encoding")),
                            BODY_LIMIT,
                            ZstdFrames.WINDOW_LIMIT);
            try {
                // A short body - every token request - is read and judged whole before anything,
                // even the credential's header, goes on.
                arriving.prefetch();
            } catch (final ScannedBody.Refused refused) {
                refused(calls, status(refused.reading()));
                refuse(out, head, refused.reading());
                return null;
            }
            if (arriving.ended()) {
                sent = arriving.whole();
            } else {
                streamed = arriving;
            }
        }

        final UsageRequest request =
                UsageRequest.prepare(
                        head.method(),
                        head.target(),
                        sent,
                        head.value("content-encoding"),
                        usage == null ? null : usage.declaration());
        final HttpRequest outbound;
        try {
            outbound =
                    reissue(
                            head,
                            streamed == null
                                    ? request.body().length == 0
                                            ? HttpRequest.BodyPublishers.noBody()
                                            : HttpRequest.BodyPublishers.ofByteArray(request.body())
                                    : streaming(streamed, length),
                            real,
                            route,
                            request.rewritten());
        } catch (final IllegalArgumentException ex) {
            refused(calls, 400);
            unsendable(head, out);
            return null;
        }
        final McpExchange own =
                calls == null
                        ? null
                        : McpExchange.own(route, streamed == null ? sent : new byte[0], calls);
        return new Prepared(granted, real, route, request, outbound, streamed, length, own);
    }

    /** Ends the calls of a request to the task's own endpoint that does not go on. */
    private static void refused(final McpSpans.@Nullable Calls calls, final int status) {
        if (calls != null) {
            calls.refused(status);
        }
    }

    /**
     * Answers a request that cannot be built: its address, or a header with a refused character.
     */
    private void unsendable(final HttpHead head, final OutputStream out) throws IOException {
        // Never the exception's own words, nor the target: either can carry what the request
        // named.
        log.accept(head.method() + " -> 400 the request target is not a valid address");
        out.write(
                HttpHead.response(
                        400,
                        "Bad Request",
                        "{\"type\":\"error\",\"error\":{\"type\":\"invalid_request_error\",\"message\":\"porelo:"
                                + " the request target is not a valid address\"}}"));
        out.flush();
    }

    /** Reads a request to an MCP server outside of Porelo, whole, before its key is attached. */
    private @Nullable Prepared mcp(
            HttpHead head,
            InputStream in,
            OutputStream out,
            TokenExchange.Granted granted,
            Route route)
            throws IOException {
        final String real = granted.credential();
        final McpMemory memory =
                java.util.Objects.requireNonNull(
                        memories.get(route.name()), "made with the routes");
        final McpSpans.Calls calls = spans.calls(route, head, memory::lists);
        final McpExchange exchange;
        try {
            exchange =
                    McpExchange.open(
                            route,
                            memory,
                            java.util.Objects.requireNonNull(journal, "checked with the routes"),
                            log,
                            presented(head),
                            real,
                            head,
                            in,
                            calls);
        } catch (McpExchange.Refused refused) {
            calls.refused(refused.status());
            log.accept(head.method() + " -> " + refused.status() + " mcp: " + refused.getMessage());
            java.util.Objects.requireNonNull(journal, "checked with the routes")
                    .refused(
                            java.util.Objects.requireNonNull(route.name(), "an MCP route's"),
                            refused.method(),
                            refused.code());
            out.write(refused.answer());
            out.flush();
            return null;
        }
        Prepared prepared = null;
        try {
            prepared = mcp(head, out, granted, route, exchange, calls);
            return prepared;
        } finally {
            if (prepared == null) {
                // Its calls went nowhere, which the journal says.
                exchange.close();
            }
        }
    }

    private @Nullable Prepared mcp(
            final HttpHead head,
            final OutputStream out,
            final TokenExchange.Granted granted,
            final Route route,
            final McpExchange exchange,
            final McpSpans.Calls calls)
            throws IOException {
        final String real = granted.credential();
        final Reading reading = assess(head.target(), exchange.body(), null);
        if (reading != Reading.CLEAN) {
            calls.refused(403);
            refuse(out, head, reading);
            return null;
        }
        final byte[] answered = exchange.answered();
        if (answered != null) {
            log.accept(head.method() + " -> mcp: every message was refused");
            out.write(answered);
            out.flush();
            return null;
        }
        final byte[] body = exchange.body();
        final HttpRequest outbound;
        try {
            outbound =
                    reissue(
                            head,
                            body.length == 0
                                    ? HttpRequest.BodyPublishers.noBody()
                                    : HttpRequest.BodyPublishers.ofByteArray(body),
                            real,
                            route,
                            false);
        } catch (final IllegalArgumentException ex) {
            calls.refused(400);
            unsendable(head, out);
            return null;
        }
        return new Prepared(
                granted,
                real,
                route,
                UsageRequest.prepare(head.method(), head.target(), body, null, null),
                outbound,
                null,
                body.length,
                exchange);
    }
}
