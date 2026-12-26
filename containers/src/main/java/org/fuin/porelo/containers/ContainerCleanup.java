package org.fuin.porelo.containers;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

/**
 * Ends and removes the containers, the secrets and the networks of a task, found by the label that
 * names the task's own container. It needs no server and no record, so it holds after either is
 * gone.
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
     * @param networks The names podman has the networks by that are still there.
     * @param reasons Why, in podman's words, and which network each is about.
     */
    public record Left(
            List<String> containers,
            List<String> secrets,
            List<String> networks,
            List<String> reasons) {

        /** Constructor that keeps its own copies. */
        public Left {
            containers = List.copyOf(containers);
            secrets = List.copyOf(secrets);
            networks = List.copyOf(networks);
            reasons = List.copyOf(reasons);
        }

        /**
         * Tells whether all is gone.
         *
         * @return {@code true} when nothing is left.
         */
        public boolean nothing() {
            return containers.isEmpty() && secrets.isEmpty() && networks.isEmpty();
        }

        /**
         * Says what is left, each kind by its names, and then why.
         *
         * @return It, for the end of a sentence; empty when nothing is left.
         */
        public String said() {
            final List<String> kinds = new ArrayList<>();
            named("containers", containers, kinds);
            named("secrets", secrets, kinds);
            named("networks", networks, kinds);
            final List<String> parts = new ArrayList<>(List.of(String.join(", ", kinds)));
            parts.addAll(reasons);
            return String.join("; ", parts);
        }

        private static void named(
                final String kind, final List<String> names, final List<String> kinds) {
            if (!names.isEmpty()) {
                kinds.add(kind + " " + String.join(" ", names));
            }
        }
    }

    /** What a task's label finds now. */
    private record Found(
            List<Engine.Labelled> containers, List<String> secrets, List<Engine.Network> networks) {

        boolean nothing() {
            return containers.isEmpty() && secrets.isEmpty() && networks.isEmpty();
        }
    }

    private Found found(final String task) {
        return new Found(engine.labelled(task), engine.secrets(task), engine.networks(task));
    }

    /**
     * Ends and removes all of a task's containers, secrets and networks.
     *
     * @param task The full id of the task's own container.
     * @return What is left, looked up after the last removal.
     * @throws EngineException When podman cannot say what there is, which is never taken as
     *     nothing.
     */
    public Left clean(final String task) {
        List<String> reasons = new ArrayList<>();
        Found found = found(task);
        for (int round = 0; round < ROUNDS && !found.nothing(); round++) {
            reasons = new ArrayList<>();
            // Podman lets no holder go before the container in its network.
            removeEach(found.containers(), each -> !each.holder(), reasons);
            removeEach(found.containers(), Engine.Labelled::holder, reasons);
            for (final String each : found.secrets()) {
                removed(() -> engine.removeSecret(each), "", reasons);
            }
            // A network's rule goes with it, so never while a container may still run in it.
            final boolean empty = engine.labelled(task).isEmpty();
            for (final Engine.Network each : found.networks()) {
                final String about = "the network " + each.name() + " is left: ";
                if (empty) {
                    removed(() -> engine.removeNetwork(each), about, reasons);
                } else {
                    reasons.add(about + "a container is still there");
                }
            }
            found = found(task);
        }
        if (found.nothing()) {
            return new Left(List.of(), List.of(), List.of(), List.of());
        }
        final List<String> networks = found.networks().stream().map(Engine.Network::name).toList();
        for (final String each : networks) {
            if (reasons.stream().noneMatch(reason -> reason.contains(each))) {
                reasons.add("the network " + each + " is left, though podman said it was removed");
            }
        }
        return new Left(
                found.containers().stream().map(Engine.Labelled::id).toList(),
                found.secrets(),
                networks,
                reasons);
    }

    private void removeEach(
            final List<Engine.Labelled> containers,
            final Predicate<Engine.Labelled> which,
            final List<String> reasons) {
        for (final Engine.Labelled each : containers) {
            if (which.test(each)) {
                removed(() -> engine.remove(each.id()), "", reasons);
            }
        }
    }

    private static void removed(
            final Runnable removal, final String about, final List<String> reasons) {
        try {
            removal.run();
        } catch (EngineException ex) {
            reasons.add(about + ex.getMessage());
        }
    }
}
