package org.fuin.porelo.gate;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import org.fuin.porelo.core.process.OwnMemory;
import org.fuin.porelo.core.process.ProgramLog;

/**
 * The git smart-HTTP endpoint an agent pushes to.
 *
 * <p>Implements the two request shapes git actually uses and delegates the protocol itself to
 * {@code git upload-pack} and {@code git receive-pack}. Reimplementing the pack protocol would be a
 * great deal of code with a great deal of room to be subtly wrong; the git binaries are already on
 * the host and are the reference implementation.
 *
 * <p><strong>Bound to loopback while a task runs</strong>, so nothing on the operator's network can
 * reach it. A rootless container can still get in because Porelo starts its own containers with
 * {@code org.fuin.porelo.runtime.LoopbackMapping}, which points pasta's address for this host at
 * the host's loopback; where podman cannot do that, no task starts. Every account of the host
 * reaches the loopback, so each request's sender is checked first ({@link Callers}). Every request
 * must carry the per-task token as well.
 */
public class GitHttpServer implements AutoCloseable {

    /** Services a client may ask for. Anything else is refused. */
    private static final Set<String> SERVICES = Set.of("git-upload-pack", "git-receive-pack");

    /** A ref a reviewer's gate may show: below {@code refs/}, no pattern or separator of git's. */
    private static final java.util.regex.Pattern PINNED_REF =
            java.util.regex.Pattern.compile("refs/[A-Za-z0-9][A-Za-z0-9._/-]*[A-Za-z0-9]");

    /** A task's name as a reader may give it: one ref component, no pattern. */
    private static final java.util.regex.Pattern TASK_NAME =
            java.util.regex.Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]*");

    /**
     * Decides by its two addresses whether a request is looked at. Asked before the request takes
     * one of the gate's places and before its token is read; a refused one is closed unanswered.
     */
    @FunctionalInterface
    public interface Callers {

        /**
         * Tells whether a request is served.
         *
         * @param from The address it came from.
         * @param here The address it arrived at.
         * @return {@code true} to go on to its token.
         */
        boolean admits(InetSocketAddress from, InetSocketAddress here);
    }

    private final HttpServer server;

    private final Callers callers;

    private final Path mirror;

    private final @org.jspecify.annotations.Nullable String ref;

    /** The one ref a reviewer's gate shows, or {@code null} for a gate that takes pushes. */
    private final @org.jspecify.annotations.Nullable String pinned;

    private final TaskToken token;

    private final GitProcess git;

    private final @org.jspecify.annotations.Nullable Upstream upstream;

    private final java.time.Duration pace;

    private volatile @org.jspecify.annotations.Nullable Arrivals arrivals;

    /** Tells the daemon, which may end the task, that a push is being taken. */
    private final PushesUnderWay underWay;

    /** Held by one push from receive-pack to its answer. */
    private final java.util.concurrent.locks.ReentrantLock pushing =
            new java.util.concurrent.locks.ReentrantLock();

    /** The longest a push waits for another of the same task to be judged and passed on. */
    static final java.time.Duration PUSH_WAIT = java.time.Duration.ofMinutes(5);

    /** {@link #PUSH_WAIT} under the account's factors. */
    private volatile java.time.Duration pushWait = PUSH_WAIT;

    /**
     * Returns this server with its own time limits under the account's factors.
     *
     * @param limits The factors.
     * @return This server.
     */
    public GitHttpServer limitedBy(final org.fuin.porelo.wire.LimitFactors limits) {
        this.pushWait = pushWait(limits);
        return this;
    }

    /**
     * Returns the longest a push waits for another of the same task.
     *
     * @param limits The factors.
     * @return {@link #PUSH_WAIT} under {@code machines}.
     */
    static java.time.Duration pushWait(final org.fuin.porelo.wire.LimitFactors limits) {
        return limits.machines(PUSH_WAIT);
    }

    private volatile @org.jspecify.annotations.Nullable OwnMemory memory;

    /**
     * Has this server tell an agent whose push failed when a git was ended for memory.
     *
     * @param own The memory of the program that serves the gate.
     * @return This server.
     */
    public GitHttpServer within(final OwnMemory own) {
        this.memory = own;
        return this;
    }

    private volatile @org.jspecify.annotations.Nullable Signer signer;

    private volatile @org.jspecify.annotations.Nullable Taken taken;

    /** The tasks whose landed work this task was started to read. */
    private volatile List<String> reads = List.of();

    private final Object refreshing = new Object();

    private long refreshedAt = Long.MIN_VALUE;

    /**
     * The most requests one gate serves at once. An agent that holds its gate's token can send as
     * many as it likes, and each starts a git on the host; beyond these it is answered at once with
     * 503, never queued without end.
     */
    public static final int AT_ONCE = 4;

    private final java.util.concurrent.Semaphore serving =
            new java.util.concurrent.Semaphore(AT_ONCE);

    /** The least time between two fetches from the upstream, however often the agent fetches. */
    public static final java.time.Duration PACE = java.time.Duration.ofSeconds(5);

    /**
     * The upstream an {@code online} task's gate passes through to: fetched from before the agent
     * fetches, and given the task's branch while the agent's push runs. Its key stays on the host;
     * the container never holds it.
     */
    public interface Upstream {

        /** Brings the mirror up to the upstream. */
        void refresh();

        /**
         * Gives the upstream one ref, with force: the task's own branch, which only it writes.
         *
         * @param ref The ref, the same at the upstream.
         * @param commit What it points at now.
         * @return {@code null} when the upstream took it, else what it said.
         */
        @org.jspecify.annotations.Nullable
        String passOn(String ref, String commit);

        /**
         * Whether the work a task's removal rescues is given to it too: only where the served
         * repository is not the one that work is kept in.
         *
         * @return False for an upstream, which never sees it.
         */
        default boolean keepsRescues() {
            return false;
        }
    }

    /** Signs a task's commit with its key, which only the host holds. */
    @FunctionalInterface
    public interface Signer {

        /**
         * Signs what git would sign.
         *
         * @param payload The commit, without its signature.
         * @return The armored signature, in namespace {@code git}.
         */
        String sign(byte[] payload);
    }

    /** The most a commit to sign may be: a commit's text, never its tree. */
    public static final int SIGN_LIMIT = 1024 * 1024;

    /** Judges what a push brought to the task's ref, before anything is passed on. */
    @FunctionalInterface
    public interface Arrivals {

        /**
         * Judges one ref's update.
         *
         * @param old What the ref pointed at before, or git's zero name.
         * @param commit What it points at now.
         * @return {@code null} when it is accepted, else why not, for the agent.
         * @throws IOException If it cannot be judged.
         */
        @org.jspecify.annotations.Nullable
        String judge(String old, String commit) throws IOException;
    }

    /** Told of each commit the task's ref took, once the push is judged and passed on. */
    @FunctionalInterface
    public interface Taken {

        /**
         * Hears of a commit the task's ref now points at; called before the push is answered, so
         * what it hands in is there when the agent's push returns. What it throws is said in the
         * gate's log and never refuses the push.
         *
         * @param commit What the ref points at now.
         */
        void taken(String commit);
    }

    /** Runs a git subprocess for one request. */
    @FunctionalInterface
    public interface GitProcess {

        /**
         * Runs git and pipes the request body through it.
         *
         * @param arguments Arguments after {@code git}.
         * @param input Request body, possibly empty.
         * @return What git wrote to standard output.
         * @throws IOException If the process fails.
         */
        byte[] run(List<String> arguments, byte[] input) throws IOException;

        /**
         * Runs git as {@link #run} does, and fails unless it exits zero, for a verdict that must
         * not rest on part of an answer. The default cannot tell how git exited, for a test's git.
         *
         * @param arguments Arguments after {@code git}.
         * @param input Request body, possibly empty.
         * @return What git wrote to standard output.
         * @throws IOException If the process fails or exits other than zero.
         */
        default byte[] runOrFail(List<String> arguments, byte[] input) throws IOException {
            return run(arguments, input);
        }

        /**
         * Runs git with a request read from a file, writing what it says to a stream as it says it.
         *
         * <p>What a push or a fetch carries can be large, so neither is held in memory whole. The
         * default reads the file and buffers the answer, for a test's git.
         *
         * @param arguments Arguments after {@code git}.
         * @param input The request body.
         * @param output Where git's standard output goes.
         * @throws IOException If the process fails.
         */
        default void stream(List<String> arguments, Path input, OutputStream output)
                throws IOException {
            output.write(run(arguments, java.nio.file.Files.readAllBytes(input)));
        }

        /**
         * Runs git as {@link #stream} does, and says whether git or a program it started was
         * killed, as the kernel does when memory runs out. The default cannot tell.
         *
         * @param arguments Arguments after {@code git}.
         * @param input The request body.
         * @param output Where git's standard output goes.
         * @return Whether one was killed by a signal it cannot catch.
         * @throws IOException If the process fails.
         */
        default boolean streamKilled(List<String> arguments, Path input, OutputStream output)
                throws IOException {
            stream(arguments, input, output);
            return false;
        }
    }

    /**
     * Binds the server.
     *
     * @param address Address and port to listen on.
     * @param callers Whose requests are served.
     * @param mirror The bare mirror to serve.
     * @param token Token a client must present.
     * @param git Runs the git subprocesses.
     * @throws GateException If the address cannot be bound.
     */
    public GitHttpServer(
            InetSocketAddress address,
            Callers callers,
            Path mirror,
            TaskToken token,
            GitProcess git) {
        this(address, callers, mirror, token, git, null);
    }

    /**
     * Constructor for one task's gate, which may update exactly one ref.
     *
     * <p><strong>Enforced here, not agreed with the agent.</strong> {@code receive-pack} accepts
     * whatever refs a push names, and a task that pushed to {@code refs/heads/main} moved the
     * mirror's own branch: the history the next task of the project clones from, and the base every
     * review compares against. A push to another task's incoming ref would have written work under
     * that task's name. So every ref a push would update is read before git sees the request, and
     * anything but this task's own ref is refused. Measured on 2026-09-29: a plain {@code git push
     * porelo <branch>} landed in {@code refs/heads/}.
     *
     * @param address Where to listen.
     * @param callers Whose requests are served.
     * @param mirror The bare mirror.
     * @param token What a push must present.
     * @param git How git is run.
     * @param ref The one ref a push may update, or {@code null} for any ref under {@link
     *     GitGate#INCOMING} - never a branch.
     */
    public GitHttpServer(
            InetSocketAddress address,
            Callers callers,
            Path mirror,
            TaskToken token,
            GitProcess git,
            @org.jspecify.annotations.Nullable String ref) {
        this(address, callers, mirror, token, git, ref, null, PACE);
    }

    /**
     * Constructor for an {@code online} task's gate, which passes its one ref on to the upstream.
     *
     * <p>A fetch first brings the mirror up to the upstream, at most once per {@code pace}, so an
     * agent that fetches in a loop cannot make the host flood the forge with the person's key. A
     * push to the task's ref is given to the upstream before the agent's push is answered; when the
     * upstream refuses it, the mirror's ref goes back to where it was and the push is refused with
     * what the upstream said. A push that deletes the ref is refused.
     *
     * @param address Where to listen.
     * @param callers Whose requests are served.
     * @param mirror The bare mirror.
     * @param token What a push must present.
     * @param git How git is run.
     * @param ref The one ref a push may update, which is passed on.
     * @param upstream Where it is passed on to, or {@code null} for a gate that keeps what it
     *     takes.
     * @param pace The least time between two fetches from the upstream.
     */
    public GitHttpServer(
            InetSocketAddress address,
            Callers callers,
            Path mirror,
            TaskToken token,
            GitProcess git,
            @org.jspecify.annotations.Nullable String ref,
            @org.jspecify.annotations.Nullable Upstream upstream,
            java.time.Duration pace) {
        this(address, callers, mirror, token, git, ref, upstream, pace, null);
    }

    private GitHttpServer(
            InetSocketAddress address,
            Callers callers,
            Path mirror,
            TaskToken token,
            GitProcess git,
            @org.jspecify.annotations.Nullable String ref,
            @org.jspecify.annotations.Nullable Upstream upstream,
            java.time.Duration pace,
            @org.jspecify.annotations.Nullable String pinned) {
        this.callers = java.util.Objects.requireNonNull(callers, "callers");
        this.pinned = pinned;
        this.upstream = upstream;
        this.pace = pace;
        this.ref = ref;
        this.mirror = mirror;
        this.underWay = new PushesUnderWay(mirror, ref);
        this.token = token;
        this.git = git;
        try {
            server = HttpServer.create(address, 0);
        } catch (IOException ex) {
            throw new GateException("Cannot listen on " + address, ex);
        }
        server.createContext("/", this::handle);
        server.setExecutor(java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor());
    }

    /**
     * Whether a reviewer's gate can show a ref: it reaches git's configuration as a pattern, so
     * only a plain ref name below {@code refs/}, nothing that matches more.
     *
     * @param pinned The ref.
     * @return True for a plain ref name.
     */
    public static boolean pinnable(final String pinned) {
        return PINNED_REF.matcher(pinned).matches() && !pinned.contains("..");
    }

    /**
     * Binds a reviewer's gate, which shows one pinned ref and takes nothing.
     *
     * <p>Every {@code receive-pack} request is refused, at service discovery and at its call, so no
     * ref moves, the task's own included. A fetch is shown the pinned ref alone, not even {@code
     * HEAD}, and a want of any commit it does not name is refused whatever git is configured with.
     * The repository served is the reviewer's own, {@link PinnedRepository}, never the shared
     * mirror: hidden refs do not keep git from acknowledging or packing what the repository holds.
     * Pinning afresh replaces that repository, and the running gate serves the new one.
     *
     * @param address Where to listen.
     * @param callers Whose requests are served.
     * @param mirror The reviewer's own repository.
     * @param token What a request must present.
     * @param git How git is run.
     * @param pinned The ref that holds the pinned state.
     * @return The server, not yet started.
     */
    public static GitHttpServer reviewing(
            InetSocketAddress address,
            Callers callers,
            Path mirror,
            TaskToken token,
            GitProcess git,
            String pinned) {
        if (!pinnable(pinned)) {
            throw new IllegalArgumentException("not a ref a gate can pin: " + pinned);
        }
        return new GitHttpServer(address, callers, mirror, token, git, null, null, PACE, pinned);
    }

    /**
     * Binds the gate of a task that may change what it reads: it shows the pinned ref and the
     * task's own, and takes a push of the task's own ref alone.
     *
     * <p>The push is received, checked for missing objects and judged in the served repository,
     * which holds nothing the pin does not reach; only then is it handed over, and the agent's push
     * is answered once that is done. So no request ever reaches the shared mirror.
     *
     * @param address Where to listen.
     * @param callers Whose requests are served.
     * @param served The task's own repository, {@link PinnedRepository}.
     * @param token What a request must present.
     * @param git How git is run.
     * @param pinned The ref that holds the pinned state.
     * @param ref The one ref a push may update.
     * @param handing Takes the work over from the served repository.
     * @return The server, not yet started.
     */
    public static GitHttpServer changing(
            InetSocketAddress address,
            Callers callers,
            Path served,
            TaskToken token,
            GitProcess git,
            String pinned,
            String ref,
            Upstream handing) {
        if (!pinnable(pinned)) {
            throw new IllegalArgumentException("not a ref a gate can pin: " + pinned);
        }
        if (!ref.startsWith(GitGate.INCOMING) || !pinnable(ref)) {
            throw new IllegalArgumentException("not a task's own ref: " + ref);
        }
        return new GitHttpServer(
                address,
                callers,
                served,
                token,
                git,
                ref,
                java.util.Objects.requireNonNull(handing, "handing"),
                PACE,
                pinned);
    }

    /** Why this gate takes no push, or {@code null} for one that takes its task's. */
    private volatile @org.jspecify.annotations.Nullable String noPush;

    /**
     * Refuses every push and every signature from now on, before git is run: the gate of a task
     * whose start recorded no right to push. No ref moves, the rescue ref included, and no object
     * is taken.
     *
     * @param said Why, for the gate's log.
     * @return This server.
     */
    public GitHttpServer refusingPushes(final String said) {
        this.noPush = java.util.Objects.requireNonNull(said, "said");
        return this;
    }

    /**
     * Has every push to the task's ref judged before it is passed on or answered: a refused one
     * puts the mirror's ref back and is refused in git's protocol, naming why.
     *
     * @param judge The judge.
     * @return This server.
     */
    public GitHttpServer judging(final Arrivals judge) {
        this.arrivals = judge;
        return this;
    }

    /**
     * Tells a listener of each commit a push to the task's ref brought, once it is taken.
     *
     * @param listener What is told.
     * @return This server.
     */
    public GitHttpServer taking(final Taken listener) {
        this.taken = listener;
        return this;
    }

    /**
     * Has the gate sign the task's commits on request, at {@code POST /porelo/sign}, behind the
     * same token as its pushes: the task's key stays on the host, and the container asks.
     *
     * @param with What signs.
     * @return This server.
     */
    public GitHttpServer signing(final Signer with) {
        this.signer = with;
        return this;
    }

    /**
     * Shows this task, read only, where the named tasks' work landed, and nothing else of theirs.
     *
     * @param tasks The tasks it was started to read.
     * @return This server.
     */
    public GitHttpServer reading(final List<String> tasks) {
        this.reads = List.copyOf(tasks);
        return this;
    }

    /** Starts serving. */
    public void start() {
        server.start();
    }

    /**
     * Returns the port actually bound, which matters when zero was requested.
     *
     * @return Port number.
     */
    public int port() {
        return server.getAddress().getPort();
    }

    void handle(HttpExchange exchange) throws IOException {
        if (!callers.admits(exchange.getRemoteAddress(), exchange.getLocalAddress())) {
            // Closed without an answer: git would ask for a token at a 401.
            exchange.close();
            return;
        }
        if (!serving.tryAcquire()) {
            ProgramLog.line("refused: more than " + AT_ONCE + " requests at once");
            exchange.getResponseHeaders().add("Retry-After", "1");
            exchange.sendResponseHeaders(503, -1);
            exchange.close();
            return;
        }
        try {
            served(exchange);
        } finally {
            serving.release();
        }
    }

    private void served(HttpExchange exchange) throws IOException {
        try {
            if (!authorized(exchange)) {
                // The realm makes git prompt for credentials rather than simply failing, which is
                // what turns a wrong token into a usable message.
                exchange.getResponseHeaders().add("WWW-Authenticate", "Basic realm=\"porelo\"");
                exchange.sendResponseHeaders(401, -1);
                return;
            }
            final String path = exchange.getRequestURI().getPath();
            if ("POST".equals(exchange.getRequestMethod()) && "/porelo/sign".equals(path)) {
                if (noPush != null) {
                    // Nothing is signed for a task that may push nothing.
                    ProgramLog.line(
                            "refused: " + noPush,
                            "a gate refused a push: the task may push nothing");
                    exchange.sendResponseHeaders(403, -1);
                    return;
                }
                sign(exchange);
            } else if ("GET".equals(exchange.getRequestMethod()) && path.endsWith("/info/refs")) {
                advertise(exchange);
            } else if ("POST".equals(exchange.getRequestMethod())) {
                service(exchange, path.substring(path.lastIndexOf('/') + 1));
            } else {
                exchange.sendResponseHeaders(404, -1);
            }
        } catch (GateException ex) {
            // To the gate's log, which the operator reads; the pushing agent sees only the 403.
            ProgramLog.failed("refused: " + ex.getMessage(), "a gate refused a request", ex);
            exchange.sendResponseHeaders(403, -1);
        } finally {
            exchange.close();
        }
    }

    private void sign(HttpExchange exchange) throws IOException {
        final Signer with = signer;
        if (with == null) {
            exchange.sendResponseHeaders(404, -1);
            return;
        }
        final byte[] payload;
        try (InputStream in = exchange.getRequestBody()) {
            payload = in.readNBytes(SIGN_LIMIT + 1);
        }
        if (payload.length > SIGN_LIMIT) {
            exchange.sendResponseHeaders(413, -1);
            return;
        }
        final byte[] signature =
                with.sign(payload).getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        exchange.getResponseHeaders().add("Content-Type", "text/plain");
        exchange.sendResponseHeaders(200, signature.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(signature);
        }
    }

    private boolean authorized(HttpExchange exchange) {
        final String header = exchange.getRequestHeaders().getFirst("Authorization");
        if (header == null || !header.startsWith("Basic ")) {
            return false;
        }
        try {
            final String decoded =
                    new String(
                            Base64.getDecoder().decode(header.substring("Basic ".length())),
                            StandardCharsets.UTF_8);
            final int colon = decoded.indexOf(':');
            return colon >= 0 && token.matches(decoded.substring(colon + 1));
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    private void advertise(HttpExchange exchange) throws IOException {

        final String query = exchange.getRequestURI().getQuery();
        final String service = query == null ? "" : query.replace("service=", "");
        if (!SERVICES.contains(service) || takesNoPush(service)) {
            exchange.sendResponseHeaders(403, -1);
            return;
        }

        if (upstream != null && "git-upload-pack".equals(service)) {
            fetchThrough();
        }
        final byte[] refs =
                git.run(
                        visible(
                                "git-upload-pack".equals(service) ? reads : List.of(),
                                service.substring("git-".length()),
                                "--stateless-rpc",
                                "--advertise-refs",
                                mirror.toString()),
                        new byte[0]);

        final ByteArrayOutputStream body = new ByteArrayOutputStream();
        body.write(PktLine.packetLine("# service=" + service + "\n"));
        body.write("0000".getBytes(StandardCharsets.US_ASCII));
        body.write(refs);

        exchange.getResponseHeaders()
                .add("Content-Type", "application/x-" + service + "-advertisement");
        exchange.getResponseHeaders().add("Cache-Control", "no-cache");
        send(exchange, body.toByteArray());
    }

    private void service(HttpExchange exchange, String service) throws IOException {

        if (!SERVICES.contains(service) || takesNoPush(service)) {
            exchange.sendResponseHeaders(403, -1);
            return;
        }
        if (!"git-receive-pack".equals(service)) {
            serve(exchange, service);
            return;
        }
        if (!underWay.entered(pushWait)) {
            ProgramLog.line(
                    "refused: a push while the task is being ended",
                    "a gate refused a push to a task that is being ended");
            exchange.sendResponseHeaders(503, -1);
            return;
        }
        try {
            serve(exchange, service);
        } finally {
            underWay.left();
        }
    }

    private void serve(final HttpExchange exchange, final String service) throws IOException {

        // Spooled to a file beside the mirror rather than held: a push can be as large as the
        // limit, and a few at once took the host's memory. Not /tmp, which is memory on some
        // machines.
        final Path body = java.nio.file.Files.createTempFile(spool(), "request-", ".git");
        try {
            try (InputStream in = exchange.getRequestBody()) {
                RequestBodySpool.spool(
                        in, exchange.getRequestHeaders().getFirst("Content-Encoding"), body);
            }
            if ("git-upload-pack".equals(service)) {
                // A fetch's answer is the pack, as large as the repository: written as git writes
                // it.
                exchange.getResponseHeaders()
                        .add("Content-Type", "application/x-" + service + "-result");
                exchange.getResponseHeaders().add("Cache-Control", "no-cache");
                exchange.sendResponseHeaders(200, 0);
                try (OutputStream out = exchange.getResponseBody()) {
                    git.stream(
                            visible(reads, "upload-pack", "--stateless-rpc", mirror.toString()),
                            body,
                            out);
                }
                return;
            }
            final byte[] request = RequestBodySpool.head(body);
            final List<String> updated = PktLine.updatedRefs(request);
            final String refused =
                    updated.stream().filter(each -> !mayUpdate(each)).findFirst().orElse(null);
            if (refused != null) {
                // Refused in git's own protocol, not with an HTTP status: a 403 reached the agent
                // as "RPC failed; HTTP 403", which it read as an authentication problem and gave up
                // on. Answered this way, git prints the reason as 'remote:' and '! [remote
                // rejected]', and an agent corrects its push.
                final String where = ref == null ? GitGate.INCOMING + "<name>" : ref;
                ProgramLog.line(
                        "refused: this gate takes a push to "
                                + where
                                + " only, not to "
                                + printable(refused),
                        "a gate refused a push to a ref that is not the task's");
                exchange.getResponseHeaders()
                        .add("Content-Type", "application/x-" + service + "-result");
                exchange.getResponseHeaders().add("Cache-Control", "no-cache");
                send(exchange, PktLine.rejection(updated, where, PktLine.capabilities(request)));
                return;
            }
            if (upstream != null) {
                final String deleted =
                        PktLine.commands(request).stream()
                                .filter(each -> ZERO.equals(each[1]))
                                .map(each -> each[2])
                                .findFirst()
                                .orElse(null);
                if (deleted != null) {
                    ProgramLog.line(
                            "refused: a push that deletes " + printable(deleted),
                            "a gate refused a push that deletes a ref");
                    exchange.getResponseHeaders()
                            .add("Content-Type", "application/x-" + service + "-result");
                    exchange.getResponseHeaders().add("Cache-Control", "no-cache");
                    send(
                            exchange,
                            PktLine.refusal(
                                    updated,
                                    "this task's branch is not deleted through its gate",
                                    PktLine.capabilities(request)));
                    return;
                }
            }

            // The push itself is the gate's use case; what is left here is HTTP and git's protocol.
            final GatePush.Answer answer =
                    new GatePush(
                                    mirror, ref, git, pushing, pushWait, arrivals, upstream, taken,
                                    memory)
                            .push(
                                    hidingOthers(
                                            ref,
                                            "receive-pack",
                                            "--stateless-rpc",
                                            mirror.toString()),
                                    body,
                                    PktLine.commands(request),
                                    response ->
                                            reportedOk(response, PktLine.capabilities(request)));
            exchange.getResponseHeaders()
                    .add("Content-Type", "application/x-" + service + "-result");
            exchange.getResponseHeaders().add("Cache-Control", "no-cache");
            switch (answer) {
                case GatePush.Busy busy ->
                        send(
                                exchange,
                                PktLine.refusal(
                                        updated, busy.said(), PktLine.capabilities(request)));
                case GatePush.Refused refusedPush ->
                        send(
                                exchange,
                                PktLine.refusal(
                                        updated,
                                        refusedPush.said(),
                                        PktLine.capabilities(request)));
                case GatePush.Landed pushed -> send(exchange, pushed.response());
            }
        } finally {
            java.nio.file.Files.deleteIfExists(body);
        }
    }

    /**
     * Returns where a request is spooled while git reads it: beside the mirror, on the disk it
     * lives on.
     *
     * @return The directory.
     */
    private Path spool() {
        final Path parent = mirror.toAbsolutePath().getParent();
        return parent == null ? mirror : parent;
    }

    static void spool(
            final InputStream in,
            final @org.jspecify.annotations.Nullable String encoding,
            final Path into)
            throws IOException {
        RequestBodySpool.spool(in, encoding, into);
    }

    /** The object id git names "no object" with: a ref created, or deleted. */
    static final String ZERO = "0000000000000000000000000000000000000000";

    /**
     * Brings the mirror up to the upstream, unless that was done less than {@link #pace} ago or is
     * being done now: a fetch in between gets what the last one brought.
     */
    private void fetchThrough() {
        synchronized (refreshing) {
            final long now = System.nanoTime();
            if (refreshedAt != Long.MIN_VALUE && now - refreshedAt < pace.toNanos()) {
                return;
            }
            try {
                java.util.Objects.requireNonNull(upstream).refresh();
            } catch (GateException ex) {
                // The agent still gets what the mirror holds; the operator reads why it is behind.
                ProgramLog.failed(
                        "could not fetch from the upstream: " + ex.getMessage(),
                        "a gate could not fetch from its upstream",
                        ex);
            }
            refreshedAt = System.nanoTime();
        }
    }

    /**
     * Returns git's arguments with every other task's incoming refs hidden, for a gate that serves
     * one task.
     *
     * <p>The mirror is the project's, shared by its tasks: served whole, one agent listed another's
     * ref and fetched its unreviewed work. Hidden refs are neither advertised nor given out when
     * asked for by name.
     *
     * @param arguments The command after {@code git}.
     * @param ref The task's incoming ref, or {@code null} for an unscoped endpoint.
     * @return The command, with the configuration in front.
     */
    /**
     * Whether this gate takes no push: one that shows a pinned ref, or one of a task without the
     * right to push. Said in the gate's log, answered with 403.
     */
    private boolean takesNoPush(final String service) {
        if (!"git-receive-pack".equals(service)) {
            return false;
        }
        final String said = noPush;
        if (said != null) {
            ProgramLog.line("refused: " + said, "a gate refused a push: the task may push nothing");
            return true;
        }
        if (pinned == null || ref != null) {
            return false;
        }
        ProgramLog.line("refused: a reviewer's gate takes no push");
        return true;
    }

    /** What git runs with for a fetch: a reviewer's pinned ref alone, else as for every task. */
    private List<String> visible(final List<String> readers, final String... arguments) {
        final String shown = pinned;
        if (shown == null) {
            return hidingOthers(ref, readers, arguments);
        }
        final String own = ref;
        return own == null
                ? pinnedOnly(shown, arguments)
                : pinnedOnly(
                        own.startsWith(GitGate.INCOMING)
                                ? List.of(
                                        shown,
                                        own,
                                        GitGate.MOVED + own.substring(GitGate.INCOMING.length()))
                                : List.of(shown, own),
                        arguments);
    }

    /**
     * Returns git's arguments hiding every ref and {@code HEAD} but one, with every want of a
     * commit no shown ref names refused; later entries win, and the command line wins over the
     * host's and the repository's own configuration.
     *
     * @param pinned The one ref shown.
     * @param arguments Arguments after these.
     * @return The command after {@code git}.
     */
    static List<String> pinnedOnly(final String pinned, final String... arguments) {
        return pinnedOnly(List.of(pinned), arguments);
    }

    private static List<String> pinnedOnly(final List<String> shown, final String... arguments) {
        final List<String> command =
                new java.util.ArrayList<>(
                        List.of("-c", "transfer.hideRefs=HEAD", "-c", "transfer.hideRefs=refs/"));
        shown.forEach(each -> command.addAll(List.of("-c", "transfer.hideRefs=!" + each)));
        command.addAll(
                List.of(
                        "-c",
                        "uploadpack.allowAnySHA1InWant=false",
                        "-c",
                        "uploadpack.allowReachableSHA1InWant=false",
                        "-c",
                        "uploadpack.allowTipSHA1InWant=false"));
        command.addAll(List.of(arguments));
        return command;
    }

    static List<String> hidingOthers(
            @org.jspecify.annotations.Nullable String ref, String... arguments) {
        return hidingOthers(ref, List.of(), arguments);
    }

    static List<String> hidingOthers(
            @org.jspecify.annotations.Nullable String ref,
            List<String> reads,
            String... arguments) {
        final List<String> command = new java.util.ArrayList<>();
        if (ref != null) {
            // git matches at a ref's component boundary, so the task's own ref and its rescue are
            // named each: 'task-1' does not reveal 'task-10'.
            command.addAll(
                    List.of(
                            "-c",
                            "transfer.hideRefs=" + GitGate.INCOMING,
                            "-c",
                            "transfer.hideRefs=!" + ref,
                            "-c",
                            "transfer.hideRefs=" + GitGate.RESCUES));
            final String rescue = rescueOf(ref);
            if (rescue != null) {
                command.addAll(List.of("-c", "transfer.hideRefs=!" + rescue));
            }
        } else {
            // Rescued work is a person's to decide, never a task's to read.
            command.addAll(List.of("-c", "transfer.hideRefs=" + GitGate.RESCUES));
        }
        // An ownership record would otherwise expose work kept out of another task's starting view.
        command.addAll(List.of("-c", "transfer.hideRefs=" + GitGate.FORWARDED));
        // A reviewer's pinned state is its own gate's to show, never another task's.
        command.addAll(List.of("-c", "transfer.hideRefs=" + GitGate.PINNED));
        // What the gate accepted may be work of any task.
        command.addAll(List.of("-c", "transfer.hideRefs=" + GitGate.ACCEPTED));
        // Where a task's work goes is the gate's own record.
        command.addAll(List.of("-c", "transfer.hideRefs=" + GitGate.GOING_ON));
        // The base of a task is its own: what another task started on is not another's to read.
        command.addAll(List.of("-c", "transfer.hideRefs=" + GitGate.BASE));
        // What its branch held when its work was refused is that task's own to bring in.
        command.addAll(List.of("-c", "transfer.hideRefs=" + GitGate.MOVED));
        // A push nobody has judged yet is nobody's to read, its own task's neither.
        command.addAll(List.of("-c", "transfer.hideRefs=" + GitGate.ARRIVING));
        if (ref != null && ref.startsWith(GitGate.INCOMING)) {
            command.addAll(
                    List.of(
                            "-c",
                            "transfer.hideRefs=!"
                                    + GitGate.BASE
                                    + ref.substring(GitGate.INCOMING.length()),
                            "-c",
                            "transfer.hideRefs=!"
                                    + GitGate.MOVED
                                    + ref.substring(GitGate.INCOMING.length())));
        }
        // Where work landed, for the readers that name its task alone: later entries win, and
        // each name is matched at a component boundary, so 'foo-1/' does not reveal 'foo-10'.
        command.addAll(List.of("-c", "transfer.hideRefs=" + GitGate.LANDED));
        for (final String task : reads) {
            if (!TASK_NAME.matcher(task).matches()) {
                // A name with a separator or a pattern could reveal more than one task's work.
                continue;
            }
            command.addAll(List.of("-c", "transfer.hideRefs=!" + GitGate.LANDED + task + "/"));
        }
        command.addAll(List.of(arguments));
        return command;
    }

    /**
     * Returns text the agent sent as one line for the log, with each control character written out.
     *
     * @param said What the agent sent.
     * @return The same, safe to print.
     */
    static String printable(String said) {
        final StringBuilder shown = new StringBuilder(said.length());
        said.codePoints()
                .forEach(
                        point -> {
                            if (point == '\n') {
                                shown.append("\\n");
                            } else if (Character.isISOControl(point)) {
                                shown.append(String.format("\\x%02x", point));
                            } else {
                                shown.appendCodePoint(point);
                            }
                        });
        return shown.toString();
    }

    static byte[] bounded(InputStream in, long limit) throws IOException {
        return RequestBodySpool.bounded(in, limit);
    }

    private static void send(HttpExchange exchange, byte[] body) throws IOException {
        exchange.sendResponseHeaders(200, body.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(body);
        }
    }

    static final int INFLATED_LIMIT = RequestBodySpool.INFLATED_LIMIT;

    private boolean mayUpdate(String updated) {
        // A task's own ref, and its rescue: the rescue pushes through this same gate, and a gate
        // that took only the one ref refused it - every rescue failed, and the container was kept.
        return ref != null
                ? ref.equals(updated) || updated.equals(rescueOf(ref))
                : updated.startsWith(GitGate.INCOMING)
                        && updated.length() > GitGate.INCOMING.length();
    }

    /** Returns where a task's work is rescued to, or {@code null} for a ref that is no task's. */
    private static @org.jspecify.annotations.Nullable String rescueOf(final String ref) {
        return ref.startsWith(GitGate.INCOMING) && ref.length() > GitGate.INCOMING.length()
                ? GitGate.RESCUES + ref.substring(GitGate.INCOMING.length())
                : null;
    }

    static List<String> updatedRefs(byte[] request) {
        return PktLine.updatedRefs(request);
    }

    static List<String[]> commands(byte[] request) {
        return PktLine.commands(request);
    }

    /**
     * Reads the refs a {@code receive-pack} answer reports {@code ok}, from its report-status:
     * within band 1 when the client asked for a side band, else the answer itself.
     *
     * @param response What receive-pack answered.
     * @param capabilities What the client asked for.
     * @return The refs, empty when the report cannot be read, or {@code null} when the client asked
     *     for no report.
     */
    static @org.jspecify.annotations.Nullable Set<String> reportedOk(
            final byte[] response, final List<String> capabilities) {
        if (!capabilities.contains("report-status") && !capabilities.contains("report-status-v2")) {
            return null;
        }
        final byte[] status;
        if (capabilities.contains("side-band-64k") || capabilities.contains("side-band")) {
            final ByteArrayOutputStream band = new ByteArrayOutputStream();
            for (final byte[] each : PktLine.packetLines(response)) {
                if (each.length > 0 && each[0] == 1) {
                    band.write(each, 1, each.length - 1);
                }
            }
            status = band.toByteArray();
        } else {
            status = response;
        }
        final java.util.Set<String> ok = new java.util.HashSet<>();
        for (final byte[] each : PktLine.packetLines(status)) {
            String line = new String(each, StandardCharsets.UTF_8);
            if (line.endsWith("\n")) {
                line = line.substring(0, line.length() - 1);
            }
            if (line.startsWith("ok ")) {
                ok.add(line.substring(3));
            }
        }
        return ok;
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
