package org.fuin.porelo.app.kernel;

import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.wire.ChosenEnvironment;

/**
 * The environment the message filter and every transport start from: chosen, never the caller's
 * whole one.
 *
 * <p><strong>What the caller had does not decide what they do</strong> (decided on 2026-09-30).
 * Inherited, a {@code PORELO_}-prefixed switch in the shell that started Porelo could turn off the
 * filter's checks or a transport's certificate checks; an outer agent's session variables reached
 * them too. They get what a process needs to find its tools, its home and its account's user
 * services - and exactly what Porelo hands them on top.
 */
public final class HelperEnvironment {

    private HelperEnvironment() {}

    /**
     * Returns a helper's command, starting from the chosen environment.
     *
     * @param command What runs the helper, with what Porelo hands it.
     * @return The same, with nothing else of the caller's.
     */
    public static Command chosen(Command command) {
        return command.withChosenEnvironment(ChosenEnvironment.base(System.getenv()));
    }
}
