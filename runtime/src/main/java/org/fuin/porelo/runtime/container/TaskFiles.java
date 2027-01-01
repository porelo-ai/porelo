package org.fuin.porelo.runtime.container;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.function.Consumer;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.OpenProgram;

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
     * <p>Where the runtime does not reach a running container's files, which {@link
     * #archivesWhileRunning} tells, they are read in the container as the agent, by the image's own
     * {@code tar}. What comes is unpacked beside the target and put in place once it is whole and
     * holds files and folders alone; until then the target stays as it was. Only where this machine
     * fails while it is put in place may part of it be there.
     *
     * @param container Container name.
     * @param source An absolute path in the container. One that ends in {@code /.} names what is in
     *     a folder; any other is copied into the target where that is a folder, and else as it.
     * @param target Path on the host.
     * @throws org.fuin.porelo.runtime.CopyRefused When it can only be read in the container and the
     *     image holds no {@code tar}, or what comes is not taken: asking again changes nothing.
     * @throws org.fuin.porelo.runtime.ContainerException When it is not there, or could not be read
     *     this time.
     */
    void copyOut(String container, String source, Path target);

    /**
     * As {@link #copyOut}, for a path that belongs to root: where it is read in the container, root
     * reads it, and no program of the agent's is started for it.
     *
     * @param container Container name.
     * @param source An absolute path in the container.
     * @param target Path on the host.
     */
    void copyOutAsRoot(String container, String source, Path target);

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

    /**
     * Puts a file or a folder of this machine into a running container as root's own, for a runtime
     * that mounts none: the agent reads it and can neither change, replace nor remove it. It is
     * unpacked by the image's own {@code tar} where only root can write, and put in place whole.
     *
     * @param container Container name.
     * @param source The file or folder on this machine; no link in it is followed.
     * @param target Its absolute path in the container, every folder above it root's.
     * @param again Whether the container was given it before, which is then replaced. Otherwise
     *     anything there but an empty folder is the image's, and is refused.
     * @param limit How long it may take.
     * @throws org.fuin.porelo.runtime.ContainerException When it is not in place, saying why in
     *     Porelo's words.
     */
    void carryIn(String container, Path source, String target, boolean again, Duration limit);

    /**
     * Makes a folder in a running container that the agent can write into, where none is yet.
     *
     * @param container Container name.
     * @param target Its absolute path in the container, every folder above it root's.
     * @param limit How long it may take.
     * @throws org.fuin.porelo.runtime.ContainerException When it is not there.
     */
    void openFolder(String container, String target, Duration limit);

    /**
     * Tells whether {@link #archive} reaches a container's files while it runs. A runtime that
     * cannot be asked throws {@link org.fuin.porelo.core.process.CommandException}.
     *
     * @param container Container name.
     * @return Whether it does; a stopped container's files it always reaches.
     */
    boolean archivesWhileRunning(String container);

    /**
     * Reads what is at a path of a container, running or stopped, as a tar archive, a link followed
     * inside the container. The runtime's program has ended when this returns or throws.
     *
     * <p>For a last name with a {@code *} in it a runtime may find another file: the reader has to
     * compare the name in the archive. One in a folder's name is refused with {@link
     * org.fuin.porelo.runtime.ContainerException}.
     *
     * @param <T> What is made of it.
     * @param container Container name.
     * @param path An absolute path in the container.
     * @param limit How long it may take in all.
     * @param reader Reads the archive to its end. What it throws unchecked is thrown on and ends
     *     the reading; interrupting the calling thread ends it too.
     * @return What the reader made of it, once the runtime said that the archive is whole.
     * @throws org.fuin.porelo.core.process.CommandException When the runtime refuses, in its words,
     *     the limit passed or the archive ended early.
     */
    <T> T archive(String container, String path, Duration limit, OpenProgram.Answer<T> reader);

    /**
     * Tells what a look at a container's files from this machine has to know. A runtime that cannot
     * be asked throws {@link org.fuin.porelo.core.process.CommandException}.
     *
     * @param container Container name.
     * @return It.
     */
    TaskView view(String container);

    /**
     * Runs a program of Porelo's own where {@link #mounted} can be used, as the account's
     * containers see its files.
     *
     * @param program The program and its arguments.
     * @param input What it reads on its standard input.
     * @param limit How long it may take.
     * @return How it ended.
     * @throws org.fuin.porelo.core.process.CommandException When it cannot be run or took too long.
     */
    CommandResult beside(List<String> program, String input, Duration limit);

    /** Looks at a container's files. */
    @FunctionalInterface
    interface Look<T> {

        /**
         * Looks.
         *
         * @param root The folder of this machine that is the container's root for the moment. A
         *     link below it leads anywhere on this machine when it is followed as any other.
         * @return What was found.
         * @throws IOException When it cannot be read.
         */
        T at(Path root) throws IOException;
    }

    /**
     * Has a container's files on this machine for the time of one look; nothing is started, and
     * nothing below the root is ever removed.
     *
     * @param <T> What is found.
     * @param id The {@link TaskView#id}.
     * @param look Looks.
     * @param left Told when the files could not be let go again, in the runtime's words.
     * @return What was found.
     * @throws IOException When the look fails.
     * @throws org.fuin.porelo.core.process.CommandException When the runtime refuses.
     */
    <T> T mounted(String id, Look<T> look, Consumer<String> left) throws IOException;
}
