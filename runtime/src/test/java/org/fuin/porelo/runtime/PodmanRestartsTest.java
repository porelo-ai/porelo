package org.fuin.porelo.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.runtime.container.ContainerRuntime;
import org.fuin.porelo.runtime.container.TaskRestartsContract;
import org.junit.jupiter.api.Test;

/**
 * Runs the {@link org.fuin.porelo.runtime.container.TaskRestarts} contract against podman, over a
 * stand-in for podman that holds one container as podman holds it: a stop leaves its id and files,
 * and {@code podman start} runs it again.
 */
class PodmanRestartsTest extends TaskRestartsContract {

    /** The id Porelo recorded for the task. */
    private static final String ID = "a1b2c3";

    private final OneContainer podman = new OneContainer();

    @Override
    protected ContainerRuntime given() {
        podman.running = true;
        // The stand-in's process is no process of this host: its start is read as one instant.
        return new Podman(podman)
                .recognizing(Map.of(TASK, ID)::get)
                .startedBy(pid -> java.util.Optional.of(1L));
    }

    @Override
    protected void agentWrites(final String path, final String content) {
        podman.files.put(path, content);
    }

    @Override
    protected boolean reached() {
        return !podman.calls.isEmpty();
    }

    @Test
    void startsAgainWithPodmansStartAndCopiesOutWithItsCopy() {
        final ContainerRuntime runtime = given();
        agentWrites("/workspace/notes.txt", "marker\n");

        runtime.restarts().orElseThrow().startAgain(TASK);
        runtime.restarts()
                .orElseThrow()
                .copyOut(TASK, "/workspace/notes.txt", directory.resolve("notes.txt"));

        assertThat(podman.calls)
                .filteredOn(call -> !call.contains("inspect"))
                .containsExactly(
                        List.of("podman", "start", ID),
                        List.of(
                                "podman",
                                "cp",
                                ID + ":/workspace/notes.txt",
                                directory.resolve("notes.txt").toString()));
    }

    // Harm: the work of a stopped task is not recovered, since nothing runs in its container.
    @Test
    void copiesOutOfAStoppedGvisorTaskWithPodmansCopyAndStartsNothingInIt() {
        final ContainerRuntime runtime = given();
        agentWrites("/workspace/notes.txt", "marker\n");
        podman.running = false;
        podman.runtime = GvisorContainer.PROGRAM;

        runtime.restarts()
                .orElseThrow()
                .copyOut(TASK, "/workspace/notes.txt", directory.resolve("notes.txt"));

        assertThat(directory.resolve("notes.txt")).hasContent("marker");
        assertThat(podman.calls).noneMatch(call -> call.contains("exec"));
    }

    /**
     * A stand-in for podman that holds the one container {@link #ID}: it answers its id and its
     * process, stops and starts it, and copies a file out of it, running or not, as podman does.
     * Anything else it refuses.
     */
    private static final class OneContainer implements org.fuin.porelo.core.process.CommandRunner {

        /** Whether the container runs. */
        boolean running;

        /** The program podman recorded for it. */
        String runtime = "crun";

        /** Its files by path, as text; a stop keeps them. */
        final Map<String, String> files = new LinkedHashMap<>();

        /** Each call's arguments, the program first. */
        final List<List<String>> calls = new ArrayList<>();

        @Override
        public CommandResult run(final Command command) {
            final List<String> arguments = command.arguments();
            calls.add(arguments);
            final List<String> asked = arguments.subList(1, arguments.size());
            if (asked.equals(List.of("container", "inspect", "--format", "{{.Id}}", ID))) {
                return answered(command, ID);
            }
            if (asked.equals(
                    List.of("container", "inspect", "--format", "{{.State.Pid}} {{.ID}}", ID))) {
                return answered(command, (running ? "4242 " : "0 ") + ID);
            }
            if (asked.size() == 4 && asked.get(0).equals("stop") && asked.get(3).equals(ID)) {
                running = false;
                return answered(command, ID);
            }
            if (asked.size() == 5 && asked.get(3).equals("{{.OCIRuntime}}")) {
                return answered(command, runtime);
            }
            if (asked.size() == 5 && asked.get(3).startsWith("{{.OCIRuntime}}")) {
                // A container of the machine's own runtime.
                return answered(command, "crun\n" + ID + "\n0\n0\n2048");
            }
            if (asked.equals(List.of("start", ID))) {
                running = true;
                return answered(command, ID);
            }
            if (asked.size() == 3
                    && asked.get(0).equals("cp")
                    && asked.get(1).startsWith(ID + ":")) {
                final String content = files.get(asked.get(1).substring(ID.length() + 1));
                if (content == null) {
                    return new CommandResult(command, 125, "", "Error: no such file");
                }
                try {
                    Files.writeString(Path.of(asked.get(2)), content, StandardCharsets.UTF_8);
                } catch (IOException ex) {
                    throw new UncheckedIOException(ex);
                }
                return answered(command, "");
            }
            return new CommandResult(command, 125, "", "Error: not held by this stand-in");
        }

        private static CommandResult answered(final Command command, final String output) {
            return new CommandResult(command, 0, output + "\n", "");
        }
    }
}
