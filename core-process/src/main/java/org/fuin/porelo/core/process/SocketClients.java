package org.fuin.porelo.core.process;

import org.fuin.porelo.contracts.http.HttpClient;

/**
 * Makes every client of a socket Porelo itself serves, porelod's before all, so that what porelod
 * does for a command is in the command's trace.
 */
public final class SocketClients {

    private SocketClients() {}

    /**
     * Returns a client whose calls are recorded and carry the trace of the thread that makes them.
     *
     * @param settings How it connects.
     * @return The client, which connects at its first call.
     */
    public static HttpClient of(final HttpClient.Settings settings) {
        return HttpClient.of(settings, RunningTelemetry.current().tracer());
    }

    /**
     * Returns a client that records nothing, for a subscription that lasts as long as a task: its
     * span would come only with the task's end.
     *
     * @param settings How it connects.
     * @return The client, which connects at its first call.
     */
    public static HttpClient unrecorded(final HttpClient.Settings settings) {
        return HttpClient.of(settings);
    }
}
