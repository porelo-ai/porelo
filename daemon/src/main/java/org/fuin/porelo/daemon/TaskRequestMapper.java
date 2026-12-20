package org.fuin.porelo.daemon;

import static org.fuin.porelo.daemon.PoreloDaemon.projectFile;

import java.nio.file.Path;
import java.util.Objects;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.task.LaunchRequest;
import org.fuin.porelo.app.task.StartAsks;
import org.fuin.porelo.app.task.StartRequest;
import org.fuin.porelo.app.task.TaskLaunch;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.jspecify.annotations.Nullable;

/**
 * Turns what a start asks into the request a task launch takes, and refuses the combinations the
 * launch must never see.
 */
final class TaskRequestMapper {

    private TaskRequestMapper() {}

    /**
     * Returns the name an unnamed start gets and the note that says its first choice was held.
     *
     * @param asked What the start asks.
     * @param context The machine.
     * @return The name and its note, or {@code null} when the start names its task or has no
     *     repository to name one after.
     */
    static org.fuin.porelo.app.task.TaskNames.@Nullable Chosen unnamed(
            StartAsks asked, PoreloContext context) {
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
            return org.fuin.porelo.app.task.TaskNames.choose(
                    context, asked.projectNamed(), TaskLaunch.ALL_REPOSITORIES_TASK);
        }
        return repository.isEmpty()
                ? null
                : org.fuin.porelo.app.task.TaskNames.choose(
                        context, asked.projectNamed(), repository);
    }

    /**
     * Returns the request a start makes, naming an unnamed one as the start would.
     *
     * @param asked What the start asks.
     * @param context The machine.
     * @param caller Who asks.
     * @return The request.
     */
    static LaunchRequest request(
            StartRequest asked, PoreloContext context, org.fuin.porelo.wire.varlink.Caller caller) {
        return request(asked, context, unnamed(asked, context), caller);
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
     * @throws org.fuin.porelo.app.base.BadRequest Naming a field the launch cannot take.
     */
    static LaunchRequest request(
            StartRequest asked,
            PoreloContext context,
            org.fuin.porelo.app.task.TaskNames.@Nullable Chosen unnamed,
            org.fuin.porelo.wire.varlink.Caller caller) {
        final @Nullable String parent =
                caller instanceof org.fuin.porelo.wire.varlink.Caller.Task own ? own.task() : null;
        final String task = asked.named();
        final Path projectFile = projectFile(asked.projectNamed(), context);
        final String repository = repositoryKey(context.projectReader(), projectFile, asked);
        final @Nullable String prompt = asked.promptGiven();
        return LaunchRequest.builder()
                .task(taskName(asked, unnamed))
                // A name, resolved here rather than taken as a path. The machine prefers the file
                // it verified; a client has no filesystem here to point at one.
                .projectFile(projectFile)
                .agentName(orNull(asked.agent()))
                .providerName(orNull(asked.provider()))
                .credentialType(orNull(asked.credentialType()))
                .tokenHours(Objects.requireNonNullElse(asked.tokenHoursAsked(), 8))
                .upstream(orNull(asked.upstreamAddress()))
                .noGate(on(asked.noGate()))
                .dryRun(on(asked.dryRun()))
                .clearance(
                        orNull(asked.clearance()) == null
                                ? "prompt"
                                : Objects.requireNonNull(asked.clearance()))
                // Inverted: the contract asks whether to REMOVE, and the request records whether to
                // keep. The default flipped with the verb - what a caller reaches for first used to
                // destroy what it had just made.
                .keep(!on(asked.rm()))
                // The same vocabulary the CLI uses, taken from the caller rather than guessed at: a
                // task started over the socket is as much a shell, a session or an unattended run
                // as one started at the machine, and it has to say which afterwards.
                .mode(
                        Objects.requireNonNullElse(
                                asked.mode(),
                                prompt == null
                                        ? org.fuin.porelo.wire.TaskMode.SHELL
                                        : org.fuin.porelo.wire.TaskMode.UNATTENDED))
                .prompt(prompt)
                .model(orNull(asked.model()))
                .maxTurns(asked.maxTurnsAsked())
                .minutes(
                        !asked.minutesGiven() && parent == null
                                ? org.fuin.porelo.app.task.StartMinutes.defaultFor(projectFile)
                                : asked.minutesAsked())
                // Not defaulted here. A project is a unit of work over one or more repositories,
                // and a client that does not say which one the task is for gets the same refusal
                // the CLI gives, naming what there is to choose from.
                .repository(repository)
                .credentials(asked.credentialsGiven())
                .parameters(asked.values())
                .branch(asked.branchAsked())
                // Absent leaves it to the project file, as at the command line.
                .subagents(asked.subagentsAsked())
                .fromLanded(asked.fromLandedAsked())
                .goesOnIn(asked.goesOnInAsked())
                .base(org.fuin.porelo.app.model.TaskBase.named(orNull(asked.from())))
                // The task whose MCP socket the call came over, never a field of the call.
                .parent(parent)
                // The caller's own word only: a name the MCP endpoint settled for it is none.
                .named(task.isEmpty() || asked.unnamed() ? null : task)
                .shortName(asked.shortGiven())
                .allRepositories(asked.everyRepository())
                // Refused by the launch with exitCode 64 when it is no file's name.
                .result(asked.resultName())
                .readOnly(on(asked.readOnly()))
                // Refused by the launch with exitCode 64 past its bounds, as the name above.
                .given(asked.givenFiles())
                // Absent screens: the files are screened unless the call says false.
                .screenGiven(!Boolean.FALSE.equals(asked.screenGiven()))
                // Refused by the launch with exitCode 64 when the agent does not list it.
                .effort(asked.effortAsked())
                .stopOnExit(on(asked.stopOnExit()))
                .endWithAgent(on(asked.endWithAgent()))
                .sources(asked.chosenSources())
                .checkout(asked.newCheckout())
                // Its name is judged before, with the start's other wrong use.
                .conversation(asked.conversation())
                .build();
    }

    /**
     * Returns the name a start's task runs under, as Start and CanStart both name it.
     *
     * @param asked What the call asks.
     * @param unnamed What {@link #unnamed} chose for it, or {@code null}.
     * @return The name given, else the one chosen, else {@code shell}.
     */
    static String taskName(
            StartAsks asked, org.fuin.porelo.app.task.TaskNames.@Nullable Chosen unnamed) {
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

    /** A text a start gives, or {@code null} when it gave none or an empty one. */
    static @Nullable String orNull(final @Nullable String value) {
        return value == null || value.isEmpty() ? null : value;
    }

    /** A flag a start gives, false unless it gave true. */
    static boolean on(final @Nullable Boolean flag) {
        return Boolean.TRUE.equals(flag);
    }
}
