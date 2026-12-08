package org.fuin.porelo.app.task;

import org.jspecify.annotations.Nullable;

/**
 * What settling a start's environment came to; the environment itself is filled in place.
 *
 * @param repositories The package repositories' broker, or {@code null} when none was asked for.
 * @param needsRelay Whether the container needs a relay to reach a broker.
 */
record EnvironmentSettled(
        CredentialWiring.@Nullable RepositoryPlumbing repositories, boolean needsRelay) {}
