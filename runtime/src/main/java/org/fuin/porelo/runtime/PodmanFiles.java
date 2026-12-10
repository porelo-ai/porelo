package org.fuin.porelo.runtime;

import java.nio.file.Path;
import org.fuin.porelo.runtime.container.FileRead;
import org.fuin.porelo.runtime.container.TaskFiles;
import org.jspecify.annotations.Nullable;

/** Reads and writes files in a task's container through podman. */
final class PodmanFiles implements TaskFiles {

    private final PodmanSettings settings;

    private final Podman podman;

    /**
     * Constructor with the settings of the runtime it acts for.
     *
     * @param settings The runtime's settings.
     */
    PodmanFiles(final PodmanSettings settings) {
        this.settings = settings;
        this.podman = new Podman(settings);
    }

    @Override
    public FileRead read(
            final String container, final String path, final long most, final Path target) {
        final int exit = podman.readFile(container, path, most, target);
        return switch (exit) {
            case 0 -> new FileRead(FileRead.Outcome.READ, exit);
            case Podman.READ_MISSING -> new FileRead(FileRead.Outcome.MISSING, exit);
            case Podman.READ_LINKED -> new FileRead(FileRead.Outcome.LINKED, exit);
            case Podman.READ_NOT_A_FILE -> new FileRead(FileRead.Outcome.NOT_A_FILE, exit);
            default -> new FileRead(FileRead.Outcome.FAILED, exit);
        };
    }

    @Override
    public void copyOut(final String container, final String source, final Path target) {
        podman.copyOut(container, source, target);
    }

    @Override
    public @Nullable String write(
            final String container, final String path, final Path content, final String mode) {
        // Three calls rather than one shell script, so the path is only ever an argument.
        if (settings.started(podman.makeParentArguments(container, path), null) != 0) {
            return "Could not create the directory for " + path + " in " + container;
        }
        if (settings.started(podman.writeFileArguments(container, path), content) != 0) {
            return "Could not write " + path + " in " + container;
        }
        if (settings.started(podman.setModeArguments(container, path, mode), null) != 0) {
            return "Could not set the permissions of " + path + " in " + container;
        }
        return null;
    }
}
