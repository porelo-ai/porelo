package org.fuin.porelo.core.process;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import org.fuin.porelo.telemetry.Telemetry;
import org.jspecify.annotations.Nullable;

/**
 * The telemetry of this process, one for its whole life: every program it starts and every line it
 * says belongs to the same one.
 *
 * <p>Only a program's own entry point opens one and puts it here. Until then, and in a program that
 * opens none, it records nothing.
 */
public final class RunningTelemetry {

    private static final AtomicReference<Telemetry> CURRENT =
            new AtomicReference<>(Telemetry.off());

    private RunningTelemetry() {}

    /**
     * Returns the telemetry in use.
     *
     * @return One that records nothing unless the program's entry point opened its own.
     */
    public static Telemetry current() {
        return Objects.requireNonNull(CURRENT.get(), "never set to null");
    }

    /**
     * Puts a telemetry in place, as a program does at its start and a test does around itself.
     *
     * @param telemetry The telemetry.
     * @return The one it replaced, for a test to put back.
     */
    public static Telemetry install(final Telemetry telemetry) {
        return Objects.requireNonNull(
                CURRENT.getAndSet(Objects.requireNonNull(telemetry)), "never set to null");
    }

    /**
     * Returns the trace a program started now belongs to.
     *
     * @return The text of a {@code traceparent}, or {@code null} when this thread records nothing.
     */
    public static @Nullable String trace() {
        return current().current().trace();
    }
}
