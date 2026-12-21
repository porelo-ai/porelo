package org.fuin.porelo.app;

import java.util.HashSet;
import java.util.Set;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.testing.FakeCommandRunner;

/** Models successful stops and removals in the runtime inventory. */
public final class StoppingCommandRunner extends FakeCommandRunner {
    private String initialState;
    private String afterStop;
    private boolean attemptedStop;
    private String scriptedTasks = "";

    /** Public for the tests that use it, which live in another package. */
    public void afterStop(String state) {
        afterStop = state;
    }

    private final java.util.Map<String, String> initialStates = new java.util.HashMap<>();

    /** Public for the tests that use it, which live in another package. */
    public void initially(String state) {
        initialState = state;
    }

    private java.util.function.Consumer<Command> beforeStart = command -> {};

    /** Runs {@code seeing} as each container start is asked, before it is answered. */
    public void beforeStart(java.util.function.Consumer<Command> seeing) {
        beforeStart = seeing;
    }

    private java.util.function.Consumer<Command> beforeCreate = command -> {};

    /** Runs {@code seeing} as each container create is asked, before it is answered. */
    public void beforeCreate(java.util.function.Consumer<Command> seeing) {
        beforeCreate = seeing;
    }

    private final java.util.Map<String, String> names = new java.util.HashMap<>();

    /**
     * Each scripted container's id by its name, so a listing of names alone drops a removed one.
     */
    private final java.util.Map<String, String> scriptedIds = new java.util.HashMap<>();

    private final Set<String> stopped = new HashSet<>();
    private final Set<String> removed = new HashSet<>();

    private int refusedRemovals;
    private String refusal = "";
    private int listedAfterRemoval;

    /** Answers the next {@code times} removals as the runtime refuses one, with its reason. */
    void refusesRemovals(int times, String reason) {
        refusedRemovals = times;
        refusal = reason;
    }

    private final java.util.Map<String, String> refusedIds = new java.util.HashMap<>();

    /** Answers every removal of the container with this id as the runtime refuses one. */
    public void refusesRemovalOf(String id, String reason) {
        refusedIds.put(id, reason);
    }

    /** Lists a removed container {@code times} more inspections, as on its way out. */
    void listsARemovedContainer(int times) {
        listedAfterRemoval = times;
    }

    private static String id(String row) {
        final String[] fields = row.split("\t", -1);
        return fields.length > 8 ? fields[8] : fields[0];
    }

    @Override
    public FakeCommandRunner answering(String match, String output) {
        if (match.equals("ps")) {
            scriptedTasks = output;
            initialStates.clear();
            output.lines()
                    .forEach(
                            row -> {
                                final String[] fields = row.split("\t", -1);
                                if (fields.length > 1)
                                    initialStates.put(id(row), stateWord(fields[1]));
                                scriptedIds.put(fields[0], id(row));
                            });
        }
        return super.answering(match, output);
    }

    /** Public for the tests that use it, which live in another package. */
    public String listedTasks() {
        return scriptedTasks
                .lines()
                .filter(row -> !removed.contains(id(row)))
                .map(
                        row ->
                                stopped.contains(id(row))
                                        ? row.replaceFirst("\t[^\t]*", "\tExited (0)")
                                        : row)
                .collect(java.util.stream.Collectors.joining("\n"));
    }

    private static String stateWord(String status) {
        final String word = status.toLowerCase(java.util.Locale.ROOT);
        if (word.startsWith("up")) return "running";
        if (word.startsWith("exited")) return "exited";
        return word;
    }

    @Override
    public CommandResult run(Command command) {
        if (command.describe().startsWith("podman rm ") && refusedRemovals > 0) {
            refusedRemovals--;
            super.run(command);
            return new CommandResult(command, 2, "", refusal);
        }
        if (command.describe().startsWith("podman rm ")
                && refusedIds.containsKey(command.arguments().getLast())) {
            super.run(command);
            return new CommandResult(
                    command, 2, "", refusedIds.getOrDefault(command.arguments().getLast(), ""));
        }
        if (command.describe().startsWith("podman start ")) beforeStart.accept(command);
        if (command.describe().startsWith("podman create ")) beforeCreate.accept(command);
        final CommandResult result = super.run(command);
        final String line = command.describe();
        if (line.startsWith("podman stop ")) attemptedStop = true;
        if (result.successful()
                && line.startsWith("podman create ")
                && !result.trimmedOutput().isEmpty()) {
            final String id = result.trimmedOutput();
            initialStates.put(id, "created");
            final int option = command.arguments().indexOf("--name");
            if (option >= 0) names.put(command.arguments().get(option + 1), id);
        }
        if (result.successful() && line.startsWith("podman start ")) {
            final String target = command.arguments().getLast();
            initialStates.put(names.getOrDefault(target, target), "running");
        }
        if (result.exitCode() == 0 && line.startsWith("podman stop ")) {
            stopped.add(command.arguments().getLast());
        }
        if (result.exitCode() == 0 && line.startsWith("podman rm ")) {
            removed.add(command.arguments().getLast());
        }
        if (line.contains("{{.State.Status}}")
                && result.successful()
                && result.trimmedOutput().isEmpty()) {
            final String id = command.arguments().getLast();
            final String state =
                    attemptedStop && afterStop != null
                            ? afterStop
                            : stopped.contains(id)
                                    ? "exited"
                                    : initialState != null ? initialState : initialStates.get(id);
            if (removed.contains(id) && listedAfterRemoval > 0) {
                listedAfterRemoval--;
                return new CommandResult(command, 0, "removing", "");
            }
            return removed.contains(id) || state == null
                    ? new CommandResult(command, 125, "", "Error: no such container " + id)
                    : new CommandResult(command, 0, state, "");
        }
        if (line.contains("{{.State.Pid}}")
                && result.successful()
                && result.trimmedOutput().isEmpty()) {
            // Unless a test names a process, none runs: podman answers 0 for a container that is
            // not running and fails for one that is gone; an empty answer is no answer at all.
            final String id = command.arguments().getLast();
            return removed.contains(id)
                    ? new CommandResult(command, 125, "", "Error: no such container " + id)
                    : new CommandResult(command, 0, "0 " + id + "\n", "");
        }
        if (line.startsWith("podman ps ")) {
            final String output =
                    result.standardOutput()
                            .lines()
                            .filter(row -> !removed.contains(id(row)))
                            .filter(
                                    row ->
                                            !removed.contains(
                                                    scriptedIds.getOrDefault(row.strip(), "")))
                            .map(
                                    row ->
                                            stopped.contains(id(row))
                                                    ? row.replaceFirst("\tUp[^\t]*", "\tExited (0)")
                                                    : row)
                            .map(
                                    row -> {
                                        if (!line.contains("{{.ID}}\t{{.State}}")) return row;
                                        final String[] fields = row.split("\t", -1);
                                        if (fields.length < 3) return row;
                                        return id(row) + "\t" + stateWord(fields[1]);
                                    })
                            .collect(java.util.stream.Collectors.joining("\n"));
            return new CommandResult(command, result.exitCode(), output, result.standardError());
        }
        return result;
    }
}
