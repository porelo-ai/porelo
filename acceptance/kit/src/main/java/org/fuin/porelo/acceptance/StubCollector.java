package org.fuin.porelo.acceptance;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.machines.Ssh;

/**
 * A stand-in telemetry collector on the machine: a process on loopback that keeps what it is sent.
 *
 * <p>It listens where Porelo looks when nothing is configured, so a scenario sets nothing. Another
 * account's Porelo on the machine sends there too; a scenario therefore asks for one trace. One
 * that names the collector as a destination and stops it takes a port of its account's own instead,
 * or another scenario's collector answers in its place.
 */
final class StubCollector {

    /** Where Porelo looks for a collector when nothing is configured. */
    static final int PORT = 4318;

    /** The first of the ports an account's own collector takes, one for each account's id. */
    private static final int OWN_PORTS = 20_000;

    private static final String WORK = "\"$HOME/porelo-stub-collector\"";

    private static final String SERVER = "stub-collector.py";

    /**
     * A span, a log line or a point of a sum the collector received.
     *
     * @param kind {@code span}, {@code line} or {@code point}.
     * @param service The program it came from.
     * @param said The span's or the metric's name or the line's text.
     * @param trace The id of its trace, empty for none.
     * @param span The id of the span, for a line the one it was written in.
     * @param parent The id of a span's parent, empty for none.
     * @param attributes Its attributes that are a text or a whole number, each as a text.
     * @param value A point's value, empty for a span and a line.
     */
    record Received(
            String kind,
            String service,
            String said,
            String trace,
            String span,
            String parent,
            Map<String, String> attributes,
            String value) {}

    private final ForgeStub.Script script;

    private int wanted;

    private boolean running;

    private boolean exporting;

    private int port;

    /**
     * Creates the collector over a scenario's connection; nothing runs until {@link #start}.
     *
     * @param script What runs a command on the machine.
     * @param wanted The port it takes, 0 for a free one.
     */
    StubCollector(ForgeStub.Script script, int wanted) {
        this.script = Objects.requireNonNull(script, "script");
        this.wanted = wanted;
    }

    /**
     * Starts it and waits until it listens.
     *
     * @throws IOException If the machine cannot be reached.
     */
    void start() throws IOException {
        must(
                script.run(
                        "set -e; w="
                                + WORK
                                + "; [ ! -e \"$w\" ] || { echo \"a stand-in collector is there already: $w\" >&2; exit 1; };"
                                + " umask 077; mkdir -p \"$w\"; cat > \"$w/"
                                + SERVER
                                + "\"",
                        resource()),
                "its script written");
        // From here on there is something to stop, also when a later step fails.
        running = true;
        listen();
    }

    /**
     * Starts it on a port no other account's collector takes, below those the system hands out.
     *
     * @throws IOException If the machine cannot be reached.
     */
    void startOnItsOwnPort() throws IOException {
        final Ssh.Output uid = script.run("id -u");
        must(uid, "the account's id read");
        wanted = OWN_PORTS + Integer.parseInt(uid.out().strip()) % 10_000;
        start();
    }

    /**
     * Starts it once more after {@link #end}, on the port it is asked for; it keeps what it
     * received before.
     *
     * @throws IOException If the machine cannot be reached.
     */
    void startAgain() throws IOException {
        listen();
    }

    private void listen() throws IOException {
        final Ssh.Output listening =
                script.run(
                        "umask 077; cd "
                                + WORK
                                + "; rm -f port; setsid python3 -I "
                                + SERVER
                                + " \"$PWD\" "
                                + wanted
                                + " > server.log 2>&1 < /dev/null & cd "
                                + WORK
                                + "; echo $! > pid; for i in $(seq 1 200); do [ -s port ] && break;"
                                + " kill -0 \"$(cat pid)\" 2>/dev/null || break; sleep 0.05; done;"
                                + " if [ -s port ]; then cat port; else cat server.log >&2; exit 1; fi");
        must(listening, "listening on port " + wanted);
        port = Integer.parseInt(listening.out().strip());
    }

    /**
     * Returns the port it listens on.
     *
     * @return The port.
     */
    int port() {
        return port;
    }

    /**
     * Reads every span, log line and point received so far.
     *
     * @return What arrived, in its order.
     * @throws IOException If the machine cannot be reached.
     */
    List<Received> received() throws IOException {
        final Ssh.Output read =
                script.run("cd " + WORK + " && { [ ! -e received.jsonl ] || cat received.jsonl; }");
        must(read, "what it received read");
        final List<Received> received = new ArrayList<>();
        for (final String line : read.out().lines().toList()) {
            final Map<?, ?> each = (Map<?, ?>) Objects.requireNonNull(Json.parse(line));
            received.add(
                    new Received(
                            text(each, "kind"),
                            text(each, "service"),
                            text(each, "said"),
                            text(each, "trace"),
                            text(each, "span"),
                            text(each, "parent"),
                            attributes(each),
                            text(each, "value")));
        }
        return received;
    }

    /**
     * Has the account send the task records of one project here, both kinds of them.
     *
     * @param project The project.
     * @throws IOException If the machine cannot be reached.
     */
    void export(String project) throws IOException {
        // One an interrupted run left would refuse this one.
        script.run("porelo telemetry export remove " + address());
        must(
                script.run(
                        "porelo telemetry export add "
                                + address()
                                + " --kind lifecycle --kind numbers --project "
                                + Shell.quote(project)),
                "named as a destination");
        exporting = true;
    }

    private String address() {
        return "http://127.0.0.1:" + port;
    }

    /**
     * Counts the requests, of measures too, whose body holds a text anywhere.
     *
     * @param text The text; empty counts every request.
     * @return How many.
     * @throws IOException If the machine cannot be reached.
     */
    int holding(String text) throws IOException {
        // On standard input: it may be a secret, which a command line would show.
        final Ssh.Output found =
                script.run(
                        "cd " + WORK + " && { grep -rlaF -f - bodies || [ $? -eq 1 ]; }",
                        text + "\n");
        must(found, "its requests searched");
        return (int) found.out().lines().count();
    }

    /**
     * Ends the process by its id and keeps what it received.
     *
     * @throws IOException If the machine cannot be reached.
     */
    void end() throws IOException {
        must(
                script.run(
                        "cd "
                                + WORK
                                + " && kill \"$(cat pid)\" && for i in $(seq 1 100); do"
                                + " kill -0 \"$(cat pid)\" 2>/dev/null || exit 0; sleep 0.05; done; exit 1"),
                "ended");
    }

    /**
     * Ends the process, if it runs, and removes its files.
     *
     * @throws IOException If the machine cannot be reached.
     */
    void remove() throws IOException {
        if (exporting) {
            must(
                    script.run("porelo telemetry export remove " + address()),
                    "no destination any more");
            exporting = false;
        }
        if (!running) {
            return;
        }
        must(
                script.run(
                        "w="
                                + WORK
                                + "; if [ -s \"$w/pid\" ]; then kill \"$(cat \"$w/pid\")\" 2>/dev/null || true; fi;"
                                + " rm -rf -- \"$w\""),
                "removed");
        running = false;
    }

    private static Map<String, String> attributes(Map<?, ?> each) {
        final Map<String, String> found = new TreeMap<>();
        ((Map<?, ?>) Objects.requireNonNull(each.get("attributes")))
                .forEach((key, value) -> found.put(String.valueOf(key), String.valueOf(value)));
        return found;
    }

    private static String text(Map<?, ?> each, String member) {
        return String.valueOf(each.get(member));
    }

    private static String resource() {
        try (InputStream in = StubCollector.class.getResourceAsStream(SERVER)) {
            if (in == null) {
                throw new AssertionError("no " + SERVER + " on the classpath");
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new AssertionError(SERVER + " could not be read", ex);
        }
    }

    private static void must(Ssh.Output output, String what) {
        if (output.status() != 0) {
            throw new AssertionError(
                    "the stand-in collector failed: " + what + "\n" + output.all());
        }
    }
}
