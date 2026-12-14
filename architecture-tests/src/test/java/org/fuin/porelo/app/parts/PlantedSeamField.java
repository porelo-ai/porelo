package org.fuin.porelo.app.parts;

import picocli.CommandLine;

/**
 * A class with a package-private mutable field a test could replace, beside the fields the scan
 * leaves alone; read only by {@code SeamFieldsTest}.
 */
public final class PlantedSeamField {

    /** The seam. */
    Runnable reader = () -> {};

    /** A picocli option, which picocli sets and the scan leaves alone. */
    @CommandLine.Option(names = "--name")
    String name = "";

    /** The command's spec, which picocli injects and the scan leaves alone. */
    @CommandLine.Spec CommandLine.Model.CommandSpec spec;

    /** A final field, which no test can replace. */
    final Runnable fixed = () -> {};

    /** A private field, out of reach of the package. */
    private Runnable own = () -> {};

    /** A static field, which the scan of instance fields leaves alone. */
    static Runnable shared = () -> {};

    /** Runs the private field, so that it is read. */
    public void run() {
        own.run();
    }
}
