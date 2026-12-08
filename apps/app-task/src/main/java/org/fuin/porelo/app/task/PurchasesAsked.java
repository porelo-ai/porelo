package org.fuin.porelo.app.task;

import java.util.Objects;

/**
 * What the check of a start's purchases reads.
 *
 * @param open The repository settled and the agents open.
 * @param extras What the task is given, which a token may have to be bought for.
 * @param container The container's name the start would make.
 */
record PurchasesAsked(AgentsOpen open, DestinationsSettled extras, String container) {

    /** Refuses a missing part. */
    PurchasesAsked {
        Objects.requireNonNull(open, "open");
        Objects.requireNonNull(extras, "extras");
        Objects.requireNonNull(container, "container");
    }
}
