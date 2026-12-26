package org.fuin.porelo.runtime;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.project.ContainerName;
import org.fuin.porelo.core.project.TaskRuntime;
import org.fuin.porelo.runtime.container.ContainerState;
import org.fuin.porelo.runtime.container.IdentityState;
import org.fuin.porelo.runtime.container.RunAnswer;
import org.fuin.porelo.runtime.container.RunMark;
import org.fuin.porelo.runtime.container.TaskContainers;
import org.fuin.porelo.runtime.container.TaskPid;
import org.fuin.porelo.wire.Sidecar;
import org.jspecify.annotations.Nullable;

/** The task containers as podman lists them, built from the same settings as its {@link Podman}. */
final class PodmanContainers implements TaskContainers {

    private final PodmanSettings settings;

    /**
     * Constructor with the settings of the runtime it lists for.
     *
     * @param settings The runtime's settings.
     */
    PodmanContainers(final PodmanSettings settings) {
        this.settings = settings;
    }

    /**
     * Creates a container without starting it.
     *
     * @param specification What to create.
     * @return Container id.
     */
    @Override
    public String create(ContainerDescription specification) {
        final List<String> arguments = new ArrayList<>();
        if (specification.runtime() == TaskRuntime.GVISOR) {
            arguments.addAll(GvisorContainer.OPTIONS);
        }
        arguments.add("create");
        arguments.addAll(PodmanArguments.create(specification));
        // The arguments name the variables; the values travel in this process's environment, where
        // they are not world-readable. The two halves come from the same object so neither can be
        // sent without the other.
        final String id =
                settings.runner()
                        .runOrFail(
                                settings.podman(arguments.toArray(String[]::new))
                                        .withEnvironment(specification.environment()))
                        .trimmedOutput();
        if (specification.runtime() == TaskRuntime.GVISOR) {
            madeForGvisor(id);
        }
        return id;
    }

    /**
     * Takes a new container away again that podman made for another program than gVisor: its
     * settings can name one for an image's platform, which goes before the one it is told.
     */
    private void madeForGvisor(final String id) {
        boolean made = false;
        try {
            made = GvisorContainer.recorded(settings, id).isPresent();
        } finally {
            if (!made) {
                settings.runner().run(settings.podman("rm", "--force", id));
            }
        }
        if (!made) {
            throw new ContainerException(
                    "podman made the container for another runtime than gVisor, so it was removed:"
                            + " look for platform_to_oci_runtime in this account's containers.conf");
        }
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
        final String target = settings.target(container);
        final Command start = withNetworkConfiguration(settings.podman("start", target));
        final GvisorContainer.Seen seen = GvisorContainer.seen(settings, target);
        final Optional<GvisorContainer.Recorded> gvisor =
                seen.gvisor() ? Optional.of(seen.recorded()) : Optional.empty();
        SharedSlice.of(seen).ifPresent(slice -> slice.bound(settings));
        if (gvisor.isPresent()) {
            final Command bounded =
                    GvisorContainer.bounded(settings, container, gvisor.get(), start);
            try {
                settings.runner().runOrFail(bounded);
            } catch (final CommandException ex) {
                if (!gvisor.get().running()) {
                    final String left = GvisorContainer.ended(settings, gvisor.get());
                    if (left != null) {
                        ex.addSuppressed(new ContainerException(left));
                    }
                }
                throw ex;
            }
            return;
        }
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
        final String target = settings.target(container);
        final Optional<GvisorContainer.Seen> seen = seenBefore(target);
        final CommandResult result =
                settings.runner().run(settings.podman("rm", "--force", target));
        if (result.successful() || result.standardError().contains("no such container")) {
            return seen.map(this::forgotten).orElse(null);
        }
        return refusal(result);
    }

    /** Takes away what stood around a container that is gone; says what is left of it. */
    private @Nullable String forgotten(final GvisorContainer.Seen seen) {
        return seen.gvisor()
                ? GvisorContainer.forget(settings, seen.recorded())
                : SharedSlice.of(seen).map(slice -> slice.forget(settings)).orElse(null);
    }

    /** What podman said of a container; empty too when it cannot be read any more. */
    private Optional<GvisorContainer.Seen> seenBefore(final String target) {
        try {
            final GvisorContainer.Seen seen = GvisorContainer.seen(settings, target);
            if (seen.gvisor()) {
                seen.recorded();
            }
            return Optional.of(seen);
        } catch (final CommandException | ContainerException ex) {
            // The removal goes on, and podman says itself what it could not remove.
            return Optional.empty();
        }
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

    /**
     * Reads the mark of a container's run: its live id and process id, when that process started as
     * the host's process table says, and the id and process id asked again, so neither a process id
     * reused nor a container made again under the same name between the two reads yields a mark.
     * The container is asked by the id Porelo recorded for a task, by its name otherwise, and the
     * mark holds the live id either way.
     *
     * @param container Container name.
     * @return The mark, or empty when it does not run, does not exist or is a task without a
     *     record.
     */
    @Override
    public Optional<RunMark> markOf(final String container) {
        final String target;
        try {
            target = settings.target(container);
        } catch (final NotATaskException ex) {
            // A task name Porelo has no record of runs nothing of Porelo's.
            return Optional.empty();
        }
        final Optional<Run> first = runOf(target);
        if (first.isEmpty() || first.get().pid() <= 0) {
            return Optional.empty();
        }
        final Optional<Long> started = settings.starts().apply(first.get().pid());
        if (!runOf(target).equals(first)) {
            throw new RuntimeUnreachable("The run of " + container + " changed while it was read");
        }
        if (started.isEmpty()) {
            throw new RuntimeUnreachable(
                    "When the process of " + container + " started cannot be read");
        }
        return Optional.of(
                new RunMark(
                        first.get().id()
                                + MARK_SEPARATOR
                                + first.get().pid()
                                + MARK_SEPARATOR
                                + started.get()));
    }

    /**
     * Asks whether the run a mark names goes on: the container of the id it holds still exists,
     * still has the process it had, and that process started when it did then.
     *
     * @param mark A mark {@link #markOf} gave.
     * @return The answer; unanswered for a mark of another runtime, a failed call or a timeout.
     */
    @Override
    public RunAnswer ask(final RunMark mark) {
        final Optional<TaskPid> process = processOf(mark);
        if (process.isEmpty()) {
            return RunAnswer.UNANSWERED;
        }
        final String id = mark.value().substring(0, mark.value().indexOf(MARK_SEPARATOR));
        final Optional<Run> now;
        try {
            now = runOf(id);
        } catch (final RuntimeUnreachable ex) {
            return RunAnswer.UNANSWERED;
        }
        if (now.isEmpty() || !now.get().equals(new Run(id, process.get().pid()))) {
            // Gone, stopped, or started again as another run with another process.
            return RunAnswer.ENDED;
        }
        return settings.starts()
                .apply(process.get().pid())
                .map(start -> start == process.get().started() ? RunAnswer.RUNS : RunAnswer.ENDED)
                .orElse(RunAnswer.UNANSWERED);
    }

    /**
     * Reads the init process a mark of this runtime names, from the mark alone.
     *
     * @param mark A mark {@link #markOf} gave.
     * @return The process, or empty for a mark of another form.
     */
    static Optional<TaskPid> processOf(final RunMark mark) {
        final String[] parts = mark.value().split(MARK_SEPARATOR, -1);
        if (parts.length != 3 || parts[0].isEmpty()) {
            return Optional.empty();
        }
        try {
            return Optional.of(new TaskPid(Long.parseLong(parts[1]), Long.parseLong(parts[2])));
        } catch (final NumberFormatException ex) {
            return Optional.empty();
        }
    }

    /** Separates the parts of a mark; no container name, id or number holds it. */
    private static final String MARK_SEPARATOR = "/";

    /**
     * A container as one question about its run found it.
     *
     * @param id Its live id.
     * @param pid Its init process's id, zero when it does not run.
     */
    private record Run(String id, long pid) {}

    /**
     * Asks the live id and process id of a container in one question, within the question's limit.
     *
     * @param target The container, by an id or by its name.
     * @return Its id and process id, the latter zero when it does not run; empty when it does not
     *     exist.
     * @throws RuntimeUnreachable If the runtime cannot be asked, fails or does not answer in time.
     */
    private Optional<Run> runOf(final String target) {
        final CommandResult result;
        try {
            result =
                    settings.runner()
                            .run(
                                    settings.podman(
                                                    "container",
                                                    "inspect",
                                                    "--format",
                                                    "{{.State.Pid}} {{.ID}}",
                                                    target)
                                            .withTimeout(
                                                    settings.limits()
                                                            .get()
                                                            .machines(QUESTION_LIMIT)));
        } catch (final CommandException ex) {
            throw new RuntimeUnreachable(
                    "Cannot ask whether " + target + " runs: " + ex.getMessage(), ex);
        }
        if (!result.successful()) {
            // The same words idOf tells absence by: any other failure is no answer.
            if (result.standardError().contains("no such container")) {
                return Optional.empty();
            }
            final CommandException failure = new CommandException(result.command(), result);
            throw new RuntimeUnreachable(
                    "Cannot ask whether " + target + " runs: " + failure.getMessage(), failure);
        }
        final String[] words = result.trimmedOutput().split(" ", -1);
        try {
            if (words.length == 2 && !words[1].isEmpty()) {
                return Optional.of(new Run(words[1], Long.parseLong(words[0])));
            }
        } catch (final NumberFormatException ex) {
            // Said below, as any other answer that names no process and no id.
        }
        throw new RuntimeUnreachable("The runtime named no process and id for " + target);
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
     * Returns the image a container was created from, as name and id.
     *
     * <p>Both are needed to tell an operator that a task is running something older than the
     * project's current image: the name is what was asked for, and the id is what it actually
     * resolved to when the container was made.
     *
     * @param container Container name or id.
     * @return {@code name} and {@code id}, or empty if the container is unknown.
     */
    @Override
    public Optional<String[]> imageOf(final String container) {
        final CommandResult result =
                settings.runner()
                        .run(
                                settings.podman(
                                        "container",
                                        "inspect",
                                        "--format",
                                        "{{.ImageName}}\t{{.Image}}",
                                        settings.target(container)));
        if (!result.successful()) {
            return Optional.empty();
        }
        final String[] parts = result.trimmedOutput().split("\t", 2);
        return parts.length == 2 && !parts[0].isBlank() ? Optional.of(parts) : Optional.empty();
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

    @Override
    public List<ContainerSummary> poreloTasksSoon() {
        return listed(taskListing().withTimeout(settings.limits().get().machines(QUESTION_LIMIT)))
                .stream()
                .filter(settings::recognized)
                .toList();
    }

    /** Unverified task-shaped containers, including ones whose recorded id no longer matches. */
    @Override
    public List<ContainerSummary> taskCandidates() {
        return listed(taskListing());
    }

    /** What asks the runtime for every container's row. */
    private Command taskListing() {
        // A tab rather than a space: the state is a phrase ("Up 4 minutes"), so anything the state
        // itself can contain cannot be the separator. Each label asked for by name. '{{.Labels}}'
        // renders Go's own map formatting - 'map[a:b c:d]', space separated, colon separated - not
        // the 'k=v,k=v' this first assumed. Measured against podman 5.7.0 after every task listed
        // no project: the parser and the test agreed with each other and with nothing else. 'index'
        // answers the one value, and empty when the container carries no such label, so there is no
        // format to get wrong.
        return settings.podman(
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
                        + "\"}}\t{{index .Labels \""
                        + GvisorContainer.LABEL
                        + "\"}}");
    }

    private List<ContainerSummary> listed(final Command listing) {
        return settings.listing(listing)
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
                                        label(parts, 8),
                                        label(parts, 10)))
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
