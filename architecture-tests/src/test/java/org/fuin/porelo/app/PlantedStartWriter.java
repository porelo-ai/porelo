package org.fuin.porelo.app;

import java.io.PrintWriter;
import java.io.Writer;
import java.util.List;
import java.util.function.Supplier;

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

    /** Only an array of writers, as a field. */
    private PrintWriter[] many;

    /** Only a writer inside a generic type, as a field. */
    private Supplier<PrintWriter> supplier;

    /** Only an array of writers, as a parameter. */
    void takesArray(final PrintWriter[] to) {}

    /** Only a writer inside a generic type, as a parameter. */
    void takesGeneric(final Supplier<PrintWriter> to) {}

    /** Only a writer inside a generic type, as a return. */
    List<PrintWriter> givesGeneric() {
        return null;
    }

    /** Only the class object of a writer. */
    Class<?> literal() {
        return PrintWriter.class;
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
