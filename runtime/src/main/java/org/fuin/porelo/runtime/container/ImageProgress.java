package org.fuin.porelo.runtime.container;

import org.jspecify.annotations.Nullable;

/**
 * Told which part of an image is being built. One part is open at a time, and a part can come
 * again. Calls come from a thread of the runtime's, one after the other, and none after the build
 * has returned.
 */
public interface ImageProgress {

    /**
     * A part begins.
     *
     * @param part Which.
     */
    default void partBegan(final ImagePart part) {}

    /**
     * The open part ended.
     *
     * @param cache How much of it was on this machine already, or {@code null} where the runtime
     *     does not say.
     * @param failure What ended the build in it, or {@code null} when it went well.
     */
    default void partEnded(final @Nullable ImageCache cache, final @Nullable Throwable failure) {}
}
