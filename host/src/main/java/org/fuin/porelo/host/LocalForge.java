package org.fuin.porelo.host;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigInteger;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Predicate;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.contracts.base.JsonException;
import org.jspecify.annotations.Nullable;

/** Forgejo administration (https://forgejo.org/docs/latest/user/api-usage/), without redirects. */
public final class LocalForge implements AutoCloseable {
    private static final int LIMIT = 1024 * 1024;
    private static final Duration TIMEOUT = Duration.ofSeconds(30);
    private final Transport transport;
    private final char[] token;
    private java.time.Clock clock = java.time.Clock.systemUTC();
    private java.time.@Nullable Instant deadline;

    /** A safe refusal carrying no remote body or credential. */
    public static final class Refusal extends RuntimeException {
        private final int exitCode;

        private Refusal(int exitCode, String message) {
            super(message);
            this.exitCode = exitCode;
        }

        /** The project's sysexits status. */
        public int exitCode() {
            return exitCode;
        }
    }

    /** A local administrator talks only to this Unix socket, with no proxy or TCP fallback. */
    public LocalForge(Path socket, char[] token) {
        this(socket, token, TIMEOUT);
    }

    /** Probe a local forge without needing a token from a possibly stopped container. */
    public static LocalForge unauthenticated(Path socket) {
        return new LocalForge(
                (method, path, authorization, body) ->
                        unix(socket, method, path, authorization, body, TIMEOUT, true));
    }

    private LocalForge(Transport transport) {
        this.transport = transport;
        token = new char[0];
    }

    /** Any HTTP status means the forge is present; no authorization is sent. */
    public boolean answers() {
        try {
            final Answer answer = transport.request("GET", "/version", new byte[0], new byte[0]);
            Arrays.fill(answer.body(), (byte) 0);
            return true;
        } catch (IOException ex) {
            return false;
        }
    }

    /** Whether this project's organization holds the pool run key, whose value is never read. */
    public boolean holdsPoolKey(String project) {
        return listing(poolSecrets(project)).stream()
                .anyMatch(item -> "PORELO_POOL_SSH".equals(item.get("name")));
    }

    /** Install the same run key used when registering a project. */
    public void sendPoolKey(String project, String secret) {
        request("PUT", poolSecrets(project) + "/PORELO_POOL_SSH", Map.of("data", secret), 201, 204);
    }

    /** Withdraw only the pool run key, preserving the organization's other secrets. */
    public void withdrawPoolKey(String project) {
        request("DELETE", poolSecrets(project) + "/PORELO_POOL_SSH", null, 204);
    }

    private static String poolSecrets(String project) {
        if (!project.matches("[a-z0-9](?:[a-z0-9-]{0,38}[a-z0-9])?")) {
            throw new IllegalArgumentException("Expected a project name");
        }
        return "/orgs/" + project + "/actions/secrets";
    }

    LocalForge(Path socket, char[] token, Duration timeout) {
        this(
                (method, path, authorization, body) ->
                        unix(socket, method, path, authorization, body, timeout),
                token);
    }

    LocalForge(Transport transport, char[] token) {
        if (token.length < 1 || token.length > 4096) {
            throw new IllegalArgumentException("Expected one printable forge token");
        }
        for (char character : token) {
            if (character < '!' || character > '~') {
                throw new IllegalArgumentException("Expected one printable forge token");
            }
        }
        this.transport = transport;
        this.token = token.clone();
    }

    /** Set the enclosing operation's deadline before this client is used. */
    public LocalForge until(java.time.Clock clock, java.time.Instant deadline) {
        this.clock = clock;
        if (this.deadline == null || deadline.isBefore(this.deadline)) {
            this.deadline = deadline;
        }
        return this;
    }

    private Answer boundedRequest(String method, String path, byte[] authorization, byte[] body)
            throws IOException {
        final java.time.Instant end = deadline;
        if (end == null) {
            return transport.request(method, path, authorization, body);
        }
        final Duration left = Duration.between(clock.instant(), end);
        if (left.isZero() || left.isNegative()) {
            throw new IOException("Forge operation deadline expired");
        }
        final byte[] auth = authorization.clone(), data = body.clone();
        final java.util.concurrent.FutureTask<Answer> task =
                new java.util.concurrent.FutureTask<>(
                        () -> {
                            try {
                                return transport.request(method, path, auth, data);
                            } finally {
                                Arrays.fill(auth, (byte) 0);
                                Arrays.fill(data, (byte) 0);
                            }
                        });
        final Thread worker = Thread.ofVirtual().name("porelo-forge-deadline").start(task);
        try {
            return task.get(left.toNanos(), TimeUnit.NANOSECONDS);
        } catch (java.util.concurrent.ExecutionException
                | java.util.concurrent.TimeoutException ex) {
            throw new IOException("Forge operation did not finish within its deadline", ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IOException("Forge operation interrupted", ex);
        } finally {
            task.cancel(true);
            worker.interrupt();
            Arrays.fill(auth, (byte) 0);
            Arrays.fill(data, (byte) 0);
        }
    }

    /** Ask once, validating status and JSON and never exposing response bodies on failure. */
    public @Nullable Object request(
            String method, String path, @Nullable Object body, int... expected) {
        return request(method, path, body, false, expected);
    }

    private @Nullable Object request(
            String method, String path, @Nullable Object body, boolean person, int... expected) {
        if (token.length == 0) {
            throw new IllegalStateException("An unauthenticated forge only probes presence");
        }
        if (!path.startsWith("/")
                || path.startsWith("//")
                || path.chars().anyMatch(c -> c < 33 || c > 126)
                || path.indexOf('#') >= 0
                || !Set.of("GET", "POST", "PUT", "PATCH", "DELETE").contains(method)) {
            throw new IllegalArgumentException("Expected an API method and relative path");
        }
        final byte[] bytes =
                body == null ? new byte[0] : Json.write(body).getBytes(StandardCharsets.UTF_8);
        final byte[] authorization = new byte[6 + token.length];
        System.arraycopy(new byte[] {'t', 'o', 'k', 'e', 'n', ' '}, 0, authorization, 0, 6);
        for (int index = 0; index < token.length; index++) {
            authorization[6 + index] = (byte) token[index];
        }
        final Answer answer;
        try {
            answer = boundedRequest(method, path, authorization, bytes);
        } catch (IOException | IllegalArgumentException ex) {
            throw new Refusal(
                    69,
                    person
                            ? "Forgejo admin API did not answer valid JSON on its private socket"
                            : "the forge did not answer " + method + " " + path + ": IOException");
        } finally {
            Arrays.fill(bytes, (byte) 0);
            Arrays.fill(authorization, (byte) 0);
        }
        try {
            final boolean accepted =
                    Arrays.stream(expected.length == 0 ? new int[] {200} : expected)
                            .anyMatch(code -> code == answer.status());
            if (!accepted || answer.body().length > LIMIT) {
                throw new Refusal(
                        person || answer.status() >= 500 ? 69 : 65,
                        person
                                ? "Forgejo admin API answered HTTP "
                                        + answer.status()
                                        + " to "
                                        + method
                                        + " "
                                        + path.substring("/admin/users/".length())
                                : "the forge answered HTTP "
                                        + answer.status()
                                        + " for "
                                        + method
                                        + " "
                                        + path);
            }
            if (person
                    ? answer.status() == 204
                    : answer.status() == 404
                            || answer.body().length == 0 && !method.equals("GET")) {
                return null;
            }
            final Object parsed;
            try {
                final String text =
                        StandardCharsets.UTF_8
                                .newDecoder()
                                .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                                .decode(ByteBuffer.wrap(answer.body()))
                                .toString();
                parsed = person ? Json.parseNumberTypes(text) : Json.parseExact(text);
            } catch (JsonException | java.nio.charset.CharacterCodingException ex) {
                throw new Refusal(
                        person ? 69 : 65,
                        person
                                ? "Forgejo admin API did not answer valid JSON on its private socket"
                                : "the forge sent invalid JSON for " + method + " " + path);
            }
            if (parsed == null && !person) {
                throw new Refusal(
                        65, "the forge sent no identity or list for " + method + " " + path);
            }
            return parsed;
        } finally {
            Arrays.fill(answer.body(), (byte) 0);
        }
    }

    /** Reads all token pages before deleting any, in numeric ID order; null means every token. */
    public List<String> dropNamed(String identity, @Nullable Set<String> names) {
        return dropTokens(identity, names == null ? null : names::contains);
    }

    /** Deletes names selected from a complete, validated snapshot of the identity's tokens. */
    public List<String> dropMatching(
            String identity, java.util.function.Predicate<String> selected) {
        return dropTokens(identity, selected);
    }

    private List<String> dropTokens(String identity, @Nullable Predicate<String> selected) {
        final Map<BigInteger, @Nullable Object> tokens = new TreeMap<>();
        for (int page = 1; ; page++) {
            final @Nullable Object answer =
                    requestUser("GET", identity + "/tokens?limit=50&page=" + page, 200, null);
            if (!(answer instanceof List<?> rows)) {
                throw new Refusal(69, "Forgejo answered no valid access-token list");
            }
            if (rows.isEmpty()) {
                break;
            }
            final Map<BigInteger, @Nullable Object> batch = new TreeMap<>();
            for (Object value : rows) {
                if (!(value instanceof Map<?, ?> row)
                        || !(row.get("id") instanceof BigInteger id)
                        || id.signum() <= 0) {
                    throw new Refusal(69, "Forgejo answered no valid access-token list");
                }
                batch.put(id, row.get("name"));
            }
            if (batch.size() != rows.size()
                    || batch.keySet().stream().anyMatch(tokens::containsKey)) {
                throw new Refusal(69, "Forgejo repeated a page of access tokens");
            }
            tokens.putAll(batch);
        }
        if (selected != null
                && tokens.values().stream().anyMatch(name -> !(name instanceof String))) {
            throw new Refusal(69, "Forgejo answered no valid access-token name");
        }
        final List<String> dropped = new ArrayList<>();
        for (var entry : tokens.entrySet()) {
            final Object name = entry.getValue();
            if (selected == null || name instanceof String text && selected.test(text)) {
                requestUser("DELETE", identity + "/tokens/" + entry.getKey(), 204, null);
                // Only names of tasks are rendered by the host; other token names stay private.
                if (name instanceof String text) {
                    dropped.add(text);
                }
            }
        }
        return dropped;
    }

    /** Sends one request; failures expose only the status, verb and locally constructed route. */
    public @Nullable Object requestUser(
            String method, String route, int expected, @Nullable Object body) {
        if (!List.of("GET", "DELETE", "PATCH").contains(method)
                || !route.matches("[a-z_][a-z0-9_-]{0,95}(/tokens([/?][a-zA-Z0-9?=&]+)?)?")) {
            throw new IllegalArgumentException("Invalid Forgejo admin route");
        }
        return request(method, "/admin/users/" + route, body, true, expected);
    }

    /** Read all pages, rejecting repetition and incomplete lists before any destructive act. */
    public List<Map<?, ?>> listing(String path) {
        final List<Map<?, ?>> result = new ArrayList<>();
        final Set<String> seen = new HashSet<>();
        for (int page = 1; page <= 100; page++) {
            final Object answer = request("GET", path + "?limit=50&page=" + page, null, 200);
            if (!(answer instanceof List<?> items)
                    || items.stream().anyMatch(item -> !(item instanceof Map<?, ?>))) {
                throw new Refusal(65, "the forge sent no list for " + path);
            }
            if (items.isEmpty()) {
                return result;
            }
            if (!seen.add(canonical(items))) {
                throw new Refusal(65, "the forge repeated a page for " + path);
            }
            for (Object item : items) {
                result.add((Map<?, ?>) item);
            }
        }
        throw new Refusal(65, "the forge did not finish listing " + path + " in 100 pages");
    }

    static boolean integral(@Nullable Object value) {
        return value instanceof java.math.BigInteger
                || value instanceof Long
                || value instanceof Integer
                || value instanceof Short
                || value instanceof Byte;
    }

    List<Map<String, @Nullable Object>> pages(String route, String field) {
        final List<Map<String, @Nullable Object>> result = new ArrayList<>();
        final Set<Object> seen = new HashSet<>();
        for (Map<?, ?> row : listing(route)) {
            final Object value = row.get(field);
            final boolean valid =
                    field.equals("id")
                            ? value instanceof Number n
                                    && integral(value)
                                    && (n instanceof java.math.BigInteger big
                                            ? big.signum() > 0
                                            : n.longValue() > 0)
                            : value instanceof String text
                                    && text.matches("[A-Za-z0-9_][A-Za-z0-9_.-]{0,95}");
            if (!valid
                    || !seen.add(
                            java.util.Objects.requireNonNull(
                                    value, "A validated page entry has its identity"))) {
                throw new HostRefusal(69, "Forgejo answered an invalid or repeated page entry");
            }
            result.add(HostJson.object(row));
        }
        return result;
    }

    /** A local repository's migration address, read only on the private socket. */
    record Repository(String name, String originalUrl) {}

    static @Nullable Object originalUrl(@Nullable Object row) {
        return row instanceof Map<?, ?> fields ? fields.get("original_url") : null;
    }

    static String api(long port) {
        return "http://127.0.0.1:" + port + "/api/v1";
    }

    List<Repository> repositories(String project) {
        final List<Repository> result = new ArrayList<>();
        for (Map<?, ?> row : listing("/orgs/" + project + "/repos")) {
            if (!(row.get("name") instanceof String name)
                    || badField(name)
                    || row.get("original_url") != null
                            && !(row.get("original_url") instanceof String)) {
                throw invalidRepositories(project);
            }
            final String address = row.get("original_url") instanceof String text ? text : "";
            if (badField(address)) throw invalidRepositories(project);
            result.add(new Repository(name, address));
        }
        return result;
    }

    List<Repository> pushRepositories(String project) {
        final List<Repository> result = new ArrayList<>();
        for (var row : pages("/orgs/" + project + "/repos", "name")) {
            if (!(row.get("name") instanceof String name)
                    || !name.matches(ProjectRecords.REPOSITORY)
                    || !(row.get("original_url") instanceof String address)
                    || !address.matches("https://[A-Za-z0-9.-]+(:[0-9]{1,5})?/[^\\s?#@]+")) {
                throw new HostRefusal(
                        65, project + ": a repository has no valid central address to push to");
            }
            result.add(new Repository(name, address));
        }
        result.sort(java.util.Comparator.comparing(Repository::name));
        return result;
    }

    private static HostRefusal invalidRepositories(String project) {
        return new HostRefusal(
                69, "the forge sent invalid JSON for /api/v1/orgs/" + project + "/repos");
    }

    private static boolean badField(String text) {
        return text.chars().anyMatch(value -> value == '\t' || value == '\r' || value == '\n');
    }

    private static String canonical(Object value) {
        if (value instanceof Map<?, ?> map) {
            final Map<String, @Nullable Object> sorted = new java.util.TreeMap<>();
            map.forEach((key, item) -> sorted.put((String) key, item));
            final StringBuilder result = new StringBuilder("{");
            sorted.forEach(
                    (key, item) ->
                            result.append(Json.write(key))
                                    .append(':')
                                    .append(item == null ? "null" : canonical(item))
                                    .append(','));
            return result.append('}').toString();
        }
        if (value instanceof List<?> items) {
            return items.stream()
                    .map(item -> item == null ? "null" : canonical(item))
                    .collect(java.util.stream.Collectors.joining(",", "[", "]"));
        }
        return Json.write(value);
    }

    @Override
    public void close() {
        Arrays.fill(token, '\0');
        transport.close();
    }

    @Override
    public String toString() {
        return "LocalForge[credential withheld]";
    }

    @FunctionalInterface
    interface Transport extends AutoCloseable {
        Answer request(String method, String path, byte[] authorization, byte[] body)
                throws IOException;

        @Override
        default void close() {}
    }

    record Answer(int status, byte[] body) {}

    private static Answer unix(
            Path path,
            String method,
            String route,
            byte[] authorization,
            byte[] body,
            Duration timeout)
            throws IOException {
        return unix(path, method, route, authorization, body, timeout, false);
    }

    private static Answer unix(
            Path path,
            String method,
            String route,
            byte[] authorization,
            byte[] body,
            Duration timeout,
            boolean probe)
            throws IOException {
        try (SocketChannel channel = SocketChannel.open(StandardProtocolFamily.UNIX)) {
            final FutureTask<Answer> task =
                    new FutureTask<>(
                            () -> {
                                channel.connect(UnixDomainSocketAddress.of(path));
                                final var out = Channels.newOutputStream(channel);
                                final byte[] before =
                                        (method
                                                        + " /api/v1"
                                                        + route
                                                        + " HTTP/1.1\r\nHost: localhost\r\n"
                                                        + (authorization.length == 0
                                                                ? ""
                                                                : "Authorization: "))
                                                .getBytes(StandardCharsets.US_ASCII);
                                final byte[] after =
                                        ((authorization.length == 0 ? "" : "\r\n")
                                                        + "Content-Type: application/json\r\nConnection: close\r\nContent-Length: "
                                                        + body.length
                                                        + "\r\n\r\n")
                                                .getBytes(StandardCharsets.US_ASCII);
                                out.write(before);
                                out.write(authorization);
                                out.write(after);
                                out.write(body);
                                out.flush();
                                return answer(Channels.newInputStream(channel), probe);
                            });
            final Thread worker = Thread.ofVirtual().name("project-forge-http").start(task);
            try {
                return task.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
            } catch (ExecutionException | TimeoutException ex) {
                throw new IOException("Forge response unavailable");
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new IOException("Forge request interrupted");
            } finally {
                task.cancel(true);
                worker.interrupt();
                channel.close();
                boolean interrupted = Thread.interrupted();
                while (worker.isAlive()) {
                    try {
                        worker.join();
                    } catch (InterruptedException ex) {
                        interrupted = true;
                    }
                }
                if (interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
        }
    }

    static Answer answer(InputStream in) throws IOException {
        return answer(in, false);
    }

    private static Answer answer(InputStream in, boolean probe) throws IOException {
        final String[] status = line(in).split(" ", 3);
        if (status.length < 2
                || !status[0].matches("HTTP/1\\.[01]")
                || !status[1].matches("[0-9]{3}")) {
            throw new IOException("Invalid HTTP status");
        }
        int size = -1;
        boolean chunked = false;
        int headerBytes = 0;
        while (true) {
            final String header = line(in);
            headerBytes += header.length() + 2;
            if (headerBytes > 65536) {
                throw new IOException("HTTP headers exceed limit");
            }
            if (header.isEmpty()) {
                break;
            }
            final int colon = header.indexOf(':');
            if (colon < 1) {
                throw new IOException("Malformed HTTP header");
            }
            final String name = header.substring(0, colon);
            final String value = header.substring(colon + 1).strip();
            if (name.equalsIgnoreCase("Content-Length")) {
                if (size != -1 || !value.matches("[0-9]{1,9}")) {
                    throw new IOException("Ambiguous HTTP length");
                }
                size = Integer.parseInt(value);
            } else if (name.equalsIgnoreCase("Transfer-Encoding")) {
                if (chunked || !value.equalsIgnoreCase("chunked")) {
                    throw new IOException("Unsupported transfer encoding");
                }
                chunked = true;
            }
        }
        if (probe) {
            return new Answer(Integer.parseInt(status[1]), new byte[0]);
        }
        if (chunked && size >= 0) {
            throw new IOException("Ambiguous HTTP framing");
        }
        final int code = Integer.parseInt(status[1]);
        if (code == 204 || code == 304) {
            return new Answer(code, new byte[0]);
        }
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        if (chunked) {
            for (int chunks = 0; chunks < LIMIT; chunks++) {
                final String chunk = line(in).split(";", 2)[0];
                if (!chunk.matches("[0-9a-fA-F]{1,8}")) {
                    throw new IOException("Invalid HTTP chunk");
                }
                final long count = Long.parseLong(chunk, 16);
                if (count == 0) {
                    return new Answer(code, bytes.toByteArray());
                }
                if (count > LIMIT - bytes.size()) {
                    throw new IOException("HTTP body exceeds limit");
                }
                bytes.write(exact(in, (int) count));
                if (!line(in).isEmpty()) {
                    throw new IOException("Invalid HTTP chunk ending");
                }
            }
            throw new IOException("Too many HTTP chunks");
        }
        if (size > LIMIT) {
            throw new IOException("HTTP body exceeds limit");
        }
        final byte[] result = size < 0 ? in.readNBytes(LIMIT + 1) : exact(in, size);
        if (result.length > LIMIT) {
            throw new IOException("HTTP body exceeds limit");
        }
        return new Answer(code, result);
    }

    private static byte[] exact(InputStream in, int count) throws IOException {
        final byte[] bytes = in.readNBytes(count);
        if (bytes.length != count) {
            throw new IOException("HTTP body was cut short");
        }
        return bytes;
    }

    private static String line(InputStream in) throws IOException {
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        for (int count = 0; count < 8192; count++) {
            final int character = in.read();
            if (character < 0) {
                throw new IOException("HTTP reply was cut short");
            }
            if (character == '\n') {
                final byte[] value = bytes.toByteArray();
                if (value.length == 0 || value[value.length - 1] != '\r') {
                    throw new IOException("Invalid HTTP line ending");
                }
                return new String(value, 0, value.length - 1, StandardCharsets.US_ASCII);
            }
            bytes.write(character);
        }
        throw new IOException("HTTP line exceeds limit");
    }
}
