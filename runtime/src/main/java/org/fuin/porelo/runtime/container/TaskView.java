package org.fuin.porelo.runtime.container;

import java.util.List;

/**
 * What a look at a container's files from this machine has to know.
 *
 * @param id What the runtime knows the container by.
 * @param covered The absolute paths in it at which something else is mounted: what a look from
 *     outside finds there is not what the task has there.
 */
public record TaskView(String id, List<String> covered) {

    /** Copies the list. */
    public TaskView {
        covered = List.copyOf(covered);
    }
}
