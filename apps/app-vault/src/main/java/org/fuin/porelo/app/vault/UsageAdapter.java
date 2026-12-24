package org.fuin.porelo.app.vault;

import java.io.PrintWriter;
import java.util.List;
import org.fuin.porelo.agent.api.AgentContracts;
import org.fuin.porelo.agent.api.AgentDirectory;
import org.fuin.porelo.agent.api.AgentException;
import org.fuin.porelo.agent.api.AnswerUsage;
import org.fuin.porelo.agent.api.InstalledAgent;
import org.fuin.porelo.agent.api.UsageDeclaration;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.core.process.AdapterCalls;
import org.fuin.porelo.supervisor.UsageReader;
import org.jspecify.annotations.Nullable;

/**
 * The task's agent adapter, started for as long as the proxy serves, so that an answer's usage is
 * read by the one that knows its provider's format.
 *
 * <p>Porelo reads no provider's format: the adapter declares which requests are observed and
 * answers {@code read-usage} for each. An adapter that is absent, does not start or does not serve
 * the function leaves every usage unknown, which is said once here.
 */
final class UsageAdapter implements AutoCloseable {

    /** An adapter that was started, as far as usage goes. */
    interface Started extends AutoCloseable {

        /**
         * @return What the adapter declares of the requests observed, or {@code null} for none.
         */
        @Nullable UsageDeclaration declaration();

        /**
         * @return Whether the adapter's describe names {@code read-usage}.
         */
        boolean readsUsage();

        /** Asks the adapter to read one answer. */
        @Nullable AnswerUsage read(
                String target,
                String request,
                boolean stream,
                List<String> events,
                int status,
                java.util.Map<String, String> headers);

        @Override
        void close();
    }

    /** Starts the adapter of an agent by its name. */
    interface Opener {

        /**
         * @param name The agent's name.
         * @return The started adapter, or {@code null} when no usable agent has that name.
         * @throws AgentException When it does not start.
         */
        @Nullable Started open(String name);
    }

    private final @Nullable Started started;

    private UsageAdapter(@Nullable Started started) {
        this.started = started;
    }

    /**
     * Starts the adapter of the named agent.
     *
     * @param context The running context.
     * @param name The task's agent, or {@code null} when none is recorded.
     * @param err Where an adapter that cannot be used is said.
     * @return The adapter, which declares nothing when none could be started.
     */
    static UsageAdapter open(PoreloContext context, @Nullable String name, PrintWriter err) {
        return open(installed(context), name, err);
    }

    /**
     * Starts the adapter through an opener, and says once when it cannot be used.
     *
     * @param opener How an agent is started.
     * @param name The task's agent, or {@code null} when none is recorded.
     * @param err Where an adapter that cannot be used is said.
     * @return The adapter, which declares nothing when none could be used.
     */
    static UsageAdapter open(Opener opener, @Nullable String name, PrintWriter err) {
        if (name == null) {
            // No agent, no adapter, nothing to say.
            return new UsageAdapter(null);
        }
        Started opened = null;
        try {
            opened = opener.open(name);
        } catch (AgentException ex) {
            // Said below, without the exception's words.
        }
        if (opened == null) {
            err.println(
                    "porelo: the agent adapter '"
                            + name
                            + "' cannot be started, so no usage is recorded for this task");
            err.flush();
            return new UsageAdapter(null);
        }
        if (!opened.readsUsage()) {
            err.println(
                    "porelo: the agent adapter '"
                            + name
                            + "' does not offer read-usage, so no usage is recorded for this task");
            err.flush();
            opened.close();
            return new UsageAdapter(null);
        }
        return new UsageAdapter(opened);
    }

    private static Opener installed(PoreloContext context) {
        return name -> {
            for (final var found : new AgentDirectory(context.paths().adapterRoots()).found()) {
                if (!found.name().equals(name)) {
                    continue;
                }
                if (!found.usable()) {
                    return null;
                }
                final InstalledAgent agent =
                        new InstalledAgent(
                                found.executable(),
                                context.paths().xdg().runtime(),
                                context.limits(),
                                AdapterCalls.to(name));
                return new Started() {
                    @Override
                    public @Nullable UsageDeclaration declaration() {
                        return agent.definition().usage();
                    }

                    @Override
                    public boolean readsUsage() {
                        return agent.description()
                                .service(AgentContracts.AGENT.service())
                                .orElseThrow()
                                .functions()
                                .contains("read-usage");
                    }

                    @Override
                    public @Nullable AnswerUsage read(
                            String target,
                            String request,
                            boolean stream,
                            List<String> events,
                            int status,
                            java.util.Map<String, String> headers) {
                        return agent.readUsage(target, request, stream, events, status, headers);
                    }

                    @Override
                    public void close() {
                        agent.close();
                    }
                };
            }
            return null;
        };
    }

    /**
     * @return What the adapter declares of the requests observed, or {@code null} for none.
     */
    @Nullable UsageDeclaration declaration() {
        return started == null ? null : started.declaration();
    }

    /**
     * @return The adapter's reading, or {@code null} when there is no adapter that serves {@code
     *     read-usage}.
     */
    @Nullable UsageReader reader() {
        final Started served = started;
        return served == null ? null : served::read;
    }

    @Override
    public void close() {
        if (started != null) {
            started.close();
        }
    }
}
