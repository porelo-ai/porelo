package org.fuin.porelo.runtime.container;

import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.runtime.ContainerCarrier;
import org.jspecify.annotations.Nullable;

/** What a runtime tells and gives for the containers a task's builds start beside the task. */
public interface BuildContainers {

    /**
     * Where a task's container runs, which its builds' containers share.
     *
     * @param image The id of the image it was made from.
     * @param slice The slice that bounds it and them, or {@code null} where it was made without.
     * @param gvisor Whether it runs under gVisor.
     */
    record Place(String image, @Nullable String slice, boolean gvisor) {}

    /**
     * Reads where a task's container runs.
     *
     * @param task The full id of the task's container.
     * @return It.
     * @throws org.fuin.porelo.runtime.ContainerException When the runtime does not say.
     */
    Place place(String task);

    /**
     * Copies the program that carries connections into a build's containers out of an image.
     *
     * @param image The image's id.
     * @param folder Where to, a folder that is not there yet.
     * @return It.
     * @throws org.fuin.porelo.runtime.ContainerException When the image does not give it.
     */
    ContainerCarrier carrier(String image, Path folder);

    /**
     * Returns the program that runs containers here.
     *
     * @return Its name or path.
     */
    String program();

    /**
     * Returns the options a container under gVisor is made and started with.
     *
     * @return The options.
     */
    List<String> gvisorOptions();
}
