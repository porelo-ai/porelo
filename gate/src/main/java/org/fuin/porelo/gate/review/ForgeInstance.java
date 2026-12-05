package org.fuin.porelo.gate.review;

import java.net.URI;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * A resolved review instance and the comment policy of the project using it.
 *
 * @param host The address's host.
 * @param adapter The adapter that serves the instance.
 * @param reading How the project's comments are screened.
 * @param service The exact instance address and project credential choice.
 */
public record ForgeInstance(
        String host,
        String adapter,
        CommentReading reading,
        org.fuin.porelo.core.project.ServiceInstance service) {

    /** Refuses a blank host or adapter. */
    public ForgeInstance {
        Objects.requireNonNull(host, "host");
        Objects.requireNonNull(adapter, "adapter");
        Objects.requireNonNull(reading, "reading");
        Objects.requireNonNull(service, "service");
        if (host.isBlank()) {
            throw new IllegalArgumentException("a forge instance names its host");
        }
        if (adapter.isBlank()) {
            throw new IllegalArgumentException("a forge instance names its adapter");
        }
    }

    /** States a review operation without a credential-name marker. */
    public ReviewNeed need(
            final URI address, final String function, final @Nullable String account) {
        return ReviewNeed.at(service, address, function, account);
    }
}
