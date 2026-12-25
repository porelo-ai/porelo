package org.fuin.porelo.runtime.container;

/** The parts a task's image is built of, by whose they are. */
public enum ImagePart {
    /** The image it starts from, with the loading of every image the build needs. */
    BASE,
    /** The packages and settings every task needs. */
    PACKAGES,
    /** What the agent brings, with the user and the paths it runs under. */
    AGENT,
    /** What the project names, or its ecosystem adapter for it. */
    PROJECT,
    /** The labels and the writing of the image. */
    END,
    /** What cannot be told to belong to one of the others. */
    OTHER
}
