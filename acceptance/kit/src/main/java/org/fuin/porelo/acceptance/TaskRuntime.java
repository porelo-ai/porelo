package org.fuin.porelo.acceptance;

import io.cucumber.java.After;
import io.cucumber.java.AfterStep;
import io.cucumber.java.Before;
import java.io.IOException;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.fuin.porelo.machines.Ssh;

/**
 * Runs the tasks of every project under gVisor, when {@code porelo.acceptance.runtime} is {@code
 * gvisor}: the kit has each project's file ask for it, and a scenario fails with a task that runs
 * under anything else, unless the scenario's own YAML names a runtime for its project.
 *
 * <p>Podman is asked and not Porelo, whose own word is what a scenario checks. Looked at after
 * every step and not only at the scenario's end: a scenario removes its own task in its last step.
 */
public final class TaskRuntime {

    /** The system property that names the runtime. */
    static final String PROPERTY = "porelo.acceptance.runtime";

    /** The one value it takes, and what a project's file says. */
    static final String GVISOR = "gvisor";

    /** The name of gVisor's program, which podman records with a container. */
    private static final String PROGRAM = "runsc";

    /** Before any hook removes a task, and before the logs of a failed scenario are printed. */
    static final int ORDER = FailedScenarioLogs.ORDER + 1000;

    /**
     * Prints id, name and program of each task's container, and of each container a build started
     * beside one, under its task's name. What only holds a network for such a container runs no
     * program of the build and is left out. One that goes while it is asked about is no fault; one
     * that is still there and does not answer is.
     */
    private static final String CONTAINERS =
            "ids=$(podman ps --all --quiet --no-trunc --filter label=org.fuin.porelo.runtime) || exit 1;"
                    + " for id in $ids; do podman container inspect --format"
                    + " '{{if not (index .Config.Labels \"org.fuin.porelo.beside\")}}"
                    + "{{.Id}} {{.Name}} {{.OCIRuntime}}{{end}}' \"$id\" 2>/dev/null"
                    + " || ! podman container exists \"$id\" || exit 1; done;"
                    + " ids=$(podman ps --all --quiet --no-trunc --filter label=org.fuin.porelo.beside"
                    + " --filter label=org.fuin.porelo.holder=no) || exit 1;"
                    + " for id in $ids; do task=;"
                    + " task=$(podman container inspect --format"
                    + " '{{index .Config.Labels \"org.fuin.porelo.beside\"}}' \"$id\" 2>/dev/null)"
                    + " && name=$(podman container inspect --format '{{.Name}}' \"$task\" 2>/dev/null)"
                    + " && podman container inspect --format \"{{.Id}} $name {{.OCIRuntime}}\" \"$id\""
                    + " 2>/dev/null || ! podman container exists \"$id\""
                    + " || ! podman container exists \"${task:-$id}\" || exit 1; done";

    private final World world;

    /** The containers there before the scenario, which are not its own. */
    private Set<String> before = Set.of();

    /**
     * Constructor with the scenario's state.
     *
     * @param world What the scenario holds.
     */
    public TaskRuntime(World world) {
        this.world = world;
    }

    /**
     * Tells whether the run asks for gVisor.
     *
     * @return Whether it does; {@code false} when the property is unset or blank.
     * @throws IllegalStateException When the property names anything else.
     */
    static boolean gvisor() {
        final String named = System.getProperty(PROPERTY, "").strip();
        if (!named.isEmpty() && !GVISOR.equals(named)) {
            throw new IllegalStateException(
                    PROPERTY + " takes " + GVISOR + " or nothing, not '" + named + "'");
        }
        return !named.isEmpty();
    }

    /**
     * Tells whether a scenario's own YAML names the runtime of its project's tasks. Only YAML with
     * an image of its own follows the project block, so only it can continue it.
     *
     * @param more The YAML.
     * @return Whether it does.
     */
    static boolean namedIn(String more) {
        return more.equals(TerminalSteps.projectImage(more))
                && more.lines()
                        .takeWhile(line -> line.isBlank() || line.startsWith(" "))
                        .anyMatch(line -> line.startsWith("  runtime:"));
    }

    /**
     * Notes the containers an earlier scenario left.
     *
     * @throws IOException If the machine cannot be reached.
     */
    @Before(order = 0)
    public void beforeTheScenario() throws IOException {
        if (gvisor()) {
            before = containers().keySet();
        }
    }

    /**
     * Fails the scenario at the step after which a task runs under another runtime.
     *
     * @throws IOException If the machine cannot be reached.
     */
    @AfterStep
    public void afterAStep() throws IOException {
        look();
    }

    /**
     * Fails a scenario that ends with a task under another runtime. One without a task passes.
     *
     * @throws IOException If the machine cannot be reached.
     */
    @After(order = ORDER)
    public void atTheEnd() throws IOException {
        look();
    }

    private void look() throws IOException {
        if (gvisor()) {
            final Map<String, String> found = containers();
            found.keySet().removeAll(before);
            requireGvisor(found, world.projectsNamingTheirRuntime());
        }
    }

    private Map<String, String> containers() throws IOException {
        final Ssh.Output asked = world.machine().run(CONTAINERS);
        if (asked.status() != 0) {
            throw new AssertionError(
                    "podman did not say which containers there are: " + asked.all().strip());
        }
        return read(asked.out());
    }

    /**
     * Reads what podman printed.
     *
     * @param printed A line for each container: its id, its name and its runtime's program.
     * @return The name and the program of each, by its id.
     */
    static Map<String, String> read(String printed) {
        return printed.lines()
                .filter(line -> !line.isBlank())
                .map(line -> line.strip().split(" ", 2))
                .collect(Collectors.toMap(each -> each[0], each -> each.length > 1 ? each[1] : ""));
    }

    /**
     * Refuses a task under another runtime than gVisor.
     *
     * @param containers The name and the program of each container, by its id.
     * @param naming The projects whose own YAML names a runtime.
     * @throws AssertionError Naming the task and what it runs under.
     */
    static void requireGvisor(Map<String, String> containers, Set<String> naming) {
        for (final String container : containers.values()) {
            final String[] said = container.split(" ", 2);
            if (naming.stream().anyMatch(each -> said[0].startsWith(ReadySteps.beginning(each)))) {
                continue;
            }
            final String program = said.length > 1 ? said[1] : "";
            if (!PROGRAM.equals(program.substring(program.lastIndexOf('/') + 1))) {
                throw new AssertionError(
                        "The task "
                                + said[0]
                                + " runs under '"
                                + program
                                + "', not under "
                                + GVISOR
                                + "; a script that writes its project's file itself puts "
                                + ScriptFunctions.PROJECT_RUNTIME
                                + " into it");
            }
        }
    }
}
