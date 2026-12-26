package org.fuin.porelo.app.model;

import java.nio.file.Path;
import java.util.Objects;
import org.fuin.porelo.app.account.UnclearAddress;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.core.project.RemoteAddress;
import org.fuin.porelo.gate.LocalRepository;
import org.jspecify.annotations.Nullable;

/** Git asked about the person's own checkout and settings, never about an organization. */
public final class LocalGit {

    private LocalGit() {}

    /**
     * Reads the address a checkout was taken from.
     *
     * @param runner Runs git.
     * @param checkout The checkout.
     * @return Its origin.
     */
    public static RemoteAddress origin(final CommandRunner runner, final Path checkout) {
        return LocalRepository.remote(runner, checkout, "origin");
    }

    /**
     * Returns an origin's address without its credential, for a caller that keeps, shows or names
     * something by it.
     *
     * @param origin The origin.
     * @return It, or "" for none.
     * @throws UnclearAddress When a password in it cannot be told apart from the rest.
     */
    public static String plain(final RemoteAddress origin) {
        final String plain = origin.plain();
        if (plain == null) {
            throw UnclearAddress.ofOrigin();
        }
        return plain;
    }

    /**
     * Returns the address a checkout was taken from without its credential, for a caller that only
     * compares it.
     *
     * @param runner Runs git.
     * @param checkout The checkout.
     * @return It, or "" for none and for one whose password cannot be told apart.
     */
    public static String knownOrigin(final CommandRunner runner, final Path checkout) {
        return Objects.requireNonNullElse(origin(runner, checkout).plain(), "");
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
