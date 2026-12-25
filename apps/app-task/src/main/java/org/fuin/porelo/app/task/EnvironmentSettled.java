package org.fuin.porelo.app.task;

import org.jspecify.annotations.Nullable;

/**
 * What settling a start's environment came to; the environment itself is filled in place.
 *
 * @param repositories The package repositories' broker, or {@code null} when none was asked for.
 */
record EnvironmentSettled(CredentialWiring.@Nullable RepositoryPlumbing repositories) {}
