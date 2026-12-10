package org.fuin.porelo.runtime.container;

/**
 * A full container identity and the state the runtime reported for it.
 *
 * @param id Full container id.
 * @param state What the runtime confirms about it.
 */
public record IdentityState(String id, ContainerState state) {}
