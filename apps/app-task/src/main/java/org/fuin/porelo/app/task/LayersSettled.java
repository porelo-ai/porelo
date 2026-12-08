package org.fuin.porelo.app.task;

import java.util.Objects;

/**
 * What settling the task's image layers came to.
 *
 * @param layers The layers the image is built from.
 */
record LayersSettled(org.fuin.porelo.runtime.ImageLayers layers) {

    /** Refuses a missing part. */
    LayersSettled {
        Objects.requireNonNull(layers, "layers");
    }
}
