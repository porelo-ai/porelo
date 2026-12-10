package org.fuin.porelo.runtime.container;

/**
 * Builds the container runtime a context hands out; the programs pass the one that builds the real
 * runtime, and nothing else builds it.
 */
@FunctionalInterface
public interface RuntimeFactory {

    /** A factory a context holds when it was given none: every act on a container refuses. */
    RuntimeFactory NONE =
            settings -> {
                throw new IllegalStateException(
                        "this context was given no container runtime: a program hands it one, and a"
                                + " test passes its own");
            };

    /**
     * Builds the runtime.
     *
     * @param settings What every role of it acts with.
     * @return The runtime.
     */
    ContainerRuntime runtime(RuntimeSettings settings);
}
