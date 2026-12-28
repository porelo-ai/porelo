package org.fuin.porelo.app.gate;

import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.TaskTarget;
import org.fuin.porelo.app.taskstate.TaskIdentities;

/** The task a person means for its held items: by its container's name or by its own. */
final class HeldTask {

    private HeldTask() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Finds the task. A container's name with a record is taken as it is, so the held items of a
     * task are reached without the container runtime.
     *
     * @param context The machine.
     * @param given What the person typed.
     * @return What was found.
     */
    static TaskTarget.Found of(final PoreloContext context, final String given) {
        return Files.isDirectory(
                        context.paths().tasks().taskRecord(given), LinkOption.NOFOLLOW_LINKS)
                ? taken(given)
                : TaskTarget.resolve(context, given, Path.of("."), null);
    }

    /**
     * Takes a name as the task's container.
     *
     * @param container The name.
     * @return It, found.
     */
    static TaskTarget.Found taken(final String container) {
        return new TaskTarget.Found(container, "", 0);
    }

    /**
     * Tells whether several tasks have the name, which is refused in every command's words.
     *
     * @param found What was found.
     * @return True for several.
     */
    static boolean several(final TaskTarget.Found found) {
        return found.reason() == TaskIdentities.Reason.AMBIGUOUS;
    }
}
