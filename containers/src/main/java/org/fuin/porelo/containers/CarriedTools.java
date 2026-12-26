package org.fuin.porelo.containers;

import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * The programs of the task's own image that Porelo runs in a build's container, by the command that
 * starts each there: a shell, {@code sleep} and {@code tar}, or a busybox that is several of them.
 *
 * @param carrier The folder they lie in, beside the loader that starts them.
 */
record CarriedTools(ContainerPolicy.Carrier carrier) {

    /** Where a container has the folder. */
    static final String MOUNT = "/.porelo";

    private static final String BUSYBOX = "busybox";

    private static final String TAR = "tar";

    private boolean has(final String name) {
        final Path file = carrier.folder().resolve(name);
        return Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS);
    }

    private List<String> command(final List<String> program) {
        final List<String> command =
                new ArrayList<>(List.of(MOUNT + "/" + carrier.loader(), "--library-path", MOUNT));
        command.add(MOUNT + "/" + program.getFirst());
        command.addAll(program.subList(1, program.size()));
        return command;
    }

    private @Nullable List<String> tool(final String name) {
        if (has(name)) {
            return List.of(name);
        }
        return has(BUSYBOX) ? List.of(BUSYBOX, name) : null;
    }

    /**
     * The command that runs a text of Porelo's own in the shell, which reads no file of the
     * container's before it.
     *
     * @param text The text, whose arguments follow the command.
     */
    List<String> shell(final String text) {
        final List<String> shell;
        if (has("bash")) {
            shell = List.of("bash", "-p", "-c", text, "sh");
        } else if (has("sh")) {
            shell = List.of("sh", "-p", "-c", text, "sh");
        } else if (has(BUSYBOX)) {
            // It has no -p, and reads a file only when it is asked to talk to a person.
            shell = List.of(BUSYBOX, "sh", "-c", text, "sh");
        } else {
            throw missing("a shell");
        }
        return command(shell);
    }

    /**
     * Tells whether the shell hands every variable on: the plain one of Debian and Ubuntu drops
     * those whose name is none in a shell, such as one with a dot.
     */
    boolean keepsEveryVariable() {
        return has("bash") || !has("sh");
    }

    List<String> sleep(final String time) {
        final List<String> sleep = tool("sleep");
        if (sleep == null) {
            throw missing("sleep");
        }
        final List<String> command = command(sleep);
        command.add(time);
        return command;
    }

    /** Whether tar is GNU's or another whole one, and not busybox's. */
    boolean wholeTar() {
        return has(TAR);
    }

    List<String> tar(final List<String> arguments) {
        final List<String> tar = tool(TAR);
        if (tar == null) {
            throw new Refused(
                    501,
                    "files are copied by the tar of the task's image, and it has none: add tar to"
                            + " the image and start the task anew");
        }
        final List<String> command = command(tar);
        command.addAll(arguments);
        return command;
    }

    private static EngineException missing(final String what) {
        return new EngineException(
                what
                        + " of the task's image, which starts a build's container, is missing on"
                        + " this host: start the task anew");
    }
}
