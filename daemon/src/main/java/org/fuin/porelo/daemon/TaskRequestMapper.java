package org.fuin.porelo.daemon;

import static org.fuin.porelo.daemon.PoreloDaemon.projectFile;
import static org.fuin.porelo.daemon.VarlinkParameters.address;
import static org.fuin.porelo.daemon.VarlinkParameters.credentials;
import static org.fuin.porelo.daemon.VarlinkParameters.effort;
import static org.fuin.porelo.daemon.VarlinkParameters.empty;
import static org.fuin.porelo.daemon.VarlinkParameters.flag;
import static org.fuin.porelo.daemon.VarlinkParameters.givenFiles;
import static org.fuin.porelo.daemon.VarlinkParameters.minutes;
import static org.fuin.porelo.daemon.VarlinkParameters.resultName;
import static org.fuin.porelo.daemon.VarlinkParameters.shortName;
import static org.fuin.porelo.daemon.VarlinkParameters.subagents;
import static org.fuin.porelo.daemon.VarlinkParameters.text;
import static org.fuin.porelo.daemon.VarlinkParameters.values;

import java.nio.file.Path;
import java.util.Map;
import java.util.Objects;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.task.LaunchRequest;
import org.fuin.porelo.app.task.TaskLaunch;
import org.jspecify.annotations.Nullable;

/**
 * Turns a start call's parameters into the request a task launch takes, and refuses the
 * combinations the launch must never see.
 */
final class TaskRequestMapper {

    private TaskRequestMapper() {}

    /**
     * Returns the name an unnamed start gets and the note that says its first choice was held.
     *
     * @param parameters The start's parameters.
     * @param context The machine.
     * @return The name and its note, or {@code null} when the start names its task or has no
     *     repository to name one after.
     */
    static org.fuin.porelo.app.model.TaskNames.@Nullable Chosen unnamed(
            Map<String, Object> parameters, PoreloContext context) {
        if (!text(parameters, "task").isEmpty()) {
            return null;
        }
        final String repository =
                key(projectFile(parameters, context), text(parameters, "repository"));
        final boolean allRepositories = flag(parameters, "allRepositories");
        if (allRepositories && repository.isEmpty()) {
            return org.fuin.porelo.app.model.TaskNames.choose(
                    context, text(parameters, "project"), TaskLaunch.ALL_REPOSITORIES_TASK);
        }
        return repository.isEmpty()
                ? null
                : org.fuin.porelo.app.model.TaskNames.choose(
                        context, text(parameters, "project"), repository);
    }

    /**
     * Returns the request a start makes, naming an unnamed one as the start would.
     *
     * @param parameters The start's parameters.
     * @param context The machine.
     * @param caller Who asks.
     * @return The request.
     */
    static LaunchRequest request(
            Map<String, Object> parameters,
            PoreloContext context,
            org.fuin.porelo.wire.varlink.Caller caller) {
        return request(parameters, context, unnamed(parameters, context), caller);
    }

    /**
     * Returns the request a start makes, named by the choice already made for it.
     *
     * @param parameters The start's parameters.
     * @param context The machine.
     * @param unnamed What {@link #unnamed} chose for this start, once, or {@code null}.
     * @param caller Who asks: a task is recorded as the started task's parent, and its start takes
     *     no default for the minutes from the project's file.
     * @return The request.
     */
    static LaunchRequest request(
            Map<String, Object> parameters,
            PoreloContext context,
            org.fuin.porelo.app.model.TaskNames.@Nullable Chosen unnamed,
            org.fuin.porelo.wire.varlink.Caller caller) {
        final @Nullable String parent =
                caller instanceof org.fuin.porelo.wire.varlink.Caller.Task own ? own.task() : null;
        final String task = text(parameters, "task");
        final Path projectFile = projectFile(parameters, context);
        final String repository = repositoryKey(projectFile, parameters);
        final boolean allRepositories = flag(parameters, "allRepositories");
        return LaunchRequest.builder()
                .task(taskName(parameters, unnamed))
                // A name, resolved here rather than taken as a path. The machine prefers the file
                // it verified; a client has no filesystem here to point at one.
                .projectFile(projectFile)
                .agentName(empty(parameters, "agent"))
                .providerName(empty(parameters, "provider"))
                .credentialType(empty(parameters, "credentialType"))
                .tokenHours(
                        Objects.requireNonNullElse(
                                org.fuin.porelo.wire.varlink.VarlinkNumbers.intParameter(
                                        parameters, "tokenHours"),
                                8))
                .upstream(
                        address(parameters, "upstream").isEmpty()
                                ? null
                                : address(parameters, "upstream"))
                .noGate(flag(parameters, "noGate"))
                .dryRun(flag(parameters, "dryRun"))
                .clearance(
                        text(parameters, "clearance").isEmpty()
                                ? "prompt"
                                : text(parameters, "clearance"))
                // Inverted: the contract asks whether to REMOVE, and the request records whether to
                // keep. The default flipped with the verb - what a caller reaches for first used to
                // destroy what it had just made.
                .keep(!flag(parameters, "rm"))
                // The same vocabulary the CLI uses, taken from the caller rather than guessed at: a
                // task started over the socket is as much a shell, a session or an unattended run
                // as one started at the machine, and it has to say which afterwards.
                .mode(
                        org.fuin.porelo.wire.TaskMode.parse(
                                text(parameters, "mode"),
                                empty(parameters, "prompt") == null
                                        ? org.fuin.porelo.wire.TaskMode.SHELL
                                        : org.fuin.porelo.wire.TaskMode.UNATTENDED))
                .prompt(empty(parameters, "prompt"))
                .model(empty(parameters, "model"))
                .maxTurns(
                        org.fuin.porelo.wire.varlink.VarlinkNumbers.intParameter(
                                parameters, "maxTurns"))
                .minutes(
                        parameters.get("minutes") == null && parent == null
                                ? org.fuin.porelo.app.task.StartMinutes.defaultFor(projectFile)
                                : minutes(parameters))
                // Not defaulted here. A project is a unit of work over one or more repositories,
                // and a client that does not say which one the task is for gets the same refusal
                // the CLI gives, naming what there is to choose from.
                .repository(repository)
                .credentials(credentials(parameters))
                .parameters(values(parameters))
                .branch(empty(parameters, "branch"))
                // Absent leaves it to the project file, as at the command line.
                .subagents(subagents(parameters))
                .base(org.fuin.porelo.app.model.TaskBase.named(empty(parameters, "from")))
                // The task whose MCP socket the call came over, never a field of the call.
                .parent(parent)
                // The caller's own word only: a name the MCP endpoint settled for it is none.
                .named(task.isEmpty() || parameters.get(UNNAMED) instanceof Own ? null : task)
                .shortName(shortName(parameters))
                .allRepositories(allRepositories)
                // Refused by the launch with exitCode 64 when it is no file's name.
                .result(resultName(parameters))
                .readOnly(flag(parameters, "readOnly"))
                // Refused by the launch with exitCode 64 past its bounds, as the name above.
                .given(givenFiles(parameters))
                // Absent screens: the files are screened unless the call says false.
                .screenGiven(!Boolean.FALSE.equals(parameters.get("screenGiven")))
                // Refused by the launch with exitCode 64 when the agent does not list it.
                .effort(effort(parameters))
                .stopOnExit(flag(parameters, "stopOnExit"))
                .endWithAgent(flag(parameters, "endWithAgent"))
                .build();
    }

    /**
     * Returns the name a start's task runs under, as Start and CanStart both name it.
     *
     * @param parameters The call's parameters.
     * @param unnamed What {@link #unnamed} chose for it, or {@code null}.
     * @return The name given, else the one chosen, else {@code shell}.
     */
    static String taskName(
            Map<String, Object> parameters,
            org.fuin.porelo.app.model.TaskNames.@Nullable Chosen unnamed) {
        final String task = text(parameters, "task");
        // Unnamed: after its repository, or after reading them all, as at the command line.
        return !task.isEmpty() ? task : unnamed == null ? "shell" : unnamed.name();
    }

    /**
     * Returns the repository a start names, by its key, as Start and CanStart both read it.
     *
     * @param projectFile The start's project file.
     * @param parameters The call's parameters.
     * @return The key, or {@code null} when the start names none.
     */
    static @Nullable String repositoryKey(Path projectFile, Map<String, Object> parameters) {
        final String repository = key(projectFile, text(parameters, "repository"));
        return repository.isEmpty() ? null : repository;
    }

    /**
     * The parameter the MCP endpoint adds to a start whose name it settled. No varlink identifier
     * and not in the contract; a caller that sent it would only lose its own name from the row.
     */
    static final String UNNAMED = ".unnamed";

    /**
     * A value Porelo itself put under a key beginning with a dot; a caller's JSON never makes one.
     *
     * @param value What Porelo put there.
     */
    record Own(Object value) {}

    /** The line a start without a name carries when its first name was held; never a caller's. */
    static final String NAME_NOTE = ".nameNote";

    /**
     * Returns the key of the repository a start names, by key or by full name, so an unnamed task
     * is named as CanStart names it. A name the project lacks is kept, for the start to refuse.
     */
    static String key(final Path projectFile, final String repository) {
        if (repository.isEmpty()) {
            return repository;
        }
        try {
            return org.fuin.porelo.app.model.GateSupport.repository(
                            org.fuin.porelo.core.project.ProjectReader.read(projectFile),
                            repository)
                    .name();
        } catch (final RuntimeException ex) {
            return repository;
        }
    }

    /**
     * Returns why a Start without an agent is wrong use, in the words the command line says it
     * with, or {@code null} when it is none: such a start names nothing only an agent or a right
     * uses, and its mode is SHELL or none.
     *
     * @param parameters The call's parameters.
     * @return The refusal, or {@code null}.
     */
    static @Nullable String noAgentRefused(Map<String, Object> parameters) {
        final Object given = parameters.get("noAgent");
        if (given != null && !(given instanceof Boolean)) {
            return "noAgent takes true or false";
        }
        if (!Boolean.TRUE.equals(given)) {
            return null;
        }
        final java.util.List<String> named = new java.util.ArrayList<>();
        for (final String each :
                java.util.List.of(
                        "agent",
                        "provider",
                        "credentialType",
                        "prompt",
                        "model",
                        "effort",
                        "subagents",
                        "credentials",
                        "waitForSignIn",
                        "maxTurns",
                        "result",
                        "tokenHours")) {
            final Object value = parameters.get(each);
            if (value != null
                    && !Boolean.FALSE.equals(value)
                    && !(value instanceof Map<?, ?> map && map.isEmpty())) {
                named.add(each);
            }
        }
        if (Boolean.TRUE.equals(parameters.get("endWithAgent"))) {
            named.add("endWithAgent");
        }
        if (parameters.get("rights") instanceof java.util.List<?> rights && !rights.isEmpty()) {
            named.add("rights");
        }
        final Object mode = parameters.get("mode");
        if (mode != null && !"SHELL".equals(mode)) {
            named.add("mode " + mode);
        }
        return named.isEmpty()
                ? null
                : "noAgent starts no agent and holds no right, so it takes no "
                        + String.join(", ", named);
    }

    /**
     * Says why a start's number of subagents is refused, as the command line refuses it.
     *
     * @param parameters The call's parameters.
     * @return The refusal, or {@code null} when none was given or it is a whole number from 0 up.
     */
    static @Nullable String subagentsRefused(Map<String, Object> parameters) {
        final Object given = parameters.get("subagents");
        if (given == null || org.fuin.porelo.agent.api.SubagentLimit.wholeNumber(given) != null) {
            return null;
        }
        // Read as a lower whole number, or dropped for the project file's, it would bound the agent
        // to something nobody asked for.
        return "subagents takes a whole number from 0 to "
                + org.fuin.porelo.agent.api.SubagentLimit.MOST
                + ", not "
                + (given instanceof String text ? "'" + text + "'" : given);
    }

    /**
     * Says why a start's time limit is refused, in the words the command line refuses it with.
     *
     * @param parameters The call's parameters.
     * @return The refusal, or {@code null} when none was given or it is a whole number from 1 up.
     */
    static @Nullable String minutesRefused(Map<String, Object> parameters) {
        final Object given = parameters.get("minutes");
        if (given == null) {
            return null;
        }
        // Clamped, cut to a whole number or dropped for the default, it bounded the run to
        // something nobody asked for; zero or less ended it before it began.
        final String refused = org.fuin.porelo.app.model.RunLimit.refusal(given);
        return refused == null ? null : "minutes " + refused;
    }
}
