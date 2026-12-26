package org.fuin.porelo.app.task;

import java.nio.file.Path;
import org.fuin.porelo.app.account.ProjectSource;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.core.process.PersonMemory;
import org.fuin.porelo.core.project.Limits;
import org.fuin.porelo.core.project.ProjectException;
import org.jspecify.annotations.Nullable;

/**
 * Asks whether one more task fits the person's memory on this host: the one question a start, a
 * task brought back and {@code CanStart} share.
 */
final class StartMemory {

    private StartMemory() {}

    /**
     * Whether even a task without a limit of its own fits: then nothing of a start need be read to
     * weigh it.
     *
     * @param context The machine.
     * @return {@code true} when it fits or the person has no bound.
     */
    static boolean fitsAny(final PoreloContext context) {
        return PersonMemory.ofAccount(context.paths().xdg()).refusal(Long.MAX_VALUE) == null;
    }

    /**
     * Says why a task does not fit.
     *
     * @param context The machine.
     * @param limits What the task may use, as its project says.
     * @return The refusal, or {@code null} when it fits or the person has no bound.
     */
    static @Nullable String refusal(final PoreloContext context, final Limits limits) {
        return PersonMemory.ofAccount(context.paths().xdg()).refusal(most(limits));
    }

    /**
     * Says why a stopped task does not fit, for a caller that knows its project by name alone.
     *
     * @param context The machine.
     * @param project The task's project, or {@code null} when nothing recorded it.
     * @return The refusal, or {@code null} when it fits or the person has no bound.
     */
    static @Nullable String refusal(final PoreloContext context, final @Nullable String project) {
        // Its project is read only once a task of any limit would not fit.
        return fitsAny(context)
                ? null
                : PersonMemory.ofAccount(context.paths().xdg())
                        .refusal(most(limits(context, project)));
    }

    private static @Nullable Limits limits(
            final PoreloContext context, final @Nullable String project) {
        if (project == null) {
            return null;
        }
        try {
            final Path file = ProjectSource.resolve(context, project).file();
            return file == null ? null : context.projectReader().read(file).limits();
        } catch (final ProjectException ex) {
            return null;
        }
    }

    /** The most a task may use; one that says none, or says it as podman alone reads it, is one. */
    private static long most(final @Nullable Limits limits) {
        final String memory = limits == null ? null : limits.memory();
        if (memory == null) {
            return Long.MAX_VALUE;
        }
        try {
            final long bytes = Limits.bytes(memory, "limits.memory");
            // podman reads 0 as no limit.
            return bytes == 0 ? Long.MAX_VALUE : bytes;
        } catch (final ProjectException ex) {
            return Long.MAX_VALUE;
        }
    }
}
