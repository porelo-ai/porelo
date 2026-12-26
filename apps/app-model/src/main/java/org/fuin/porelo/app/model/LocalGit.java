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
