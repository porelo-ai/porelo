package org.fuin.porelo.runtime;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.runtime.container.ContainerState;
import org.fuin.porelo.runtime.container.IdentityState;
import org.fuin.porelo.runtime.container.TaskContainers;
import org.fuin.porelo.wire.Sidecar;
import org.jspecify.annotations.Nullable;

/** The task containers as podman lists them, built from the same settings as its {@link Podman}. */
final class PodmanContainers implements TaskContainers {

    private final PodmanSettings settings;

    private final Podman podman;

    /**
     * Constructor with the settings of the runtime it lists for.
     *
     * @param settings The runtime's settings.
     */
    PodmanContainers(final PodmanSettings settings) {
        this.settings = settings;
        this.podman = new Podman(settings);
    }

    /**
     * Creates a container without starting it.
     *
     * @param specification What to create.
     * @return Container id.
     */
    @Override
    public String create(ContainerDescription specification) {
        final List<String> arguments = new ArrayList<>(List.of("create"));
        arguments.addAll(PodmanArguments.create(specification));
        // The arguments name the variables; the values travel in this process's environment, where
        // they are not world-readable. The two halves come from the same object so neither can be
        // sent without the other.
        return settings.runner()
                .runOrFail(
                        settings.podman(arguments.toArray(String[]::new))
                                .withEnvironment(specification.environment()))
                .trimmedOutput();
    }

    /**
     * Starts a created container.
     *
     * <p>This is where {@link LoopbackMapping} has to be applied - podman builds the pasta command
     * line here and nowhere else - and it is applied to every start rather than to the one in
     * {@code task start}, so that a task started again later comes up with the same networking as
     * one that never stopped. A gate the container cannot reach only shows up as a push that hangs.
     *
     * @param container Container name or id.
     */
    @Override
    public void start(String container) {
        // In a scope of its own: 'podman start' leaves the container's monitor (conmon), its
        // network and whatever the hooks start in the caller's control group, and a monitor that
        // dies takes the container with it - measured, when the caller was the daemon and the
        // daemon was stopped.
        final Command start =
                withNetworkConfiguration(settings.podman("start", settings.target(container)));
        settings.runner()
                .runOrFail(
                        new Command(
                                org.fuin.porelo.core.process.Scope.around(
                                        "porelo " + container, start.arguments()),
                                start.workingDirectory(),
                                start.environment(),
                                start.input()));
    }

    /**
     * Returns the command with Porelo's own network configuration in its environment, writing that
     * configuration first.
     *
     * <p>Written on every start rather than once at setup: the file belongs to this build of
     * Porelo, and an operator who upgraded would otherwise keep whatever the older one left behind.
     *
     * @param command Command to run.
     * @return The command, unchanged when there is no configuration to apply.
     */
    private Command withNetworkConfiguration(Command command) {
        final java.nio.file.Path networkConfiguration = settings.networkConfiguration();
        if (networkConfiguration == null) {
            return command;
        }
        LoopbackMapping.write(networkConfiguration);
        return new Command(
                command.arguments(),
                command.workingDirectory(),
                Map.of(LoopbackMapping.VARIABLE, networkConfiguration.toString()),
                command.input());
    }

    /**
     * Stops a container without removing it.
     *
     * <p>A stopped container keeps its filesystem, so the task's workspace and everything the agent
     * did in it survive and can be resumed. Removing it is a separate decision.
     *
     * @param container Container name or id.
     * @return Whether podman said it stopped; a stop it refused leaves the container as it was.
     */
    @Override
    public boolean stop(String container) {
        return settings.runner()
                .run(
                        settings.podman(
                                "stop",
                                "--time",
                                String.valueOf(Podman.stopGrace(settings.limits().get())),
                                settings.target(container)))
                .successful();
    }

    /**
     * Stops a container, then removes it. Neither step fails the caller: this runs on the way out,
     * where a container that is already gone is the desired state, not a problem.
     *
     * @param container Container name or id.
     * @return Why the runtime refused the removal, or {@code null} when it removed the container or
     *     found none.
     */
    @Override
    public @Nullable String remove(String container) {
        final String id = settings.target(container);
        settings.runner()
                .run(
                        settings.podman(
                                "stop",
                                "--time",
                                String.valueOf(Podman.stopGrace(settings.limits().get())),
                                id));
        return forceRemove(id);
    }

    /**
     * Removes a container, running or not, without stopping it first.
     *
     * <p>The stop's own cleanup of the container can still run beside a removal, which then loses
     * the race; asked again once that cleanup is over, the runtime removes it.
     *
     * @param container Container name or id.
     * @return Why the runtime refused, in Porelo's words, or {@code null} when it removed the
     *     container or found none.
     */
    @Override
    public @Nullable String forceRemove(String container) {
        final CommandResult result =
                settings.runner().run(settings.podman("rm", "--force", settings.target(container)));
        if (result.successful() || result.standardError().contains("no such container")) {
            return null;
        }
        return refusal(result);
    }

    /**
     * The runtime's reasons a removal can be refused for, in its own fixed wording, so a refusal
     * names one of them without repeating a line the runtime printed, which may hold anything.
     */
    private static final List<String> REMOVAL_REFUSALS =
            List.of(
                    "container state improper",
                    "dependent containers",
                    "is being removed",
                    "is locked",
                    "is in use",
                    "device or resource busy");

    /** Says a refused removal in Porelo's own words: the exit code and a known reason. */
    private static String refusal(CommandResult result) {
        final String said = result.standardError();
        return "the runtime refused its removal, exit "
                + result.exitCode()
                + REMOVAL_REFUSALS.stream()
                        .filter(said::contains)
                        .findFirst()
                        .map(reason -> ": " + reason)
                        .orElse("");
    }

    @Override
    public boolean running(final String container) {
        try {
            return podman.pidOf(container).isPresent();
        } catch (final NotATaskException ex) {
            // A task name Porelo has no record of runs nothing of Porelo's.
            return false;
        }
    }

    /**
     * Returns the id of a container, or empty only for confirmed absence or a task without a
     * record.
     *
     * @param container Container name.
     * @return Container id, or empty for confirmed absence or a task name without a record.
     * @throws RuntimeUnreachable If the runtime cannot be asked or its answer gives no id.
     */
    @Override
    public Optional<String> idOf(String container) {
        final String target;
        try {
            target = settings.target(container);
        } catch (final NotATaskException ex) {
            // A task Porelo has no record of does not exist as one: thrown, it replaced the refusal
            // of a start that made nothing and asked here while cleaning up.
            return Optional.empty();
        }
        final CommandResult result;
        try {
            result =
                    settings.runner()
                            .run(
                                    settings.podman(
                                            "container", "inspect", "--format", "{{.Id}}", target));
        } catch (final CommandException ex) {
            throw new RuntimeUnreachable(
                    "Cannot inspect "
                            + container
                            + ": "
                            + ex.getMessage()
                            + (ex.standardError().isBlank()
                                    ? ""
                                    : ": " + ex.standardError().strip()),
                    ex);
        }
        if (!result.successful()) {
            if (result.standardError().contains("no such container")) {
                return Optional.empty();
            }
            final CommandException failure = new CommandException(result.command(), result);
            throw new RuntimeUnreachable(
                    "Cannot inspect " + container + ": " + failure.getMessage(), failure);
        }
        if (result.trimmedOutput().isEmpty()) {
            throw new RuntimeUnreachable("Runtime returned no container id for " + container);
        }
        return Optional.of(result.trimmedOutput());
    }

    /**
     * Inspects the captured container id directly, independently of its current name.
     *
     * @param id The recorded container id.
     * @return Absence or a terminal state only when positively confirmed.
     */
    @Override
    public ContainerState stateOf(String id) {
        final CommandResult result;
        try {
            result =
                    settings.runner()
                            .run(
                                    settings.podman(
                                            "container",
                                            "inspect",
                                            "--format",
                                            "{{.State.Status}}",
                                            id));
        } catch (org.fuin.porelo.core.process.CommandException ex) {
            return ContainerState.UNCONFIRMED;
        }
        if (!result.successful()) {
            return result.standardError().contains("no such container")
                    ? ContainerState.ABSENT
                    : ContainerState.UNCONFIRMED;
        }
        return classifyState(result.trimmedOutput());
    }

    /**
     * Lists all identities in runtime order, failing if the inventory cannot be read.
     *
     * @return Full ids and states from one query.
     */
    @Override
    public List<IdentityState> containerStates() {
        // State is the state word; Status is a display phrase such as "Up 4 minutes".
        return settings.listing(
                        settings.podman(
                                "ps", "--all", "--no-trunc", "--format", "{{.ID}}\t{{.State}}"))
                .standardOutput()
                .lines()
                .filter(line -> !line.isBlank())
                .map(
                        line -> {
                            final String[] fields = line.split("\t", -1);
                            if (fields.length != 2 || fields[0].isBlank()) {
                                throw new IllegalStateException(
                                        "invalid container identity inventory");
                            }
                            return new IdentityState(fields[0], classifyState(fields[1]));
                        })
                .toList();
    }

    private static ContainerState classifyState(String state) {
        return switch (state) {
            case "exited", "stopped", "created" -> ContainerState.TERMINAL;
            default -> ContainerState.UNCONFIRMED;
        };
    }

    /**
     * Lists the names of all containers Porelo created.
     *
     * @return Container names, running or not.
     */
    @Override
    public List<String> poreloContainers() {
        return settings.listing(settings.podman("ps", "--all", "--format", "{{.Names}}"))
                .standardOutput()
                .lines()
                .map(String::strip)
                .filter(name -> !name.isEmpty())
                .filter(ContainerName::isPorelo)
                .toList();
    }

    /**
     * Lists the login containers on this machine, running or not, each with the value of one label.
     *
     * @param label The label naming whose login it is.
     * @return Each login container's name with that label's value, "" where it carries none.
     */
    @Override
    public java.util.Map<String, String> loginContainers(final String label) {
        // A tab, and the label asked for by name: 'index' answers "" for a container without it.
        final java.util.Map<String, String> logins = new java.util.LinkedHashMap<>();
        settings.listing(
                        settings.podman(
                                "ps",
                                "--all",
                                "--format",
                                "{{.Names}}\t{{index .Labels \"" + label + "\"}}"))
                .standardOutput()
                .lines()
                .map(line -> line.split("\t", 2))
                .filter(parts -> ContainerName.isLogin(parts[0].strip()))
                .forEach(
                        parts ->
                                logins.put(
                                        parts[0].strip(),
                                        parts.length > 1 ? parts[1].strip() : ""));
        return logins;
    }

    /**
     * Lists Porelo's containers with the state the runtime reports for each.
     *
     * @return Summaries, running or not, in the runtime's own order.
     */
    @Override
    public List<ContainerSummary> poreloTasks() {
        return taskCandidates().stream().filter(settings::recognized).toList();
    }

    /** Unverified task-shaped containers, including ones whose recorded id no longer matches. */
    @Override
    public List<ContainerSummary> taskCandidates() {
        // A tab rather than a space: the state is a phrase ("Up 4 minutes"), so anything the state
        // itself can contain cannot be the separator. Each label asked for by name. '{{.Labels}}'
        // renders Go's own map formatting - 'map[a:b c:d]', space separated, colon separated - not
        // the 'k=v,k=v' this first assumed. Measured against podman 5.7.0 after every task listed
        // no project: the parser and the test agreed with each other and with nothing else. 'index'
        // answers the one value, and empty when the container carries no such label, so there is no
        // format to get wrong.
        return settings.listing(
                        settings.podman(
                                "ps",
                                "--all",
                                "--no-trunc",
                                "--format",
                                "{{.Names}}\t{{.Status}}\t{{.StartedAt}}\t{{.ExitedAt}}"
                                        + "\t{{index .Labels \""
                                        + Sidecar.PROJECT_LABEL
                                        + "\"}}"
                                        + "\t{{index .Labels \""
                                        + Sidecar.CLASS_LABEL
                                        + "\"}}"
                                        + "\t{{index .Labels \""
                                        + Sidecar.REPOSITORY_LABEL
                                        + "\"}}"
                                        + "\t{{index .Labels \""
                                        + Sidecar.COMMIT_LABEL
                                        + "\"}}\t{{.ID}}\t{{index .Labels \""
                                        + Sidecar.TASK_LABEL
                                        + "\"}}"))
                .standardOutput()
                .lines()
                .map(String::stripLeading)
                .filter(line -> !line.isEmpty())
                .map(line -> line.split("\t", -1))
                .filter(parts -> ContainerName.isTask(parts[0]))
                .map(
                        parts ->
                                new ContainerSummary(
                                        parts[0],
                                        parts.length > 1 ? parts[1] : "",
                                        since(parts),
                                        label(parts, 4),
                                        label(parts, 5),
                                        label(parts, 6),
                                        label(parts, 7),
                                        label(parts, 9),
                                        label(parts, 8)))
                .toList();
    }

    /**
     * Returns one label from a {@code ps} line, or {@code null} when it carries none.
     *
     * <p>The field is the label's value, because the format asked for it by name rather than for
     * the whole map. Empty means the container has no such label - a container created before
     * Porelo wrote them, which the sidecar still answers for.
     *
     * @param parts The ps line, split.
     * @param field Which field the label was asked for in.
     * @return The value, or {@code null}.
     */
    @org.jspecify.annotations.Nullable
    private static String label(String[] parts, int field) {
        if (parts.length <= field) {
            return null;
        }
        final String value = parts[field].strip();
        return value.isEmpty() ? null : value;
    }

    /**
     * Returns when the container's current state began, as an instant.
     *
     * <p>The state that matters is the current one: a running container has been up since it
     * started, a stopped one has been down since it exited. Both come from {@code ps} rather than
     * from an inspect per task, which would be one call per row of a list an interface redraws.
     *
     * <p><strong>Both fields can be nonsense.</strong> A container that was created and never
     * started answers {@code -62135596800} - Go's zero time, the year 1 - and podman renders it as
     * "Exited (0) 292 years ago". Measured on a machine with one such container left over from a
     * failed start. Anything at or below zero is treated as "the runtime did not say".
     *
     * @param parts The ps line, split.
     * @return ISO-8601 instant, or empty.
     */
    private static String since(String[] parts) {
        final boolean up = parts.length > 1 && parts[1].startsWith("Up");
        final int field = up ? 2 : 3;
        if (parts.length <= field) {
            return "";
        }
        try {
            final long seconds = Long.parseLong(parts[field].strip());
            return seconds <= 0 ? "" : java.time.Instant.ofEpochSecond(seconds).toString();
        } catch (NumberFormatException ex) {
            return "";
        }
    }
}
