package org.fuin.porelo.legs;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Runs the parts of a leg beside each other, each on a machine of its own, and ends all of them
 * when one fails: a machine costs money and a job's log is not served before the job ends.
 *
 * <p>A part that fails ends the programs the others run here, so each comes back from its suite and
 * gives its machine back itself. Nothing is interrupted: an interrupted thread could not send the
 * request that deletes its machine. A part still renting is waited for as long as a machine takes
 * to come, so that it gives back one already on its way; one that waits longer waits for room,
 * holds none and is left behind.
 */
final class Beside {

    /** One part, on its own thread. */
    @FunctionalInterface
    interface Part {

        /**
         * Runs it.
         *
         * @param beside What the parts share.
         * @throws IOException If it fails, which ends the others.
         */
        void run(Beside beside) throws IOException;
    }

    /** What rents a machine. */
    @FunctionalInterface
    interface Renting<T> {

        /**
         * Rents it.
         *
         * @return The machine.
         * @throws IOException If there is none.
         */
        T rent() throws IOException;
    }

    private static final Duration LOOK = Duration.ofMillis(200);

    /** How long a machine asked for takes to come; measured, one to two minutes. */
    private static final Duration ON_ITS_WAY = Duration.ofMinutes(3);

    private final Duration onItsWay;

    private final Set<Process> running = ConcurrentHashMap.newKeySet();

    /** The parts that hold no machine yet, by thread. */
    private final Set<Thread> renting = ConcurrentHashMap.newKeySet();

    private volatile boolean ended;

    Beside() {
        this(ON_ITS_WAY);
    }

    Beside(final Duration onItsWay) {
        this.onItsWay = onItsWay;
    }

    /**
     * Runs every part and returns when all are done, or, after a failure, when every part that
     * holds a machine has given it back.
     *
     * @param parts The parts by the name their lines carry.
     * @throws IOException If one failed, naming each that did.
     */
    void run(final Map<String, Part> parts) throws IOException {
        final Map<String, Throwable> failed =
                java.util.Collections.synchronizedMap(new java.util.LinkedHashMap<>());
        final List<Thread> threads = new ArrayList<>();
        parts.forEach(
                (name, part) ->
                        threads.add(
                                Thread.ofPlatform()
                                        .daemon()
                                        .name("leg-" + name)
                                        .start(
                                                () -> {
                                                    PartLines.of(name);
                                                    try {
                                                        part.run(this);
                                                    } catch (final IOException
                                                            | RuntimeException
                                                            | Error ex) {
                                                        // What the end itself broke is no finding.
                                                        if (!ended) {
                                                            System.out.println(
                                                                    "FAILED: " + ex.getMessage());
                                                            failed.put(name, ex);
                                                        }
                                                        end();
                                                    }
                                                })));
        try {
            long since = 0;
            while (threads.stream().anyMatch(Thread::isAlive)) {
                if (ended && since == 0) {
                    since = System.nanoTime();
                }
                if (ended
                        && System.nanoTime() - since > onItsWay.toNanos()
                        && threads.stream().filter(Thread::isAlive).allMatch(renting::contains)) {
                    break;
                }
                Thread.sleep(LOOK);
            }
        } catch (final InterruptedException ex) {
            Thread.currentThread().interrupt();
            end();
            throw new IOException("interrupted running the parts of the leg", ex);
        }
        if (!failed.isEmpty()) {
            final IOException all =
                    new IOException(
                            String.join(
                                    "; ",
                                    failed.entrySet().stream()
                                            .map(
                                                    each ->
                                                            each.getKey()
                                                                    + ": "
                                                                    + each.getValue().getMessage())
                                            .toList()));
            failed.values().forEach(all::addSuppressed);
            throw all;
        }
    }

    /**
     * Rents a machine, which may wait an hour for room: a part in here is not waited for that long
     * after another failed.
     *
     * @param <T> What a machine is.
     * @param how Rents it.
     * @return The machine.
     * @throws IOException If there is none, or another part failed before it was asked for.
     */
    <T> T rented(final Renting<T> how) throws IOException {
        renting.add(Thread.currentThread());
        try {
            goOn();
            return how.rent();
        } finally {
            renting.remove(Thread.currentThread());
        }
    }

    /**
     * Stops a part between two steps when another has failed.
     *
     * @throws IOException If one has.
     */
    void goOn() throws IOException {
        if (ended) {
            throw new IOException("ended, since another part failed");
        }
    }

    /**
     * Waits for what another part makes.
     *
     * @param made Open once it is there.
     * @throws IOException If another part failed meanwhile.
     */
    void await(final java.util.concurrent.CountDownLatch made) throws IOException {
        try {
            while (!made.await(LOOK.toMillis(), java.util.concurrent.TimeUnit.MILLISECONDS)) {
                goOn();
            }
        } catch (final InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted waiting for another part of the leg", ex);
        }
    }

    /**
     * Runs a program here, its lines under the part's name, and waits for it.
     *
     * @param program The program; its error stream goes with its output.
     * @return Its exit code.
     * @throws IOException If it cannot be started, or another part has failed.
     */
    int program(final ProcessBuilder program) throws IOException {
        goOn();
        final Process process =
                program.redirectErrorStream(true)
                        .redirectOutput(ProcessBuilder.Redirect.PIPE)
                        .redirectInput(ProcessBuilder.Redirect.from(new java.io.File("/dev/null")))
                        .start();
        running.add(process);
        try {
            if (ended) {
                endOf(process);
            }
            try (BufferedReader lines =
                    new BufferedReader(
                            new InputStreamReader(
                                    process.getInputStream(), StandardCharsets.UTF_8))) {
                for (String line = lines.readLine(); line != null; line = lines.readLine()) {
                    System.out.println(line);
                }
            }
            return process.waitFor();
        } catch (final InterruptedException ex) {
            Thread.currentThread().interrupt();
            endOf(process);
            throw new IOException("interrupted running " + program.command().getFirst(), ex);
        } finally {
            running.remove(process);
        }
    }

    private void end() {
        ended = true;
        running.forEach(Beside::endOf);
    }

    /** The program and what it started: Maven's test process holds the pipe open without it. */
    private static void endOf(final Process process) {
        process.descendants().forEach(ProcessHandle::destroyForcibly);
        process.destroyForcibly();
    }
}
