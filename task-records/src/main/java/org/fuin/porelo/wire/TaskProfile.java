package org.fuin.porelo.wire;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.LinkedHashMap;
import java.util.Map;
import org.fuin.porelo.contracts.base.Json;
import org.jspecify.annotations.Nullable;

/**
 * What a task is, written down when it starts, for anything that asks about it later.
 *
 * <p>The container knows it is up and the runtime knows since when; only the launcher knows which
 * agent it started, how somebody is meant to be involved, what the agent was asked to do and which
 * ref its work goes to. None of that can be recovered afterwards - an interface asking "which agent
 * is this?" was reduced to guessing - so it is recorded at the one moment it is known.
 *
 * <p><strong>Not the sidecar.</strong> That file is the contract between the launcher and the three
 * hook binaries, which are installed once and outlive any release of the CLI; adding operator-
 * facing fields to it would make every one of them a protocol change. This file has no such
 * readers.
 *
 * @param version Schema version, so a file from an older Porelo is recognized rather than
 *     half-understood.
 * @param agent Name of the agent running in the task, or {@code null} when it has none.
 * @param mode How a person is meant to be involved.
 * @param prompt What an unattended task was asked to do, or {@code null}. Kept after it finishes,
 *     because "what was this asked to do" is a question people have about a task that is over.
 * @param branch Ref the task's work goes to, or {@code null} when it has no gate.
 * @param startedAt When the task was started, ISO-8601.
 * @param clearance What the task does with a blocked connection: {@code prompt}, {@code allow},
 *     {@code deny} or {@code off}. The most consequential state a task can be in is {@code off} -
 *     nobody is asked and what nobody allowed stays blocked - and until this was recorded it was
 *     invisible: nothing an interface listed could mark it, because nothing told the interface it
 *     was true.
 * @param label A changeable caption a person gave this task, or {@code null} when nobody has.
 *     <strong>Beside the identity, never instead of it.</strong> The task's name is what every
 *     other call takes and what somebody types into {@code porelo} at the machine, so a label that
 *     replaced it would make the interface and the command line disagree about what a thing is
 *     called. Absent and empty are deliberately the same state: both mean the row shows its real
 *     name, and a third would cost a value class to express a difference nobody can act on.
 * @param provider The model provider the task was brokered to, by the name {@code porelo providers}
 *     lists, or {@code null} when it was brokered to none. Settled once at start and asked about
 *     afterwards - "which service did this task's prompts go to" - when nothing else records it.
 * @param model Model requested at start, or {@code null} for the agent's default.
 * @param forgeBranch The branch the task's work carries beyond the gate, as its start settled it
 *     from the project's scheme or {@code --branch}; {@code null} in a profile from before it was
 *     recorded, which means {@code porelo/<task>}.
 * @param subagents The most subagents the task's agent may run at the same time, as its start
 *     settled it; a continuation hands its agent this number again. 0 in a profile from before it
 *     was recorded, which is what the agent was told then.
 * @param parent The task that started this one through its MCP endpoint, by container name, or
 *     {@code null} for a task a person started. Taken from the socket the start came over, never
 *     from what the start said; a stop over that socket takes only a task naming its caller here.
 * @param modelFrom Where its model was settled from: {@code start}, {@code repository}, {@code
 *     project}, or {@code agent} when nothing named one and the agent runs on its own default. A
 *     profile from before it was recorded reads as {@code start} with a model, {@code agent}
 *     without, which is all a start could do then.
 * @param modelLabel What a person is shown for the model, as the file that named it gives it, or
 *     {@code null} when it gives none.
 * @param named The task's name as its start was given it, or {@code null} when the start took it
 *     from the repository. What a client shows; the container name stays what every call takes.
 * @param settingsHash Hash of the repository overrides this task was created with, or {@code null}
 *     when no earlier start recorded any. Kept through a stop and a reboot.
 * @param callerKey The key the program that started this task gave it, or {@code null} when it gave
 *     none. <strong>The caller's own, and opaque to Porelo</strong>: never shown as a caption,
 *     never changed by a label or a resume, and kept through a stop and a reboot, so a caller that
 *     restarts finds every task it started by the key it chose.
 * @param effort The reasoning effort its agent was started with, one of the values its definition
 *     lists, or {@code null} when the start named none and the agent runs on its own. A task
 *     brought back keeps it; a profile from before it was recorded has none.
 * @param stopOnExit Whether a normal session end stops and keeps the task.
 * @param endWithAgent Whether the agent ending ends the session too; implies stopOnExit.
 * @param conversation The conversation of its project the task's start named, or {@code null} for a
 *     task in none. A task brought back keeps it.
 * @param whenSettled What becomes of the task once its agent has ended and nothing of it is held or
 *     waiting any more, or {@code null} when it does not end by itself. A task brought back keeps
 *     it.
 * @param view What the virtual screen it was made with holds, or {@code null} for a task without
 *     one. A task brought back keeps it, whatever its project says by then.
 * @param readable The name its start gave it for a person, or {@code null}. No call takes it, two
 *     tasks may have the same, and a task brought back keeps it.
 */
public record TaskProfile(
        int version,
        @Nullable String agent,
        TaskMode mode,
        @Nullable String prompt,
        @Nullable String branch,
        String startedAt,
        @Nullable String clearance,
        @Nullable String label,
        @Nullable String provider,
        @Nullable String model,
        @Nullable String forgeBranch,
        int subagents,
        @Nullable String parent,
        String modelFrom,
        @Nullable String modelLabel,
        @Nullable String named,
        @Nullable String settingsHash,
        @Nullable String callerKey,
        @Nullable String effort,
        boolean stopOnExit,
        boolean endWithAgent,
        @Nullable String conversation,
        @Nullable WhenSettled whenSettled,
        @Nullable ViewKind view,
        @Nullable String readable) {

    /** Ending with the agent also stops the task when its session ends. */
    public TaskProfile {
        stopOnExit = stopOnExit || endWithAgent;
    }

    /**
     * Creates a profile of a task that does not end by itself.
     *
     * @param version Schema version.
     * @param agent Agent running in the task, or {@code null}.
     * @param mode How a person is meant to be involved.
     * @param prompt What an unattended task was asked to do, or {@code null}.
     * @param branch Ref the work goes to, or {@code null}.
     * @param startedAt When it started, ISO-8601.
     * @param clearance What it does with a blocked connection.
     * @param label Its caption, or {@code null}.
     * @param provider Its model provider, or {@code null}.
     * @param model Model it runs on, or {@code null}.
     * @param forgeBranch The branch beyond the gate, or {@code null}.
     * @param subagents The most subagents at the same time.
     * @param parent The task that started it, or {@code null}.
     * @param modelFrom Where its model was settled from.
     * @param modelLabel What a person is shown for the model, or {@code null}.
     * @param named The task's name as its start was given it, or {@code null}.
     * @param settingsHash Hash of the repository overrides it was created with, or {@code null}.
     * @param callerKey The key its caller gave it, or {@code null}.
     * @param effort The effort it was started with, or {@code null}.
     * @param stopOnExit Whether a normal session end stops and keeps the task.
     * @param endWithAgent Whether the agent ending ends the session too; implies stopOnExit.
     * @param conversation The conversation of its project its start named, or {@code null}.
     */
    public TaskProfile(
            int version,
            @Nullable String agent,
            TaskMode mode,
            @Nullable String prompt,
            @Nullable String branch,
            String startedAt,
            @Nullable String clearance,
            @Nullable String label,
            @Nullable String provider,
            @Nullable String model,
            @Nullable String forgeBranch,
            int subagents,
            @Nullable String parent,
            String modelFrom,
            @Nullable String modelLabel,
            @Nullable String named,
            @Nullable String settingsHash,
            @Nullable String callerKey,
            @Nullable String effort,
            boolean stopOnExit,
            boolean endWithAgent,
            @Nullable String conversation) {
        this(
                version,
                agent,
                mode,
                prompt,
                branch,
                startedAt,
                clearance,
                label,
                provider,
                model,
                forgeBranch,
                subagents,
                parent,
                modelFrom,
                modelLabel,
                named,
                settingsHash,
                callerKey,
                effort,
                stopOnExit,
                endWithAgent,
                conversation,
                null,
                null,
                null);
    }

    /**
     * Creates a profile whose start named no conversation.
     *
     * @param version Schema version.
     * @param agent Agent running in the task, or {@code null}.
     * @param mode How a person is meant to be involved.
     * @param prompt What an unattended task was asked to do, or {@code null}.
     * @param branch Ref the work goes to, or {@code null}.
     * @param startedAt When it started, ISO-8601.
     * @param clearance What it does with a blocked connection.
     * @param label Its caption, or {@code null}.
     * @param provider Its model provider, or {@code null}.
     * @param model Model it runs on, or {@code null}.
     * @param forgeBranch The branch beyond the gate, or {@code null}.
     * @param subagents The most subagents at the same time.
     * @param parent The task that started it, or {@code null}.
     * @param modelFrom Where its model was settled from.
     * @param modelLabel What a person is shown for the model, or {@code null}.
     * @param named The task's name as its start was given it, or {@code null}.
     * @param settingsHash Hash of the repository overrides it was created with, or {@code null}.
     * @param callerKey The key its caller gave it, or {@code null}.
     * @param effort The effort it was started with, or {@code null}.
     * @param stopOnExit Whether a normal session end stops and keeps the task.
     * @param endWithAgent Whether the agent ending ends the session too; implies stopOnExit.
     */
    public TaskProfile(
            int version,
            @Nullable String agent,
            TaskMode mode,
            @Nullable String prompt,
            @Nullable String branch,
            String startedAt,
            @Nullable String clearance,
            @Nullable String label,
            @Nullable String provider,
            @Nullable String model,
            @Nullable String forgeBranch,
            int subagents,
            @Nullable String parent,
            String modelFrom,
            @Nullable String modelLabel,
            @Nullable String named,
            @Nullable String settingsHash,
            @Nullable String callerKey,
            @Nullable String effort,
            boolean stopOnExit,
            boolean endWithAgent) {
        this(
                version,
                agent,
                mode,
                prompt,
                branch,
                startedAt,
                clearance,
                label,
                provider,
                model,
                forgeBranch,
                subagents,
                parent,
                modelFrom,
                modelLabel,
                named,
                settingsHash,
                callerKey,
                effort,
                stopOnExit,
                endWithAgent,
                null);
    }

    /**
     * Creates a task with both session end choices off.
     *
     * @param version Schema version.
     * @param agent Agent running in the task, or {@code null}.
     * @param mode How a person is meant to be involved.
     * @param prompt What an unattended task was asked to do, or {@code null}.
     * @param branch Ref the work goes to, or {@code null}.
     * @param startedAt When it started, ISO-8601.
     * @param clearance What it does with a blocked connection.
     * @param label Its caption, or {@code null}.
     * @param provider Its model provider, or {@code null}.
     * @param model Model it runs on, or {@code null}.
     * @param forgeBranch The branch beyond the gate, or {@code null}.
     * @param subagents The most subagents at the same time.
     * @param parent The task that started it, or {@code null}.
     * @param modelFrom Where its model was settled from.
     * @param modelLabel What a person is shown for the model, or {@code null}.
     * @param named The task's name as its start was given it, or {@code null}.
     * @param settingsHash Hash of the repository overrides it was created with, or {@code null}.
     * @param callerKey The key its caller gave it, or {@code null}.
     * @param effort The effort it was started with, or {@code null}.
     */
    public TaskProfile(
            int version,
            @Nullable String agent,
            TaskMode mode,
            @Nullable String prompt,
            @Nullable String branch,
            String startedAt,
            @Nullable String clearance,
            @Nullable String label,
            @Nullable String provider,
            @Nullable String model,
            @Nullable String forgeBranch,
            int subagents,
            @Nullable String parent,
            String modelFrom,
            @Nullable String modelLabel,
            @Nullable String named,
            @Nullable String settingsHash,
            @Nullable String callerKey,
            @Nullable String effort) {
        this(
                version,
                agent,
                mode,
                prompt,
                branch,
                startedAt,
                clearance,
                label,
                provider,
                model,
                forgeBranch,
                subagents,
                parent,
                modelFrom,
                modelLabel,
                named,
                settingsHash,
                callerKey,
                effort,
                false,
                false);
    }

    /**
     * Creates a profile whose start named no reasoning effort.
     *
     * @param version Schema version.
     * @param agent Agent running in the task, or {@code null}.
     * @param mode How a person is meant to be involved.
     * @param prompt What an unattended task was asked to do, or {@code null}.
     * @param branch Ref the work goes to, or {@code null}.
     * @param startedAt When it started, ISO-8601.
     * @param clearance What it does with a blocked connection.
     * @param label Its caption, or {@code null}.
     * @param provider Its model provider, or {@code null}.
     * @param model Model it runs on, or {@code null}.
     * @param forgeBranch The branch beyond the gate, or {@code null}.
     * @param subagents The most subagents at the same time.
     * @param parent The task that started it, or {@code null}.
     * @param modelFrom Where its model was settled from.
     * @param modelLabel What a person is shown for the model, or {@code null}.
     * @param named The task's name as its start was given it, or {@code null}.
     * @param settingsHash Hash of the repository overrides it was created with, or {@code null}.
     * @param callerKey The key its caller gave it, or {@code null}.
     */
    public TaskProfile(
            int version,
            @Nullable String agent,
            TaskMode mode,
            @Nullable String prompt,
            @Nullable String branch,
            String startedAt,
            @Nullable String clearance,
            @Nullable String label,
            @Nullable String provider,
            @Nullable String model,
            @Nullable String forgeBranch,
            int subagents,
            @Nullable String parent,
            String modelFrom,
            @Nullable String modelLabel,
            @Nullable String named,
            @Nullable String settingsHash,
            @Nullable String callerKey) {
        this(
                version,
                agent,
                mode,
                prompt,
                branch,
                startedAt,
                clearance,
                label,
                provider,
                model,
                forgeBranch,
                subagents,
                parent,
                modelFrom,
                modelLabel,
                named,
                settingsHash,
                callerKey,
                null);
    }

    /**
     * Creates a profile whose start was given no caller's key.
     *
     * @param version Schema version.
     * @param agent Agent running in the task, or {@code null}.
     * @param mode How a person is meant to be involved.
     * @param prompt What an unattended task was asked to do, or {@code null}.
     * @param branch Ref the work goes to, or {@code null}.
     * @param startedAt When it started, ISO-8601.
     * @param clearance What it does with a blocked connection.
     * @param label Its caption, or {@code null}.
     * @param provider Its model provider, or {@code null}.
     * @param model Model it runs on, or {@code null}.
     * @param forgeBranch The branch beyond the gate, or {@code null}.
     * @param subagents The most subagents at the same time.
     * @param parent The task that started it, or {@code null}.
     * @param modelFrom Where its model was settled from.
     * @param modelLabel What a person is shown for the model, or {@code null}.
     * @param named The task's name as its start was given it, or {@code null}.
     * @param settingsHash Hash of the repository overrides it was created with, or {@code null}.
     */
    public TaskProfile(
            int version,
            @Nullable String agent,
            TaskMode mode,
            @Nullable String prompt,
            @Nullable String branch,
            String startedAt,
            @Nullable String clearance,
            @Nullable String label,
            @Nullable String provider,
            @Nullable String model,
            @Nullable String forgeBranch,
            int subagents,
            @Nullable String parent,
            String modelFrom,
            @Nullable String modelLabel,
            @Nullable String named,
            @Nullable String settingsHash) {
        this(
                version,
                agent,
                mode,
                prompt,
                branch,
                startedAt,
                clearance,
                label,
                provider,
                model,
                forgeBranch,
                subagents,
                parent,
                modelFrom,
                modelLabel,
                named,
                settingsHash,
                null);
    }

    /** Creates a profile from before repository settings were recorded. */
    public TaskProfile(
            int version,
            @Nullable String agent,
            TaskMode mode,
            @Nullable String prompt,
            @Nullable String branch,
            String startedAt,
            @Nullable String clearance,
            @Nullable String label,
            @Nullable String provider,
            @Nullable String model,
            @Nullable String forgeBranch,
            int subagents,
            @Nullable String parent,
            String modelFrom,
            @Nullable String modelLabel,
            @Nullable String named) {
        this(
                version,
                agent,
                mode,
                prompt,
                branch,
                startedAt,
                clearance,
                label,
                provider,
                model,
                forgeBranch,
                subagents,
                parent,
                modelFrom,
                modelLabel,
                named,
                null);
    }

    /** Where a model a start asked for comes from. */
    public static final String FROM_START = "start";

    /** Where no model comes from: the agent's own default. */
    public static final String FROM_AGENT = "agent";

    /**
     * Constructor for a task whose model, if any, its start asked for, and whose start took its
     * name from its repository.
     *
     * @param version Schema version.
     * @param agent Agent running in the task, or {@code null}.
     * @param mode How a person is meant to be involved.
     * @param prompt What an unattended task was asked to do, or {@code null}.
     * @param branch Ref the work goes to, or {@code null}.
     * @param startedAt When it started, ISO-8601.
     * @param clearance What it does with a blocked connection.
     * @param label Its caption, or {@code null}.
     * @param provider Its model provider, or {@code null}.
     * @param model Model requested at start, or {@code null}.
     * @param forgeBranch The branch beyond the gate, or {@code null}.
     * @param subagents The most subagents at the same time.
     * @param parent The task that started it, or {@code null}.
     */
    public TaskProfile(
            int version,
            @Nullable String agent,
            TaskMode mode,
            @Nullable String prompt,
            @Nullable String branch,
            String startedAt,
            @Nullable String clearance,
            @Nullable String label,
            @Nullable String provider,
            @Nullable String model,
            @Nullable String forgeBranch,
            int subagents,
            @Nullable String parent) {
        this(
                version,
                agent,
                mode,
                prompt,
                branch,
                startedAt,
                clearance,
                label,
                provider,
                model,
                forgeBranch,
                subagents,
                parent,
                model == null ? FROM_AGENT : FROM_START,
                null,
                null);
    }

    /**
     * Constructor for a task whose start took its name from its repository.
     *
     * @param version Schema version.
     * @param agent Agent running in the task, or {@code null}.
     * @param mode How a person is meant to be involved.
     * @param prompt What an unattended task was asked to do, or {@code null}.
     * @param branch Ref the work goes to, or {@code null}.
     * @param startedAt When it started, ISO-8601.
     * @param clearance What it does with a blocked connection.
     * @param label Its caption, or {@code null}.
     * @param provider Its model provider, or {@code null}.
     * @param model Model it runs on, or {@code null}.
     * @param forgeBranch The branch beyond the gate, or {@code null}.
     * @param subagents The most subagents at the same time.
     * @param parent The task that started it, or {@code null}.
     * @param modelFrom Where its model was settled from.
     * @param modelLabel What a person is shown for the model, or {@code null}.
     */
    public TaskProfile(
            int version,
            @Nullable String agent,
            TaskMode mode,
            @Nullable String prompt,
            @Nullable String branch,
            String startedAt,
            @Nullable String clearance,
            @Nullable String label,
            @Nullable String provider,
            @Nullable String model,
            @Nullable String forgeBranch,
            int subagents,
            @Nullable String parent,
            String modelFrom,
            @Nullable String modelLabel) {
        this(
                version,
                agent,
                mode,
                prompt,
                branch,
                startedAt,
                clearance,
                label,
                provider,
                model,
                forgeBranch,
                subagents,
                parent,
                modelFrom,
                modelLabel,
                null);
    }

    /**
     * Constructor for a task whose model, if any, its start asked for.
     *
     * @param version Schema version.
     * @param agent Agent running in the task, or {@code null}.
     * @param mode How a person is meant to be involved.
     * @param prompt What an unattended task was asked to do, or {@code null}.
     * @param branch Ref the work goes to, or {@code null}.
     * @param startedAt When it started, ISO-8601.
     * @param clearance What it does with a blocked connection.
     * @param label Its caption, or {@code null}.
     * @param provider Its model provider, or {@code null}.
     * @param model Model it runs on, or {@code null}.
     * @param forgeBranch The branch beyond the gate, or {@code null}.
     * @param subagents The most subagents at the same time.
     * @param parent The task that started it, or {@code null}.
     * @param named The task's name as its start was given it, or {@code null}.
     */
    public TaskProfile(
            int version,
            @Nullable String agent,
            TaskMode mode,
            @Nullable String prompt,
            @Nullable String branch,
            String startedAt,
            @Nullable String clearance,
            @Nullable String label,
            @Nullable String provider,
            @Nullable String model,
            @Nullable String forgeBranch,
            int subagents,
            @Nullable String parent,
            @Nullable String named) {
        this(
                version,
                agent,
                mode,
                prompt,
                branch,
                startedAt,
                clearance,
                label,
                provider,
                model,
                forgeBranch,
                subagents,
                parent,
                model == null ? FROM_AGENT : FROM_START,
                null,
                named);
    }

    /**
     * Constructor for a task a person started.
     *
     * @param version Schema version.
     * @param agent Agent running in the task, or {@code null}.
     * @param mode How a person is meant to be involved.
     * @param prompt What an unattended task was asked to do, or {@code null}.
     * @param branch Ref the work goes to, or {@code null}.
     * @param startedAt When it started, ISO-8601.
     * @param clearance What it does with a blocked connection.
     * @param label Its caption, or {@code null}.
     * @param provider Its model provider, or {@code null}.
     * @param model Model requested at start, or {@code null}.
     * @param forgeBranch The branch beyond the gate, or {@code null}.
     * @param subagents The most subagents at the same time.
     */
    public TaskProfile(
            int version,
            @Nullable String agent,
            TaskMode mode,
            @Nullable String prompt,
            @Nullable String branch,
            String startedAt,
            @Nullable String clearance,
            @Nullable String label,
            @Nullable String provider,
            @Nullable String model,
            @Nullable String forgeBranch,
            int subagents) {
        this(
                version,
                agent,
                mode,
                prompt,
                branch,
                startedAt,
                clearance,
                label,
                provider,
                model,
                forgeBranch,
                subagents,
                null);
    }

    /**
     * Constructor for a task whose agent may run no subagents.
     *
     * @param version Schema version.
     * @param agent Agent running in the task, or {@code null}.
     * @param mode How a person is meant to be involved.
     * @param prompt What an unattended task was asked to do, or {@code null}.
     * @param branch Ref the work goes to, or {@code null}.
     * @param startedAt When it started, ISO-8601.
     * @param clearance What it does with a blocked connection.
     * @param label Its caption, or {@code null}.
     * @param provider Its model provider, or {@code null}.
     * @param model Model requested at start, or {@code null}.
     * @param forgeBranch The branch beyond the gate, or {@code null}.
     */
    public TaskProfile(
            int version,
            @Nullable String agent,
            TaskMode mode,
            @Nullable String prompt,
            @Nullable String branch,
            String startedAt,
            @Nullable String clearance,
            @Nullable String label,
            @Nullable String provider,
            @Nullable String model,
            @Nullable String forgeBranch) {
        this(
                version,
                agent,
                mode,
                prompt,
                branch,
                startedAt,
                clearance,
                label,
                provider,
                model,
                forgeBranch,
                0);
    }

    /**
     * Constructor for a task whose branch beyond the gate is today's, {@code porelo/<task>}.
     *
     * @param version Schema version.
     * @param agent Agent running in the task, or {@code null}.
     * @param mode How a person is meant to be involved.
     * @param prompt What an unattended task was asked to do, or {@code null}.
     * @param branch Ref the work goes to, or {@code null}.
     * @param startedAt When it started, ISO-8601.
     * @param clearance What it does with a blocked connection.
     * @param label Its caption, or {@code null}.
     * @param provider Its model provider, or {@code null}.
     * @param model Model requested at start, or {@code null}.
     */
    public TaskProfile(
            int version,
            @Nullable String agent,
            TaskMode mode,
            @Nullable String prompt,
            @Nullable String branch,
            String startedAt,
            @Nullable String clearance,
            @Nullable String label,
            @Nullable String provider,
            @Nullable String model) {
        this(
                version, agent, mode, prompt, branch, startedAt, clearance, label, provider, model,
                null);
    }

    /**
     * Constructor for a task that requests no model.
     *
     * @param version Schema version.
     * @param agent Agent running in the task, or {@code null}.
     * @param mode How a person is meant to be involved.
     * @param prompt What an unattended task was asked to do, or {@code null}.
     * @param branch Ref the work goes to, or {@code null}.
     * @param startedAt When it started, ISO-8601.
     * @param clearance What it does with a blocked connection.
     * @param label Its caption, or {@code null}.
     * @param provider Its model provider, or {@code null}.
     */
    public TaskProfile(
            int version,
            @Nullable String agent,
            TaskMode mode,
            @Nullable String prompt,
            @Nullable String branch,
            String startedAt,
            @Nullable String clearance,
            @Nullable String label,
            @Nullable String provider) {
        this(version, agent, mode, prompt, branch, startedAt, clearance, label, provider, null);
    }

    /**
     * Constructor for a task that names no provider.
     *
     * @param version Schema version.
     * @param agent Agent running in the task, or {@code null}.
     * @param mode How a person is meant to be involved.
     * @param prompt What an unattended task was asked to do, or {@code null}.
     * @param branch Ref the work goes to, or {@code null}.
     * @param startedAt When it started, ISO-8601.
     * @param clearance What it does with a blocked connection.
     * @param label Its caption, or {@code null}.
     */
    public TaskProfile(
            int version,
            @Nullable String agent,
            TaskMode mode,
            @Nullable String prompt,
            @Nullable String branch,
            String startedAt,
            @Nullable String clearance,
            @Nullable String label) {
        this(version, agent, mode, prompt, branch, startedAt, clearance, label, null);
    }

    /**
     * Constructor for a task that has just started, which never has a label yet.
     *
     * @param version Schema version.
     * @param agent Agent running in the task, or {@code null}.
     * @param mode How a person is meant to be involved.
     * @param prompt What an unattended task was asked to do, or {@code null}.
     * @param branch Ref the work goes to, or {@code null}.
     * @param startedAt When it started, ISO-8601.
     * @param clearance What it does with a blocked connection.
     */
    public TaskProfile(
            int version,
            @Nullable String agent,
            TaskMode mode,
            @Nullable String prompt,
            @Nullable String branch,
            String startedAt,
            @Nullable String clearance) {
        this(version, agent, mode, prompt, branch, startedAt, clearance, null, null);
    }

    /**
     * Returns this profile with a different label.
     *
     * @param caption The new caption, or {@code null} to remove it. Blank counts as removing it: a
     *     label of spaces is a row with an invisible caption and no way to tell it from one that
     *     was never set.
     * @return A copy.
     */
    public TaskProfile withLabel(@Nullable String caption) {
        return new TaskProfile(
                version,
                agent,
                mode,
                prompt,
                branch,
                startedAt,
                clearance,
                caption == null || caption.isBlank() ? null : caption.strip(),
                provider,
                model,
                forgeBranch,
                subagents,
                parent,
                modelFrom,
                modelLabel,
                named,
                settingsHash,
                callerKey,
                effort,
                stopOnExit,
                endWithAgent,
                conversation,
                whenSettled,
                view,
                readable);
    }

    /**
     * Returns a copy recording a different clearance mode.
     *
     * <p>Written when enforcement is changed on a task that is already running, so that what a task
     * reports is what it is doing rather than what it was started with. A field that kept saying
     * "prompt" for a task nobody is being asked about would be worse than not having it.
     *
     * @param mode prompt, allow, deny or off.
     * @return A copy.
     */
    public TaskProfile withClearance(String mode) {
        return new TaskProfile(
                version,
                agent,
                this.mode,
                prompt,
                branch,
                startedAt,
                mode,
                label,
                provider,
                model,
                forgeBranch,
                subagents,
                parent,
                modelFrom,
                modelLabel,
                named,
                settingsHash,
                callerKey,
                effort,
                stopOnExit,
                endWithAgent,
                conversation,
                whenSettled,
                view,
                readable);
    }

    /**
     * Returns the branch the task's work carries beyond the gate.
     *
     * @return The recorded one; for a profile from before it was recorded, {@code porelo/<task>}
     *     from the gate's ref; {@code null} for a task with no gate.
     */
    public @Nullable String forgeBranchOrToday() {
        if (forgeBranch != null) {
            return forgeBranch;
        }
        final String incoming = "refs/porelo/incoming/";
        return branch != null && branch.startsWith(incoming)
                ? "porelo/" + branch.substring(incoming.length())
                : null;
    }

    /** Current schema version. */
    public static final int VERSION = 12;

    /** Name of the file in a task's state directory. */
    public static final String FILE = "task.json";

    /**
     * Writes the profile into a task's state directory.
     *
     * @param stateDirectory Where the task keeps its files.
     * @throws IOException If it cannot be written.
     */
    public void writeTo(Path stateDirectory) throws IOException {
        final Map<String, Object> document = new LinkedHashMap<>();
        document.put("version", version);
        document.put("agent", agent == null ? "" : agent);
        document.put("mode", mode.wire());
        document.put("prompt", prompt == null ? "" : prompt);
        document.put("branch", branch == null ? "" : branch);
        document.put("startedAt", startedAt);
        document.put("clearance", clearance == null ? "" : clearance);
        document.put("label", label == null ? "" : label);
        document.put("provider", provider == null ? "" : provider);
        document.put("model", model == null ? "" : model);
        document.put("forgeBranch", forgeBranch == null ? "" : forgeBranch);
        document.put("subagents", subagents);
        document.put("parent", parent == null ? "" : parent);
        document.put("modelFrom", modelFrom);
        document.put("modelLabel", modelLabel == null ? "" : modelLabel);
        document.put("named", named == null ? "" : named);
        document.put("settingsHash", settingsHash == null ? "" : settingsHash);
        document.put("callerKey", callerKey == null ? "" : callerKey);
        document.put("effort", effort == null ? "" : effort);
        document.put("stopOnExit", stopOnExit);
        document.put("endWithAgent", endWithAgent);
        document.put("conversation", conversation == null ? "" : conversation);
        document.put("whenSettled", whenSettled == null ? "" : whenSettled.wire());
        document.put("view", view == null ? "" : view.wire());
        document.put("readable", readable == null ? "" : readable);
        final Path file = stateDirectory.resolve(FILE);
        Files.writeString(file, Json.write(document), StandardCharsets.UTF_8);
        // A prompt is the operator's own words and may name anything they were working on; the same
        // permissions as the other files here.
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
    }

    /**
     * Reads what a task recorded about itself.
     *
     * @param stateDirectory Where the task keeps its files.
     * @return The profile, or {@code null} when there is none - a task from an older Porelo, or one
     *     whose state directory has been removed.
     */
    @Nullable
    public static TaskProfile readFrom(Path stateDirectory) {
        final Path file = stateDirectory.resolve(FILE);
        if (!Files.isRegularFile(file)) {
            return null;
        }
        try {
            if (!(Json.parse(Files.readString(file, StandardCharsets.UTF_8))
                    instanceof Map<?, ?> document)) {
                return null;
            }
            return new TaskProfile(
                    document.get("version") instanceof Number number ? number.intValue() : 0,
                    text(document, "agent"),
                    TaskMode.parse(String.valueOf(document.get("mode")), TaskMode.SHELL),
                    text(document, "prompt"),
                    text(document, "branch"),
                    document.get("startedAt") == null
                            ? ""
                            : String.valueOf(document.get("startedAt")),
                    text(document, "clearance"),
                    // A profile from before labels existed has no key at all, and reads as
                    // unlabeled - which is the same state as a label somebody cleared, on purpose.
                    text(document, "label"),
                    // A task started before the provider was recorded reads as brokered to none,
                    // which is what an interface shows for "not known" as well.
                    text(document, "provider"),
                    text(document, "model"),
                    // A task started before it was recorded reads as porelo/<task>, its name then.
                    text(document, "forgeBranch"),
                    // A task started before it was recorded was told none.
                    subagents(document),
                    // A task started before it was recorded was started by a person.
                    text(document, "parent"),
                    modelFrom(document),
                    text(document, "modelLabel"),
                    // A task started before it was recorded is shown by its short name.
                    text(document, "named"),
                    text(document, "settingsHash"),
                    // A task started before it was recorded, or without one, has none.
                    text(document, "callerKey"),
                    // A task started before it was recorded, or without one, ran on its own.
                    text(document, "effort"),
                    Boolean.TRUE.equals(document.get("stopOnExit")),
                    Boolean.TRUE.equals(document.get("endWithAgent")),
                    // A task started before it was recorded, or without one, is in none.
                    text(document, "conversation"),
                    // A task started before it was recorded, or without one, does not end itself.
                    WhenSettled.parse(text(document, "whenSettled")),
                    // A task started before it was recorded has no screen.
                    ViewKind.parse(text(document, "view")),
                    // A task started before it was recorded, or without one, has none.
                    text(document, "readable"));
        } catch (IOException | RuntimeException ex) {
            // A half-written file from a start that was killed. A task nobody can describe is still
            // a task somebody may need to stop.
            return null;
        }
    }

    private static String modelFrom(Map<?, ?> document) {
        final String recorded = text(document, "modelFrom");
        if (recorded != null) {
            return recorded;
        }
        // Before it was recorded, only a start could name a model.
        return text(document, "model") == null ? FROM_AGENT : FROM_START;
    }

    private static int subagents(Map<?, ?> document) {
        // Anything but a whole number from 0 up reads as none, the fewest it could mean.
        return document.get("subagents") instanceof Number number
                        && number.doubleValue() >= 0
                        && number.doubleValue() <= Integer.MAX_VALUE
                        && number.doubleValue() == Math.rint(number.doubleValue())
                ? number.intValue()
                : 0;
    }

    @Nullable
    private static String text(Map<?, ?> document, String key) {
        final Object value = document.get(key);
        final String text = value == null ? "" : String.valueOf(value);
        return text.isEmpty() ? null : text;
    }
}
