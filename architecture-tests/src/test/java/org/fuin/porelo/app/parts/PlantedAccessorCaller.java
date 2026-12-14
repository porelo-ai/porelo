package org.fuin.porelo.app.parts;

import java.util.function.Supplier;
import org.fuin.porelo.app.base.PoreloContext;

/**
 * A class that reaches the task runner by a method reference and the vault from a nested class,
 * both through the context, as no new class may; read only by {@code ContextAccessorCallersTest}.
 */
public final class PlantedAccessorCaller {

    private PlantedAccessorCaller() {}

    /**
     * Returns the task runner, through a reference to the accessor.
     *
     * @param machine The context, under a name the scan does not look for.
     * @return The runner, typed as nothing in particular.
     */
    public static Object runner(final PoreloContext machine) {
        final Supplier<Object> tasks = machine::tasks;
        return tasks.get();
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
