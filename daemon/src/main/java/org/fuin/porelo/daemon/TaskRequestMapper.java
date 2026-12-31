package org.fuin.porelo.daemon;

import java.nio.file.Path;
import java.util.Objects;
import org.fuin.porelo.app.account.ProjectSource;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.task.LaunchRequest;
import org.fuin.porelo.app.task.StartAsked;
import org.fuin.porelo.app.task.StartAsks;
import org.fuin.porelo.app.task.StartTold;
import org.fuin.porelo.app.task.TaskLaunch;
import org.fuin.porelo.app.task.TaskNames;
import org.fuin.porelo.contracts.daemon.common.Failed;
import org.fuin.porelo.contracts.daemon.common.ProjectRequired;
import org.fuin.porelo.contracts.daemon.taskcontrol.StartRequest;
import org.fuin.porelo.contracts.http.Caller;
import org.fuin.porelo.contracts.http.ContractException;
import org.fuin.porelo.contracts.http.InvalidParameter;
import org.fuin.porelo.core.project.ProjectException;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.jspecify.annotations.Nullable;

/**
 * Turns what a start asks into the request a task launch takes, and refuses the combinations the
 * launch must never see.
 */
final class TaskRequestMapper {

    private TaskRequestMapper() {}

    /**
     * Returns the name an unnamed start gets, as the form below.
     *
     * @param asked What the start asks.
     * @param context The machine.
     * @return The name and its note, or {@code null}.
     */
    static TaskNames.@Nullable Chosen unnamed(
            final StartRequest asked, final PoreloContext context) {
        return unnamed(StartAsks.of(asked), context);
    }

    /**
     * Returns the name an unnamed start gets and the note that says its first choice was held.
     *
     * @param asked What the start asks.
     * @param context The machine.
     * @return The name and its note, or {@code null} when the start names its task or has no
     *     repository to name one after.
     */
    static TaskNames.@Nullable Chosen unnamed(final StartAsks asked, final PoreloContext context) {
        if (!asked.named().isEmpty()) {
            return null;
        }
        final org.fuin.porelo.app.task.NewCheckout checkout = asked.newCheckout();
        // A checkout that is not there yet names its task as the repository it becomes.
        final String repository =
                checkout != null && !asked.chosenSources().isEmpty()
                        ? checkout.name()
                        : key(
                                context.projectReader(),
                                projectFile(asked.projectNamed(), context),
                                asked.repositoryNamed());
        if (asked.everyRepository() && repository.isEmpty()) {
            return TaskNames.choose(
                    context, asked.projectNamed(), TaskLaunch.ALL_REPOSITORIES_TASK);
        }
        return repository.isEmpty()
                ? null
                : TaskNames.choose(context, asked.projectNamed(), repository);
    }

    /**
     * Returns the request a start makes, named by the choice already made for it.
     *
     * @param asked What the start asks.
     * @param context The machine.
     * @param unnamed What {@link #unnamed} chose for this start, once, or {@code null}.
     * @param caller Who asks: a task is recorded as the started task's parent, and its start takes
     *     no default for the minutes from the project's file.
     * @return The request.
     * @throws InvalidParameter Naming a member the launch cannot take.
     */
    static LaunchRequest request(
            final StartRequest asked,
            final PoreloContext context,
            final TaskNames.@Nullable Chosen unnamed,
            final Caller caller) {
        return request(asked, context, unnamed, caller, StartTold.NOTHING);
    }

    /**
     * Returns the request a start makes, as the form above, knowing what its admission settled.
     *
     * @param sent What the start asks.
     * @param context The machine.
     * @param unnamed What {@link #unnamed} chose for this start, once, or {@code null}.
     * @param caller Who asks.
     * @param told What the admission settled beside the request.
     * @return The request.
     * @throws InvalidParameter Naming a member the launch cannot take.
     */
    static LaunchRequest request(
            final StartRequest sent,
            final PoreloContext context,
            final TaskNames.@Nullable Chosen unnamed,
            final Caller caller,
            final StartTold told) {
        final StartAsked start = StartAsked.of(sent);
        final StartAsks asked = start.asks();
        final @Nullable String parent = caller instanceof Caller.Task own ? own.task() : null;
        final String task = asked.named();
        final Path projectFile = projectFile(asked.projectNamed(), context);
        final String repository = repositoryKey(context.projectReader(), projectFile, asked);
        final @Nullable String prompt = start.promptGiven();
        return LaunchRequest.builder()
                .task(taskName(asked, unnamed))
                // A name, resolved here rather than taken as a path. The machine prefers the file
                // it verified; a client has no filesystem here to point at one.
                .projectFile(projectFile)
                .agentName(orNull(sent.agent()))
                .providerName(orNull(sent.provider()))
                .credentialType(orNull(sent.credentialType()))
                .tokenHours(Objects.requireNonNullElse(start.tokenHoursAsked(), 8))
                .upstream(orNull(start.upstreamAddress()))
                .noGate(on(sent.noGate()))
                .dryRun(on(sent.dryRun()))
                .clearance(
                        orNull(sent.clearance()) == null
                                ? "prompt"
                                : Objects.requireNonNull(sent.clearance()))
                // Inverted: the contract asks whether to REMOVE, and the request records whether to
                // keep. The default flipped with the verb - what a caller reaches for first used to
                // destroy what it had just made.
                .keep(!on(sent.rm()))
                // The same vocabulary the CLI uses, taken from the caller rather than guessed at: a
                // task started over the socket is as much a shell, a session or an unattended run
                // as one started at the machine, and it has to say which afterwards.
                .mode(
                        Objects.requireNonNullElse(
                                start.mode(),
                                prompt == null
                                        ? org.fuin.porelo.wire.TaskMode.SHELL
                                        : org.fuin.porelo.wire.TaskMode.UNATTENDED))
                .prompt(prompt)
                .model(orNull(sent.model()))
                .maxTurns(start.maxTurnsAsked())
                .minutes(
                        !start.minutesGiven() && parent == null
                                ? org.fuin.porelo.app.task.StartMinutes.defaultFor(projectFile)
                                : start.minutesAsked())
                // Not defaulted here. A project is a unit of work over one or more repositories,
                // and a client that does not say which one the task is for gets the same refusal
                // the CLI gives, naming what there is to choose from.
                .repository(repository)
                .credentials(start.credentialsGiven())
                .parameters(asked.values())
                .branch(asked.branchAsked())
                // Absent leaves it to the project file, as at the command line.
                .subagents(start.subagentsAsked())
                .fromLanded(asked.fromLandedAsked())
                .goesOnIn(asked.goesOnInAsked())
                .base(org.fuin.porelo.app.model.TaskBase.named(orNull(sent.from())))
                // The task whose MCP socket the call came over, never a field of the call.
                .parent(parent)
                // The caller's own word only: a name the MCP endpoint settled for it is none.
                .named(task.isEmpty() || told.unnamed() ? null : task)
                .shortName(sent.short_())
                .allRepositories(asked.everyRepository())
                // Refused by the launch with exitCode 64 when it is no file's name.
                .result(sent.result())
                .readOnly(on(sent.readOnly()))
                // Refused by the launch with exitCode 64 past its bounds, as the name above.
                .given(start.givenFiles())
                // Absent screens: the files are screened unless the call says false.
                .screenGiven(!Boolean.FALSE.equals(sent.screenGiven()))
                // Refused by the launch with exitCode 64 when the agent does not list it.
                .effort(sent.effort())
                .stopOnExit(on(sent.stopOnExit()))
                .endWithAgent(on(sent.endWithAgent()))
                .sources(asked.chosenSources())
                .checkout(asked.newCheckout())
                // Its name is judged before, with the start's other wrong use.
                .conversation(sent.conversation())
                .online(on(sent.online()))
                .hostDirectory(start.hostDirectoryGiven())
                .build();
    }

    /**
     * Returns the name a start's task runs under, as Start and CanStart both name it.
     *
     * @param asked What the call asks.
     * @param unnamed What {@link #unnamed} chose for it, or {@code null}.
     * @return The name given, else the one chosen, else {@code shell}.
     */
    static String taskName(StartAsks asked, TaskNames.@Nullable Chosen unnamed) {
        final String task = asked.named();
        // Unnamed: after its repository, or after reading them all, as at the command line.
        return !task.isEmpty() ? task : unnamed == null ? "shell" : unnamed.name();
    }

    /**
     * Returns the repository a start names, by its key, as Start and CanStart both read it.
     *
     * @param projectReader The reader, including the caller's placement.
     * @param projectFile The start's project file.
     * @param asked What the call asks.
     * @return The key, or {@code null} when the start names none.
     */
    static @Nullable String repositoryKey(
            ProjectReader projectReader, Path projectFile, StartAsks asked) {
        final String repository = key(projectReader, projectFile, asked.repositoryNamed());
        return repository.isEmpty() ? null : repository;
    }

    /**
     * Returns the key of the repository a start names, by key or by full name, so an unnamed task
     * is named as CanStart names it. A name the project lacks is kept, for the start to refuse.
     */
    static String key(
            final ProjectReader projectReader, final Path projectFile, final String repository) {
        if (repository.isEmpty()) {
            return repository;
        }
        try {
            return org.fuin.porelo.app.model.GateSupport.repository(
                            projectReader.read(projectFile), repository)
                    .name();
        } catch (final RuntimeException ex) {
            return repository;
        }
    }

    /**
     * Returns the project file of the project a call names. A name, not a path: where the file
     * comes from is the machine's answer, and it prefers the one it verified.
     *
     * @param name The project's name, "" when the call named none.
     * @param context The machine.
     * @return The file.
     * @throws ContractException {@code ProjectRequired} for no name, {@code Failed} for a project
     *     this machine does not have.
     */
    static Path projectFile(final String name, final PoreloContext context) {
        if (name.isEmpty()) {
            throw new ProjectRequired();
        }
        try {
            return ProjectSource.require(context, name);
        } catch (final ProjectException ex) {
            throw new Failed(String.valueOf(ex.getMessage()));
        }
    }

    /** A text a start gives, or {@code null} when it gave none or an empty one. */
    static @Nullable String orNull(final @Nullable String value) {
        return value == null || value.isEmpty() ? null : value;
    }

    /** A flag a start gives, false unless it gave true. */
    static boolean on(final @Nullable Boolean flag) {
        return Boolean.TRUE.equals(flag);
    }
}
