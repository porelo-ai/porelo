package org.fuin.porelo.app.gate;

import org.jspecify.annotations.Nullable;

/**
 * The gate a call of a method that is not read as a request record names, read as the request
 * records read it.
 *
 * @param project The project's name.
 * @param upstream The upstream, or {@code null} when the call sent none.
 * @param repository The repository, or {@code null} when the call sent none.
 */
public record GateAddress(String project, @Nullable String upstream, @Nullable String repository)
        implements GateNaming {}
