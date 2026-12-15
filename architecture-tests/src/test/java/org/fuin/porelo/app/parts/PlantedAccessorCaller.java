package org.fuin.porelo.app.parts;

import java.util.function.Supplier;
import org.fuin.porelo.app.base.PoreloContext;

/**
 * A class that reaches the runtime by a method reference and the vault from a nested class, both
 * through the context, as no new class may; read only by {@code ContextAccessorCallersTest}.
 */
public final class PlantedAccessorCaller {

    private PlantedAccessorCaller() {}

    /**
     * Returns the runtime, through a reference to the accessor.
     *
     * @param machine The context, under a name the scan does not look for.
     * @return The runtime, typed as nothing in particular.
     */
    public static Object runtime(final PoreloContext machine) {
        final Supplier<Object> runtime = machine::runtime;
        return runtime.get();
    }

    /** A nested class, which counts as its top-level class. */
    public static final class Inner {

        private Inner() {}

        /**
         * Returns the vault.
         *
         * @param machine The context.
         * @return The vault, typed as nothing in particular.
         */
        public static Object vault(final PoreloContext machine) {
            return machine.vault();
        }
    }
}
