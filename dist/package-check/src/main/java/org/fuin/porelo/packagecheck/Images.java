package org.fuin.porelo.packagecheck;

import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * How the checks hand an image to podman: never pulled, since {@code porelo-image.sh} loads it
 * beforehand, so a missing image is said as such instead of fetched from wherever podman looks.
 */
final class Images {

    /**
     * Set to {@code true} where the check's podman runs as root through {@code sudo -n}: porelo
     * takes a program as root's only where root owns its file, which no rootless container's image
     * gives it, so setup and agent discovery are checked only under root's podman.
     */
    static final String ROOTFUL_VARIABLE = "PORELO_PACKAGE_CHECK_ROOTFUL";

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
        final List<String> command = podman("run", "--rm", PULL_NEVER);
        command.addAll(List.of(more));
        return command;
    }

    /**
     * A podman command, as root's where {@link #ROOTFUL_VARIABLE} says so.
     *
     * @param arguments podman's arguments
     * @return the command, to be added to
     */
    static List<String> podman(final String... arguments) {
        return podmanFor(System.getenv(ROOTFUL_VARIABLE), arguments);
    }

    /**
     * A podman command for the given setting.
     *
     * @param rootful {@code true}, {@code false} or unset
     * @param arguments podman's arguments
     * @return the command, to be added to
     * @throws IllegalArgumentException for any other setting, which would otherwise check less in
     *     silence
     */
    static List<String> podmanFor(final @Nullable String rootful, final String... arguments) {
        final List<String> command = new ArrayList<>();
        if ("true".equals(rootful)) {
            command.addAll(List.of("sudo", "-n", "podman"));
        } else if (rootful == null || "false".equals(rootful)) {
            command.add("podman");
        } else {
            throw new IllegalArgumentException(
                    ROOTFUL_VARIABLE + " is true or false, not '" + rootful + "'");
        }
        command.addAll(List.of(arguments));
        return command;
    }
}
