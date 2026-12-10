package org.fuin.porelo.runtime.container;

/** How much of a previous build to discard. */
public enum Rebuild {

    /**
     * Whatever podman's cache still considers valid is reused.
     *
     * <p>What every task start does. Not "skip the build": the build runs and the cache decides
     * layer by layer, so an edited project file rebuilds what it changed and nothing else.
     */
    CACHED,

    /**
     * The agent's tooling is rebuilt; the base image and its packages are kept.
     *
     * <p>Done by passing a value podman has not seen for the argument that marks where the agent's
     * layers begin, which invalidates the cache from that line down. There is no podman flag for
     * "rebuild from here", so this is a mechanism rather than an option.
     */
    AGENT,

    /** Nothing is reused. Downloads the base image's packages again. */
    EVERYTHING
}
