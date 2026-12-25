package org.fuin.porelo.supervisor;

import static org.fuin.porelo.supervisor.ProxyResponse.error;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.UnixDomainSocketAddress;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.channels.Channels;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Semaphore;
import org.fuin.porelo.forge.http.HttpObserver;
import org.fuin.porelo.supervisor.ProxyResponse.Reading;
import org.fuin.porelo.wire.Directories;
import org.fuin.porelo.wire.SocketContext;
import org.jspecify.annotations.Nullable;

/**
 * Turns a phantom token into a real credential, on the way out.
 *
 * <p>One proxy per task container, listening on a port of this host's loopback, which the task
 * reaches through its network, on a unix socket a relay in the task goes to, or on both. The agent
 * presents the phantom token it was given; the proxy checks it, <strong>removes every credential
 * header the agent sent</strong>, adds the real one, and reissues the request upstream over TLS.
 * The real credential is read per request and never handed to the container, so an agent that leaks
 * what it holds has leaked something that stops working when the task ends.
 *
 * <p><strong>Every account of the host reaches a port</strong>, so the owner of each connection
 * there is looked up before a byte of it is read, and another account's is closed. What crosses the
 * loopback is plain HTTP. The token is asked for in each request, on the port as on the socket.
 *
 * <p><strong>The socket's directory carries its access control, not the socket file.</strong>
 * Measured: a rootless container's unprivileged user is a subordinate uid on the host, so it cannot
 * open a {@code 0600} socket the host user owns - the connection fails outright. Podman's {@code
 * --userns=keep-id} would fix that, but only by pinning the agent's uid in the image, and Porelo
 * deliberately does not pin one because {@code 1000} is already taken on common bases (the agent is
 * {@code 1001} on {@code ubuntu:24.04}). So the socket itself is group- and world-writable and its
 * parent directory is {@code 0700}: no other host user can traverse to it.
 *
 * <p>The provider's host itself stays reachable for the task: an agent with a compiled-in base URL
 * that ignores this proxy sends the provider the phantom token, which is worth nothing there. See
 * {@link org.fuin.porelo.agent.api.ProviderRoute}.
 *
 * <p>{@link #AT_ONCE} connections are served at once, those of the port and the socket together.
 * The next one waits and is not closed, since a closed one looks to an agent like a failed
 * provider.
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
    static final Set<String> UNDERSTOOD_TYPES = Set.of("application/json", "text/event-stream");

    /** How a line of server-sent events starts; a lone colon opens a comment. */
    static final List<String> EVENT_FIELDS = List.of("event:", "data:", "id:", "retry:", ":");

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
     * The headers of a trace and what travels with it, dropped from a task's request: the task
     * chooses what they hold, and passed on they would carry its text to the destination and put
     * its work into another's trace.
     */
    static final Set<String> TRACE_HEADERS = Set.of("traceparent", "tracestate", "baggage");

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
    static final String LOCAL = "http://localhost";

    /**
     * How many connections are served at once. The program's scope allows 256 processes and
     * threads, and the client for the way out may make ordinary threads as it needs them; an agent
     * with several sub-agents needs tens.
     */
    static final int AT_ONCE = 64;

    /** How many connections of the port are taken together before their owners are looked up. */
    static final int MAX_TAKEN = 256;

    /** How many connections to the port may wait to be accepted. */
    private static final int WAITING = 4096;

    /** How long a listener waits for a place at most before it looks at an end again. */
    private static final Duration LOOK = Duration.ofSeconds(1);

    /**
     * Where a broker listens: a port, a socket, or both.
     *
     * @param socket The socket to bind, or {@code null} for none.
     * @param port The port to bind, or {@code null} for none.
     */
    public record Listening(@Nullable Path socket, @Nullable Port port) {

        /** Constructor that refuses a broker nobody could reach. */
        public Listening {
            if (socket == null && port == null) {
                throw new IllegalArgumentException("a broker listens on a port or a socket");
            }
        }

        /**
         * Returns a broker's place on a socket alone.
         *
         * @param socket The socket to bind.
         * @return The place.
         */
        public static Listening on(Path socket) {
            return new Listening(socket, null);
        }
    }

    /**
     * A port of this host's loopback, on 127.0.0.1 alone.
     *
     * @param number The port, which may be held for the task; zero picks a free one.
     * @param account Which account's connections are served.
     */
    public record Port(int number, SameAccount account) {}

    private final @Nullable Path socket;

    /** The port bound, or zero for none. */
    private final int port;

    /** One for each place this listens at. */
    private final List<Acceptor> acceptors;

    /** Fair, so that neither the port nor the socket keeps the other waiting. */
    private final Semaphore serving = new Semaphore(AT_ONCE, true);

    private final String upstream;

    private final TokenExchange exchange;

    private final String authHeader;

    private final String authPrefix;

    private final @org.jspecify.annotations.Nullable String authQuery;

    private final Map<String, Route> routes;

    private final Map<String, String> ownHeaders;

    private final HttpClient http;

    private final HttpObserver observer;

    private final McpSpans spans;

    /** The requests not answered to their end yet. */
    private final Set<PassedOn> passing = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** What is open of the MCP calls, whose spans end with the requests below them. */
    private final Set<McpExchange> calling = java.util.concurrent.ConcurrentHashMap.newKeySet();

    private final java.util.function.Consumer<String> log;

    private final @Nullable Usage usage;

    private final @Nullable McpJournal journal;

    /** What is remembered of each MCP server outside of Porelo, by its name. */
    private final Map<String, McpMemory> memories;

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
            @Nullable String provider,
            @Nullable String name,
            Kind kind,
            McpJudge judge) {

        /** What a route leads to, which says whether its messages are read. */
        public enum Kind {
            /** A service whose requests are passed on unread but for a token grant. */
            OTHER,
            /** An MCP server outside of Porelo, read by {@link McpExchange}. */
            MCP,
            /** The task's own MCP endpoint, which judges its calls itself. */
            OWN_MCP
        }

        /** Constructor for a route whose messages are not read. */
        public Route(
                String upstream,
                String authHeader,
                String authPrefix,
                @Nullable String authQuery,
                Map<String, String> headers,
                @Nullable String provider) {
            this(
                    upstream,
                    authHeader,
                    authPrefix,
                    authQuery,
                    headers,
                    provider,
                    null,
                    Kind.OTHER,
                    McpJudge.PASS);
        }

        /**
         * Returns the route to an MCP server outside of Porelo.
         *
         * @param name The name the project file gives the server.
         * @param upstream Its one address.
         * @param authHeader The header its key goes in, when it takes one.
         * @param authPrefix The prefix.
         * @param authQuery The URL parameter instead, or {@code null}.
         * @param judge Decides about each message.
         * @return The route.
         */
        public static Route mcp(
                String name,
                String upstream,
                String authHeader,
                String authPrefix,
                @Nullable String authQuery,
                McpJudge judge) {
            return new Route(
                    upstream,
                    authHeader,
                    authPrefix,
                    authQuery,
                    Map.of(),
                    null,
                    name,
                    Kind.MCP,
                    judge);
        }

        /**
         * Returns this route as the one of the task's own MCP endpoint.
         *
         * @param endpoint The endpoint's name.
         * @return The route.
         */
        public Route ownMcp(String endpoint) {
            return new Route(
                    upstream,
                    authHeader,
                    authPrefix,
                    authQuery,
                    headers,
                    provider,
                    endpoint,
                    Kind.OWN_MCP,
                    McpJudge.PASS);
        }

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
         * @param provider The model provider it leads to, or {@code null}.
         * @param name The MCP server's name, or {@code null} for another service.
         * @param kind What it leads to.
         * @param judge Decides about each message of an MCP server outside of Porelo.
         */
        public Route {
            if (kind == Kind.MCP && name == null) {
                throw new IllegalArgumentException("a route to an MCP server names it");
            }
            // An MCP server has one address, sent as it is declared.
            upstream =
                    kind != Kind.MCP && upstream.endsWith("/")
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
                Listening.on(socket),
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
                org.fuin.porelo.wire.LimitFactors.DEFAULT,
                null,
                HttpObserver.NONE,
                McpSpans.NONE);
    }

    /** How long a connect to an upstream may take. */
    static final Duration CONNECT = Duration.ofSeconds(30);

    /** How long one request passed on to an upstream may take. */
    static final Duration UPSTREAM = Duration.ofMinutes(10);

    /** How long an MCP server may take to accept an answer of the gateway's own. */
    static final Duration ANSWERING = Duration.ofSeconds(30);

    private static final String MCP_SESSION = "Mcp-Session-Id";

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
     * Returns how long an MCP server may take to accept an answer of the gateway's own.
     *
     * @param limits The factors.
     * @return The time limit.
     */
    static Duration answering(final org.fuin.porelo.wire.LimitFactors limits) {
        return limits.services(ANSWERING);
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

    /** The places for the gateway's own answers on their way to each MCP server. */
    private final Map<String, Semaphore> answering;

    /** {@link #ANSWERING} under the account's factors. */
    private final Duration answeringLimit;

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
     * @param journal The task's journal of MCP calls, which every route to an MCP server outside of
     *     Porelo needs; {@code null} without one.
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
            org.fuin.porelo.wire.LimitFactors limits,
            @Nullable McpJournal journal) {
        this(
                Listening.on(socket),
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
                limits,
                journal,
                HttpObserver.NONE,
                McpSpans.NONE);
    }

    /**
     * Creates a broker as the constructor above does, an observer told of every request it passes
     * on: the destination's name, never what the task asked there.
     *
     * @param listening Where it listens.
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
     * @param journal The task's journal of MCP calls, or {@code null}, as above.
     * @param observer What is told of every request.
     * @param spans Records the calls to MCP servers, by the same telemetry as the observer.
     */
    public VaultProxy(
            Listening listening,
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
            org.fuin.porelo.wire.LimitFactors limits,
            @Nullable McpJournal journal,
            HttpObserver observer,
            McpSpans spans) {
        this.observer = observer;
        this.spans = spans;
        this.journal = journal;
        final Map<String, McpMemory> remembered = new java.util.HashMap<>();
        routes.values().stream()
                .filter(route -> route.kind() == Route.Kind.MCP)
                .forEach(
                        route -> {
                            final String name =
                                    java.util.Objects.requireNonNull(route.name(), "checked");
                            final McpJournal kept =
                                    java.util.Objects.requireNonNull(
                                            journal, "an MCP server needs the task's journal");
                            remembered.put(
                                    name, new McpMemory(() -> kept.digests(name), WHOLE_LIMIT));
                        });
        this.memories = Map.copyOf(remembered);
        final Map<String, Semaphore> places = new java.util.HashMap<>();
        routes.values().stream()
                .filter(route -> route.kind() != Route.Kind.OTHER)
                .map(Route::name)
                .filter(java.util.Objects::nonNull)
                .forEach(name -> places.put(name, new Semaphore(McpBack.AT_ONCE)));
        this.answering = Map.copyOf(places);
        this.upstreamLimit = upstream(limits);
        this.answeringLimit = answering(limits);
        this.closingLimit = closing(limits);
        this.idle = UnixHttp.idle(limits);
        this.usage = usage;
        this.ownHeaders = Map.copyOf(headers);
        this.routes = Map.copyOf(routes);
        this.authQuery = authQuery == null || authQuery.isBlank() ? null : authQuery;
        this.log = log;
        this.socket = listening.socket();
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

        final List<Acceptor> bound = new java.util.ArrayList<>();
        final Port wanted = listening.port();
        if (wanted == null) {
            this.port = 0;
        } else {
            final ServerSocketChannel listener = bind(wanted.number());
            this.port = listener.socket().getLocalPort();
            bound.add(new Acceptor(listener, wanted.account()::admitted, MAX_TAKEN, serving, LOOK));
        }
        if (this.socket != null) {
            try {
                // One at a time: whoever reaches it is this task, so there is nobody to look up.
                bound.add(
                        new Acceptor(
                                bind(this.socket, "credential proxy", "vault socket"),
                                (peers, here) -> Set.of(),
                                1,
                                serving,
                                LOOK));
            } catch (RuntimeException ex) {
                bound.forEach(Acceptor::close);
                throw ex;
            }
        }
        this.acceptors = List.copyOf(bound);
    }

    /** Binds the broker's port, on the loopback alone. */
    private static ServerSocketChannel bind(int port) {
        final InetSocketAddress address =
                new InetSocketAddress(InetAddress.ofLiteral("127.0.0.1"), port);
        try {
            return HeldPorts.listener(address, WAITING);
        } catch (IOException ex) {
            throw new SupervisorException(
                    "Could not bind the credential proxy to 127.0.0.1:"
                            + port
                            + ": "
                            + ex.getMessage(),
                    ex);
        }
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
     * @throws IllegalStateException If it serves none.
     */
    public Path socket() {
        if (socket == null) {
            throw new IllegalStateException("this broker serves no socket");
        }
        return socket;
    }

    /**
     * Returns the port being served, which matters when zero was asked for.
     *
     * @return The port, or zero when it serves none.
     */
    public int port() {
        return port;
    }

    /**
     * Tells whether it was closed, or ended by itself.
     *
     * @return {@code true} once {@link #close()} was called.
     */
    public boolean closed() {
        return !running;
    }

    /**
     * Serves until closed, or until one of its listeners keeps failing. Each connection is handled
     * on its own virtual thread, so one slow upstream response does not stall the next request.
     */
    @Override
    public void run() {
        final CountDownLatch ended = new CountDownLatch(1);
        for (final Acceptor each : acceptors) {
            Thread.ofPlatform()
                    .name("porelo-vault-accept")
                    .daemon(true)
                    .start(
                            () -> {
                                try {
                                    each.accept(this::serve);
                                } catch (InterruptedException ex) {
                                    Thread.currentThread().interrupt();
                                } finally {
                                    ended.countDown();
                                }
                            });
        }
        try {
            ended.await();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } finally {
            acceptors.forEach(Acceptor::close);
        }
    }

    /** Handles one connection that has a place, and gives the place back once it is closed. */
    private void serve(SocketChannel channel) {
        Thread.ofVirtual()
                .start(
                        () -> {
                            try (SocketChannel open = channel) {
                                handle(open);
                            } catch (IOException ex) {
                                // A client that goes away mid-request is not this proxy's problem
                                // to solve.
                                return;
                            } finally {
                                serving.release();
                            }
                        });
    }

    private void handle(SocketChannel channel) throws IOException {

        final InputStream in = new java.io.BufferedInputStream(Channels.newInputStream(channel));
        final OutputStream out = Channels.newOutputStream(channel);

        final HttpHead head = HttpHead.read(in);
        if (head == null) {
            return;
        }
        final ProxyRequest requests =
                new ProxyRequest(
                        upstream,
                        exchange,
                        authHeader,
                        authPrefix,
                        authQuery,
                        routes,
                        ownHeaders,
                        usage,
                        upstreamLimit,
                        log,
                        journal,
                        memories,
                        spans);
        final ProxyRequest.Prepared prepared = requests.prepare(head, in, out);
        if (prepared == null) {
            return;
        }
        // Closed whatever became of the request, so a call without an answer is journaled too.
        final PassedOn passed =
                new PassedOn(observer, destination(prepared.route()), head.method());
        final McpExchange called = prepared.mcp();
        passing.add(passed);
        if (called != null) {
            calling.add(called);
        }
        if (!running) {
            // Asked after it was added: a broker that closes meanwhile may have missed it.
            passed.brokenOff("Closed");
            passed.close();
            if (called != null) {
                called.brokenOff();
            }
        }
        try (passed;
                McpExchange mcp = called) {
            try {
                pass(requests, prepared, mcp, passed, head, out);
            } catch (IOException | RuntimeException ex) {
                passed.brokenOff(ex.getClass().getSimpleName());
                if (mcp != null) {
                    mcp.brokenOff();
                }
                throw ex;
            }
        } finally {
            passing.remove(passed);
            if (called != null) {
                calling.remove(called);
            }
        }
    }

    /** Sends a prepared request on and its answer back. */
    private void pass(
            ProxyRequest requests,
            ProxyRequest.Prepared prepared,
            @Nullable McpExchange mcp,
            PassedOn passed,
            HttpHead head,
            OutputStream out)
            throws IOException {
        final TokenExchange.Granted granted = prepared.granted();
        final String real = prepared.real();
        final Route route = prepared.route();
        final UsageRequest request = prepared.request();
        final HttpRequest outbound = prepared.outbound();
        final ScannedBody streamed = prepared.streamed();
        final long length = prepared.length();
        final Usage configured = usage;
        final UsageObservation observation =
                configured != null
                                && real != null
                                && route.kind() != Route.Kind.MCP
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
                                requests.presented(head))
                        : null;
        if (observation != null) {
            observations.add(observation);
            observation.whenDone(() -> observations.remove(observation));
        }
        final HttpResponse<InputStream> response;
        try {
            // A destination on this host is reached over its socket; HttpClient dials hosts only.
            if (!UnixUpstream.is(route.upstream())) {
                response = passed.send(http, outbound);
            } else if (streamed == null) {
                response =
                        passed.send(
                                UnixUpstream.path(route.upstream()),
                                outbound,
                                request.body(),
                                idle);
            } else {
                response =
                        passed.send(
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
                requests.refuse(out, head, refused);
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
            passed.close();
            if (observation != null) {
                observation.start(false, 403);
                observation.finish(false);
            }
            requests.refuse(out, head, late);
            return;
        }
        log.accept(
                head.method()
                        + " "
                        + Query.redacted(head.target())
                        + " -> "
                        + response.statusCode()
                        + " from the provider");
        final HttpResponse<InputStream> read;
        try {
            read =
                    mcp == null
                            ? response
                            : mcp.answer(
                                    response,
                                    new McpBack(
                                            message ->
                                                    answerBack(
                                                            destination(route),
                                                            outbound,
                                                            response,
                                                            message),
                                            route.name(),
                                            journal,
                                            java.util.Objects.requireNonNull(
                                                    answering.get(route.name()),
                                                    "made with the routes")));
        } catch (McpExchange.Refused refused) {
            log.accept("mcp answer withheld: " + refused.getMessage());
            passed.close();
            if (mcp != null) {
                mcp.brokenOff();
            }
            if (observation != null) {
                observation.withheld();
                observation.finish(false);
            }
            out.write(refused.answer());
            out.flush();
            return;
        }
        boolean natural = false;
        try {
            new ProxyResponse(log, route.kind() != Route.Kind.MCP)
                    .writeResponse(out, read, observation);
            natural = true;
        } finally {
            if (observation != null) observation.finish(natural);
        }
    }

    /**
     * The name a request's destination has in the trace: an MCP server's as the project file names
     * it, a provider's, else a fixed word. Never the credential's: a person chose it, and it may
     * say who their customer is. Never an address either, whatever stands in the server's name.
     */
    static String destination(final Route route) {
        if (route.kind() != Route.Kind.OTHER) {
            final String name = route.name();
            return name != null && org.fuin.porelo.core.project.CredentialName.allowed(name)
                    ? name
                    : "mcp";
        }
        return route.provider() != null ? route.provider() : OAuthHttp.UNNAMED;
    }

    static boolean opensAsEvents(final byte[] first) {
        return ProxyResponse.opensAsEvents(first);
    }

    static boolean undecided(final byte[] first) {
        return ProxyResponse.undecided(first);
    }

    /**
     * Returns the headers this proxy refuses to forward, for tests and documentation.
     *
     * @return Header names, lower case.
     */
    public static List<String> strippedHeaders() {
        return ProxyRequest.strippedHeaders();
    }

    /**
     * Posts the gateway's own answer to an MCP server's request, a call of its own beside the
     * stream the request came in.
     *
     * @param destination The server's name.
     * @param asked The request that stream answers, as it went to the server: with its key and
     *     without any trace of the task.
     * @param response Its answer, which may have opened the session.
     * @param message The answer to post.
     * @return The server's status.
     */
    private int answerBack(
            final String destination,
            final HttpRequest asked,
            final HttpResponse<?> response,
            final byte[] message)
            throws IOException, InterruptedException {
        final HttpRequest.Builder request =
                HttpRequest.newBuilder(asked, (name, value) -> !describesTheAsked(name))
                        .timeout(answeringLimit)
                        .header("Accept", "application/json, text/event-stream")
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofByteArray(message));
        if (asked.headers().firstValue(MCP_SESSION).isEmpty()) {
            response.headers()
                    .firstValue(MCP_SESSION)
                    .ifPresent(id -> request.header(MCP_SESSION, id));
        }
        try (PassedOn passed = new PassedOn(observer, destination, "POST")) {
            final HttpResponse<InputStream> said = passed.send(http, request.build());
            // Closed unread: nothing in it is for the task, and it may have no end.
            said.body().close();
            return said.statusCode();
        }
    }

    /** Whether a header describes the request it came with, and not the server or the session. */
    private static boolean describesTheAsked(final String header) {
        final String name = header.toLowerCase(Locale.ROOT);
        return Set.of("accept", "content-type", "last-event-id", "mcp-method", "mcp-name")
                        .contains(name)
                || name.startsWith("mcp-param-");
    }

    /** Stops serving and gives bounded observers time to retain their last records. */
    @Override
    public void close() {
        running = false;
        acceptors.forEach(Acceptor::close);
        http.shutdownNow();
        for (final PassedOn each : List.copyOf(passing)) {
            each.brokenOff("Closed");
            each.close();
        }
        // Here and not by their own threads: one may hang in a write to a task that reads no more.
        List.copyOf(calling).forEach(McpExchange::brokenOff);
        final long deadline = System.nanoTime() + closingLimit.toNanos();
        final List<UsageObservation> finishing = List.copyOf(observations);
        finishing.forEach(observation -> observation.finish(false));
        finishing.forEach(observation -> observation.awaitUntil(deadline));
        http.close();
        if (socket == null) {
            return;
        }
        try {
            Files.deleteIfExists(socket);
        } catch (IOException ex) {
            // The socket lives in the runtime directory, which the kernel clears at session end.
        }
    }
}
