package org.fuin.porelo.acceptance;

import io.cucumber.java.After;
import io.cucumber.java.AfterStep;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Runs the tasks of offline projects under gVisor, when {@code porelo.acceptance.runtime} is {@code
 * gvisor}: the kit has each offline project's file ask for it, and a scenario fails with a task of
 * such a project that ran under anything else.
 *
 * <p>Looked at after every step and not only at the scenario's end: a scenario removes its own task
 * in its last step, and nothing says afterwards what the task ran under.
 */
public final class TaskRuntime {

    /** The system property that names the runtime. */
    static final String PROPERTY = "porelo.acceptance.runtime";

    /** The one value it takes, and what a project's file says. */
    static final String GVISOR = "gvisor";

    /** Before any hook removes a task, and before the logs of a failed scenario are printed. */
    static final int ORDER = FailedScenarioLogs.ORDER + 1000;

    private final World world;

    /** What each task seen so far said it runs under, by its container; "" while it said none. */
    private final Map<String, String> said = new LinkedHashMap<>();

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
     * Tells whether the kit has a project's file ask for gVisor in such a run.
     *
     * @param securityClass The project's class; Porelo refuses gVisor for any but {@code offline}.
     * @param more The scenario's own YAML, which may name a runtime itself.
     * @return Whether it does.
     */
    static boolean givesGvisor(String securityClass, String more) {
        return "offline".equals(securityClass) && !saysRuntime(more);
    }

    /** Only YAML with an image of its own follows the project block, so only it can continue it. */
    private static boolean saysRuntime(String more) {
        return more.equals(TerminalSteps.projectImage(more))
                && more.lines()
                        .takeWhile(line -> line.isBlank() || line.startsWith(" "))
                        .anyMatch(line -> line.startsWith("  runtime:"));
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
     * Fails a scenario with a task that never said it runs under gVisor. One without a task passes.
     *
     * @throws IOException If the machine cannot be reached.
     */
    @After(order = ORDER)
    public void atTheEnd() throws IOException {
        look();
        requireGvisor();
    }

    private void look() throws IOException {
        final Set<String> projects = world.gvisorProjects();
        if (!projects.isEmpty()) {
            read(JsonAnswer.ask(world, "porelo task list --json"), projects);
        }
    }

    /**
     * Notes the runtime of each task of the projects, and refuses another one than gVisor.
     *
     * @param list What {@code porelo task list --json} answered.
     * @param projects The projects whose files ask for gVisor.
     * @throws AssertionError Naming the task that runs under another runtime.
     */
    void read(JsonAnswer list, Set<String> projects) {
        for (final JsonAnswer row : list.entries("tasks")) {
            if (!projects.contains(row.text("project"))) {
                continue;
            }
            final String task = row.text("name");
            // Absent while a start has not recorded it yet.
            if (!row.has("runtime")) {
                said.putIfAbsent(task, "");
                continue;
            }
            final String runtime = row.text("runtime");
            if (!GVISOR.equals(runtime)) {
                throw new AssertionError(
                        "The task " + task + " runs under " + runtime + ", not under " + GVISOR);
            }
            said.put(task, runtime);
        }
    }

    /**
     * Refuses a task that was seen and never said what it runs under.
     *
     * @throws AssertionError Naming each such task.
     */
    void requireGvisor() {
        final java.util.List<String> silent =
                said.entrySet().stream()
                        .filter(task -> task.getValue().isEmpty())
                        .map(Map.Entry::getKey)
                        .toList();
        if (!silent.isEmpty()) {
            throw new AssertionError(
                    "Nothing says that these tasks ran under "
                            + GVISOR
                            + ": "
                            + String.join(", ", silent));
        }
    }
}
