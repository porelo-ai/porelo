package org.fuin.porelo.supervisor;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.channels.Channels;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.fuin.porelo.forge.http.HttpObserver;
import org.fuin.porelo.vault.PhantomToken;
import org.jspecify.annotations.Nullable;

/**
 * Reads a company's package repository for a task, with a credential the task never holds.
 *
 * <p>The second kind of broker beside {@link VaultProxy}, and not a mode of it: that one picks its
 * route by a phantom token in a header and answers only what its scan can read; a package
 * repository is read by a build tool that knows an address alone, and answers jars. So here the
 * task's token is the <strong>first part of the path</strong>, {@code /<token>/<name>/...}: it is
 * compared and taken off before anything else is read of the request. A request without it is
 * answered 403, and neither its method nor its path is logged, since the first part may be another
 * task's token. What follows names the repository; the vault's credential is added, and every
 * credential header the task sent is dropped.
 *
 * <p><strong>The token stays here.</strong> A header that carries it, such as a {@code Referer}, is
 * dropped; a path or a query that carries it a second time is refused. It is never logged.
 *
 * <p><strong>Read only, and only under the prefix.</strong> GET and HEAD pass, every other method
 * is refused, so a task cannot deploy with the company's credential. The rest of the path is held
 * to the declared prefix before anything is sent: a {@code .} or {@code ..} segment, plain or
 * percent-encoded, a path parameter ({@code ;}, plain or encoded), an encoded slash or backslash,
 * an encoded percent, an empty segment and a control character are each refused, so no reading of
 * the path by the repository leaves it. The one encoded slash that passes is the one npm's clients
 * put in a scoped package's name, {@code @scope%2fname} ({@link #SCOPED_NAME}). A redirect is
 * followed by the broker itself while it stays under the prefix, and answered as a failure,
 * unfollowed and unrepeated, when it leaves.
 *
 * <p><strong>What comes back.</strong> A text answer is scanned as it streams for the credential's
 * values, plain, JSON-escaped or percent-encoded, and cut off where one appears; it is asked for
 * uncompressed and whole, never as a range, and one that comes compressed anyway, or in a charset
 * the scan does not read, is withheld. Only the headers in {@link #ALLOWED} come back. A binary
 * answer is streamed unread: a jar or a tarball cannot be scanned, and the prefix, which the person
 * chooses, is the control. Every request is logged by its method, its path and the status, never a
 * header, a query or a credential.
 *
 * <p>It listens as the agent's broker does ({@link VaultProxy}): on a port of this host's loopback,
 * for the connections of this account alone, {@link VaultProxy#AT_ONCE} of them at once. One
 * request per connection, answered with {@code Connection: close}.
 */
public final class RepositoryProxy implements AutoCloseable, Runnable {

    /** The methods that pass; every other is refused before the repository. */
    public static final Set<String> METHODS = Set.of("GET", "HEAD");

    /** The most redirects under the prefix the broker follows for one request. */
    public static final int REDIRECTS = 5;

    /**
     * Headers dropped from the task's request beside {@link VaultProxy#CREDENTIAL_HEADERS} and
     * {@link VaultProxy#TRACE_HEADERS}: a cookie is a credential too, a compressed answer is one
     * the scan cannot read, and a range would hand out a text answer in pieces no single scan sees
     * whole.
     */
    private static final Set<String> DROPPED =
            Set.of("cookie", "accept-encoding", "range", "if-range");

    /**
     * The headers of the repository's answer the task is given; every other is dropped. What a
     * build tool reads: the type and length, the coding of a binary answer, the validators and
     * freshness Maven and npm cache by, and the checksums Nexus and Artifactory send, which Maven
     * reads instead of fetching a checksum file.
     */
    static final Set<String> ALLOWED =
            Set.of(
                    "content-type",
                    "content-encoding",
                    "etag",
                    "last-modified",
                    "cache-control",
                    "expires",
                    "date",
                    "x-checksum-sha1",
                    "x-checksum-sha256",
                    "x-checksum-md5");

    /**
     * A scoped npm package's name as one whole segment, passed on as sent: a repository that
     * decodes it reads two plain segments, neither a dot-segment, so both stay under the prefix.
     */
    private static final Pattern SCOPED_NAME =
            Pattern.compile("@[A-Za-z0-9_~-][A-Za-z0-9._~-]*%2[fF][A-Za-z0-9_~-][A-Za-z0-9._~-]*");

    /** The charsets the scan reads a text answer in: each spells ASCII as its own bytes. */
    private static final Set<String> CHARSETS = Set.of("utf-8", "utf8", "us-ascii", "iso-8859-1");

    /** The most bytes one character of a secret takes in an answer: {@code \u0041} is six. */
    private static final int ESCAPED = 6;

    /**
     * One repository the task reads.
     *
     * @param name The first segment of the path the task asks for it by.
     * @param prefix The URL every request goes under, ending with a slash.
     * @param header The header the credential goes in.
     * @param value The header's value, the credential in it. Never logged.
     * @param secrets The values an answer must not carry: the credential in each form it has.
     */
    public record Repository(
            String name, String prefix, String header, String value, List<String> secrets) {

        /** Constructor that ends the prefix with a slash, so a sibling path never matches it. */
        public Repository {
            prefix = prefix.endsWith("/") ? prefix : prefix + "/";
            secrets = secrets.stream().filter(secret -> !secret.isEmpty()).toList();
        }

        @Override
        public String toString() {
            // Never the value, wherever a repository is printed.
            return "Repository[" + name + " -> " + prefix + "]";
        }
    }

    private final PhantomToken token;

    /** The token, in the form an answer's scan takes what it looks for. */
    private final List<String> own;

    private final int port;

    private final Acceptor acceptor;

    private final Map<String, Repository> repositories;

    private final java.util.function.Consumer<String> log;

    private final HttpClient http;

    private final HttpObserver observer;

    /** The requests not answered to their end yet. */
    private final Set<PassedOn> passing = java.util.concurrent.ConcurrentHashMap.newKeySet();

    private volatile boolean running = true;

    /**
     * Binds the port. Nothing is served until {@link #run()} is called.
     *
     * @param token The task's token, the first part of every path.
     * @param listening The port, and whose connections are served.
     * @param repositories What the task reads, by name.
     * @param log Receives one line per request, and one per answer cut off.
     * @param authorities The account's added certificate authorities.
     */
    public RepositoryProxy(
            PhantomToken token,
            VaultProxy.Port listening,
            List<Repository> repositories,
            java.util.function.Consumer<String> log,
            Path authorities) {
        this(
                token,
                listening,
                repositories,
                log,
                authorities,
                org.fuin.porelo.wire.LimitFactors.DEFAULT);
    }

    /** How long the broker's connect to a repository's host may take. */
    static final Duration CONNECT = Duration.ofSeconds(30);

    /**
     * Returns how long the broker's connect to a repository's host may take.
     *
     * @param limits The factors.
     * @return {@link #CONNECT} under {@code machines}.
     */
    static Duration connect(final org.fuin.porelo.wire.LimitFactors limits) {
        return limits.machines(CONNECT);
    }

    /**
     * Binds the port, its time limits under the account's factors. Nothing is served until {@link
     * #run()} is called.
     *
     * @param token The task's token, the first part of every path.
     * @param listening The port, and whose connections are served.
     * @param repositories What the task reads, by name.
     * @param log Receives one line per request, and one per answer cut off.
     * @param authorities The account's added certificate authorities.
     * @param limits The factors.
     */
    public RepositoryProxy(
            PhantomToken token,
            VaultProxy.Port listening,
            List<Repository> repositories,
            java.util.function.Consumer<String> log,
            Path authorities,
            org.fuin.porelo.wire.LimitFactors limits) {
        this(token, listening, repositories, log, authorities, limits, HttpObserver.NONE);
    }

    /**
     * Binds the port as the constructor above does, an observer told of every request sent to a
     * repository: the repository's name, never what the task asked there.
     *
     * @param token The task's token, the first part of every path.
     * @param listening The port, and whose connections are served.
     * @param repositories What the task reads, by name.
     * @param log Receives one line per request, and one per answer cut off.
     * @param authorities The account's added certificate authorities.
     * @param limits The factors.
     * @param observer What is told of every request.
     */
    public RepositoryProxy(
            PhantomToken token,
            VaultProxy.Port listening,
            List<Repository> repositories,
            java.util.function.Consumer<String> log,
            Path authorities,
            org.fuin.porelo.wire.LimitFactors limits,
            HttpObserver observer) {
        this.observer = observer;
        final Map<String, Repository> byName = new LinkedHashMap<>();
        repositories.forEach(repository -> byName.put(repository.name(), repository));
        this.repositories = Map.copyOf(byName);
        this.log = log;
        this.token = token;
        this.own = List.of(token.value());
        this.http =
                org.fuin.porelo.core.net.TrustedCertificates.builder(authorities)
                        .connectTimeout(connect(limits))
                        // Followed here, and only while under the prefix.
                        .followRedirects(HttpClient.Redirect.NEVER)
                        .build();
        final ServerSocketChannel listener =
                VaultProxy.bind(listening.number(), "repository broker");
        this.port = listener.socket().getLocalPort();
        this.acceptor = VaultProxy.acceptor(listener, listening.account());
    }

    /**
     * Returns the port being served, which matters when zero was asked for.
     *
     * @return The port.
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

    /** Serves until closed, or until its listener keeps failing. */
    @Override
    public void run() {
        acceptor.serve(
                channel -> {
                    try {
                        handle(channel);
                    } catch (RuntimeException ex) {
                        // Its kind alone: its words may quote the request, the token in it.
                        log.accept("a request failed: " + ex.getClass().getSimpleName());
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
        final String asked = withoutToken(head.target());
        if (asked == null) {
            // Nothing of the request: what stands in the token's place may be another task's.
            refuse(out, 403, "Forbidden", "the address carries no token of this task");
            return;
        }
        if (carries(head.method(), own) || carries(asked, own)) {
            refuse(out, 400, "Bad Request", "the request carries the task's token a second time");
            return;
        }
        final String method = head.method().toUpperCase(Locale.ROOT);
        final String shown = shown(asked);
        if (!METHODS.contains(method)) {
            refuse(out, 405, "Method Not Allowed", method, shown, "only GET and HEAD are read");
            return;
        }
        final Target target = target(asked);
        if (target == null) {
            refuse(
                    out,
                    400,
                    "Bad Request",
                    method,
                    shown,
                    "the path could leave its repository's prefix");
            return;
        }
        final Repository repository = repositories.get(target.repository());
        if (repository == null) {
            refuse(out, 404, "Not Found", method, shown, "no repository of that name");
            return;
        }
        @Nullable URI next;
        try {
            next = URI.create(repository.prefix() + target.rest() + target.query());
        } catch (IllegalArgumentException ex) {
            refuse(out, 400, "Bad Request", method, shown, "the address is none a client can ask");
            return;
        }
        for (int hop = 0; next != null; hop++) {
            final PassedOn passed = new PassedOn(observer, destination(repository), method);
            passing.add(passed);
            if (!running) {
                // Asked after it was added: a broker that closes meanwhile may have missed it.
                passed.brokenOff("Closed");
                passed.close();
            }
            try (passed) {
                next = sent(passed, hop, next, head, method, shown, repository, out);
            } finally {
                passing.remove(passed);
            }
        }
    }

    /**
     * Returns a request's target without the task's token, or {@code null} when its first part is
     * not that token as it was given: an encoded one is another.
     */
    private @Nullable String withoutToken(String raw) {
        final int end = raw.startsWith("/") ? raw.indexOf('/', 1) : -1;
        return end > 0 && token.matches(raw.substring(1, end)) ? raw.substring(end) : null;
    }

    /** Sends one request, and returns where the repository redirects it to, if it may go there. */
    private @Nullable URI sent(
            PassedOn passed,
            int hop,
            URI next,
            HttpHead head,
            String method,
            String shown,
            Repository repository,
            OutputStream out)
            throws IOException {
        final HttpResponse<InputStream> response;
        try {
            response = passed.send(http, request(head, method, next, repository));
        } catch (IllegalArgumentException ex) {
            // Never the exception's words: they may quote the request.
            refuse(out, 400, "Bad Request", method, shown, "a header the client cannot send");
            return null;
        } catch (IOException | InterruptedException ex) {
            if (ex instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            refuse(out, 502, "Bad Gateway", method, shown, "the repository could not be reached");
            return null;
        }
        final int status = response.statusCode();
        if (!redirect(status)) {
            try {
                if (!answer(out, response, method, shown, repository)) {
                    passed.brokenOff("CutOff");
                }
            } catch (IOException | RuntimeException ex) {
                passed.brokenOff(ex.getClass().getSimpleName());
                throw ex;
            } finally {
                passed.close();
            }
            return null;
        }
        passed.close();
        final URI moved = moved(response, next, repository);
        if (moved == null) {
            // Where it pointed is neither followed nor repeated: a signed URL is a credential.
            refuse(
                    out,
                    502,
                    "Bad Gateway",
                    method,
                    shown,
                    "the repository's redirect leaves its prefix");
            return null;
        }
        if (hop + 1 >= REDIRECTS) {
            refuse(
                    out,
                    502,
                    "Bad Gateway",
                    method,
                    shown,
                    "the repository redirects more than " + REDIRECTS + " times");
            return null;
        }
        return moved;
    }

    /** The name a repository has in the trace: the one its project gives it, never an address. */
    static String destination(Repository repository) {
        return repository.name().matches(org.fuin.porelo.core.project.ToolRepository.NAME_PATTERN)
                ? repository.name()
                : "repository";
    }

    /**
     * The repository and the rest of a request's path.
     *
     * @param repository The first segment.
     * @param rest The rest, segments as sent, each checked.
     * @param query The query with its {@code ?}, or empty.
     */
    record Target(String repository, String rest, String query) {}

    /**
     * Reads a request target: an origin-form path whose first segment names a repository and whose
     * every segment stays where it is however it is decoded.
     *
     * @param raw The target as sent.
     * @return It, or {@code null} when it could leave the prefix or is no path.
     */
    static @Nullable Target target(String raw) {
        if (!raw.startsWith("/") || raw.startsWith("//") || !printable(raw)) {
            return null;
        }
        final int mark = raw.indexOf('?');
        final String path = mark < 0 ? raw : raw.substring(0, mark);
        final String query = mark < 0 ? "" : raw.substring(mark);
        if (raw.indexOf('#') >= 0) {
            return null;
        }
        final String[] segments = path.substring(1).split("/", -1);
        if (segments.length < 2) {
            // "/corp" alone: no slash after the name, so nothing under the prefix.
            return null;
        }
        for (int at = 0; at < segments.length; at++) {
            // Never the first segment: it names the repository, and no name holds a slash.
            if (at > 0 && SCOPED_NAME.matcher(segments[at]).matches()) {
                continue;
            }
            // An empty last segment is a listing under the prefix: "/corp/" or ".../dir/".
            if (!safe(segments[at], at > 0 && at == segments.length - 1)) {
                return null;
            }
        }
        return new Target(
                segments[0],
                String.join("/", java.util.Arrays.copyOfRange(segments, 1, segments.length)),
                query);
    }

    private static boolean safe(String segment, boolean mayBeEmpty) {
        if (segment.isEmpty()) {
            return mayBeEmpty;
        }
        // A path parameter: some servers drop ";x=1" before they read "..", so "..;x=1" leaves.
        if (segment.indexOf('\\') >= 0 || segment.indexOf(';') >= 0) {
            return false;
        }
        final String lower = segment.toLowerCase(Locale.ROOT);
        // An encoded slash or backslash is a separator to some servers, an encoded dot a
        // dot-segment to some, and an encoded percent a second decoding away from either.
        if (lower.contains("%2f")
                || lower.contains("%5c")
                || lower.contains("%2e")
                || lower.contains("%25")
                || lower.contains("%3b")
                || lower.contains("%00")) {
            return false;
        }
        return !".".equals(segment) && !"..".equals(segment);
    }

    private static boolean printable(String text) {
        return text.chars().allMatch(each -> each > 0x20 && each < 0x7f);
    }

    /** The target as logged: its path, never a query, which may carry what the task named. */
    private static String shown(String raw) {
        final int mark = raw.indexOf('?');
        final String path = mark < 0 ? raw : raw.substring(0, mark) + "?...";
        return printable(path) && path.length() <= 512
                ? path
                : "(a target of " + raw.length() + " characters)";
    }

    private HttpRequest request(HttpHead head, String method, URI uri, Repository repository) {
        final HttpRequest.Builder builder =
                HttpRequest.newBuilder(uri).method(method, HttpRequest.BodyPublishers.noBody());
        final String credential = repository.header().toLowerCase(Locale.ROOT);
        for (int at = 0; at < head.names().size(); at++) {
            final String name = head.names().get(at);
            final String lower = name.toLowerCase(Locale.ROOT);
            if (VaultProxy.HOP_BY_HOP.contains(lower)
                    || VaultProxy.CREDENTIAL_HEADERS.contains(lower)
                    || VaultProxy.TRACE_HEADERS.contains(lower)
                    || DROPPED.contains(lower)
                    || lower.equals(credential)
                    || carries(name, own)
                    || carries(head.values().get(at), own)) {
                continue;
            }
            builder.header(name, head.values().get(at));
        }
        builder.header(repository.header(), repository.value());
        return builder.build();
    }

    private static boolean redirect(int status) {
        return status == 301 || status == 302 || status == 303 || status == 307 || status == 308;
    }

    /**
     * Returns where a redirect points when it stays under the repository's prefix, on its scheme,
     * host and port, every segment of the rest held to a request's rule; {@code null} otherwise.
     */
    private static @Nullable URI moved(
            HttpResponse<InputStream> response, URI from, Repository repository) {
        final String location = response.headers().firstValue("location").orElse(null);
        if (location == null) {
            return null;
        }
        final URI resolved;
        try {
            resolved = from.resolve(new URI(location));
        } catch (java.net.URISyntaxException | IllegalArgumentException ex) {
            return null;
        }
        final URI prefix = URI.create(repository.prefix());
        final String path = resolved.getRawPath();
        if (path == null
                || resolved.getRawFragment() != null
                || resolved.getRawUserInfo() != null
                || !prefix.getScheme().equalsIgnoreCase(String.valueOf(resolved.getScheme()))
                || !prefix.getHost().equalsIgnoreCase(String.valueOf(resolved.getHost()))
                || port(prefix) != port(resolved)
                || !path.startsWith(prefix.getRawPath())) {
            return null;
        }
        final String rest = path.substring(prefix.getRawPath().length());
        final String query = resolved.getRawQuery() == null ? "" : "?" + resolved.getRawQuery();
        if (target("/" + repository.name() + "/" + rest + query) == null) {
            return null;
        }
        return URI.create(repository.prefix() + rest + query);
    }

    private static int port(URI uri) {
        if (uri.getPort() >= 0) {
            return uri.getPort();
        }
        return "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
    }

    private void refuse(
            OutputStream out, int status, String reason, String method, String shown, String why)
            throws IOException {
        refuse(out, status, reason, method + " " + shown + " ->", why);
    }

    /** Refuses a request of which nothing is said. */
    private void refuse(OutputStream out, int status, String reason, String why)
            throws IOException {
        refuse(out, status, reason, "a request ->", why);
    }

    private void refuse(OutputStream out, int status, String reason, String what, String why)
            throws IOException {
        log.accept(what + " " + status + " " + why);
        out.write(HttpHead.response(status, reason, "{\"error\":\"porelo: " + why + "\"}"));
        out.flush();
    }

    /** Passes an answer on, and says whether it did so to its end or cut it off. */
    private boolean answer(
            OutputStream out,
            HttpResponse<InputStream> response,
            String method,
            String shown,
            Repository repository)
            throws IOException {
        final int status = response.statusCode();
        final boolean text = text(response);
        final String coding =
                response.headers()
                        .firstValue("content-encoding")
                        .map(value -> value.strip().toLowerCase(Locale.ROOT))
                        .orElse("identity");
        if (text && !"HEAD".equals(method) && !readable(response)) {
            response.body().close();
            refuse(
                    out,
                    502,
                    "Bad Gateway",
                    method,
                    shown,
                    "the repository answered " + status + " in a charset the broker cannot read");
            return true;
        }
        if (text && !"HEAD".equals(method) && !"identity".equals(coding)) {
            response.body().close();
            refuse(
                    out,
                    502,
                    "Bad Gateway",
                    method,
                    shown,
                    "the repository answered " + status + " in text the broker cannot read");
            return true;
        }
        log.accept(method + " " + shown + " -> " + status + " from the repository");
        final StringBuilder head = new StringBuilder();
        head.append("HTTP/1.1 ").append(status).append(" \r\n");
        response.headers()
                .map()
                .forEach(
                        (name, values) -> {
                            final String lower = name.toLowerCase(Locale.ROOT);
                            if (!ALLOWED.contains(lower)) {
                                return;
                            }
                            for (final String value : values) {
                                if (value.chars().allMatch(each -> each >= 0x20 && each < 0x7f)
                                        && !carries(value, repository)) {
                                    head.append(name).append(": ").append(value).append("\r\n");
                                }
                            }
                        });
        response.headers()
                .firstValue("content-length")
                .ifPresent(length -> head.append("Content-Length: ").append(length).append("\r\n"));
        head.append("Connection: close\r\n\r\n");
        out.write(head.toString().getBytes(StandardCharsets.ISO_8859_1));
        boolean whole = true;
        try (InputStream body = response.body()) {
            if ("HEAD".equals(method)) {
                // Nothing follows a HEAD's head.
            } else if (!text) {
                body.transferTo(out);
            } else if (!scanned(body, out, repository)) {
                whole = false;
                log.accept(
                        method
                                + " "
                                + shown
                                + " answer cut off: it carried the credential of "
                                + repository.name());
            }
        }
        out.flush();
        return whole;
    }

    private static boolean carries(String value, Repository repository) {
        return first(value.getBytes(StandardCharsets.ISO_8859_1), needles(repository)) >= 0;
    }

    /** Whether a text answer's charset is one the scan reads; none named is read as UTF-8. */
    private static boolean readable(HttpResponse<InputStream> response) {
        final String type = response.headers().firstValue("content-type").orElse("");
        for (final String parameter : type.split(";")) {
            final String[] pair = parameter.strip().split("=", 2);
            if (pair.length == 2 && "charset".equalsIgnoreCase(pair[0].strip())) {
                final String charset = pair[1].strip().replace("\"", "").toLowerCase(Locale.ROOT);
                return CHARSETS.contains(charset);
            }
        }
        return true;
    }

    /**
     * Whether an answer is text the scan reads: typed as text, or as anything JSON, YAML, XML or
     * JavaScript, or untyped.
     */
    private static boolean text(HttpResponse<InputStream> response) {
        final String type =
                response.headers()
                        .firstValue("content-type")
                        .map(value -> value.split(";", 2)[0].strip().toLowerCase(Locale.ROOT))
                        .orElse("");
        return type.isEmpty()
                || type.startsWith("text/")
                || type.contains("json")
                || type.contains("yaml")
                || type.contains("xml")
                || type.endsWith("/javascript");
    }

    /**
     * Streams a text answer, holding back the bytes a secret could still be completing, and stops
     * before the first secret.
     *
     * <p>Read as the client would decode it: a JSON escape {@code \\uXXXX} or {@code \\/} and a
     * percent-encoded byte count as the character they stand for, in either case and in any mix
     * with plain characters, so an echo spelled that way is found as one spelled plainly. A held
     * back tail never begins inside such an escape, so no part of one is sent before it is read
     * whole. A NUL byte stops the answer too: no text the scan reads holds one, and UTF-16 does.
     *
     * @return Whether it streamed whole.
     */
    static boolean scanned(InputStream body, OutputStream out, Repository repository)
            throws IOException {
        return scanned(body, out, needles(repository));
    }

    /**
     * Says whether a text carries one of the secrets, in any spelling a scanned answer is stopped
     * for.
     *
     * @param text The text.
     * @param secrets The secrets.
     * @return Whether it does.
     */
    static boolean carries(final byte[] text, final List<String> secrets) {
        if (secrets.isEmpty()) {
            return false;
        }
        try {
            return !scanned(
                    new java.io.ByteArrayInputStream(text),
                    OutputStream.nullOutputStream(),
                    spelled(secrets));
        } catch (final IOException ex) {
            throw new java.io.UncheckedIOException("bytes in memory were read", ex);
        }
    }

    private static boolean carries(final String text, final List<String> secrets) {
        return carries(text.getBytes(StandardCharsets.ISO_8859_1), secrets);
    }

    private static boolean scanned(
            final InputStream body, final OutputStream out, final List<byte[]> needles)
            throws IOException {
        final int keep =
                needles.stream().mapToInt(needle -> needle.length).max().orElse(1) * ESCAPED;
        byte[] pending = new byte[0];
        final byte[] chunk = new byte[16 * 1024];
        int got;
        while ((got = body.read(chunk)) >= 0) {
            final byte[] window = new byte[pending.length + got];
            System.arraycopy(pending, 0, window, 0, pending.length);
            System.arraycopy(chunk, 0, window, pending.length, got);
            final Decoded decoded = Decoded.of(window);
            final int found = first(decoded.bytes(), needles);
            if (found >= 0) {
                out.write(window, 0, decoded.origin()[found]);
                return false;
            }
            final int passed = decoded.boundary(Math.max(0, window.length - keep));
            out.write(window, 0, passed);
            pending = java.util.Arrays.copyOfRange(window, passed, window.length);
        }
        final Decoded rest = Decoded.of(pending);
        final int found = first(rest.bytes(), needles);
        if (found >= 0) {
            out.write(pending, 0, rest.origin()[found]);
            return false;
        }
        out.write(pending);
        return true;
    }

    /** The secrets as the bytes a decoded answer would show them in, and a NUL. */
    private static List<byte[]> needles(Repository repository) {
        final List<byte[]> needles = spelled(repository.secrets());
        needles.add(new byte[] {0});
        return needles;
    }

    private static List<byte[]> spelled(final List<String> secrets) {
        final List<byte[]> needles = new java.util.ArrayList<>();
        secrets.forEach(secret -> needles.add(secret.getBytes(StandardCharsets.UTF_8)));
        return needles;
    }

    /**
     * Bytes as a client would decode their escapes.
     *
     * @param bytes The decoded bytes.
     * @param origin For each decoded byte, where its escape or byte begins in the original.
     * @param starts Where each escape or plain byte begins in the original, ascending.
     */
    private record Decoded(byte[] bytes, int[] origin, int[] starts) {

        static Decoded of(byte[] raw) {
            final java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
            final int[] origin = new int[raw.length * 3 + 1];
            final int[] starts = new int[raw.length + 1];
            int tokens = 0;
            int at = 0;
            while (at < raw.length) {
                starts[tokens++] = at;
                final int from = bytes.size();
                final int used;
                if (raw[at] == '\\'
                        && at + 5 < raw.length
                        && (raw[at + 1] == 'u' || raw[at + 1] == 'U')
                        && hex(raw, at + 2, 4) >= 0) {
                    final byte[] spelled =
                            String.valueOf((char) hex(raw, at + 2, 4))
                                    .getBytes(StandardCharsets.UTF_8);
                    bytes.write(spelled, 0, spelled.length);
                    used = 6;
                } else if (raw[at] == '\\' && at + 1 < raw.length && raw[at + 1] == '/') {
                    bytes.write('/');
                    used = 2;
                } else if (raw[at] == '%' && at + 2 < raw.length && hex(raw, at + 1, 2) >= 0) {
                    bytes.write(hex(raw, at + 1, 2));
                    used = 3;
                } else {
                    bytes.write(raw[at]);
                    used = 1;
                }
                for (int each = from; each < bytes.size(); each++) {
                    origin[each] = at;
                }
                at += used;
            }
            return new Decoded(
                    bytes.toByteArray(),
                    java.util.Arrays.copyOf(origin, bytes.size()),
                    java.util.Arrays.copyOf(starts, tokens));
        }

        /** The last start of an escape or byte at or before an offset, so none is split. */
        int boundary(int offset) {
            int last = 0;
            for (final int start : starts) {
                if (start > offset) {
                    break;
                }
                last = start;
            }
            return last;
        }

        private static int hex(byte[] raw, int from, int digits) {
            if (from + digits > raw.length) {
                return -1;
            }
            int value = 0;
            for (int at = from; at < from + digits; at++) {
                final int digit = Character.digit(raw[at], 16);
                if (digit < 0) {
                    return -1;
                }
                value = value * 16 + digit;
            }
            return value;
        }
    }

    private static int first(byte[] window, List<byte[]> needles) {
        int earliest = -1;
        for (final byte[] needle : needles) {
            final int at = indexOf(window, needle);
            if (at >= 0 && (earliest < 0 || at < earliest)) {
                earliest = at;
            }
        }
        return earliest;
    }

    private static int indexOf(byte[] haystack, byte[] needle) {
        for (int at = 0; at + needle.length <= haystack.length; at++) {
            if (java.util.Arrays.equals(
                    haystack, at, at + needle.length, needle, 0, needle.length)) {
                return at;
            }
        }
        return -1;
    }

    @Override
    public void close() {
        running = false;
        acceptor.close();
        http.shutdownNow();
        for (final PassedOn each : List.copyOf(passing)) {
            each.brokenOff("Closed");
            each.close();
        }
        http.close();
    }
}
