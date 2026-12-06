package org.fuin.porelo.app;

import java.io.PrintWriter;
import java.io.Writer;

/**
 * A class with one member for each way a class may name a writer, and one that names none: the rule
 * on the start's classes is run on it to show that each of its checks fails alone.
 */
final class PlantedStartWriter {

    /** Only a field. */
    private PrintWriter held;

    /** Only a parameter. */
    void takes(final PrintWriter to) {}

    /** Only a return. */
    PrintWriter gives() {
        return null;
    }

    /** Only a local that is made and used. */
    void prints() {
        new PrintWriter(Writer.nullWriter()).println("marker");
    }

    /** Only a parameter of a type that is a writer. */
    void takesSubclass(final Quiet to) {}

    /** Names no writer. */
    String cleanText(final String text) {
        return text;
    }

    /** A writer of its own, as a start's notice writer is. */
    static class Quiet extends PrintWriter {
        Quiet() {
            super(Writer.nullWriter());
        }
    }

    /** A subclass of a writer. */
    static final class Printing extends PrintWriter {
        Printing() {
            super(Writer.nullWriter());
        }
    }
}
