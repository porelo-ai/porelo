package org.fuin.porelo.clearance;

import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import org.fuin.porelo.contracts.daemon.clearance.AnsweredBy;
import org.fuin.porelo.contracts.daemon.clearance.ClearanceRoutes;
import org.fuin.porelo.contracts.daemon.clearance.ClearanceServer;
import org.fuin.porelo.contracts.daemon.clearance.ReportAnswer;
import org.fuin.porelo.contracts.daemon.clearance.ReportRequest;
import org.fuin.porelo.contracts.daemon.clearance.SubscribeAnswer;
import org.fuin.porelo.contracts.daemon.clearance.SubscribeRequest;
import org.fuin.porelo.contracts.daemon.clearance.VerdictAnswer;
import org.fuin.porelo.contracts.daemon.clearance.VerdictRequest;
import org.fuin.porelo.contracts.http.Allowed;
import org.fuin.porelo.contracts.http.Answers;
import org.fuin.porelo.contracts.http.Call;
import org.fuin.porelo.contracts.http.Caller;
import org.fuin.porelo.contracts.http.Guard;
import org.fuin.porelo.contracts.http.HttpServer;
import org.fuin.porelo.contracts.http.InvalidParameter;
import org.fuin.porelo.wire.SocketContext;
import org.jspecify.annotations.Nullable;

/**
 * The clearance hub, reachable at a socket of its own.
 *
 * <p>Three methods, and the split between them is the architecture:
 *
 * <ul>
 *   <li>{@code Report} is called by the NFLOG reader, which runs inside the container's network
 *       namespace and cannot talk to the session bus from there.
 *   <li>{@code Subscribe} streams events to whatever wants to watch - a desktop client, a terminal,
 *       later a GUI. It is the reason this is a socket rather than a pipe: a pipe has exactly one
 *       reader, and the events are interesting to more than one. Both the questions and the answers
 *       go out on it; an answer is the same event carrying a {@code verdict}.
 *   <li>{@code Verdict} lets a subscriber answer, so a decision can come from somewhere other than
 *       the notification that Porelo itself raised. Its optional {@code by} names who answered, as
 *       the daemon's own connection established them; see {@link #by(Caller)}. The watcher takes
 *       {@code by} as the request carries it and records it so: it trusts the daemon's word because
 *       only the account reaches this socket, which lies owner-only in an owner-only directory and
 *       admits only a connection of the account's own user.
 * </ul>
 */
public class ClearanceService implements AutoCloseable {

    private final HttpServer server;

    private final ClearanceHub hub;

    private final List<Backlog> subscribers = new CopyOnWriteArrayList<>();

    /**
     * The questions put and not yet decided, by key, so a subscriber that comes later is told them.
     * The daemon subscribes when a list or an interface asks it to, and a question put before then
     * is not put again: its retries are settled for the hub.
     */
    private final Map<String, Map<String, Object>> open =
            java.util.Collections.synchronizedMap(new LinkedHashMap<>());

    /**
     * Binds the socket and serves the contract there.
     *
     * @param socket Where to create the socket.
     * @param hub Decides what happens to each reported connection.
     * @throws IOException If the socket cannot be made.
     */
    public ClearanceService(Path socket, ClearanceHub hub) throws IOException {

        this.hub = hub;
        final HttpServer.Settings usual =
                HttpServer.Settings.of(
                        socket,
                        List.of(
                                ClearanceRoutes.of(
                                        new Served(), operation -> Allowed.OWNER, Guard.none())));
        this.server =
                HttpServer.bind(
                        new HttpServer.Settings(
                                socket,
                                usual.routes(),
                                usual.callers(),
                                SocketContext::openUnixSocket,
                                usual.description(),
                                usual.largestRequest(),
                                usual.largestAnswer(),
                                usual.log()));

        // Every decision is broadcast as well, carrying the fields of the question plus what was
        // decided. A subscriber that saw a question and never sees an answer cannot tell a prompt
        // that ran out from one still on screen, and the one that ran out is the one that needs
        // showing: nothing will ask again.
        hub.onDecision(decision -> broadcast(decision.event()));
        // An allow a withdrawal overtook ends its question too: told as the same event shape, so a
        // client takes it off screen, and never journaled, as nothing was decided.
        hub.onWithdrawn(decision -> broadcast(decision.event()));
    }

    /** What the socket answers. */
    private final class Served implements ClearanceServer {

        @Override
        public ReportAnswer report(final Call<ReportRequest> call) {
            final ReportRequest request = call.request();
            final String destination = request.destination();
            final String protocol = request.protocol();
            final int port = port(request.port());
            // What was blocked, as read, and nothing its sender added: forwarded as it came, a
            // report carrying 'verdict' and 'source' read to an interface like an answer.
            final Map<String, Object> event = new LinkedHashMap<>();
            event.put("destination", destination);
            event.put("port", port);
            event.put("protocol", protocol);
            // A question is kept for a later subscriber by its key; what the hub settles without
            // asking is no question and is not kept, since nothing would end it.
            final String key = key(protocol, destination, port);
            if (!hub.settled(key) && !hub.neverAsked(destination)) {
                event.put("key", key);
            }
            final String shown = port == 0 ? destination : destination + ":" + port;
            final Blocked blocked = new Blocked(destination, port, protocol, shown);
            if (!hub.settled(key) && !hub.neverAsked(destination)) {
                hub.prepare(blocked);
            }
            broadcast(event);
            return new ReportAnswer(hub.handle(blocked).name().toLowerCase(java.util.Locale.ROOT));
        }

        @Override
        public void subscribe(
                final Call<SubscribeRequest> call, final Answers<? super SubscribeAnswer> answers) {
            final Backlog queue = new Backlog(1024);
            // Joined and told what is open in one step with every broadcast: apart, a question
            // kept before a deny was delivered after it, and read as open again.
            synchronized (open) {
                subscribers.add(queue);
                open.values().forEach(queue::offer);
            }
            try {
                // Until its client goes: a subscriber that left was waited for until the next
                // event, for ever when none came.
                while (answers.open()) {
                    final Map<String, Object> event = queue.poll(1, TimeUnit.SECONDS);
                    if (event != null) {
                        answers.more(answer(event));
                    }
                }
            } catch (final InterruptedException ex) {
                Thread.currentThread().interrupt();
            } catch (final IOException ex) {
                // The subscriber went away, which is the normal way a subscription ends.
            } finally {
                subscribers.remove(queue);
            }
        }

        @Override
        public VerdictAnswer verdict(final Call<VerdictRequest> call) {
            final VerdictRequest request = call.request();
            final Verdict applied =
                    hub.decide(
                            request.key(),
                            request.address(),
                            Boolean.TRUE.equals(request.allow()) ? Verdict.ALLOW : Verdict.DENY,
                            caller(request.by()));
            return applied == Verdict.WITHDRAWN
                    ? new VerdictAnswer(false, "the name was withdrawn")
                    : new VerdictAnswer(true, null);
        }
    }

    /** The port reported, 0 when none is; one no socket has is refused, never cut to another. */
    private static int port(final @Nullable Long given) {
        if (given == null) {
            return 0;
        }
        if (given < 0 || given > 65_535) {
            throw new InvalidParameter("port");
        }
        return given.intValue();
    }

    /** An event as the contract says it: what the watcher's reader wrote has every member. */
    private static SubscribeAnswer answer(final Map<String, Object> event) {
        return SubscribeAnswer.builder()
                .key(text(event, "key"))
                .destination(String.valueOf(event.getOrDefault("destination", "")))
                .address(text(event, "address"))
                .protocol(String.valueOf(event.getOrDefault("protocol", "")))
                .port(event.get("port") instanceof Number port ? port.longValue() : 0)
                .name(text(event, "name"))
                .shown(text(event, "shown"))
                .project(text(event, "project"))
                .at(text(event, "at"))
                .prefix(text(event, "prefix"))
                .deadline(text(event, "deadline"))
                .verdict(text(event, "verdict"))
                .source(text(event, "source"))
                .missed(
                        event.get(Backlog.MISSED) instanceof Number missed
                                ? missed.longValue()
                                : null)
                .build();
    }

    private static @Nullable String text(final Map<String, Object> event, final String member) {
        return event.get(member) instanceof String text ? text : null;
    }

    /**
     * Returns the key that identifies one blocked connection.
     *
     * <p>Public and used from both ends on purpose. A subscriber has to send this back with its
     * verdict, and it is derived from fields the event already carries - so a client could build
     * it, and would then be one separator away from answering a prompt that does not exist while
     * the task stays blocked. Deriving it here means there is one derivation.
     *
     * @param protocol {@code tcp} or {@code udp}.
     * @param destination Host or address the task asked for.
     * @param port Port, or {@code 0} when there is none.
     * @return The key.
     */
    public static String key(String protocol, String destination, int port) {
        return protocol + "/" + destination + "/" + port;
    }

    /**
     * Returns a caller as {@code Verdict}'s {@code by} carries it: an owner by its login, a task by
     * its project and container, a caller nobody established by why.
     *
     * @param caller Who answered.
     * @return The member's value.
     */
    public static AnsweredBy by(Caller caller) {
        return switch (caller) {
            case Caller.Owner owner -> AnsweredBy.builder().owner(owner.login()).build();
            case Caller.Task task ->
                    AnsweredBy.builder().project(task.project()).task(task.task()).build();
            case Caller.Unknown unknown -> AnsweredBy.builder().unknown(unknown.why()).build();
        };
    }

    /** The caller {@code by} names, or {@code null} when the call names none it can read. */
    private static @Nullable Caller caller(final @Nullable AnsweredBy by) {
        if (by == null) {
            return null;
        }
        final String owner = by.owner();
        final String project = by.project();
        final String task = by.task();
        final String unknown = by.unknown();
        if (owner != null) {
            return new Caller.Owner(owner);
        }
        if (project != null && task != null) {
            return new Caller.Task(project, task);
        }
        return unknown == null ? null : new Caller.Unknown(unknown);
    }

    /**
     * Sends an event to every subscriber, for one that did not arrive through {@code Report}.
     *
     * <p>The watcher has two ways in. When it starts its own reader, events arrive as {@code
     * Report} calls and are broadcast on the way past. When the reader hook is already running
     * inside the container, the watcher <em>follows the file</em> that hook appends to and decides
     * from there - and that path reached the hub without ever reaching a subscriber. Measured: a
     * client subscribed to a live task and saw nothing at all, while the log beside it recorded the
     * decisions. The point of this service is that these events are interesting to more than one
     * thing, so both ways in have to feed it.
     *
     * @param event The event, as the reader wrote it.
     */
    public void publish(Map<String, Object> event) {
        broadcast(new LinkedHashMap<>(event));
    }

    private void broadcast(Map<String, Object> event) {
        // Never waits: a subscriber that has stopped reading must not block the reader, which is on
        // the path of every dropped packet. What does not fit is counted and told. Kept and
        // delivered in one step, so every subscriber sees a question and its answer in order.
        synchronized (open) {
            if (event.get("key") instanceof String key) {
                if (event.containsKey("verdict")) {
                    open.remove(key);
                } else {
                    open.put(key, event);
                }
            }
            subscribers.forEach(queue -> queue.offer(event));
        }
    }

    /**
     * Returns the socket path.
     *
     * @return Path subscribers connect to.
     */
    public Path socketPath() {
        return server.socket();
    }

    /**
     * Returns the number of current subscribers.
     *
     * @return Subscriber count.
     */
    public int subscriberCount() {
        return subscribers.size();
    }

    /**
     * Starts serving on a virtual thread.
     *
     * @return The thread, so a caller can join it.
     */
    public Thread start() {
        return Thread.ofVirtual().start(server);
    }

    @Override
    public void close() {
        server.close();
    }
}
