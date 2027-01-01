package org.fuin.porelo.runtime.recording;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.fuin.porelo.core.project.ContainerName;
import org.fuin.porelo.runtime.ContainerDescription;
import org.fuin.porelo.runtime.ContainerException;
import org.fuin.porelo.runtime.ContainerSummary;
import org.fuin.porelo.runtime.RuntimeUnreachable;
import org.fuin.porelo.runtime.container.ContainerState;
import org.fuin.porelo.runtime.container.IdentityState;
import org.fuin.porelo.runtime.container.RunAnswer;
import org.fuin.porelo.runtime.container.RunMark;
import org.fuin.porelo.runtime.container.TaskContainers;
import org.fuin.porelo.wire.Sidecar;
import org.jspecify.annotations.Nullable;

/**
 * TaskContainers in memory: what a test asks is recorded in the runtime's state, and nothing runs.
 *
 * <p>It holds the containers in {@link RecordingRuntime.State#tasks} and the login containers apart
 * in {@link RecordingRuntime.State#logins}, and lists both among the identities, as {@code podman
 * ps --all} does. A container is resolved as {@link HeldTasks} resolves it: a task name without a
 * recorded task is acted on by nothing, as the contract says.
 */
public final class RecordingContainers implements TaskContainers {

    private final RecordingRuntime.State state;

    RecordingContainers(final RecordingRuntime.State state) {
        this.state = state;
    }

    @Override
    public List<ContainerSummary> poreloTasks() {
        state.ask("poreloTasks");
        final List<ContainerSummary> listed =
                candidates().stream().filter(task -> task.recorded).map(this::summary).toList();
        final Runnable then = state.after.get("poreloTasks");
        if (then != null) {
            then.run();
        }
        return listed;
    }

    @Override
    public List<ContainerSummary> poreloTasksSoon() {
        return poreloTasks();
    }

    @Override
    public List<ContainerSummary> taskCandidates() {
        state.ask("taskCandidates");
        refuse("taskCandidates");
        return candidates().stream().map(this::summary).toList();
    }

    @Override
    public List<String> poreloContainers() {
        state.ask("poreloContainers");
        final List<String> names = new ArrayList<>();
        state.tasks.keySet().stream().filter(ContainerName::isPorelo).forEach(names::add);
        state.logins.keySet().stream().filter(ContainerName::isPorelo).forEach(names::add);
        return names;
    }

    @Override
    public List<IdentityState> containerStates() {
        state.ask("containerStates");
        return HeldTasks.all(state).stream()
                .map(task -> new IdentityState(task.id, stateOf(task)))
                .toList();
    }

    @Override
    public ContainerState stateOf(final String id) {
        state.ask("stateOf " + id);
        return HeldTasks.all(state).stream()
                .filter(task -> task.id.equals(id))
                .findFirst()
                .map(RecordingContainers::stateOf)
                .orElse(ContainerState.ABSENT);
    }

    @Override
    public Optional<String> idOf(final String container) {
        state.ask("idOf " + container);
        if (ContainerName.isTask(container) && HeldTasks.find(state, container).isEmpty()) {
            return Optional.empty();
        }
        final String refused = state.refusing.get("idOf");
        if (refused != null) {
            throw new RuntimeUnreachable(refused);
        }
        return HeldTasks.find(state, container).map(task -> task.id);
    }

    @Override
    public Optional<String[]> imageOf(final String container) {
        state.ask("imageOf " + container);
        final RecordingRuntime.Task task = HeldTasks.find(state, container).orElse(null);
        if (task == null) {
            return Optional.empty();
        }
        final String name = task.image;
        final String id = task.imageId;
        return name == null || id == null ? Optional.empty() : Optional.of(new String[] {name, id});
    }

    @Override
    public Map<String, String> loginContainers(final String label) {
        state.ask("loginContainers " + label);
        final Map<String, String> logins = new LinkedHashMap<>();
        state.logins.values().stream()
                .filter(login -> ContainerName.isLogin(login.name))
                .forEach(login -> logins.put(login.name, login.labels.getOrDefault(label, "")));
        return logins;
    }

    @Override
    public String create(final ContainerDescription description) {
        final String name = description.name();
        state.ask("create " + name);
        refuse("create");
        state.described.add(description);
        if (state.tasks.containsKey(name) || state.logins.containsKey(name)) {
            throw new ContainerException("the name " + name + " is already in use");
        }
        state.made++;
        final RecordingRuntime.Task task =
                new RecordingRuntime.Task(name, String.format("%064x", state.made));
        task.labels.putAll(description.labels());
        task.image = description.image();
        final RecordingRuntime.Image image = image(state, description.image());
        task.imageId = image == null ? null : image.id;
        if (ContainerName.isLogin(name)) {
            state.logins.put(name, task);
        } else {
            state.tasks.put(name, task);
        }
        return task.id;
    }

    @Override
    public void start(final String container) {
        state.ask("start " + container);
        refuse("start");
        final RecordingRuntime.Task task = HeldTasks.of(state, container);
        task.running = true;
        task.run++;
    }

    @Override
    public boolean stop(final String container) {
        state.ask("stop " + container);
        if (state.refusing.containsKey("stop")) {
            return false;
        }
        final Optional<RecordingRuntime.Task> task = HeldTasks.held(state, container);
        task.ifPresent(held -> held.running = false);
        return task.isPresent();
    }

    @Override
    public @Nullable String remove(final String container) {
        state.ask("remove " + container);
        final Runnable meanwhile = state.during.get("remove");
        if (meanwhile != null) {
            meanwhile.run();
        }
        final String refused = state.refusing.get("remove");
        if (refused != null) {
            return refused;
        }
        return take(container);
    }

    @Override
    public @Nullable String forceRemove(final String container) {
        state.ask("forceRemove " + container);
        meanwhile("forceRemove");
        final String refused = state.refusing.get("forceRemove");
        if (refused != null) {
            return refused;
        }
        return take(container);
    }

    /**
     * Gives the mark of a running container's run: its id, which of its runs this is, and its
     * process with the instant that process started. A test that names {@code markOf} among the
     * refused calls has the runtime answer nothing.
     */
    @Override
    public Optional<RunMark> markOf(final String container) {
        state.ask("markOf " + container);
        final Optional<RecordingRuntime.Task> task = HeldTasks.find(state, container);
        if (ContainerName.isTask(container) && task.isEmpty()) {
            return Optional.empty();
        }
        final String refused = state.refusing.get("markOf");
        if (refused != null) {
            throw new RuntimeUnreachable(refused);
        }
        return task.filter(held -> held.running).map(RecordingContainers::mark);
    }

    /**
     * Answers whether the run a mark names goes on; a test that names {@code ask} among the refused
     * calls has the runtime answer nothing, and one that sets {@code asking} decides each answer's
     * refusal itself.
     */
    @Override
    public RunAnswer ask(final RunMark mark) {
        state.ask("ask " + mark);
        final java.util.function.BooleanSupplier asking = state.asking;
        if (state.refusing.containsKey("ask") || asking != null && !asking.getAsBoolean()) {
            return RunAnswer.UNANSWERED;
        }
        return HeldTasks.all(state).stream()
                        .anyMatch(task -> task.running && mark(task).equals(mark))
                ? RunAnswer.RUNS
                : RunAnswer.ENDED;
    }

    private static RunMark mark(final RecordingRuntime.Task task) {
        return new RunMark(task.id + "/" + task.run + "/" + task.pid + "/" + task.started);
    }

    /**
     * Runs what a test said happens meanwhile, then fails the call as the runtime refuses it, where
     * a test said it would.
     */
    private void refuse(final String method) {
        meanwhile(method);
        final String refused = state.refusing.get(method);
        if (refused != null) {
            throw new ContainerException(refused);
        }
    }

    /** Runs what a test said happens while a call is under way. */
    private void meanwhile(final String method) {
        final Runnable meanwhile = state.during.get(method);
        if (meanwhile != null) {
            meanwhile.run();
        }
    }

    /**
     * Takes a container away, running or not; one that is not there is the outcome asked for, but a
     * task name without a recorded task is refused, as podman refuses it.
     */
    private @Nullable String take(final String container) {
        HeldTasks.held(state, container)
                .ifPresent(
                        task -> {
                            state.tasks.remove(task.name);
                            state.logins.remove(task.name);
                        });
        return null;
    }

    /**
     * Returns the image a name or an id names.
     *
     * @param state What the runtime holds.
     * @param name An image's name or id.
     * @return The image, or {@code null} when there is none.
     */
    static RecordingRuntime.@Nullable Image image(
            final RecordingRuntime.State state, final String name) {
        final RecordingRuntime.Image named = state.images.get(name);
        if (named != null) {
            return named;
        }
        return state.images.values().stream()
                .filter(image -> image.id.equals(name))
                .findFirst()
                .orElse(null);
    }

    private List<RecordingRuntime.Task> candidates() {
        return state.tasks.values().stream()
                .filter(task -> ContainerName.isTask(task.name))
                .toList();
    }

    private ContainerSummary summary(final RecordingRuntime.Task task) {
        return new ContainerSummary(
                task.name,
                task.running ? "Up" : "Exited (0)",
                task.since,
                task.labels.get(Sidecar.PROJECT_LABEL),
                task.labels.get(Sidecar.CLASS_LABEL),
                task.labels.get(Sidecar.REPOSITORY_LABEL),
                task.labels.get(Sidecar.COMMIT_LABEL),
                task.labels.get(Sidecar.TASK_LABEL),
                task.id,
                task.labels.get("org.fuin.porelo.runtime"));
    }

    private static ContainerState stateOf(final RecordingRuntime.Task task) {
        return task.running ? ContainerState.UNCONFIRMED : ContainerState.TERMINAL;
    }
}
