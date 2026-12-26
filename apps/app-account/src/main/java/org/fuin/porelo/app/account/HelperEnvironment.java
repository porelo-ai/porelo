package org.fuin.porelo.app.account;

import java.util.HashMap;
import java.util.Map;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.ProgramSpan;
import org.fuin.porelo.core.process.RunningTelemetry;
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

    /** The name a started program records itself under. */
    static final String SERVICE = ProgramSpan.SERVICE;

    /** The trace a started program belongs to, which Porelo alone sets. */
    static final String TRACE = ProgramSpan.TRACE;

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

    /**
     * Returns the command of a program that answers no calls, such as a transport or the filter,
     * starting from the chosen environment with the current trace, which no call can hand it. What
     * the command itself carries, such as a transport's secrets, sets nothing of telemetry.
     *
     * @param command What runs the program, with what Porelo hands it.
     * @param service The name it records itself under.
     * @return The same, with nothing else of the caller's.
     */
    public static Command traced(Command command, String service) {
        final Map<String, String> base = new HashMap<>(ChosenEnvironment.base(System.getenv()));
        trace(base, service);
        return command.without(ChosenEnvironment::ofTelemetry).withChosenEnvironment(base);
    }

    /**
     * Puts the service's name and the current trace into the environment of a program to start, and
     * keeps only the collector's settings that may be handed on.
     *
     * @param environment The environment, such as this process's whole one, changed in place.
     * @param service The name it records itself under.
     */
    public static void trace(Map<String, String> environment, String service) {
        ChosenEnvironment.handOnTelemetry(environment);
        environment.put(SERVICE, service);
        final String trace = RunningTelemetry.trace();
        if (trace == null) {
            // One left from whoever started this process is not the trace of this work.
            environment.remove(TRACE);
        } else {
            environment.put(TRACE, trace);
        }
    }
}
