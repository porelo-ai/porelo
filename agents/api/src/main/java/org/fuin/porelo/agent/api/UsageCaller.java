package org.fuin.porelo.agent.api;

import java.nio.file.Path;
import java.util.function.Supplier;
import org.fuin.porelo.contracts.adapter.agent.AgentClient;
import org.fuin.porelo.contracts.adapter.agent.ReadUsageRequest;
import org.fuin.porelo.contracts.http.HttpClient;
import org.jspecify.annotations.Nullable;

/**
 * The connection usage questions go over, apart from every other call to the agent.
 *
 * <p>A call that fails or runs past its deadline leaves its connection unusable, so the next call
 * is made over a new one: one slow answer costs that answer, never the ones after it. Questions are
 * asked one at a time, as the agent's connection serves one question at once.
 */
final class UsageCaller implements AutoCloseable {

    private final Supplier<HttpClient> connect;
    private final Path executable;
    private final java.time.Duration deadline;
    private @Nullable HttpClient client;

    /**
     * Constructor.
     *
     * @param connect Opens a new connection to the agent.
     * @param executable The agent, as a failure names it.
     * @param deadline How long one question may take.
     */
    UsageCaller(
            final Supplier<HttpClient> connect,
            final Path executable,
            final java.time.Duration deadline) {
        this.connect = connect;
        this.executable = executable;
        this.deadline = deadline;
    }

    /**
     * Asks the agent to read one answer's usage.
     *
     * @param request What Porelo's proxy observed of the answer.
     * @return The usage, or {@code null} when the agent reads no such answer.
     * @throws AgentException When the agent does not answer in time, fails or answers out of shape;
     *     the next call then uses a new connection.
     */
    synchronized @Nullable AnswerUsage read(final ReadUsageRequest request) {
        try {
            if (client == null) {
                client = connect.get();
            }
            return InstalledAgent.readUsage(new AgentClient(client), executable, deadline, request);
        } catch (RuntimeException failed) {
            drop();
            throw failed;
        }
    }

    private void drop() {
        final HttpClient dead = client;
        client = null;
        if (dead != null) {
            dead.close();
        }
    }

    @Override
    public synchronized void close() {
        drop();
    }
}
