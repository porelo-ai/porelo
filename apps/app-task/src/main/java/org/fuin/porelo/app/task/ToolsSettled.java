package org.fuin.porelo.app.task;

import java.util.List;
import java.util.Objects;
import org.fuin.porelo.agent.api.ContainerFile;
import org.fuin.porelo.app.account.PackagesNeed;

/**
 * What settling the project's tool repositories came to.
 *
 * @param readBy Which credential reads each tool repository.
 * @param files The tool settings to place in the task.
 */
record ToolsSettled(List<PackagesNeed.Resolved> readBy, List<ContainerFile> files) {

    /** Refuses a missing part. */
    ToolsSettled {
        Objects.requireNonNull(readBy, "readBy");
        Objects.requireNonNull(files, "files");
    }
}
