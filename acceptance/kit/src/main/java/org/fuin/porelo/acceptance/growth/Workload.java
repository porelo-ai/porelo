package org.fuin.porelo.acceptance.growth;

/**
 * One run of the chain a growth check measures, at a size fixed when it was made.
 *
 * <p>What it needs is made before, in {@link Sized#at(int)}, so that only the run itself is
 * measured. A workload that holds resources implements {@link AutoCloseable} too, and is closed
 * once its size is measured.
 */
@FunctionalInterface
public interface Workload {

    /**
     * Runs the chain once.
     *
     * @throws Exception If the chain fails; the check fails with it.
     */
    void run() throws Exception;

    /** Makes the workload of each size. */
    @FunctionalInterface
    interface Sized {

        /**
         * Makes what a run at this size needs.
         *
         * @param size The size, in the unit the check names.
         * @return The workload of that size.
         * @throws Exception If it cannot be made; the check fails with it.
         */
        Workload at(int size) throws Exception;
    }
}
