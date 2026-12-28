package org.fuin.porelo.app.task;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.List;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.TaskSession;
import org.fuin.porelo.app.taskstate.AgentBinary;
import org.fuin.porelo.app.taskstate.MemoryEnding;
import org.fuin.porelo.app.taskstate.TaskIdentities;
import org.jspecify.annotations.Nullable;

/**
 * Starts a new attended task's agent session at once, in the task's own screen and with nobody
 * attached, as {@code porelo task attach} would start it: its kept opening is the first turn, no
 * run limit applies, and the session stays up for a person to join and for a message to wake.
 */
public final class AttendedSessionStart {

    /** The shell the session leaves behind its agent, as an attach leaves it. */
    private static final String SHELL = "/bin/bash";

    private AttendedSessionStart() {}

    /**
     * Starts the session. Decided and started under the task's session lock, so an attach at the
     * same moment joins it rather than starting a second one.
     *
     * @param context The machine.
     * @param container The running task.
     * @param project Its project's name, which the window's label names.
     * @param opening The opening kept for the session, or {@code null} for none; kept again when no
     *     session was made, for the next attach.
     * @param notices Where the session's lines are said.
     * @return {@code null} once the session stands, or why it was not started.
     */
    public static StartResult.@Nullable Failed start(
            final PoreloContext context,
            final String container,
            final String project,
            final @Nullable String opening,
            final StartNotices notices) {
        final TaskSession sessions = new TaskSession(context);
        final StringWriter said = new StringWriter();
        try {
            return sessions.<java.util.Optional<StartResult.Failed>>holding(
                            container,
                            () -> {
                                // Taken by a caller that came first: that caller runs the first
                                // turn, and a session without it would be a second one.
                                if (opening != null && !sessions.keepsOpening(container)) {
                                    return java.util.Optional.empty();
                                }
                                final String agent;
                                try (PrintWriter out = new PrintWriter(said)) {
                                    agent = sessions.attachedAgent(container, out);
                                }
                                if (agent == null) {
                                    return stands(context, container)
                                            ? java.util.Optional.empty()
                                            : refused(
                                                    StartRefusal.START_FAILED,
                                                    "no agent session was started in " + container,
                                                    container);
                                }
                                try (PrintWriter out = new PrintWriter(said)) {
                                    agentBegins(context, container, out);
                                }
                                final int code =
                                        context.sessions()
                                                .start(
                                                        container,
                                                        SHELL,
                                                        agent,
                                                        project
                                                                + "/"
                                                                + new TaskIdentities(context)
                                                                        .taskOf(
                                                                                container,
                                                                                project));
                                // A session that stands ran its first turn, whatever the start
                                // answered: its opening is not given back for a second.
                                if (code == 0 || stands(context, container)) {
                                    return java.util.Optional.empty();
                                }
                                final String why =
                                        "the screen of "
                                                + container
                                                + " did not start its agent's session (exit "
                                                + code
                                                + ")";
                                if (opening != null) {
                                    try {
                                        sessions.open(container, opening);
                                    } catch (java.io.IOException ex) {
                                        return refused(
                                                StartRefusal.START_FAILED,
                                                why
                                                        + ", and its prompt could not be kept for"
                                                        + " the next attach: "
                                                        + ex.getMessage(),
                                                container);
                                    }
                                }
                                return refused(StartRefusal.START_FAILED, why, container);
                            })
                    .orElse(null);
        } catch (TaskSession.OnlyShell only) {
            return failed(
                    only.unsaved() ? StartRefusal.LAST_RUN_NOT_KEPT : StartRefusal.TASK_RUNNING,
                    only.refused(),
                    container);
        } catch (AgentBinary.Refusal refusal) {
            return failed(StartRefusal.BINARY_REFUSED, refusal.refused().said(), container);
        } catch (TaskSession.EffortRefusal refusal) {
            return failed(StartRefusal.EFFORT_GONE, refusal.said(), container);
        } finally {
            said.toString().lines().forEach(line -> notices.notice(Notice.said(line)));
        }
    }

    /**
     * Keeps the machine's memory counts as an agent is about to begin in a session, which its end
     * is read against. A session starts without them all the same.
     *
     * @param context The machine.
     * @param container The running task.
     * @param out Where a failure is said.
     */
    static void agentBegins(
            final PoreloContext context, final String container, final PrintWriter out) {
        try {
            MemoryEnding.of(context).begins(container, null);
        } catch (java.io.IOException ex) {
            out.println(
                    StartLines.PREFIX
                            + "could not keep the memory counts this session begins with: "
                            + ex.getMessage());
            out.flush();
        }
    }

    /** Whether tmux says the task's session lives. */
    private static boolean stands(final PoreloContext context, final String container) {
        return context.sessions().state(container)
                == org.fuin.porelo.runtime.container.SessionState.ALIVE;
    }

    private static java.util.Optional<StartResult.Failed> refused(
            final StartRefusal reason, final String why, final String container) {
        return java.util.Optional.of(failed(reason, why, container));
    }

    private static StartResult.Failed failed(
            final StartRefusal reason, final String why, final String container) {
        return new StartResult.Failed(
                reason, List.of(why, container + " is kept running; no session was started in it"));
    }
}
