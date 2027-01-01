package org.fuin.porelo.app.task;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.EventLog;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.RunPlace;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.app.model.TaskState;
import org.fuin.porelo.app.taskstate.TaskHelpers;
import org.fuin.porelo.app.taskstate.TaskProtection;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.core.project.Parameters;
import org.fuin.porelo.wire.TaskProfile;
import org.jspecify.annotations.Nullable;

/**
 * Writes what a start records about a task, each record into the task's state directory: what the
 * task is, how its work began, how to resume it, the values and credentials it was started with and
 * who certified its keys.
 *
 * <p>A start says what is recorded; this class says where, under which name and in which form. A
 * record that cannot be written is said as a warning and the start goes on, except where it says
 * otherwise.
 */
final class TaskRecords {

    private final PoreloContext context;

    /**
     * Creates the writer.
     *
     * @param context Where tasks keep their state.
     */
    TaskRecords(final PoreloContext context) {
        this.context = context;
    }

    /** A start whose chosen session end cannot be recorded, and so is no start. */
    static final class ProfileNotKept extends RuntimeException {
        private static final long serialVersionUID = 1L;

        ProfileNotKept(final String message) {
            super(message);
        }
    }

    private Path state(final String container) {
        return context.paths().tasks().containerState(container);
    }

    /**
     * Writes down what a task is, for anything that asks about it later, owner-only.
     *
     * <p>Fails the run only when a session end or an end by itself was chosen: that choice is read
     * back from here alone, so a task that started without it would end otherwise than it was asked
     * to. Otherwise never: a task that cannot describe itself is worse than one that can, and far
     * better than one that did not start.
     *
     * @param container Container name.
     * @param profile What the task is.
     * @param notices Where a failure to record is said.
     * @throws ProfileNotKept When such an end was chosen and cannot be recorded.
     */
    void writeProfile(
            final String container, final TaskProfile profile, final StartNotices notices) {
        try {
            profile.writeTo(state(container));
        } catch (IOException ex) {
            if (profile.stopOnExit() || profile.whenSettled() != null) {
                throw new ProfileNotKept(
                        "could not record what this task is ("
                                + ex.getMessage()
                                + "), so "
                                + (profile.endWithAgent()
                                        ? "--end-with-agent"
                                        : profile.stopOnExit()
                                                ? "--stop-on-exit"
                                                : "--end-when-settled")
                                + " could not be kept; nothing was started");
            }
            TaskLaunch.warn(
                    notices,
                    StartLines.PREFIX + "could not record what this task is: " + ex.getMessage());
        }
    }

    /**
     * Starts the task's work record and writes the event log's {@code started} event for a task
     * another task started.
     *
     * @param container Container name.
     * @param projectName Its project.
     * @param repository The repository it works on, or {@code null}.
     * @param values The values it was started with, by name.
     * @param agent The agent's name, or {@code null} when the task has none.
     * @param model The model it was started with, or {@code null}.
     * @param modelFrom Where the model was settled from.
     * @param effort The effort it was started with, or {@code null}.
     * @param callerKey The key its start was given, or {@code null}.
     * @param parts The parts its start recorded.
     * @param place Its run's place, or {@code null}.
     * @param protection How its start holds it.
     * @param parent The task that started it, or {@code null}.
     * @param notices Where a failure to record is said.
     */
    void recordStart(
            final String container,
            final String projectName,
            final @Nullable String repository,
            final Map<String, Parameters.Given> values,
            final @Nullable String agent,
            final @Nullable String model,
            final String modelFrom,
            final @Nullable String effort,
            final @Nullable String callerKey,
            final org.fuin.porelo.gate.review.TaskParts parts,
            final @Nullable RunPlace place,
            final TaskProtection protection,
            final @Nullable String parent,
            final StartNotices notices) {
        try {
            new TaskRunRecords(context)
                    .started(
                            container,
                            projectName,
                            repository,
                            values,
                            agent,
                            model,
                            modelFrom,
                            effort,
                            callerKey,
                            parts,
                            place,
                            protection);
        } catch (IOException ex) {
            TaskLaunch.warn(
                    notices,
                    StartLines.PREFIX
                            + "could not start this task's work record: "
                            + ex.getMessage());
        }
        if (parent != null) {
            // Who started what, where a person reads the log: a task its parent stops is one the
            // log shows it started.
            EventLog.record(
                    context,
                    EventLog.STARTED,
                    projectName,
                    container,
                    "started by " + parent + " through its MCP endpoint");
        }
    }

    /**
     * Writes what was started so far, before the task runs: porelod has the task's ports held again
     * from this record, so a start that cannot write it is refused.
     *
     * @param container Container name.
     * @param helpers What was started, in order.
     * @throws NetworkServices.Down When it cannot be written.
     */
    void portsRecorded(final String container, final List<TaskHelpers.Helper> helpers) {
        try {
            new TaskHelpers(List.copyOf(helpers)).writeTo(state(container));
        } catch (IOException ex) {
            throw new NetworkServices.Down(
                    "the ports held for the task could not be recorded: " + ex.getMessage());
        }
    }

    /**
     * Writes how to bring back what a start started, owner-only; nothing when it started no helper.
     *
     * @param container Container name.
     * @param helpers What was started, in order.
     * @param notices Where a failure to record is said.
     */
    void writeResumeRecord(
            final String container,
            final List<TaskHelpers.Helper> helpers,
            final StartNotices notices) {
        if (helpers.isEmpty()) {
            return;
        }
        try {
            new TaskHelpers(List.copyOf(helpers)).writeTo(state(container));
        } catch (IOException ex) {
            // The task runs regardless; only resuming it later is lost.
            TaskLaunch.warn(
                    notices,
                    StartLines.PREFIX
                            + "could not record how to resume this task: "
                            + ex.getMessage());
        }
    }

    /**
     * Writes the values a task was started with, each with its origin, so a branch named from one
     * can be traced back; fixed for the task's life, as its environment is.
     *
     * @param container Container name.
     * @param values The values, by name; nothing is written for none.
     * @param notices Where a failure to record is said.
     */
    void writeParameters(
            final String container,
            final Map<String, Parameters.Given> values,
            final StartNotices notices) {
        if (values.isEmpty()) {
            return;
        }
        final Map<String, Object> recorded = new LinkedHashMap<>();
        values.forEach(
                (name, given) ->
                        recorded.put(
                                name, Map.of("values", given.values(), "origin", given.origin())));
        try {
            Files.writeString(
                    state(container).resolve(TaskInventory.PARAMETERS_FILE),
                    Json.write(recorded),
                    StandardCharsets.UTF_8);
        } catch (IOException ex) {
            TaskLaunch.warn(
                    notices,
                    StartLines.PREFIX
                            + "could not record the values this task was started with: "
                            + ex.getMessage());
        }
    }

    /**
     * Writes which credentials a task holds, by name and destination, for anything that asks what
     * the task holds; never a token.
     *
     * @param container Container name.
     * @param destinations The destination's name of each credential, by credential name; nothing is
     *     written for none.
     * @param notices Where a failure to record is said.
     */
    void writeCredentials(
            final String container,
            final Map<String, String> destinations,
            final StartNotices notices) {
        if (destinations.isEmpty()) {
            return;
        }
        try {
            Files.writeString(
                    state(container).resolve(TaskInventory.CREDENTIALS_FILE),
                    Json.write(new LinkedHashMap<String, Object>(destinations)),
                    StandardCharsets.UTF_8);
        } catch (IOException ex) {
            TaskLaunch.warn(
                    notices,
                    StartLines.PREFIX
                            + "could not record which credentials this task holds: "
                            + ex.getMessage());
        }
    }

    /**
     * Writes a certified task's certifiers beside its state, where its gate and a resume find them,
     * and keeps until when the certificate holds.
     *
     * @param container Container name.
     * @param signers The certifiers' keys, as the gate reads them.
     * @param validBefore When the certificate ends.
     * @param meantToEnd Whether the start said that it is meant to, and it is a released one.
     * @return The file written.
     * @throws IOException If it cannot be written.
     */
    Path writeCertifiers(
            final String container,
            final String signers,
            final Instant validBefore,
            final boolean meantToEnd)
            throws IOException {
        final Path file = state(container).resolve(TaskState.CERTIFIERS);
        Files.writeString(file, signers);
        TaskState.certifiedUntil(state(container), validBefore);
        TaskState.meantToEnd(state(container), meantToEnd ? validBefore : null);
        return file;
    }
}
