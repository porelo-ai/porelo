package org.fuin.porelo.runtime.container;

import java.nio.file.Path;

/** Reads and writes files in a task's container; a file's bytes go over standard input. */
public interface TaskFiles {

    /**
     * Reads a file into a file on the host, refusing a link and anything not a regular file. A
     * runtime refusal answers {@link FileRead.Outcome#FAILED}; a runtime that cannot be run throws
     * {@link org.fuin.porelo.runtime.ContainerException}.
     *
     * @param container Container name.
     * @param path The file in the container.
     * @param most The most bytes read.
     * @param target Where it is written on the host.
     * @return How the read ended.
     */
    FileRead read(String container, String path, long most, Path target);

    /**
     * Copies a file or directory out of a running container. Out of a stopped one it copies only
     * through {@link TaskRestarts}, which a runtime may lack. A runtime that refuses or cannot be
     * run throws {@link org.fuin.porelo.core.process.CommandException}.
     *
     * @param container Container name.
     * @param source Path in the container.
     * @param target Path on the host.
     */
    void copyOut(String container, String source, Path target);

    /**
     * Writes a file in the container, its directory made first, and sets its mode. A runtime
     * refusal is returned as a diagnostic; a runtime that cannot be run throws {@link
     * org.fuin.porelo.runtime.ContainerException}.
     *
     * @param container Container name.
     * @param path The file in the container.
     * @param content File on the host whose bytes are written.
     * @param mode The file's mode, such as {@code 644}.
     * @return {@code null} when written, else which step failed, in Porelo's words.
     */
    @org.jspecify.annotations.Nullable
    String write(String container, String path, Path content, String mode);
}
