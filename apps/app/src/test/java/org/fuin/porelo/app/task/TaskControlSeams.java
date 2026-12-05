package org.fuin.porelo.app.task;

import java.util.function.Function;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.messaging.HostPerson;

/**
 * Sets what a task's control reaches in a test, from the control's own package, so a test that also
 * sets another area's seams needs no field of either to be public.
 */
public final class TaskControlSeams {

    private TaskControlSeams() {}

    /**
     * Gives the control another way to reach the host.
     *
     * @param control The control under test.
     * @param hosts Makes the host's person for a context.
     */
    public static void hosts(
            final TaskControl control, final Function<PoreloContext, HostPerson> hosts) {
        control.hosts = hosts;
    }
}
