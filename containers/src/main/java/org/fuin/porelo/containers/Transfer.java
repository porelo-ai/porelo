package org.fuin.porelo.containers;

import java.io.OutputStream;
import java.util.List;

/** A program of Porelo's own at work in a container, which is sent bytes and answers with some. */
public interface Transfer extends Engine.Running {

    /**
     * Returns what takes the bytes for the program.
     *
     * @return Its standard input.
     */
    OutputStream input();

    /** Tells the program that nothing more comes. */
    void endInput();

    /** Begins such programs. */
    @FunctionalInterface
    interface Programs {

        /**
         * Runs one.
         *
         * @param id The container.
         * @param command The command, made by Porelo alone.
         * @return The program at work.
         * @see Engine#transfer
         */
        Transfer transfer(String id, List<String> command);
    }
}
