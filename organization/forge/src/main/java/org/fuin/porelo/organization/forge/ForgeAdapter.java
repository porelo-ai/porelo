package org.fuin.porelo.organization.forge;

import java.util.function.Function;
import org.fuin.porelo.build.api.InstalledAdminWriter;
import org.fuin.porelo.build.api.InstalledDirectoryReader;
import org.fuin.porelo.build.api.InstalledReviewReader;

/**
 * One installed forge adapter, started for each question and ended after it, so no process outlives
 * the call that needed it.
 */
public interface ForgeAdapter {

    /**
     * Asks the adapter's directory service.
     *
     * @param ask What is asked, on one started adapter.
     * @param <T> What it answers.
     * @return The answer.
     * @throws org.fuin.porelo.build.api.BuildReaderException When the adapter cannot be started or
     *     serves no directory.
     */
    <T> T directory(Function<InstalledDirectoryReader, T> ask);

    /**
     * Asks the adapter's review service, for whose account a token is.
     *
     * @param ask What is asked, on one started adapter.
     * @param <T> What it answers.
     * @return The answer.
     * @throws org.fuin.porelo.build.api.BuildReaderException When the adapter cannot be started or
     *     serves no review.
     */
    <T> T review(Function<InstalledReviewReader, T> ask);

    /**
     * Asks the adapter's administration service.
     *
     * @param ask What is asked, on one started adapter.
     * @param <T> What it answers.
     * @return The answer.
     * @throws org.fuin.porelo.build.api.BuildReaderException When the adapter cannot be started or
     *     serves no administration.
     */
    <T> T admin(Function<InstalledAdminWriter, T> ask);
}
