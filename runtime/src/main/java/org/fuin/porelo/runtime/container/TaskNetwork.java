package org.fuin.porelo.runtime.container;

import java.io.IOException;
import java.time.Duration;
import java.util.List;

/**
 * Shows from inside a running task, as its agent's user, that the task's network block holds:
 * before an agent's session comes up there, on the enforcement in place at that moment.
 */
@FunctionalInterface
public interface TaskNetwork {

    /**
     * How long the whole probe may run, before the machine's factor: on a slow machine starting it
     * in the task alone takes several seconds.
     */
    Duration DEADLINE = Duration.ofSeconds(30);

    /**
     * Names a probe asks inside a task, in this order: the first this host resolves and the task
     * may not resolve. Each is a name that exists for exactly such use.
     */
    List<String> CANARIES = List.of("example.com", "example.net", "example.org", "iana.org");

    /**
     * Where a probe is pointed.
     *
     * @param hostAddress The address the task reaches this host at.
     * @param bind The address what serves the task binds on this host, which the probe's listener
     *     binds too.
     * @param openPort A port of that address a rule opens: its git gate's, or its resolver's for a
     *     task without a gate.
     * @param serves What listens there, as a refusal names it.
     * @param proxied Whether the task has a proxy, which must refuse a name outside its allowances;
     *     a task that reaches nothing outside this host has none.
     * @param canaries Names outside the task's allowances, in the order they are tried: the first
     *     this host resolves is the one asked inside the task.
     * @param upstreams The upstream resolvers, which the task must not reach on port 53.
     */
    record Target(
            String hostAddress,
            String bind,
            int openPort,
            String serves,
            boolean proxied,
            List<String> canaries,
            List<String> upstreams) {

        /** Copies the lists. */
        public Target {
            canaries = List.copyOf(canaries);
            upstreams = List.copyOf(upstreams);
        }
    }

    /**
     * A listener of the probe's own on this host, as the task tries to reach it.
     *
     * @param address The address the task tries.
     * @param port The listener's port there.
     */
    record Endpoint(String address, int port) {}

    /** Told what the probe will make the task try, before it tries it. */
    @FunctionalInterface
    interface Listening {

        /**
         * Says where the probe's listeners wait and which name it asks, before the probe runs, so
         * whatever records the task's refused connections can tell the probe's from the agent's.
         *
         * @param listeners Where the task tries to reach this host.
         * @param canary The name the probe asks.
         * @throws IOException When that cannot be recorded; the probe then does not run.
         */
        void at(List<Endpoint> listeners, String canary) throws IOException;
    }

    /**
     * Probes the task.
     *
     * @param container The running task.
     * @param target Where the probe is pointed.
     * @param listening Told where the listener waits, before the probe runs.
     * @return What the probe showed; never an exception for a probe that could not be read.
     */
    ProbeResult probe(String container, Target target, Listening listening);

    /**
     * Returns how long a probe may run at the most, after which this host ends it.
     *
     * @return The deadline.
     */
    default Duration deadline() {
        return DEADLINE;
    }
}
