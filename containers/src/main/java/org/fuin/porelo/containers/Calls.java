package org.fuin.porelo.containers;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** The part of the Docker API that is served: a table of calls, and what each does. */
final class Calls implements AutoCloseable {

    /** How long a stop may take at most, whatever the build asks for. */
    private static final int LONGEST_STOP = 10;

    private static final int PULLS = 8;

    private static final Duration AGAIN = Duration.ofMillis(200);

    private static final Set<String> NONE = Set.of();

    private static final Pattern SECONDS = Pattern.compile("-?[0-9]{1,18}");

    private static final Pattern TIME = Pattern.compile("[0-9]{1,11}(\\.[0-9]{1,9})?");

    private static final Pattern LINES = Pattern.compile("[0-9]{1,9}");

    private static final Pattern WAY = Pattern.compile("([0-9a-f]{64}):([0-9]{1,5})");

    /** Every way a client writes the one signal that is served. */
    private static final Set<String> KILL = Set.of("", "KILL", "SIGKILL", "9");

    private final ContainerPolicy policy;

    private final Engine engine;

    private final Containers containers;

    private final Execs execs = new Execs();

    private final Copies copies;

    private final Semaphore pulls = new Semaphore(PULLS);

    /** The programs whose output is on its way to a client. */
    private final Set<Engine.Running> open = ConcurrentHashMap.newKeySet();

    private volatile boolean closed;

    private final List<Route> routes =
            List.of(
                    Route.of("GET", "/_ping", NONE, NONE, this::ping),
                    Route.of("HEAD", "/_ping", NONE, NONE, this::ping),
                    Route.of("GET", "/version", NONE, NONE, this::version),
                    Route.of("GET", "/info", NONE, NONE, this::info),
                    Route.of(
                            "GET",
                            "/images/json",
                            NONE,
                            Set.of("all", "digests", "shared-size"),
                            this::images),
                    Route.of("GET", "/images/{...}/json", NONE, NONE, this::image),
                    Route.of(
                            "POST",
                            "/images/create",
                            Set.of("fromImage", "tag"),
                            Set.of("platform"),
                            this::pull),
                    Route.of("POST", "/images/prune", NONE, Set.of("filters"), this::pruneImages),
                    Route.of("GET", "/networks", Set.of("filters"), NONE, this::listNetworks),
                    Route.of("POST", "/networks/create", NONE, NONE, this::createNetwork),
                    Route.of(
                            "POST",
                            "/networks/prune",
                            Set.of("filters"),
                            NONE,
                            this::pruneNetworks),
                    Route.of(
                            "GET",
                            "/networks/{}",
                            NONE,
                            Set.of("verbose", "scope"),
                            this::inspectNetwork),
                    Route.of("DELETE", "/networks/{}", NONE, NONE, this::removeNetwork),
                    Route.of("POST", "/networks/{}/connect", NONE, NONE, Calls::changeNetwork),
                    Route.of("POST", "/networks/{}/disconnect", NONE, NONE, Calls::changeNetwork),
                    Route.of("POST", "/volumes/prune", NONE, Set.of("filters"), this::pruneVolumes),
                    Route.of(
                            "GET",
                            "/containers/json",
                            Set.of("all", "filters"),
                            Set.of("size"),
                            this::list),
                    Route.of(
                            "POST",
                            "/containers/create",
                            Set.of("name"),
                            Set.of("platform"),
                            this::create),
                    Route.of("POST", "/containers/prune", Set.of("filters"), NONE, this::prune),
                    Route.of("GET", "/containers/{}/json", NONE, Set.of("size"), this::inspect),
                    Route.of(
                            "POST",
                            "/containers/{}/start",
                            NONE,
                            Set.of("detachKeys"),
                            this::start),
                    Route.of("POST", "/containers/{}/stop", Set.of("t"), NONE, this::stop),
                    Route.of("POST", "/containers/{}/kill", Set.of("signal"), NONE, this::kill),
                    Route.of("POST", "/containers/{}/rename", Set.of("name"), NONE, this::rename),
                    Route.of("POST", "/containers/{}/wait", Set.of("condition"), NONE, this::await),
                    Route.of(
                            "GET",
                            "/containers/{}/logs",
                            Set.of("stdout", "stderr", "follow", "timestamps", "since", "tail"),
                            NONE,
                            this::logs),
                    Route.of("POST", "/containers/{}/exec", NONE, NONE, this::exec),
                    Route.of(
                            "PUT",
                            "/containers/{}/archive",
                            Set.of("path"),
                            Set.of("noOverwriteDirNonDir"),
                            this::copyIn),
                    Route.of("GET", "/containers/{}/archive", Set.of("path"), NONE, this::copyOut),
                    Route.of("HEAD", "/containers/{}/archive", Set.of("path"), NONE, this::copyOut),
                    Route.of(
                            "DELETE", "/containers/{}", Set.of("force"), Set.of("v"), this::remove),
                    Route.of("POST", "/exec/{}/start", NONE, NONE, this::startExec),
                    Route.of("GET", "/exec/{}/json", NONE, NONE, this::inspectExec),
                    Route.of(
                            "POST",
                            "/build",
                            NONE,
                            Set.of(
                                    "dockerfile",
                                    "t",
                                    "q",
                                    "nocache",
                                    "pull",
                                    "rm",
                                    "forcerm",
                                    "buildargs",
                                    "labels",
                                    "platform"),
                            Calls::build));

    /**
     * Constructor.
     *
     * @param parts What the server is made of.
     */
    Calls(final ContainerServer.Parts parts) {
        this.policy = parts.policy();
        this.engine = parts.engine();
        this.containers = new Containers(parts);
        this.copies =
                new Copies(engine::transfer, new CarriedTools(policy.carrier()), Copies.Bounds.SET);
    }

    /** Answers one call. */
    void answer(final Call call, final Reply reply) throws IOException {
        for (final Route each : routes) {
            final String part = each.part(call);
            if (part != null) {
                each.check(call);
                each.handler().answer(call, part, reply);
                return;
            }
        }
        throw new Refused(501, call.named() + " is not served in a task");
    }

    private void ping(final Call call, final String part, final Reply reply) throws IOException {
        call.nothing();
        reply.text("OK");
    }

    private void version(final Call call, final String part, final Reply reply) throws IOException {
        call.nothing();
        reply.json(200, Answers.version());
    }

    private void info(final Call call, final String part, final Reply reply) throws IOException {
        call.nothing();
        reply.json(200, Answers.info(containers.all().size(), policy));
    }

    private static void build(final Call call, final String part, final Reply reply) {
        throw new Refused(
                403,
                "an image is not built in a task: name a ready one in the project file under"
                        + " containers.images");
    }

    private void images(final Call call, final String part, final Reply reply) throws IOException {
        call.nothing();
        reply.json(200, policy.images().stream().map(Answers::image).toList());
    }

    private void image(final Call call, final String name, final Reply reply) throws IOException {
        call.nothing();
        final ContainerPolicy.Image image =
                policy.images().stream()
                        .filter(each -> name.equals("sha256:" + each.id()))
                        .findFirst()
                        .orElseGet(() -> known(name));
        reply.json(200, Answers.image(image, engine.image(image.id())));
    }

    /** A client pulls what it is told is not there, and only the pull is refused in full. */
    private ContainerPolicy.Image known(final String name) {
        try {
            return policy.named(name);
        } catch (Refused ex) {
            throw new Refused(404, "No such image: " + ex.getMessage());
        }
    }

    private void pull(final Call call, final String part, final Reply reply) throws IOException {
        call.nothing();
        final String from = call.text("fromImage");
        final String tag = call.text("tag");
        if (from.isEmpty()) {
            throw new Refused(403, "an image is only pulled by its name");
        }
        final String name;
        if (tag.isEmpty()) {
            name = from;
        } else if (from.indexOf('@') >= 0 || from.lastIndexOf(':') > from.lastIndexOf('/')) {
            throw new Refused(400, "the image's tag is given twice");
        } else {
            name = from + (tag.startsWith("sha256:") ? "@" : ":") + tag;
        }
        pulls.acquireUninterruptibly();
        try {
            // It was pulled at the task's start, and nothing is fetched for a build.
            reply.json(
                    200,
                    Map.of(
                            "status",
                            "Status: Image is up to date for "
                                    + policy.named(name).name().familiar()));
        } finally {
            pulls.release();
        }
    }

    private void pruneImages(final Call call, final String part, final Reply reply)
            throws IOException {
        call.nothing();
        reply.json(200, Map.of("ImagesDeleted", List.of(), "SpaceReclaimed", 0));
    }

    private void pruneNetworks(final Call call, final String part, final Reply reply)
            throws IOException {
        call.nothing();
        final Filters filters = Filters.read(call.text("filters"), Set.of("label"));
        reply.json(
                200,
                Map.of(
                        "NetworksDeleted",
                        containers.pruneNetworks(
                                containers.networks().all().stream()
                                        .filter(each -> filters.labels(each.labels()))
                                        .toList())));
    }

    private void listNetworks(final Call call, final String part, final Reply reply)
            throws IOException {
        call.nothing();
        final Filters filters = Filters.read(call.text("filters"), Set.of("label", "name", "id"));
        reply.json(
                200,
                containers.networks().all().stream()
                        .filter(filters::meets)
                        .map(each -> Answers.network(each, List.of()))
                        .toList());
    }

    private void createNetwork(final Call call, final String part, final Reply reply)
            throws IOException {
        final NetworkRecord made = containers.createNetwork(NetworkRequest.read(call.json()));
        reply.json(201, Map.of("Id", made.id(), "Warning", ""));
    }

    private void inspectNetwork(final Call call, final String name, final Reply reply)
            throws IOException {
        call.nothing();
        final NetworkRecord network = containers.networks().find(name);
        reply.json(200, Answers.network(network, containers.settled(network.id())));
    }

    private void removeNetwork(final Call call, final String name, final Reply reply)
            throws IOException {
        call.nothing();
        containers.removeNetwork(name);
        reply.empty(204);
    }

    private static void changeNetwork(final Call call, final String name, final Reply reply) {
        throw new Refused(
                403,
                call.named()
                        + " is refused: a container joins its network when it is created, and"
                        + " stays in it");
    }

    private void pruneVolumes(final Call call, final String part, final Reply reply)
            throws IOException {
        call.nothing();
        reply.json(200, Map.of("VolumesDeleted", List.of(), "SpaceReclaimed", 0));
    }

    private void list(final Call call, final String part, final Reply reply) throws IOException {
        call.nothing();
        final Filters filters =
                Filters.read(
                        call.text("filters"), Set.of("label", "ancestor", "name", "id", "status"));
        final boolean all = call.flag("all") || filters.narrowsStatus();
        final List<Object> found = new ArrayList<>();
        for (final ContainerRecord each : containers.all()) {
            if (!filters.meets(each, policy)) {
                continue;
            }
            final Containers.@Nullable Look look = still(each.id());
            if (look != null
                    && (all || look.seen().running())
                    && filters.status(Answers.status(look.seen()))) {
                found.add(Answers.summary(look));
            }
        }
        reply.json(200, found);
    }

    /** Looks at a container of a listing, or gives none when it was removed meanwhile. */
    private Containers.@Nullable Look still(final String id) {
        try {
            return containers.look(id);
        } catch (Refused ex) {
            return null;
        }
    }

    private void create(final Call call, final String part, final Reply reply) throws IOException {
        final CreateRequest asked = CreateRequest.read(call.json(), policy);
        final ContainerRecord made = containers.create(asked, call.text("name"));
        reply.json(201, Map.of("Id", made.id(), "Warnings", List.of()));
    }

    private void prune(final Call call, final String part, final Reply reply) throws IOException {
        call.nothing();
        final Filters filters = Filters.read(call.text("filters"), Set.of("label"));
        final List<String> removed = new ArrayList<>();
        for (final ContainerRecord each : containers.all()) {
            if (filters.labels(each.labels())) {
                final Containers.@Nullable Look look = still(each.id());
                if (look != null && look.record().state() == ContainerState.ENDED) {
                    containers.remove(each.id(), false);
                    execs.forget(each.id());
                    removed.add(each.id());
                }
            }
        }
        reply.json(200, Map.of("ContainersDeleted", removed, "SpaceReclaimed", 0));
    }

    private void inspect(final Call call, final String name, final Reply reply) throws IOException {
        call.nothing();
        reply.json(200, Answers.container(containers.look(name)));
    }

    private void start(final Call call, final String name, final Reply reply) throws IOException {
        call.nothing();
        reply.empty(containers.start(name) ? 204 : 304);
    }

    private void stop(final Call call, final String name, final Reply reply) throws IOException {
        call.nothing();
        reply.empty(containers.stop(name, grace(call.text("t"))) ? 204 : 304);
    }

    /** A negative time is Docker's word for no end, which is not served. */
    private static Duration grace(final String asked) {
        if (asked.isEmpty()) {
            return Duration.ofSeconds(LONGEST_STOP);
        }
        if (!SECONDS.matcher(asked).matches()) {
            throw new Refused(400, "the parameter t is no number of seconds");
        }
        final long seconds = Long.parseLong(asked);
        return Duration.ofSeconds(seconds < 0 ? LONGEST_STOP : Math.min(seconds, LONGEST_STOP));
    }

    private void kill(final Call call, final String name, final Reply reply) throws IOException {
        call.nothing();
        if (!KILL.contains(call.text("signal"))) {
            throw new Refused(400, "a container is only sent SIGKILL");
        }
        if (!containers.stop(name, Duration.ZERO)) {
            throw new Refused(409, "the container is not running");
        }
        reply.empty(204);
    }

    private void rename(final Call call, final String name, final Reply reply) throws IOException {
        call.nothing();
        containers.rename(name, call.text("name"));
        reply.empty(204);
    }

    private void remove(final Call call, final String name, final Reply reply) throws IOException {
        call.nothing();
        execs.forget(containers.remove(name, call.flag("force")).id());
        reply.empty(204);
    }

    private void await(final Call call, final String name, final Reply reply) throws IOException {
        call.nothing();
        if (!Set.of("", "not-running").contains(call.text("condition"))) {
            throw new Refused(400, "a wait is only for a container that no longer runs");
        }
        Containers.Look look = containers.look(name);
        final String id = look.record().id();
        final Watched log = new Watched();
        while (look.seen().running() && !log.gone()) {
            // A followed log ends with its container, so nothing has to ask podman again and again.
            final Engine.Running followed =
                    opened(engine.logs(id, new Engine.LogRequest(true, false, null, 0)));
            try {
                log.now(followed);
                if (!call.dropping()) {
                    call.drop(log::left, false);
                }
                pour(followed, null, false, false);
            } finally {
                closed(followed);
            }
            look = containers.look(id);
            if (look.seen().running()) {
                pause();
            }
        }
        if (look.seen().running()) {
            // The client is gone, and there is no code to tell.
            return;
        }
        reply.json(200, Map.of("StatusCode", look.seen().exitCode()));
    }

    /** The log a wait follows, which ends when the client goes away. */
    private static final class Watched {

        private Engine.@Nullable Running log;

        private boolean gone;

        synchronized void now(final Engine.Running followed) {
            log = followed;
            if (gone) {
                followed.close();
            }
        }

        synchronized void left() {
            gone = true;
            if (log != null) {
                log.close();
            }
        }

        synchronized boolean gone() {
            return gone;
        }
    }

    private static void pause() {
        try {
            Thread.sleep(AGAIN);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new Refused(503, "the task's containers are being taken down");
        }
    }

    private void logs(final Call call, final String name, final Reply reply) throws IOException {
        call.nothing();
        final boolean output = call.flag("stdout");
        final boolean errors = call.flag("stderr");
        if (!output && !errors) {
            throw new Refused(400, "a log is asked for with stdout, stderr or both");
        }
        final Engine.LogRequest wanted =
                new Engine.LogRequest(
                        call.flag("follow"),
                        call.flag("timestamps"),
                        since(call.text("since")),
                        tail(call.text("tail")));
        final String id = containers.look(name).record().id();
        final Engine.Running log = opened(engine.logs(id, wanted));
        try {
            final Reply.Stream stream = reply.stream(false, true);
            call.drop(log::close, true);
            pour(log, stream, output, errors);
        } finally {
            closed(log);
        }
    }

    private static @Nullable String since(final String asked) {
        if (asked.isEmpty()) {
            return null;
        }
        if (!TIME.matcher(asked).matches()) {
            throw new Refused(400, "the parameter since is no time in seconds since 1970");
        }
        final BigDecimal seconds = new BigDecimal(asked);
        if (seconds.signum() == 0) {
            return null;
        }
        return Instant.ofEpochSecond(
                        seconds.longValue(),
                        seconds.remainder(BigDecimal.ONE).movePointRight(9).longValue())
                .toString();
    }

    private static int tail(final String asked) {
        if (asked.isEmpty() || "all".equals(asked)) {
            return -1;
        }
        if (!LINES.matcher(asked).matches()) {
            throw new Refused(400, "the parameter tail is no number of lines");
        }
        return Integer.parseInt(asked);
    }

    private void exec(final Call call, final String name, final Reply reply) throws IOException {
        final StrictObject body = call.json();
        // docker-java, and so Testcontainers, repeats the address's container here.
        final String repeated = body.text("containerId");
        if (repeated != null && !repeated.equals(name)) {
            throw new Refused(400, "containerId names another container than the address");
        }
        body.flag("AttachStdout");
        body.flag("AttachStderr");
        body.text("DetachKeys");
        final boolean raw = body.flag("Tty");
        final List<String> command = CreateRequest.arguments("Cmd", body.texts("Cmd"));
        body.end(
                Map.of(
                        "AttachStdin", "a command in a container gets no input",
                        "Privileged", "a command in a container is never privileged",
                        "User", "a command in a container runs as the container's user",
                        "Env", "a command in a container has the container's variables",
                        "WorkingDir", "a command in a container runs in its working folder"));
        if (command == null) {
            throw new Refused(400, "Cmd is missing");
        }
        final Containers.Look look = running(name);
        reply.json(201, Map.of("Id", execs.add(look.record().id(), command, raw).id()));
    }

    private Containers.Look running(final String name) {
        final Containers.Look look = containers.look(name);
        if (!look.seen().running()) {
            throw new Refused(409, "the container " + look.record().name() + " is not running");
        }
        return look;
    }

    private void startExec(final Call call, final String id, final Reply reply) throws IOException {
        final StrictObject body = call.json();
        body.flag("Tty");
        if (body.given("ConsoleSize")) {
            body.numbers("ConsoleSize");
        }
        body.end(Map.of("Detach", "a command is only run with its output attached"));
        final Execs.Exec exec = execs.find(id);
        final String container = running(exec.container()).record().id();
        exec.begin();
        int code = -1;
        try {
            final Engine.Running program = opened(engine.exec(container, exec.command()));
            try {
                final Reply.Stream stream = reply.stream(call.upgrade(), !exec.raw());
                // A client without input may end its half at once and still wait for the output.
                call.drop(program::close, false);
                pour(program, stream, true, true);
                code = program.exitCode();
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            } finally {
                closed(program);
            }
        } finally {
            // Before the stream ends, since a client asks for the code right after it.
            exec.ended(code);
        }
    }

    private void inspectExec(final Call call, final String id, final Reply reply)
            throws IOException {
        call.nothing();
        reply.json(200, Answers.exec(execs.find(id)));
    }

    private void copyIn(final Call call, final String name, final Reply reply) throws IOException {
        final CopyPath folder = CopyPath.absolute(call.text("path"));
        final String id = containers.copied(name).id();
        copies.in(id, folder, call.stream(), call::giveUp);
        reply.empty(200);
    }

    private void copyOut(final Call call, final String name, final Reply reply) throws IOException {
        call.nothing();
        final CopyPath path = CopyPath.absolute(call.text("path"));
        final String id = containers.copied(name).id();
        copies.out(
                id,
                path,
                (stat, copy) -> {
                    final OutputStream to = reply.archive(stat);
                    // A client without anything to send may end its half at once and still read.
                    call.drop(copy::close, false);
                    return to;
                },
                call::giveUp);
    }

    private Engine.Running opened(final Engine.Running program) {
        open.add(program);
        if (closed) {
            program.close();
        }
        return program;
    }

    private void closed(final Engine.Running program) {
        open.remove(program);
        program.close();
    }

    /** Hands a program's output on until it ends or the client is gone. */
    private static void pour(
            final Engine.Running program,
            final Reply.@Nullable Stream stream,
            final boolean output,
            final boolean errors) {
        final Thread second =
                Thread.ofPlatform()
                        .name("porelo-containers-errors")
                        .daemon(true)
                        .start(
                                () ->
                                        pump(
                                                program,
                                                program.errors(),
                                                Reply.ERRORS,
                                                errors ? stream : null));
        pump(program, program.output(), Reply.OUTPUT, output ? stream : null);
        try {
            second.join();
        } catch (InterruptedException ex) {
            program.close();
            Thread.currentThread().interrupt();
        }
    }

    private static void pump(
            final Engine.Running program,
            final InputStream from,
            final int kind,
            final Reply.@Nullable Stream to) {
        final byte[] buffer = new byte[32 * 1024];
        try {
            int read;
            while ((read = from.read(buffer)) >= 0) {
                if (to != null && read > 0) {
                    to.write(kind, buffer, read);
                }
            }
        } catch (IOException ex) {
            // The client or the program is gone, and with it what the other still does.
            program.close();
        }
    }

    /**
     * Opens the way {@code CONNECT <id>:<port>} asks for: into a container of this task's records,
     * to a port it was made with.
     */
    Engine.Way connect(final String target) {
        final Matcher way = WAY.matcher(target);
        if (!way.matches()) {
            throw new Refused(400, "a way leads to a container's full id and a port");
        }
        final ContainerRecord record = containers.find(way.group(1));
        final int port = Integer.parseInt(way.group(2));
        if (record.state() != ContainerState.STARTED || !record.ports().containsKey(port)) {
            throw new Refused(403, "the container has no such port open");
        }
        return engine.connect(record.id(), port, policy.carrier());
    }

    /** Takes no further change, waits for those at work, and ends every stream. */
    @Override
    public void close() {
        containers.close();
        closed = true;
        open.forEach(Engine.Running::close);
        copies.close();
    }
}
