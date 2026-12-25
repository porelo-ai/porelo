package org.fuin.porelo.runtime.container;

/** How much of a part of an image was on this machine already. */
public enum ImageCache {
    /** All of it. */
    ALL,
    /** Some of it. */
    SOME,
    /** Nothing of it. */
    NONE
}
