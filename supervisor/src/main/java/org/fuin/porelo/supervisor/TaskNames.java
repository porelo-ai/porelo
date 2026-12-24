package org.fuin.porelo.supervisor;

/**
 * What a task may reach by name, as {@link NameResolver} and {@link EgressProxy} ask it: at each
 * question and each connection, never remembered.
 *
 * <p>A name is asked in lower case and without a last dot. What is thrown refuses the name.
 */
public interface TaskNames {

    /**
     * Returns whether the task may reach a name through its proxy.
     *
     * @param name The name.
     * @return {@code true} if so.
     */
    boolean reaches(String name);

    /**
     * Returns whether a name is a declared service of this host.
     *
     * @param name The name.
     * @return {@code true} if so.
     */
    boolean hostService(String name);
}
