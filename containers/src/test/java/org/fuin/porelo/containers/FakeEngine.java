package org.fuin.porelo.containers;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicInteger;

/** Podman as a test has it: containers that live in memory, each until it is stopped. */
final class FakeEngine implements Engine {

    /** One container. */
    static final class Made {

        final Creation creation;

        /** Set for a holder alone. */
        volatile boolean holds;

        /** Where a holder is, or null. */
        volatile Place place;

        volatile String status = "created";

        volatile int exitCode;

        Made(final Creation creation) {
            this.creation = creation;
        }

        boolean running() {
            return "running".equals(status);
        }
    }

    final Map<String, Made> containers = new ConcurrentHashMap<>();

    /** The secrets by name, each with the task it is labelled with. */
    final Map<String, String> secrets = new ConcurrentHashMap<>();

    final Map<String, byte[]> values = new ConcurrentHashMap<>();

    /** The networks by id, each with the task it is labelled with. */
    final Map<String, String> networkTasks = new ConcurrentHashMap<>();

    final Map<String, Network> networks = new ConcurrentHashMap<>();

    /** A creation of a network waits for it where one is set. */
    volatile CountDownLatch holdNetwork;

    /** Every call that names a container, as its verb and the id. */
    final List<String> asked = new CopyOnWriteArrayList<>();

    final List<Duration> graces = new CopyOnWriteArrayList<>();

    /** The verbs that fail. */
    final List<String> failing = new CopyOnWriteArrayList<>();

    final List<List<String>> commands = new CopyOnWriteArrayList<>();

    final List<LogRequest> logRequests = new CopyOnWriteArrayList<>();

    /** What {@link #prepare} was told of a slice. */
    final List<String> slices = new CopyOnWriteArrayList<>();

    final BlockingQueue<Pipes> ways = new LinkedBlockingQueue<>();

    /** Runs before a holder starts. */
    volatile Runnable whenHeld = () -> {};

    /** Runs at the beginning of a create. */
    volatile Runnable whenCreating = () -> {};

    /** Runs at the beginning of an inspect. */
    volatile Runnable whenInspecting = () -> {};

    /** Runs at the beginning of a removal. */
    volatile Runnable whenRemoving = () -> {};

    volatile Map<String, String> imageVariables = Map.of("PATH", "/usr/bin");

    /** Runs a program of Porelo's own in the place of a container. */
    volatile Transfer.Programs programs =
            (id, command) -> {
                throw new EngineException("no program planted");
            };

    /** What a command of Porelo's own ends with. */
    volatile int runCode;

    volatile String printed = "";

    volatile String printedErrors = "";

    volatile int execCode;

    /** A create waits for it where one is set. */
    volatile CountDownLatch holdCreate;

    final CountDownLatch creating = new CountDownLatch(1);

    private final AtomicInteger next = new AtomicInteger(1);

    static String id(final int number) {
        return String.format("%08x", number).repeat(8);
    }

    private void ask(final String verb, final String id) {
        asked.add(verb + " " + id);
        if (failing.contains(verb)) {
            throw new EngineException("podman " + verb + " failed: planted");
        }
    }

    @Override
    public Image image(final String id) {
        return new Image(
                List.of("docker-entrypoint.sh"),
                List.of("postgres"),
                "",
                "/srv",
                List.of("5432/tcp"),
                "amd64",
                "linux",
                "2026-01-02T03:04:05+01:00",
                4711,
                imageVariables);
    }

    @Override
    public String create(final Creation creation) {
        creating.countDown();
        whenCreating.run();
        if (holdCreate != null) {
            try {
                holdCreate.await();
            } catch (InterruptedException ex) {
                throw new EngineException("interrupted", ex);
            }
        }
        ask("create", "");
        return add(creation);
    }

    String add(final Creation creation) {
        final String id = id(next.getAndIncrement());
        containers.put(id, new Made(creation));
        return id;
    }

    /** Another task's container on the same machine. */
    String foreign(final String task) {
        final String id =
                add(
                        new Creation(
                                task,
                                "f".repeat(64),
                                null,
                                List.of("x"),
                                null,
                                null,
                                Map.of(),
                                Map.of(),
                                null,
                                false,
                                null,
                                TestServer.NO_CARRIER,
                                null));
        containers.get(id).status = "running";
        return id;
    }

    @Override
    public String createHolder(
            final String task, final String image, final String cgroupParent, final Place place) {
        ask("holder", image);
        final String id =
                add(
                        new Creation(
                                task,
                                image,
                                null,
                                List.of("sleep"),
                                null,
                                null,
                                Map.of(),
                                Map.of(),
                                cgroupParent,
                                false,
                                null,
                                TestServer.NO_CARRIER,
                                null));
        containers.get(id).holds = true;
        containers.get(id).place = place;
        return id;
    }

    /** The ids of the holders that are there. */
    List<String> holders() {
        return containers.entrySet().stream()
                .filter(each -> each.getValue().holds)
                .map(Map.Entry::getKey)
                .toList();
    }

    @Override
    public void startHolder(final String id) {
        ask("hold", id);
        whenHeld.run();
        containers.get(id).status = "running";
    }

    @Override
    public Way connect(final String id, final int port, final ContainerPolicy.Carrier carrier) {
        ask("connect", id + ":" + port);
        final Pipes way = new Pipes();
        ways.add(way);
        return way;
    }

    /** A way whose far end is the test's own. */
    static final class Pipes implements Way {

        /** What the port sends. */
        final PipedOutputStream sends = new PipedOutputStream();

        /** What the port was sent. */
        final PipedInputStream got = new PipedInputStream(64 * 1024);

        final CountDownLatch closed = new CountDownLatch(1);

        private final PipedInputStream output = new PipedInputStream(64 * 1024);

        private final PipedOutputStream input = new PipedOutputStream();

        Pipes() {
            try {
                sends.connect(output);
                input.connect(got);
            } catch (IOException ex) {
                throw new UncheckedIOException(ex);
            }
        }

        @Override
        public InputStream output() {
            return output;
        }

        @Override
        public OutputStream input() {
            return input;
        }

        @Override
        public void endInput() {
            try {
                input.close();
            } catch (IOException ex) {
                throw new UncheckedIOException(ex);
            }
        }

        @Override
        public void close() {
            closed.countDown();
            try {
                sends.close();
                input.close();
            } catch (IOException ex) {
                throw new UncheckedIOException(ex);
            }
        }
    }

    @Override
    public void prepare(final String id, final String slice) {
        ask("prepare", id);
        slices.add(String.valueOf(slice));
        final String holder = containers.get(id).creation.holder();
        if (holder != null && !containers.get(holder).running()) {
            throw new EngineException("podman init failed: the holder does not run");
        }
        containers.get(id).status = "initialized";
    }

    @Override
    public void start(final String id, final String slice) {
        ask("start", id);
        containers.get(id).status = "running";
    }

    @Override
    public Optional<Seen> inspect(final String id) {
        whenInspecting.run();
        ask("inspect", id);
        final Made made = containers.get(id);
        return made == null
                ? Optional.empty()
                : Optional.of(
                        new Seen(
                                made.status,
                                made.running(),
                                made.exitCode,
                                false,
                                "2026-01-02T03:04:05+01:00",
                                "2026-01-02T03:04:06+01:00",
                                "0001-01-01T00:00:00Z"));
    }

    @Override
    public void stop(final String id, final Duration grace) {
        ask("stop", id);
        graces.add(grace);
        final Made made = containers.get(id);
        if (made.running()) {
            made.exitCode = 137;
        }
        made.status = "exited";
    }

    @Override
    public void remove(final String id) {
        whenRemoving.run();
        ask("remove", id);
        if (containers.values().stream().anyMatch(each -> id.equals(each.creation.holder()))) {
            throw new EngineException("podman rm failed: a container depends on it");
        }
        final Made made = containers.remove(id);
        if (made != null) {
            made.status = "gone";
        }
        if (failing.contains("inspect after remove")) {
            failing.add("inspect");
        }
    }

    @Override
    public Running logs(final String id, final LogRequest wanted) {
        ask("logs", id);
        logRequests.add(wanted);
        return new Printed(wanted.follow() ? containers.get(id) : null, 0);
    }

    @Override
    public Running exec(final String id, final List<String> command) {
        ask("exec", id);
        commands.add(command);
        return new Printed(null, execCode);
    }

    @Override
    public int run(final String id, final List<String> command) {
        ask("run", id);
        return runCode;
    }

    @Override
    public Transfer transfer(final String id, final List<String> command) {
        ask("transfer", id);
        return programs.transfer(id, command);
    }

    /** Prints what the test planted, and goes on until its container ends where it has one. */
    private final class Printed implements Running {

        private final InputStream output;

        private final int code;

        private volatile boolean closed;

        Printed(final Made until, final int code) {
            this.code = code;
            final byte[] text = printed.getBytes(StandardCharsets.UTF_8);
            if (until == null) {
                output = new ByteArrayInputStream(text);
                return;
            }
            final PipedInputStream in = new PipedInputStream(64 * 1024);
            output = in;
            // Connected before anybody reads it.
            final PipedOutputStream to;
            try {
                to = new PipedOutputStream(in);
            } catch (IOException ex) {
                throw new UncheckedIOException(ex);
            }
            Thread.ofPlatform()
                    .daemon(true)
                    .start(
                            () -> {
                                try (PipedOutputStream out = to) {
                                    out.write(text);
                                    out.flush();
                                    while (until.running() && !closed) {
                                        Thread.sleep(10);
                                    }
                                } catch (Exception ex) {
                                    // The reader is gone.
                                }
                            });
        }

        @Override
        public InputStream output() {
            return output;
        }

        @Override
        public InputStream errors() {
            return new ByteArrayInputStream(printedErrors.getBytes(StandardCharsets.UTF_8));
        }

        @Override
        public int exitCode() {
            return code;
        }

        @Override
        public void close() {
            closed = true;
        }
    }

    @Override
    public List<Labelled> labelled(final String task) {
        ask("list", task);
        final List<Labelled> found = new ArrayList<>();
        containers.forEach(
                (id, made) -> {
                    if (made.creation.task().equals(task)) {
                        found.add(new Labelled(id, made.holds));
                    }
                });
        return found;
    }

    @Override
    public Network createNetwork(final String task) {
        creating.countDown();
        if (holdNetwork != null) {
            try {
                holdNetwork.await();
            } catch (InterruptedException ex) {
                throw new EngineException("interrupted", ex);
            }
        }
        ask("network", task);
        final int number = next.getAndIncrement();
        final Network network =
                new Network(
                        id(number),
                        "beside-" + task.substring(0, 12) + "-" + String.format("%016x", number),
                        "por" + String.format("%012x", number),
                        List.of("10.89.0.254"));
        networks.put(network.id(), network);
        networkTasks.put(network.id(), task);
        return network;
    }

    /** The holders in a network. */
    List<Made> in(final Network network) {
        return containers.values().stream()
                .filter(each -> each.place != null && each.place.network().equals(network))
                .toList();
    }

    @Override
    public void guard(final Network network) {
        ask("guard", network.id());
        if (in(network).stream().noneMatch(Made::running)) {
            throw new EngineException("podman unshare failed: no bridge without a holder");
        }
    }

    @Override
    public String address(final String holder, final Network network) {
        ask("address", holder);
        return "10.89.0." + in(network).size();
    }

    @Override
    public void removeNetwork(final Network network) {
        ask("unnetwork", network.id());
        if (!in(network).isEmpty()) {
            throw new EngineException("podman network rm failed: network is being used");
        }
        networks.remove(network.id());
    }

    @Override
    public List<Network> networks(final String task) {
        return networks.values().stream()
                .filter(each -> task.equals(networkTasks.get(each.id())))
                .toList();
    }

    @Override
    public String createSecret(final String task, final byte[] value) {
        ask("secret", task);
        final String name = "secret-" + next.getAndIncrement();
        secrets.put(name, task);
        values.put(name, value);
        return name;
    }

    @Override
    public void removeSecret(final String name) {
        ask("unsecret", name);
        secrets.remove(name);
    }

    @Override
    public List<String> secrets(final String task) {
        final Map<String, String> of = new LinkedHashMap<>(secrets);
        of.values().removeIf(each -> !each.equals(task));
        return List.copyOf(of.keySet());
    }
}
