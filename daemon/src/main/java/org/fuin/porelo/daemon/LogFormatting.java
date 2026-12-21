package org.fuin.porelo.daemon;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.app.base.PoreloContext;
import org.jspecify.annotations.Nullable;

/**
 * The formatting of a task's log as its own agent shows it, which the core's {@code Tail} and the
 * history's {@code LogBefore} share.
 */
final class LogFormatting {

    private LogFormatting() {}

    /**
     * Each line as the agent shows it, or {@code null} for one it hides, in the lines' places; as
     * they are without an agent to ask, or when it fails.
     */
    static List<@Nullable String> formatted(
            java.util.function.@Nullable Function<List<String>, List<@Nullable String>> formatting,
            List<String> lines) {
        if (formatting == null || lines.isEmpty()) {
            return new ArrayList<@Nullable String>(lines);
        }
        final List<@Nullable String> formatted;
        try {
            formatted = formatting.apply(lines);
        } catch (org.fuin.porelo.wire.varlink.VarlinkException ex) {
            // A log is still worth reading unformatted; a failed formatter must not end the stream.
            return new ArrayList<@Nullable String>(lines);
        }
        return formatted.size() == lines.size()
                ? formatted
                : new ArrayList<@Nullable String>(lines);
    }

    /**
     * The agent a task runs, from its profile, or {@code null} when it has none or nothing says.
     */
    static @Nullable String agentOf(Path state) {
        try {
            final org.fuin.porelo.wire.TaskProfile profile =
                    org.fuin.porelo.wire.TaskProfile.readFrom(state);
            return profile == null ? null : profile.agent();
        } catch (RuntimeException ex) {
            return null;
        }
    }

    /**
     * The formatting a call asked for: the task's own agent's, started for the call and ended with
     * it, or none.
     *
     * @param agents The agents started, or {@code null} when none was asked for.
     * @param function The agent's formatting, or {@code null} for the lines as they are.
     */
    record Formatting(
            org.fuin.porelo.agent.api.@Nullable InstalledAgents agents,
            java.util.function.@Nullable Function<List<String>, List<@Nullable String>> function)
            implements AutoCloseable {

        /**
         * Through the task's own agent when a call asks: as they are when the task has none here.
         * One agent for a whole stream.
         */
        static Formatting of(final PoreloContext context, final boolean asked, final Path log) {
            final String agent = asked && log.getParent() != null ? agentOf(log.getParent()) : null;
            if (agent == null) {
                return new Formatting(null, null);
            }
            final org.fuin.porelo.agent.api.InstalledAgents agents = context.agents();
            final org.fuin.porelo.agent.api.InstalledAgent formatter =
                    agents.find(agent).orElse(null);
            return new Formatting(agents, formatter == null ? null : formatter::format);
        }

        @Override
        public void close() {
            if (agents != null) {
                agents.close();
            }
        }
    }
}
