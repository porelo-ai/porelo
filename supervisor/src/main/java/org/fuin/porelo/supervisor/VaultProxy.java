package org.fuin.porelo.supervisor;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.UnixDomainSocketAddress;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.channels.Channels;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.fuin.porelo.wire.Directories;
import org.fuin.porelo.wire.SocketContext;
import org.jspecify.annotations.Nullable;

/**
 * Turns a phantom token into a real credential, on the way out.
 *
 * <p>One proxy per task container, listening on a unix socket the task's relay forwards to. The
 * agent presents the phantom token it was given; the proxy checks it, <strong>removes every
 * credential header the agent sent</strong>, adds the real one, and reissues the request upstream
 * over TLS. The real credential is read per request and never handed to the container, so an agent
 * that leaks what it holds has leaked something that stops working when the task ends.
 *
 * <p><strong>A socket, not a port.</strong> No firewall hole and no plaintext hop across the
 * namespace boundary; the filesystem decides who may connect, rather than a rule that has to be got
 * right.
 *
 * <p><strong>The directory carries the access control, not the socket file.</strong> Measured: a
 * rootless container's unprivileged user is a subordinate uid on the host, so it cannot open a
 * {@code 0600} socket the host user owns - the connection fails outright. Podman's {@code
 * --userns=keep-id} would fix that, but only by pinning the agent's uid in the image, and Porelo
 * deliberately does not pin one because {@code 1000} is already taken on common bases (the agent is
 * {@code 1001} on {@code ubuntu:24.04}). So the socket itself is group- and world-writable and its
 * parent directory is {@code 0700}: no other host user can traverse to it, and only the one
 * container it is mounted into can see it at all.
 *
 * <p>This is only half the containment. The other half is a firewall rule denying the upstream
 * host, because an agent with a compiled-in base URL will otherwise ignore the socket and send the
 * phantom token straight to the provider. See {@link org.fuin.porelo.agent.api.ProviderRoute}.
 *
 * <p>One request per connection, answered with {@code Connection: close}. Keep-alive would buy
 * throughput that a single agent's request rate does not need, at the cost of connection state this
 * has no reason to hold.
 */
public class VaultProxy implements AutoCloseable, Runnable {

    /**
     * The media types the credential scan can actually read.
     *
     * <p>Everything else is refused rather than streamed. The scan looks for JSON member names in
     * decoded text, so an answer in a form it cannot read is one it cannot judge - and streaming
     * what cannot be judged is the same as judging it harmless. This is a fail-closed decision with
     * an availability cost, taken deliberately: a provider that starts answering in a form not
     * listed here breaks tasks visibly, where the alternative fails silently and in the direction
     * that loses a credential.
     */
    private static final Set<String> UNDERSTOOD_TYPES =
            Set.of("application/json", "text/event-stream");

    /** The UTF-8 byte order mark, which may open a body before its text. */
    private static final byte[] BOM = {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF};

    /** How a line of server-sent events starts; a lone colon opens a comment. */
    private static final List<String> EVENT_FIELDS =
            List.of("event:", "data:", "id:", "retry:", ":");

    /**
     * Headers carrying a credential, all of which are dropped before forwarding.
     *
     * <p>Public, like the other bounds below, because {@code doc/reach.md} states them to the
     * operator and a test holds the two together: a bound that changes here fails the build until
     * the document says the same.
     */
    public static final Set<String> CREDENTIAL_HEADERS =
            Set.of("authorization", "x-api-key", "private-token", "proxy-authorization");

    /**
     * Headers that describe one connection rather than the message, plus the ones the client
     * library sets for itself. Forwarding these produces a request that contradicts the connection
     * actually being used.
     */
    static final Set<String> HOP_BY_HOP =
            Set.of(
                    "connection",
                    "keep-alive",
                    "host",
                    "transfer-encoding",
                    "content-length",
                    "upgrade",
                    "te",
                    "trailer",
                    "proxy-connection",
                    "expect");

    /**
     * Largest request body accepted, in bytes - and so the most one request to the provider can
     * carry out: 2 GiB, the largest asset a forge release takes.
     *
     * <p>Passed on as it arrives, never held whole; see {@link ScannedBody} for what one request
     * holds instead, and how every byte is still read for a token grant before the request is let
     * complete. A request the usage counting reads is the exception, bound by {@link #WHOLE_LIMIT}.
     */
    public static final long BODY_LIMIT = 2L * 1024 * 1024 * 1024;

    /**
     * Largest body of a model request, in bytes: one the usage counting reads, and may rewrite, is
     * read whole before anything of it goes on, and so is held to a bound a daemon can hold.
     */
    public static final int WHOLE_LIMIT = 32 * 1024 * 1024;

    /** Largest body or SSE event parsed for optional usage metadata, in bytes. */
    public static final int USAGE_LIMIT = 1024 * 1024;

    /** Most event blocks of one streamed answer observed for usage in all, in bytes. */
    public static final int USAGE_ANSWER_LIMIT = 16 * 1024 * 1024;

    /**
     * How much of an answer is read and examined before any of it is handed over; the rest is
     * examined as it streams.
     *
     * <p>Visible because the adversarial tests place a credential field exactly across this
     * boundary, and a copy of the number in a test would be a second statement of one fact - the
     * test would keep passing against a changed bound while testing nothing.
     */
    public static final int PEEK = 8192;

    /**
     * Marks a request as asking the provider to mint or renew a credential.
     *
     * <p><strong>Two grant types, one hazard.</strong> This began as {@code refresh_token} alone,
     * and the reason written beside the refusal - forwarding it attaches the real credential to a
     * request whose answer is a new one - is exactly as true of {@code client_credentials}. A
     * container asking for a token of its own is asking the one question the broker exists to make
     * unnecessary, and it would be answered with Porelo's credential rather than the task's.
     *
     * <p><strong>What this does not refuse:</strong> the broker fetching a credential for a task by
     * client-credentials grant. That is the broker's own call to the authorization server, made on
     * this side of the socket, and it never passes through here.
     *
     * <p>Latent when written: no supported provider mints this way, so nothing reaches it today. It
     * was one pattern away from being reachable.
     */
    public static final List<String> REFUSED_GRANTS =
            List.of("refresh_token", "client_credentials");

    /**
     * The address a request to a {@code unix:} destination names: never dialed, since {@link
     * UnixHttp} sends it over the socket, but {@link HttpRequest} takes nothing else.
     */
    private static final String LOCAL = "http://localhost";

    private final Path socket;

    private final String upstream;

    private final TokenExchange exchange;

    private final String authHeader;

    private final String authPrefix;

    private final @org.jspecify.annotations.Nullable String authQuery;

    private final Map<String, Route> routes;

    private final Map<String, String> ownHeaders;

    private final HttpClient http;

    private final ServerSocketChannel server;

    private final java.util.function.Consumer<String> log;

    private final @Nullable Usage usage;

    private final Set<UsageObservation> observations =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    /**
     * Task identity, the private append-only usage destination, and how usage is read.
     *
     * @param file The record.
     * @param agent The task's agent.
     * @param provider The provider of the primary credential, or {@code null}.
     * @param credential The primary credential's name.
     * @param declaration Which requests are observed and rewritten, as the agent declared it, or
     *     {@code null} when it declares none: then no request is observed.
     * @param reader The agent adapter that reads an observed answer, or {@code null} when it
     *     cannot: then every usage is unknown.
     * @param limits The account's directory of usage limits, which an answer saying the limit is
     *     reached writes and a positive answer clears; {@code null} to keep none.
     */
    public record Usage(
            Path file,
            @Nullable String agent,
            @Nullable String provider,
            String credential,
            org.fuin.porelo.agent.api.@Nullable UsageDeclaration declaration,
            @Nullable UsageReader reader,
            @Nullable Path limits) {}

    private volatile boolean running = true;

    /**
     * Binds the socket. Nothing is served until {@link #run()} is called.
     *
     * @param socket Path to bind, created with owner-only permissions.
     * @param upstream Real API endpoint requests are reissued to.
     * @param exchange Turns the presented token into a credential, called once per request.
     * @param authHeader Header the real credential belongs in.
     * @param authPrefix String placed before the credential, for example {@code "Bearer "}.
     */
    public VaultProxy(
            Path socket,
            String upstream,
            TokenExchange exchange,
            String authHeader,
            String authPrefix) {
        this(socket, upstream, exchange, authHeader, authPrefix, line -> {});
    }

    /**
     * Constructor that also reports what passes through.
     *
     * <p>One line per request, without the token or the credential. Worth having: when an agent
     * fails to authenticate, the first question is whether it used the proxy at all, and that is
     * otherwise unanswerable from the outside - an agent that silently ignores the socket looks
     * exactly like one whose credential is wrong.
     *
     * @param socket Path to bind.
     * @param upstream Real API endpoint.
     * @param exchange Turns a presented token into a credential.
     * @param authHeader Header the credential belongs in.
     * @param authPrefix String placed before the credential.
     * @param log Receives one line per request.
     */
    public VaultProxy(
            Path socket,
            String upstream,
            TokenExchange exchange,
            String authHeader,
            String authPrefix,
            java.util.function.Consumer<String> log) {
        this(socket, upstream, exchange, authHeader, authPrefix, null, log);
    }

    /**
     * Constructor for a service that takes its key in the URL.
     *
     * <p>The container's request may carry its phantom token in that parameter; it is taken out,
     * and the real key is put into the same parameter of the request that goes upstream, and into
     * no header. Forwarded as it came, the phantom would have travelled to the provider beside the
     * real one: one request, two credentials, one of them wrong.
     *
     * @param socket Path to bind.
     * @param upstream Real API endpoint.
     * @param exchange Turns a presented token into a credential.
     * @param authHeader Header the credential belongs in, when it does not go in the URL.
     * @param authPrefix String placed before the credential in that header.
     * @param authQuery Query parameter the key goes in, or {@code null} for the header.
     * @param log Receives one line per request.
     */
    public VaultProxy(
            Path socket,
            String upstream,
            TokenExchange exchange,
            String authHeader,
            String authPrefix,
            @org.jspecify.annotations.Nullable String authQuery,
            java.util.function.Consumer<String> log) {
        this(socket, upstream, exchange, authHeader, authPrefix, authQuery, Map.of(), log);
    }

    /**
     * Where one credential's requests go, and where its key goes on them.
     *
     * @param upstream The destination.
     * @param authHeader The header the key goes in.
     * @param authPrefix Text before the key in that header.
     * @param authQuery The URL parameter the key goes in instead, or {@code null}.
     * @param headers Headers set on every request beside the key, by name; whatever the container
     *     sent under those names is dropped. Values taken from the stored credential, never secret.
     */
    public record Route(
            String upstream,
            String authHeader,
            String authPrefix,
            @org.jspecify.annotations.Nullable String authQuery,
            Map<String, String> headers,
            @Nullable String provider) {

        /** Retains routes that do not identify a model provider. */
        public Route(
                String upstream,
                String authHeader,
                String authPrefix,
                @Nullable String authQuery,
                Map<String, String> headers) {
            this(upstream, authHeader, authPrefix, authQuery, headers, null);
        }

        /**
         * Constructor for a route that sets nothing beside the key.
         *
         * @param upstream The destination.
         * @param authHeader The header.
         * @param authPrefix The prefix.
         * @param authQuery The URL parameter, or {@code null}.
         */
        public Route(
                String upstream,
                String authHeader,
                String authPrefix,
                @org.jspecify.annotations.Nullable String authQuery) {
            this(upstream, authHeader, authPrefix, authQuery, Map.of());
        }

        /**
         * Constructor.
         *
         * @param upstream The destination.
         * @param authHeader The header.
         * @param authPrefix The prefix.
         * @param authQuery The URL parameter, or {@code null}.
         * @param headers Headers set beside the key.
         */
        public Route {
            upstream =
                    upstream.endsWith("/")
                            ? upstream.substring(0, upstream.length() - 1)
                            : upstream;
            authQuery = authQuery == null || authQuery.isBlank() ? null : authQuery;
            headers = Map.copyOf(headers);
        }
    }

    /**
     * Constructor for a task that holds more than one credential.
     *
     * <p><strong>The token picks the route, never the request.</strong> Each credential has its own
     * phantom token, scoped to it, and a request goes to the destination of the credential its
     * token stands for, with that credential's key where that destination expects it. A token
     * presented with a path meant for another service still goes to its own: a credential held for
     * one service cannot be attached to a request bound for another, whichever route the container
     * asks for.
     *
     * @param socket Path to bind.
     * @param upstream The agent's own destination, for a token scoped to no other route.
     * @param exchange Turns a presented token into a credential and the scope it stands for.
     * @param authHeader The agent's own header.
     * @param authPrefix The agent's own prefix.
     * @param authQuery The agent's own URL parameter, or {@code null}.
     * @param routes The other credentials' routes, by the credential a token is scoped to.
     * @param log Receives one line per request.
     */
    public VaultProxy(
            Path socket,
            String upstream,
            TokenExchange exchange,
            String authHeader,
            String authPrefix,
            @org.jspecify.annotations.Nullable String authQuery,
            Map<String, Route> routes,
            java.util.function.Consumer<String> log) {
        this(socket, upstream, exchange, authHeader, authPrefix, authQuery, Map.of(), routes, log);
    }

    /**
     * Constructor for a task whose own credential carries headers beside its key.
     *
     * @param socket Path to bind.
     * @param upstream The agent's own destination, for a token scoped to no other route.
     * @param exchange Turns a presented token into a credential and the scope it stands for.
     * @param authHeader The agent's own header.
     * @param authPrefix The agent's own prefix.
     * @param authQuery The agent's own URL parameter, or {@code null}.
     * @param headers Headers set on the agent's own requests beside its key, by name.
     * @param routes The other credentials' routes, by the credential a token is scoped to.
     * @param log Receives one line per request.
     */
    public VaultProxy(
            Path socket,
            String upstream,
            TokenExchange exchange,
            String authHeader,
            String authPrefix,
            @org.jspecify.annotations.Nullable String authQuery,
            Map<String, String> headers,
            Map<String, Route> routes,
            java.util.function.Consumer<String> log) {
        this(
                socket,
                upstream,
                exchange,
                authHeader,
                authPrefix,
                authQuery,
                headers,
                routes,
                log,
                NO_AUTHORITIES);
    }

    /** A file nobody has: the built-in authorities and no others. */
    private static final Path NO_AUTHORITIES = Path.of("/nonexistent/porelo-no-authorities");

    /**
     * Constructor for a proxy that also trusts the authorities an account adds.
     *
     * @param socket Path to bind.
     * @param upstream The agent's own destination, for a token scoped to no other route.
     * @param exchange Turns a presented token into a credential and the scope it stands for.
     * @param authHeader The agent's own header.
     * @param authPrefix The agent's own prefix.
     * @param authQuery The agent's own URL parameter, or {@code null}.
     * @param headers Headers set on the agent's own requests beside its key, by name.
     * @param routes The other credentials' routes, by the credential a token is scoped to.
     * @param log Receives one line per request.
     * @param authorities The file of authorities the account adds, which need not exist.
     */
    public VaultProxy(
            Path socket,
            String upstream,
            TokenExchange exchange,
            String authHeader,
            String authPrefix,
            @org.jspecify.annotations.Nullable String authQuery,
            Map<String, String> headers,
            Map<String, Route> routes,
            java.util.function.Consumer<String> log,
            Path authorities) {

        this(
                socket,
                upstream,
                exchange,
                authHeader,
                authPrefix,
                authQuery,
                headers,
                routes,
                log,
                authorities,
                null);
    }

    /**
     * Creates a broker with optional task usage observation, preserving its credential boundary.
     */
    public VaultProxy(
            Path socket,
            String upstream,
            TokenExchange exchange,
            String authHeader,
            String authPrefix,
            @Nullable String authQuery,
            Map<String, String> headers,
            Map<String, Route> routes,
            java.util.function.Consumer<String> log,
            Path authorities,
            @Nullable Usage usage) {
        this(
                socket,
                upstream,
                exchange,
                authHeader,
                authPrefix,
                authQuery,
                headers,
                routes,
                log,
                authorities,
                usage,
                org.fuin.porelo.wire.LimitFactors.DEFAULT);
    }

    /** How long a connect to an upstream may take. */
    static final Duration CONNECT = Duration.ofSeconds(30);

    /** How long one request passed on to an upstream may take. */
    static final Duration UPSTREAM = Duration.ofMinutes(10);

    /** How long closing waits for the usage observers' last records. */
    static final Duration CLOSING = Duration.ofSeconds(2);

    /**
     * Returns how long a connect to an upstream may take.
     *
     * @param limits The factors.
     * @return {@link #CONNECT} under {@code services}.
     */
    static Duration connect(final org.fuin.porelo.wire.LimitFactors limits) {
        return limits.services(CONNECT);
    }

    /**
     * Returns how long one request passed on to an upstream may take.
     *
     * @param limits The factors.
     * @return {@link #UPSTREAM} under {@code services}.
     */
    static Duration upstream(final org.fuin.porelo.wire.LimitFactors limits) {
        return limits.services(UPSTREAM);
    }

    /**
     * Returns how long closing waits for the usage observers' last records.
     *
     * @param limits The factors.
     * @return {@link #CLOSING} under {@code machines}.
     */
    static Duration closing(final org.fuin.porelo.wire.LimitFactors limits) {
        return limits.machines(CLOSING);
    }

    /** {@link #UPSTREAM} under the account's factors. */
    private final Duration upstreamLimit;

    /** {@link #CLOSING} under the account's factors. */
    private final Duration closingLimit;

    /** {@link UnixHttp#IDLE} under the account's factors. */
    private final Duration idle;

    /**
     * Creates a broker as the constructor above does, its time limits under the account's factors.
     *
     * @param socket Path to bind.
     * @param upstream The agent's own destination.
     * @param exchange Turns a presented token into a credential and the scope it stands for.
     * @param authHeader The agent's own header.
     * @param authPrefix The agent's own prefix.
     * @param authQuery The agent's own URL parameter, or {@code null}.
     * @param headers Headers set on the agent's own requests beside its key, by name.
     * @param routes The other credentials' routes, by the credential a token is scoped to.
     * @param log Receives one line per request.
     * @param authorities The file of authorities the account adds, which need not exist.
     * @param usage The task's usage observation, or {@code null}.
     * @param limits The factors.
     */
    public VaultProxy(
            Path socket,
            String upstream,
            TokenExchange exchange,
            String authHeader,
            String authPrefix,
            @Nullable String authQuery,
            Map<String, String> headers,
            Map<String, Route> routes,
            java.util.function.Consumer<String> log,
            Path authorities,
            @Nullable Usage usage,
            org.fuin.porelo.wire.LimitFactors limits) {
        this.upstreamLimit = upstream(limits);
        this.closingLimit = closing(limits);
        this.idle = UnixHttp.idle(limits);
        this.usage = usage;
        this.ownHeaders = Map.copyOf(headers);
        this.routes = Map.copyOf(routes);
        this.authQuery = authQuery == null || authQuery.isBlank() ? null : authQuery;
        this.log = log;
        this.socket = socket;
        this.upstream =
                upstream.endsWith("/") ? upstream.substring(0, upstream.length() - 1) : upstream;
        this.exchange = exchange;
        this.authHeader = authHeader;
        this.authPrefix = authPrefix;
        // The authorities the account adds to the built-in ones, as every other client here.
        this.http =
                org.fuin.porelo.core.net.TrustedCertificates.builder(authorities)
                        .connectTimeout(connect(limits))
                        .followRedirects(HttpClient.Redirect.NEVER)
                        .build();

        server = bind(socket, "credential proxy", "vault socket");
    }

    /**
     * Binds a broker's socket: never over a live one, its directory owner-only before the socket
     * exists, the socket itself open to the container's subordinate uid. See the class comment.
     *
     * @param socket Path to bind.
     * @param serving What serves it, for a refusal to take over a live one.
     * @param named What the socket is, for a failure.
     * @return The bound server socket.
     */
    static ServerSocketChannel bind(Path socket, String serving, String named) {
        try {
            // Never over a live one. This socket answers with a credential; replacing it on the
            // strength of a pathname would orphan whoever was serving and leave two processes
            // disagreeing about which of them the container is talking to.
            org.fuin.porelo.wire.LiveSocket.refuseToStealFrom(socket, serving);
            Files.deleteIfExists(socket);
            Directories.create(socket.getParent());
            // Locked down BEFORE the socket exists, because this is what keeps other host users
            // out. A window in which the directory is traversable is the whole hole.
            Files.setPosixFilePermissions(
                    socket.getParent(),
                    Set.of(
                            PosixFilePermission.OWNER_READ,
                            PosixFilePermission.OWNER_WRITE,
                            PosixFilePermission.OWNER_EXECUTE));
            // Labelled as it is created: SELinux checks connectto against the socket, not the file.
            final ServerSocketChannel server = SocketContext.openUnixSocket();
            server.bind(UnixDomainSocketAddress.of(socket));
            // Deliberately permissive; see the class comment. The container's agent user is a
            // subordinate uid and cannot open an owner-only socket.
            Files.setPosixFilePermissions(
                    socket,
                    Set.of(
                            PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE,
                            PosixFilePermission.GROUP_READ, PosixFilePermission.GROUP_WRITE,
                            PosixFilePermission.OTHERS_READ, PosixFilePermission.OTHERS_WRITE));
            return server;
        } catch (IOException ex) {
            throw new SupervisorException("Could not bind the " + named + " " + socket, ex);
        }
    }

    /**
     * Returns the socket being served.
     *
     * @return Socket path.
     */
    public Path socket() {
        return socket;
    }

    /**
     * Serves until closed. Each connection is handled on its own virtual thread, so one slow
     * upstream response does not stall the next request.
     */
    @Override
    public void run() {
        while (running) {
            final SocketChannel channel;
            try {
                channel = server.accept();
            } catch (IOException ex) {
                // Closing the server socket lands here, which is the normal way out.
                return;
            }
            Thread.ofVirtual()
                    .start(
                            () -> {
                                try (SocketChannel open = channel) {
                                    handle(open);
                                } catch (IOException ex) {
                                    // A client that goes away mid-request is not this proxy's
                                    // problem to solve, and must not take the accept loop down with
                                    // it.
                                    return;
                                }
                            });
        }
    }

    private void handle(SocketChannel channel) throws IOException {

        final InputStream in = new java.io.BufferedInputStream(Channels.newInputStream(channel));
        final OutputStream out = Channels.newOutputStream(channel);

        final HttpHead head = HttpHead.read(in);
        if (head == null) {
            return;
        }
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
            return;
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
                            "{\"type\":\"error\",\"error\":{\"type\":\"authentication_error\","
                                    + "\"message\":\"porelo: the presented token is not this task's token\"}}"));
            out.flush();
            return;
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
                                    + "; resume the task to mint it again, or start tasks with a longer"
                                    + " --token-hours\"}}"));
            out.flush();
            return;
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
            return;
        }
        final TokenExchange.Granted granted = (TokenExchange.Granted) result;
        final String real = granted.credential();
        final Route route =
                granted.scope() == null ? own() : routes.getOrDefault(granted.scope(), own());

        final Reading reading =
                whole
                        ? assess(head.target(), body, head.value("content-encoding"))
                        : assess(head.target(), length, head.value("content-encoding"));
        if (reading != Reading.CLEAN) {
            refuse(out, head, reading);
            return;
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
                refuse(out, head, refused.reading());
                return;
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
            // Never the exception's own words, nor the target: either can carry what the request
            // named.
            log.accept(head.method() + " -> 400 the request target is not a valid address");
            out.write(
                    HttpHead.response(
                            400,
                            "Bad Request",
                            "{\"type\":\"error\",\"error\":{\"type\":\"invalid_request_error\","
                                    + "\"message\":\"porelo: the request target is not a valid address\"}}"));
            out.flush();
            return;
        }
        final Usage configured = usage;
        final UsageObservation observation =
                configured != null
                                && UsageRequest.observes(
                                        configured.declaration(), head.method(), head.target())
                        ? new UsageObservation(
                                new UsageReading(
                                        configured.agent() == null
                                                ? "of the task's agent"
                                                : configured.agent(),
                                        // No value of any query parameter: one may be a credential.
                                        Query.redacted(head.target()),
                                        request.plain(),
                                        request.asked(),
                                        configured.reader(),
                                        configured.declaration() == null
                                                ? java.util.List.of()
                                                : configured.declaration().headers(),
                                        log),
                                configured,
                                route.provider(),
                                granted.scope() == null ? configured.credential() : granted.scope(),
                                real,
                                presented(head))
                        : null;
        if (observation != null) {
            observations.add(observation);
            observation.whenDone(() -> observations.remove(observation));
        }
        final HttpResponse<InputStream> response;
        try {
            // A destination on this host is reached over its socket; HttpClient dials hosts only.
            if (!UnixUpstream.is(route.upstream())) {
                response = http.send(outbound, HttpResponse.BodyHandlers.ofInputStream());
            } else if (streamed == null) {
                response =
                        UnixHttp.send(
                                UnixUpstream.path(route.upstream()),
                                outbound,
                                request.body(),
                                idle);
            } else {
                response =
                        UnixHttp.send(
                                UnixUpstream.path(route.upstream()),
                                outbound,
                                streamed,
                                length,
                                idle);
            }
        } catch (UnixHttp.Unframed ex) {
            if (observation != null) {
                observation.start(false, 502);
                observation.finish(false);
            }
            // Never the answer's own bytes: what could not be framed is not repeated.
            log.accept(
                    head.method() + " -> 502 the answer could not be framed: " + ex.getMessage());
            out.write(
                    HttpHead.response(
                            502,
                            "Bad Gateway",
                            error(
                                    "api_error",
                                    "porelo: the destination answered in a form the gateway cannot"
                                            + " frame, so nothing was passed on")));
            out.flush();
            return;
        } catch (IOException | InterruptedException ex) {
            if (observation != null) {
                observation.start(false, 502);
                observation.finish(false);
            }
            if (ex instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            final Reading refused = streamed == null ? null : streamed.verdict();
            if (refused != null) {
                // The body was refused partway: the request was stopped before its end, so the
                // destination never had all of it, and the agent hears why.
                refuse(out, head, refused);
                return;
            }
            out.write(
                    HttpHead.response(
                            502,
                            "Bad Gateway",
                            "{\"type\":\"error\",\"error\":{\"type\":\"api_error\","
                                    + "\"message\":\"porelo: could not reach the provider\"}}"));
            out.flush();
            return;
        }

        final Reading late = streamed == null ? null : streamed.verdict();
        if (late != null) {
            // The destination answered before it had the whole body, and the rest was refused:
            // its answer is not passed on, as the request it answers was not the agent's.
            response.body().close();
            if (observation != null) {
                observation.start(false, 403);
                observation.finish(false);
            }
            refuse(out, head, late);
            return;
        }
        log.accept(
                head.method()
                        + " "
                        + Query.redacted(head.target())
                        + " -> "
                        + response.statusCode()
                        + " from the provider");
        boolean natural = false;
        try {
            writeResponse(out, response, observation);
            natural = true;
        } finally {
            if (observation != null) observation.finish(natural);
        }
    }

    /**
     * The answer to a withheld body. The same request is withheld again and a client retries a 5xx
     * or a 403 (measured with an agent CLI 0.163.0: 30 requests for a 502, 6 for a 403, 1 for a
     * 400), so it is a 400 - unless the provider itself failed for now, which a client is right to
     * back off from and retry.
     */
    private static byte[] withheld(final int upstream, final String message) {
        final boolean forNow = upstream >= 500 || upstream == 429;
        return HttpHead.response(
                forNow ? 502 : 400,
                forNow ? "Bad Gateway" : "Bad Request",
                error("api_error", message));
    }

    /**
     * Returns an error answer in the provider's vocabulary, with a message that may carry text from
     * elsewhere.
     *
     * @param type The error's type.
     * @param message What to say; quoted as JSON, so whatever it carries cannot break the answer.
     * @return The answer's body.
     */
    private static String error(final String type, final String message) {
        final Map<String, Object> inner = new java.util.LinkedHashMap<>();
        inner.put("type", type);
        inner.put("message", message);
        final Map<String, Object> outer = new java.util.LinkedHashMap<>();
        outer.put("type", "error");
        outer.put("error", inner);
        return org.fuin.porelo.wire.Json.write(outer);
    }

    /** What a request is, read for a token grant. */
    enum Reading {

        /** Nothing in it asks for a token: it goes on. */
        CLEAN,

        /** It asks the provider for a token: refused. */
        MINTS,

        /**
         * Its body is coded in a way the broker does not read, or in more than one: refused, never
         * forwarded unread.
         */
        UNSUPPORTED,

        /** Its body says it is coded and does not decode: refused. */
        UNREADABLE,

        /** Its body, as sent or unpacked, passes the body limit: refused. */
        TOO_LARGE,

        /** Its body breaks its own framing, or ends before it says it does: refused. */
        BROKEN
    }

    /**
     * Reads a request for a token grant, in its target's query and in its whole body, decoded.
     *
     * <p>The query was not read, a compressed body was read to its first 8 KiB and forwarded whole,
     * and a coding this did not know was scanned as raw bytes and forwarded: three ways to send a
     * grant past the refusal. Each is closed - a body is decoded in full up to the limit a body
     * has, and what cannot be read is refused rather than forwarded.
     *
     * <p>For a body read whole, a model request: the same reading a streamed body has, run over the
     * bytes in hand, bound by {@link #WHOLE_LIMIT}.
     *
     * @param target The request target, with its query.
     * @param body The request body, as it came.
     * @param coding Its {@code Content-Encoding}, or {@code null}.
     * @return What it is.
     */
    static Reading assess(final String target, final byte[] body, final @Nullable String coding) {
        final Reading head = assess(target, body.length, coding);
        if (head != Reading.CLEAN) {
            return head;
        }
        try (ScannedBody read =
                new ScannedBody(
                        new java.io.ByteArrayInputStream(body),
                        body.length,
                        coding(coding),
                        WHOLE_LIMIT,
                        WHOLE_LIMIT)) {
            read.transferTo(OutputStream.nullOutputStream());
            return Reading.CLEAN;
        } catch (final ScannedBody.Refused refused) {
            return refused.reading();
        } catch (final IOException ex) {
            return Reading.UNREADABLE;
        }
    }

    /**
     * Reads what a request says before its body: a grant in its query, a coding the broker does not
     * read, or a declared length past {@link #BODY_LIMIT}.
     *
     * @param target The request target, with its query.
     * @param length The declared length, or {@code -1} for chunks.
     * @param coding Its {@code Content-Encoding}, or {@code null}.
     * @return What it is, so far.
     */
    static Reading assess(final String target, final long length, final @Nullable String coding) {
        final int query = target.indexOf('?');
        if (query >= 0 && GrantScan.names(target.substring(query + 1))) {
            return Reading.MINTS;
        }
        final List<String> codings = codings(coding);
        if (codings.size() > 1
                || codings.size() == 1
                        && !List.of("gzip", "x-gzip", "deflate", "zstd").contains(codings.get(0))) {
            return Reading.UNSUPPORTED;
        }
        return length > BODY_LIMIT ? Reading.TOO_LARGE : Reading.CLEAN;
    }

    /** The codings a {@code Content-Encoding} names, lower case, without {@code identity}. */
    private static List<String> codings(final @Nullable String coding) {
        final List<String> codings = new java.util.ArrayList<>();
        if (coding != null) {
            for (final String each : coding.split(",")) {
                final String name = each.strip().toLowerCase(Locale.ROOT);
                if (!name.isEmpty() && !name.equals("identity")) {
                    codings.add(name);
                }
            }
        }
        return codings;
    }

    /** The one coding a body has, once {@link #assess} let it through, or {@code null}. */
    private static @Nullable String coding(final @Nullable String coding) {
        final List<String> codings = codings(coding);
        return codings.isEmpty() ? null : codings.get(0);
    }

    /**
     * Answers a refused request, saying why.
     *
     * @param out The agent's connection.
     * @param head The request.
     * @param reading Why it is refused.
     * @throws IOException If the answer cannot be written.
     */
    private void refuse(final OutputStream out, final HttpHead head, final Reading reading)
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
                            "{\"type\":\"error\",\"error\":{\"type\":\"permission_error\","
                                    + "\"message\":\"porelo: the broker holds this credential and buys or renews its tokens"
                                    + " itself; it cannot be renewed or exchanged for another from inside the container."
                                    + " The token the task holds is minted per task and ends with it\"}}"));
            out.flush();
            return;
        }
        // Refused, never forwarded unread: a body this cannot read is one it cannot say carries
        // no grant.
        final int status =
                switch (reading) {
                    case TOO_LARGE -> 413;
                    case UNSUPPORTED -> 415;
                    default -> 400;
                };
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
    private String presented(HttpHead head) {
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
            String real,
            Route route,
            boolean rewritten) {

        // Every parameter any route carries a key in is taken out, so a phantom in another route's
        // parameter never travels; the real key goes back in only where this route says.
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
        final String sent = local ? UnixUpstream.target(target) : target;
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
                                                + (route.authQuery() == null
                                                        ? sent
                                                        : Query.replace(
                                                                sent, route.authQuery(), real))))
                        .timeout(upstreamLimit)
                        .method(head.method(), body);

        final java.util.Set<String> keyHeaders = new java.util.HashSet<>(CREDENTIAL_HEADERS);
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
                    || rewritten && name.equals("content-encoding")) {
                continue;
            }
            request.header(head.names().get(i), head.values().get(i));
        }
        // The scan reads text, so the answer is asked for uncompressed. An agent's own 'gzip,
        // deflate, br' got every answer compressed, and every one was withheld as unreadable.
        request.header("Accept-Encoding", "identity");
        if (route.authQuery() == null) {
            request.header(route.authHeader(), route.authPrefix() + real);
        }
        route.headers().forEach(request::header);
        return request.build();
    }

    private Route own() {
        return new Route(
                upstream,
                authHeader,
                authPrefix,
                authQuery,
                ownHeaders,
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
     * Reads the start of an answer, so it can be judged before any of it is handed over.
     *
     * <p>Bounded and then streamed: a completion arrives as a long stream of events, and buffering
     * all of it to look at the first line would make every answer wait for its last byte. A
     * credential response is small and says what it is within the first bytes.
     *
     * @param body The upstream body.
     * @return What was read, which is all there was when the answer is shorter than the bound.
     * @throws IOException If the stream fails.
     */
    private static byte[] peek(InputStream body) throws IOException {
        final byte[] buffer = new byte[PEEK];
        int filled = 0;
        // Waits for the first bytes and then takes only what has already arrived. It waited for all
        // PEEK of them: an MCP server that sends one small event and then waits - a notification, a
        // progress event - reached the agent only once 8 KiB had piled up or the server closed
        // (measured: 3 s held for a 3 s pause). Whatever comes after is scanned chunk by chunk
        // below, so a credential later in the answer still never crosses.
        while (filled < PEEK) {
            final int read = body.read(buffer, filled, PEEK - filled);
            if (read < 0) {
                break;
            }
            filled += read;
            if (body.available() <= 0) {
                break;
            }
        }
        return java.util.Arrays.copyOf(buffer, filled);
    }

    /**
     * Says why an answer cannot be checked for a credential, or {@code null} when it can.
     *
     * <p>Two cases, and both are blindness rather than suspicion. A body in any content coding but
     * {@code identity} reaches the scan as compressed bytes, in which a member name is simply not
     * present to be found. A media type outside {@link #UNDERSTOOD_TYPES} may frame a credential in
     * a way the scan does not look for at all.
     *
     * <p>An answer with no body is not refused: there is nothing in it to carry a credential, and
     * refusing one would break every {@code 204} and every redirect. That is decided on the bytes
     * that actually arrived rather than on a declared length - a chunked answer declares none, and
     * an empty one would have been refused for saying nothing about a body it does not have.
     *
     * <p>An answer that declares no type is read by its first bytes: a provider answers an agent
     * turn so. A body that opens as neither JSON nor events stays refused; one that opens as events
     * is held to {@link EventFraming} as it streams, since its opening says nothing about the rest.
     *
     * @param response The upstream answer.
     * @param first The body's first bytes, read before judging.
     * @return What makes it unreadable, or {@code null}.
     */
    @org.jspecify.annotations.Nullable
    private static String whyUnreadable(HttpResponse<InputStream> response, byte[] first) {
        final String coding =
                response.headers()
                        .firstValue("content-encoding")
                        .map(value -> value.trim().toLowerCase(Locale.ROOT))
                        .orElse("identity");
        if (!"identity".equals(coding)) {
            return "content-encoding " + coding;
        }
        if (first.length == 0) {
            return null;
        }
        final String media = media(response);
        if (media.isEmpty()) {
            return startsAsJsonOrEvents(first) ? null : "no content-type";
        }
        return UNDERSTOOD_TYPES.contains(media) ? null : "content-type " + media;
    }

    /** The declared media type without its parameters, empty when none is declared. */
    private static String media(HttpResponse<InputStream> response) {
        final String type = response.headers().firstValue("content-type").orElse("");
        return type.split(";", 2)[0].trim().toLowerCase(Locale.ROOT);
    }

    /**
     * Says whether a body opens as JSON or as server-sent events, the two framings the scan reads.
     *
     * @param first The body's first bytes.
     * @return Whether the first text after a byte order mark and whitespace is an object, an array
     *     or an event field.
     */
    static boolean startsAsJsonOrEvents(final byte[] first) {
        final int at = opening(first);
        if (at >= first.length) {
            return false;
        }
        return opensAsJson(first, at) || opensAsEvents(first, at);
    }

    /**
     * Says whether the text opens a JSON object whose first member is quoted or an array of
     * objects, arrays or strings: "[tokens]", an INI section, and "{access_token: x}", YAML, open
     * neither.
     */
    private static boolean opensAsJson(final byte[] first, final int at) {
        if (at >= first.length || first[at] != '{' && first[at] != '[') {
            return false;
        }
        final int next = meaningAfter(first, at + 1);
        return next < first.length
                && (first[at] == '{' ? "\"}" : "{[\"]").indexOf(first[next]) >= 0;
    }

    /** Where the next byte that is not JSON whitespace is, or the length when there is none. */
    private static int meaningAfter(final byte[] first, final int from) {
        int next = from;
        while (next < first.length
                && (first[next] == ' '
                        || first[next] == '\t'
                        || first[next] == '\n'
                        || first[next] == '\r')) {
            next++;
        }
        return next;
    }

    static boolean opensAsEvents(final byte[] first) {
        return opensAsEvents(first, opening(first));
    }

    private static boolean opensAsEvents(final byte[] first, final int at) {
        return EVENT_FIELDS.stream().anyMatch(field -> opensWith(first, at, field));
    }

    /**
     * Says whether too few bytes have arrived to tell the opening, so that more must be read before
     * judging: whitespace alone, part of a byte order mark, or part of an event field.
     */
    static boolean undecided(final byte[] first) {
        if (first.length < BOM.length
                && java.util.Arrays.equals(first, java.util.Arrays.copyOf(BOM, first.length))) {
            return true;
        }
        final int at = opening(first);
        if (at >= first.length) {
            return true;
        }
        if ((first[at] == '{' || first[at] == '[') && meaningAfter(first, at + 1) >= first.length) {
            return true;
        }
        final int left = first.length - at;
        return EVENT_FIELDS.stream()
                .anyMatch(
                        field ->
                                left < field.length()
                                        && opensWith(first, at, field.substring(0, left)));
    }

    /** Where the text starts after a byte order mark and JSON whitespace. */
    private static int opening(final byte[] first) {
        int at =
                first.length >= BOM.length
                                && java.util.Arrays.equals(
                                        java.util.Arrays.copyOf(first, BOM.length), BOM)
                        ? BOM.length
                        : 0;
        while (at < first.length
                && (first[at] == ' '
                        || first[at] == '\t'
                        || first[at] == '\n'
                        || first[at] == '\r')) {
            at++;
        }
        return at;
    }

    private static boolean opensWith(final byte[] first, final int at, final String field) {
        if (first.length - at < field.length()) {
            return false;
        }
        for (int each = 0; each < field.length(); each++) {
            if (first[at + each] != field.charAt(each)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Reads on until an untyped body's opening can be told, within the peek's bound: a first read
     * of only "ev" or a newline would otherwise withhold a stream of events.
     */
    private static byte[] decided(final InputStream body, final byte[] first) throws IOException {
        byte[] read = first;
        while (read.length < PEEK && undecided(read)) {
            final byte[] more = new byte[PEEK - read.length];
            final int got = body.read(more);
            if (got < 0) {
                break;
            }
            final byte[] joined = java.util.Arrays.copyOf(read, read.length + got);
            System.arraycopy(more, 0, joined, read.length, got);
            read = joined;
        }
        return read;
    }

    /**
     * Streams the provider's answer back without buffering it.
     *
     * <p>Streaming rather than collecting, because a completion arrives as server-sent events over
     * a response that stays open: buffering it would hold the whole answer and deliver it at the
     * end, which reads to a user as the agent having hung.
     */
    private void writeResponse(
            OutputStream out,
            HttpResponse<InputStream> response,
            @Nullable UsageObservation observation)
            throws IOException {

        final InputStream upstreamBody = response.body();
        final boolean untyped = media(response).isEmpty();
        final CredentialScan scan = new CredentialScan();
        if (observation != null) {
            observation.start(media(response).equals("text/event-stream"), response.statusCode());
            observation.headers(response.headers().map());
        }
        final byte[] peeked = peek(upstreamBody);
        final byte[] first = untyped && peeked.length > 0 ? decided(upstreamBody, peeked) : peeked;
        if (observation != null)
            observation.start(
                    media(response).equals("text/event-stream")
                            || untyped && first.length > 0 && opensAsEvents(first, opening(first)),
                    response.statusCode());
        final String framed = whyUnreadable(response, first);
        final EventFraming framing =
                framed == null && untyped && first.length > 0 && !opensAsJson(first, opening(first))
                        ? new EventFraming()
                        : null;
        String unreadable = framed;
        byte[] judged = first;
        boolean ended = false;
        if (framing != null) {
            // Read on until the framing has passed something, so a refusal is still a status:
            // a first read of "data: " alone would otherwise send the headers before the value.
            final java.io.ByteArrayOutputStream passed = new java.io.ByteArrayOutputStream();
            try {
                passed.writeBytes(framing.pass(first, first.length));
                int total = first.length;
                final byte[] more = new byte[PEEK];
                while (passed.size() == 0 && !ended && total < PEEK) {
                    final int got = upstreamBody.read(more, 0, PEEK - total);
                    if (got < 0) {
                        passed.writeBytes(framing.end());
                        ended = true;
                    } else {
                        total += got;
                        passed.writeBytes(framing.pass(more, got));
                    }
                }
            } catch (EventFraming.Refused refused) {
                unreadable = "no content-type, and not events of JSON: " + refused.getMessage();
            }
            judged = passed.toByteArray();
        }
        final String upstream = "upstream " + response.statusCode();
        if (unreadable != null) {
            upstreamBody.close();
            if (observation != null) observation.withheld();
            log.accept("answer withheld: its framing could not be checked");
            out.write(
                    withheld(
                            response.statusCode(),
                            "porelo: the provider answered in a form this proxy cannot check for credentials ("
                                    + upstream
                                    + ", "
                                    + unreadable
                                    + "), so nothing was passed on"));
            out.flush();
            return;
        }
        if (scan.sees(judged, judged.length)) {
            // The one exchange whose answer is itself a credential. Measured with a stub provider:
            // the container received access_token and refresh_token verbatim, which is the single
            // thing the phantom token exists to prevent. What the provider did upstream cannot be
            // undone from here - it may already have rotated - so this stops the answer rather than
            // the act, and says so plainly.
            upstreamBody.close();
            if (observation != null) observation.withheld();
            log.accept("answer withheld: it carried a credential");
            out.write(
                    withheld(
                            response.statusCode(),
                            "porelo: the provider answered with a credential, which this"
                                    + " container may not have ("
                                    + upstream
                                    + "); nothing was passed on"));
            out.flush();
            return;
        }

        final StringBuilder head =
                new StringBuilder("HTTP/1.1 ").append(response.statusCode()).append(" \r\n");
        response.headers()
                .map()
                .forEach(
                        (name, values) -> {
                            if (!forwardable(name)) {
                                return;
                            }
                            for (final String value : values) {
                                head.append(name).append(": ").append(value).append("\r\n");
                            }
                        });
        // Chunked, because the length is not known until the stream ends.
        head.append("Transfer-Encoding: chunked\r\nConnection: close\r\n\r\n");
        if (observation != null) observation.agent();
        out.write(head.toString().getBytes(StandardCharsets.UTF_8));
        out.flush();

        try (InputStream body = upstreamBody) {
            if (observation != null) observation.accept(judged, judged.length);
            chunk(out, judged, judged.length);
            if (observation != null) observation.provider();
            final byte[] buffer = new byte[8192];
            int read;
            while ((read = body.read(buffer)) != -1) {
                if (read == 0) {
                    continue;
                }
                final byte[] passed = framing == null ? buffer : cutOff(framing, buffer, read);
                final int length = framing == null ? read : passed.length;
                if (scan.sees(passed, length)) {
                    // The headers have already gone, so there is no status left to answer with: the
                    // only thing that still withholds the credential is to stop writing and drop
                    // the connection. The agent sees a truncated answer, which is what a failure
                    // looks like, and the credential does not cross.
                    //
                    // Scanning only the first few thousand bytes and streaming the rest unread was
                    // the earlier shape, and a credential after that point reached the container. A
                    // partial check on a stream is not a check.
                    log.accept("answer cut off: it carried a credential after the first bytes");
                    out.flush();
                    throw new IOException(
                            "The provider's answer carried a credential"
                                    + " partway through; nothing further was passed on");
                }
                if (observation != null) {
                    observation.accept(passed, length);
                    observation.agent();
                }
                chunk(out, passed, length);
                if (observation != null) observation.provider();
            }
            if (framing != null && !ended) {
                final byte[] tail = cutOff(framing, null, 0);
                if (scan.sees(tail, tail.length)) {
                    log.accept("answer cut off: it carried a credential after the first bytes");
                    out.flush();
                    throw new IOException(
                            "The provider's answer carried a credential"
                                    + " partway through; nothing further was passed on");
                }
                if (observation != null) {
                    observation.accept(tail, tail.length);
                    observation.agent();
                }
                chunk(out, tail, tail.length);
                if (observation != null) observation.provider();
            }
        }
        // Before the last chunk: an agent that closes on reading it had the whole answer.
        if (observation != null) observation.finish(true);
        out.write("0\r\n\r\n".getBytes(StandardCharsets.UTF_8));
        out.flush();
    }

    /**
     * Writes one chunk of the answer, flushed, or streamed events arrive in batches and the agent
     * looks slower than it is; nothing at all when there is nothing to pass on.
     */
    private static void chunk(final OutputStream out, final byte[] data, final int length)
            throws IOException {
        if (length == 0) {
            return;
        }
        out.write((Integer.toHexString(length) + "\r\n").getBytes(StandardCharsets.UTF_8));
        out.write(data, 0, length);
        out.write("\r\n".getBytes(StandardCharsets.UTF_8));
        out.flush();
    }

    /**
     * Passes the next read through the framing, or ends it when {@code read} is null; untyped
     * events that stop being events of JSON are cut off, as a credential is once the headers went.
     */
    private byte[] cutOff(
            final EventFraming framing, final byte @Nullable [] read, final int length)
            throws IOException {
        try {
            return read == null ? framing.end() : framing.pass(read, length);
        } catch (EventFraming.Refused refused) {
            log.accept("answer cut off: untyped events stopped being events of JSON");
            throw new IOException(
                    "The provider's untyped answer stopped being events of JSON partway through ("
                            + refused.getMessage()
                            + "); nothing further was passed on",
                    refused);
        }
    }

    /**
     * Returns the headers this proxy refuses to forward, for tests and documentation.
     *
     * @return Header names, lower case.
     */
    public static List<String> strippedHeaders() {
        return List.copyOf(CREDENTIAL_HEADERS);
    }

    /** Stops serving and gives bounded observers time to retain their last records. */
    @Override
    public void close() {
        running = false;
        try {
            server.close();
        } catch (IOException ex) {
            // Nothing useful to do while shutting down.
        }
        http.shutdownNow();
        final long deadline = System.nanoTime() + closingLimit.toNanos();
        final List<UsageObservation> finishing = List.copyOf(observations);
        finishing.forEach(observation -> observation.finish(false));
        finishing.forEach(observation -> observation.awaitUntil(deadline));
        http.close();
        try {
            Files.deleteIfExists(socket);
        } catch (IOException ex) {
            // The socket lives in the runtime directory, which the kernel clears at session end.
        }
    }
}
