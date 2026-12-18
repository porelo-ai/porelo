package org.fuin.porelo.app.task;

import java.io.PrintWriter;
import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.app.base.PoreloContext;

/**
 * Says which sources moved past a checkout, and pulls them, for a start that offers it.
 *
 * <p>Plugged in by the binary: a checkout's subtrees are read and pulled by the project's area,
 * which the task's area does not depend on.
 */
public interface MovedSources {

    /**
     * Returns the subtrees whose confirmed source has newer commits than the checkout took.
     *
     * @param context The machine.
     * @param checkout The checkout's top level.
     * @return Their directories; none where no address is confirmed. One that cannot be asked is
     *     left out, since the start's own check names it.
     */
    List<String> moved(PoreloContext context, Path checkout);

    /**
     * Pulls them, as {@code porelo task subtrees pull} does, and says how each ended.
     *
     * @param context The machine.
     * @param checkout The checkout's top level.
     * @param directories The directories.
     * @param said Where it is said.
     * @return Whether every one is up to date now.
     */
    boolean pull(PoreloContext context, Path checkout, List<String> directories, PrintWriter said);
}
