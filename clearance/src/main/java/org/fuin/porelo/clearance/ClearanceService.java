package org.fuin.porelo.clearance;

import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import org.fuin.porelo.wire.varlink.Allowed;
import org.fuin.porelo.wire.varlink.Caller;
import org.fuin.porelo.wire.varlink.VarlinkServer;
import org.jspecify.annotations.Nullable;

/**
 * The clearance hub, reachable over varlink.
 *
 * <p>Three methods, and the split between them is the architecture:
 *
 * <ul>
 *   <li>{@code Report} is called by the NFLOG reader, which runs inside the container's network
 *       namespace and cannot talk to the session bus from there.
 *   <li>{@code Subscribe} streams events to whatever wants to watch - a desktop client, a terminal,
 *       later a GUI. It is the reason this is varlink rather than a pipe: a pipe has exactly one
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

    /** Interface name this service implements. */
    public static final String INTERFACE = "org.fuin.porelo.Clearance1";

    private final VarlinkServer server;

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
     * Binds the socket and registers the methods.
     *
     * @param socket Where to create the socket.
     * @param hub Decides what happens to each reported connection.
     */
    public ClearanceService(Path socket, ClearanceHub hub) {

        this.hub = hub;
        this.server = new VarlinkServer(socket, INTERFACE);

        // Every decision is broadcast as well, carrying the fields of the question plus what was
        // decided. A subscriber that saw a question and never sees an answer cannot tell a prompt
        // that ran out from one still on screen, and the one that ran out is the one that needs
        // showing: nothing will ask again.
        hub.onDecision(decision -> broadcast(decision.event()));
        // An allow a withdrawal overtook ends its question too: told as the same event shape, so a
        // client takes it off screen, and never journaled, as nothing was decided.
        hub.onWithdrawn(decision -> broadcast(decision.event()));

        server.method(
                "Report",
                Allowed.OWNER,
                (caller, parameters, replies) -> {
                    final String destination = String.valueOf(parameters.get("destination"));
                    final String protocol = String.valueOf(parameters.get("protocol"));
                    final Integer given =
                            org.fuin.porelo.wire.varlink.VarlinkNumbers.intParameter(
                                    parameters, "port");
                    final int port = given == null ? 0 : given;
                    // What was blocked, as read, and nothing its sender added: forwarded as it
                    // came, a report carrying 'verdict' and 'source' read to an interface like an
                    // answer.
                    final Map<String, Object> event = new LinkedHashMap<>();
                    event.put("destination", destination);
                    event.put("port", port);
                    event.put("protocol", protocol);
                    // A question is kept for a later subscriber by its key; what the hub settles
                    // without asking is no question and is not kept, since nothing would end it.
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
                    final Verdict verdict = hub.handle(blocked);
                    replies.last(Map.of("verdict", verdict.name().toLowerCase()));
                });

        server.method(
                "Subscribe",
                Allowed.OWNER,
                (caller, parameters, replies) -> {
                    if (!replies.streaming()) {
                        // Answering a non-streaming Subscribe with one event would look like it
                        // worked and then deliver nothing ever again.
                        replies.last(Map.of("error", "Subscribe requires more=true"));
                        return;
                    }
                    final Backlog queue = new Backlog(1024);
                    // Joined and told what is open in one step with every broadcast: apart, a
                    // question kept before a deny was delivered after it, and read as open again.
                    synchronized (open) {
                        subscribers.add(queue);
                        open.values().forEach(queue::offer);
                    }
                    try {
                        // Until its client goes: a subscriber that left was waited for until the
                        // next event, for ever when none came.
                        while (replies.open()) {
                            final Map<String, Object> event = queue.poll(1, TimeUnit.SECONDS);
                            if (event != null) {
                                replies.more(event);
                            }
                        }
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                    } catch (IOException ex) {
                        // The subscriber went away, which is the normal way a subscription ends.
                    } finally {
                        subscribers.remove(queue);
                    }
                });

        server.method(
                "Verdict",
                Allowed.OWNER,
                (caller, parameters, replies) -> {
                    final String key = String.valueOf(parameters.get("key"));
                    final boolean allow = Boolean.TRUE.equals(parameters.get("allow"));
                    final Verdict applied =
                            hub.decide(
                                    key,
                                    String.valueOf(parameters.get("address")),
                                    allow ? Verdict.ALLOW : Verdict.DENY,
                                    caller(parameters.get("by")));
                    replies.last(
                            applied == Verdict.WITHDRAWN
                                    ? Map.of("ok", Boolean.FALSE, "error", "the name was withdrawn")
                                    : Map.of("ok", Boolean.TRUE));
                });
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
     * Returns a caller as {@code Verdict}'s {@code by} parameter carries it: an owner as {@code
     * {"owner": login}}, a task as {@code {"project": ..., "task": container}}, a caller nobody
     * established as {@code {"unknown": why}}.
     *
     * @param caller Who answered.
     * @return The parameter's value.
     */
    public static Map<String, Object> by(Caller caller) {
        return switch (caller) {
            case Caller.Owner owner -> Map.of("owner", owner.login());
            case Caller.Task task -> Map.of("project", task.project(), "task", task.task());
            case Caller.Unknown unknown -> Map.of("unknown", unknown.why());
        };
    }

    /** The caller {@code by} names, or {@code null} when the call names none it can read. */
    private static @Nullable Caller caller(@Nullable Object by) {
        if (!(by instanceof Map<?, ?> fields)) {
            return null;
        }
        if (fields.get("owner") instanceof String login) {
            return new Caller.Owner(login);
        }
        if (fields.get("project") instanceof String project
                && fields.get("task") instanceof String task) {
            return new Caller.Task(project, task);
        }
        if (fields.get("unknown") instanceof String why) {
            return new Caller.Unknown(why);
        }
        return null;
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
        return server.socketPath();
    }

    /**
     * Returns the server its methods are registered on, for a test that reads which callers each
     * one answers.
     *
     * @return The server.
     */
    VarlinkServer varlink() {
        return server;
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
