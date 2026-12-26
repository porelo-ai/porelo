package org.fuin.porelo.app.model;

import java.nio.file.Path;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.gate.LocalRepository;
import org.jspecify.annotations.Nullable;

/** Git asked about the person's own checkout and settings, never about an organization. */
public final class LocalGit {

    private LocalGit() {}

    /**
     * Returns the question for the address a checkout was taken from.
     *
     * @param checkout The checkout.
     * @return The command.
     */
    public static Command origin(final Path checkout) {
        return Command.of("git", "remote", "get-url", "origin").in(checkout);
    }

    /**
     * Returns the address {@link #origin} answers as the settings hold it, before git expands it by
     * an {@code insteadOf}: the first, an empty one taking back those before it.
     *
     * @param runner Runs git.
     * @param checkout The checkout.
     * @return The address, or "" when the settings name none.
     */
    public static String configuredOrigin(final CommandRunner runner, final Path checkout) {
        final var listed =
                runner.run(
                        Command.of("git", "config", "-z", "--get-all", "remote.origin.url")
                                .in(checkout));
        String first = "";
        if (listed.successful()) {
            for (final String each : listed.standardOutput().split("\0")) {
                if (first.isEmpty() || each.isEmpty()) first = each;
            }
        }
        return first;
    }

    /**
     * Returns the top directory of the checkout holding a directory, as a start there finds it.
     *
     * @param runner Runs git.
     * @param directory The directory.
     * @return The top directory, or {@code null} when it is in no checkout.
     */
    public static @Nullable Path topLevel(final CommandRunner runner, final Path directory) {
        return LocalRepository.topLevel(runner, directory);
    }

    /**
     * Returns the question for one of the person's settings.
     *
     * @param field The setting's name.
     * @return The command.
     */
    public static Command config(final String field) {
        return Command.of("git", "config", "--get", field);
    }
}
