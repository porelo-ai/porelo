package org.fuin.porelo.packagecheck;

import java.util.List;

/**
 * How the checks hand an image to podman: never pulled, since {@code porelo-image.sh} loads it
 * beforehand, so a missing image is said as such instead of fetched from wherever podman looks.
 */
final class Images {

    /** Keeps podman from pulling; the image must be loaded already. */
    static final String PULL_NEVER = "--pull=never";

    private Images() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * A reference podman finds in the store the loader fills: the loader keeps an image under its
     * repository and digest, so a tag before the digest is only a second way to miss it.
     *
     * @param reference {@code <registry>/<path>[:<tag>]@sha256:<digest>}
     * @return the same without the tag
     */
    static String withoutTag(final String reference) {
        final int at = reference.indexOf('@');
        if (at < 0) {
            return reference;
        }
        final String name = reference.substring(0, at);
        final int colon = name.lastIndexOf(':');
        return colon > name.lastIndexOf('/')
                ? name.substring(0, colon) + reference.substring(at)
                : reference;
    }

    /**
     * Says whether podman answered that the image is not in its store.
     *
     * @param output what podman printed
     * @return whether the image is missing
     */
    static boolean missing(final String output) {
        return output.contains("image not known") || output.contains("no such image");
    }

    /**
     * What a missing image costs the person: which reference, and what brings it.
     *
     * @param reference the image reference podman was given
     * @return the sentence
     */
    static String notLoaded(final String reference) {
        return "the image "
                + reference
                + " is not loaded; .github/actions/porelo-fetch/porelo-image.sh fetch and load bring it";
    }

    /**
     * The start of a {@code podman run}: never pulling.
     *
     * @param more the arguments between the options and the image
     * @return the command so far
     */
    static List<String> run(final String... more) {
        final List<String> command =
                new java.util.ArrayList<>(List.of("podman", "run", "--rm", PULL_NEVER));
        command.addAll(List.of(more));
        return command;
    }
}
