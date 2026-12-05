package org.fuin.porelo.app;

import java.io.IOException;
import java.nio.file.Path;
import java.util.UUID;
import java.util.function.Function;
import org.fuin.porelo.build.api.BuildReaderException;
import org.fuin.porelo.build.api.InstalledBuildReader;
import org.fuin.porelo.build.api.InstalledReviewReader;
import org.fuin.porelo.wire.Directories;

/** Starts an installed forge adapter for the questions Porelo asks it about an instance. */
final class ReviewAdapter {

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
    static <T> T asking(
            final PoreloContext context,
            final String adapter,
            final Function<InstalledReviewReader, T> ask) {
        final Path executable =
                InstalledBuildReader.find(adapter, ForgeAdapters.of(context).directories());
        final Path socket =
                context.paths()
                        .xdg()
                        .runtime()
                        .resolve("porelo/credential-account-" + UUID.randomUUID() + ".sock");
        try {
            Directories.create(socket.getParent());
        } catch (IOException ex) {
            throw new BuildReaderException(
                    "cannot make the folder for " + executable + "'s socket", ex);
        }
        try (InstalledReviewReader reader =
                new InstalledReviewReader(executable, adapter, socket, context.limits())) {
            return ask.apply(reader);
        }
    }
}
