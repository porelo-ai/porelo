package org.fuin.porelo.containers;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * Ends and removes the containers and the secrets of a task, found by the label that names the
 * task's own container. It needs no server and no record, so it holds after either is gone.
 */
public final class ContainerCleanup {

    /** How often it looks again: a create that was in flight may end after the first look. */
    private static final int ROUNDS = 3;

    private final Engine engine;

    /**
     * Constructor.
     *
     * @param engine What podman is asked through.
     */
    public ContainerCleanup(final Engine engine) {
        this.engine = engine;
    }

    /**
     * What a clean-up left behind.
     *
     * @param containers The ids of the containers that are still there.
     * @param secrets The names of the secrets that are still there.
     * @param reasons Why, in podman's words.
     */
    public record Left(List<String> containers, List<String> secrets, List<String> reasons) {

        /** Constructor that keeps its own copies. */
        public Left {
            containers = List.copyOf(containers);
            secrets = List.copyOf(secrets);
            reasons = List.copyOf(reasons);
        }

        /**
         * Tells whether all is gone.
         *
         * @return {@code true} when nothing is left.
         */
        public boolean nothing() {
            return containers.isEmpty() && secrets.isEmpty();
        }
    }

    /**
     * Ends and removes all of a task's containers and secrets.
     *
     * @param task The full id of the task's own container.
     * @return What is left, looked up after the last removal.
     * @throws EngineException When podman cannot say what there is, which is never taken as
     *     nothing.
     */
    public Left clean(final String task) {
        List<String> reasons = new ArrayList<>();
        List<String> containers = engine.labelled(task);
        List<String> secrets = engine.secrets(task);
        for (int round = 0; round < ROUNDS; round++) {
            if (containers.isEmpty() && secrets.isEmpty()) {
                return new Left(containers, secrets, List.of());
            }
            reasons = new ArrayList<>();
            removeEach(containers, engine::remove, reasons);
            removeEach(secrets, engine::removeSecret, reasons);
            containers = engine.labelled(task);
            secrets = engine.secrets(task);
        }
        return new Left(containers, secrets, reasons);
    }

    private static void removeEach(
            final List<String> names, final Consumer<String> remove, final List<String> reasons) {
        for (final String each : names) {
            try {
                remove.accept(each);
            } catch (EngineException ex) {
                reasons.add(String.valueOf(ex.getMessage()));
            }
        }
    }
}
