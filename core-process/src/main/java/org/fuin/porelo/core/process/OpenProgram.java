package org.fuin.porelo.core.process;

import java.io.IOException;
import java.io.InputStream;

/**
 * A program kept running to answer one question after another, in bytes.
 *
 * <p>A question that fails, by its limit, an interruption or an answer its reader refuses, ends the
 * program: where the next answer would begin is no longer known. Used by one thread at a time.
 */
public interface OpenProgram extends AutoCloseable {

    /**
     * Reads one answer.
     *
     * @param <T> What is made of it.
     */
    @FunctionalInterface
    interface Answer<T> {

        /**
         * Reads exactly the bytes of one answer, on a thread of the runner's.
         *
         * @param answer The program's standard output.
         * @return What the answer says.
         * @throws IOException When it is not whole or not in the form expected.
         */
        T read(InputStream answer) throws IOException;
    }

    /**
     * Asks the program and reads its answer, both within the command's limit.
     *
     * @param <T> What is made of the answer.
     * @param question The bytes to write; none to read on without a question.
     * @param answer Reads the answer.
     * @return What the answer says.
     * @throws CommandException When the limit passed, the wait was interrupted, the program ended,
     *     or the answer was refused with an {@link IOException}.
     */
    <T> T ask(byte[] question, Answer<T> answer);

    /**
     * Ends the program's input and waits for it to end by itself, within the command's limit.
     *
     * @return How it ended; its standard output is empty.
     * @throws CommandException When it did not end in time, or said more than was read.
     */
    CommandResult finish();

    /** Ends the program, if it still runs, and waits until it is gone. */
    @Override
    void close();
}
