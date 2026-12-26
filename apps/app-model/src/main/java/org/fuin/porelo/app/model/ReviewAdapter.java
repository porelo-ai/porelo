package org.fuin.porelo.app.model;

import java.io.IOException;
import java.nio.file.Path;
import java.util.UUID;
import java.util.function.Function;
import org.fuin.porelo.app.account.AccountContext;
import org.fuin.porelo.app.account.ForgeAdapters;
import org.fuin.porelo.app.account.HostForgeReviewLending;
import org.fuin.porelo.build.api.BuildReaderException;
import org.fuin.porelo.build.api.InstalledAdminWriter;
import org.fuin.porelo.build.api.InstalledReviewReader;
import org.fuin.porelo.core.process.AdapterCalls;
import org.fuin.porelo.wire.Directories;

/**
 * Starts an installed forge adapter for the questions Porelo asks it about an instance.
 *
 * <p>The adapter is found by its name only in the adapter directories of this machine, and each
 * call it answers is bounded by {@code InstalledBuildReader}'s call limit, 330 seconds under the
 * account's {@code services} factor; a wait an adapter does for the forge, such as for a new fork
 * to read, lies within that one call.
 */
public final class ReviewAdapter {

    private ReviewAdapter() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Starts the adapter on an owner-only socket of its own, asks, and stops it.
     *
     * @param context The machine.
     * @param adapter The adapter's name.
     * @param ask What is asked of it.
     * @param <T> What the question answers.
     * @return The answer.
     * @throws BuildReaderException When the adapter cannot be started or its socket made.
     */
    public static <T> T asking(
            final AccountContext context,
            final String adapter,
            final Function<InstalledReviewReader, T> ask) {
        try (InstalledReviewReader reader = started(context, adapter)) {
            return ask.apply(reader);
        }
    }

    /**
     * Starts the adapter for its review service on an owner-only socket of its own; the caller
     * closes it.
     *
     * @param context The machine.
     * @param adapter The adapter's name.
     * @return The started adapter.
     * @throws BuildReaderException When the adapter cannot be found, started or its socket made.
     */
    public static InstalledReviewReader started(
            final AccountContext context, final String adapter) {
        return new InstalledReviewReader(
                adapter,
                ForgeAdapters.of(context).catalog(),
                socket(context, adapter),
                context.limits(),
                AdapterCalls.to(adapter),
                HostForgeReviewLending.forReview(context));
    }

    /**
     * Starts the adapter for its administration service on an owner-only socket of its own; the
     * caller closes it.
     *
     * @param context The machine.
     * @param adapter The adapter's name.
     * @return The started adapter.
     * @throws BuildReaderException When the adapter cannot be found, started or its socket made, or
     *     serves no administration.
     */
    public static InstalledAdminWriter admin(final AccountContext context, final String adapter) {
        return new InstalledAdminWriter(
                adapter,
                ForgeAdapters.of(context).catalog(),
                socket(context, adapter),
                context.limits(),
                AdapterCalls.to(adapter),
                HostForgeReviewLending.forReview(context));
    }

    private static Path socket(final AccountContext context, final String adapter) {
        final Path socket =
                context.paths()
                        .xdg()
                        .runtime()
                        .resolve("porelo/credential-account-" + UUID.randomUUID() + ".sock");
        try {
            Directories.create(socket.getParent());
        } catch (IOException ex) {
            throw new BuildReaderException(
                    "cannot make the folder for " + adapter + "'s socket", ex);
        }
        return socket;
    }
}
