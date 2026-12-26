package org.fuin.porelo.core.process;

import java.nio.file.Path;
import java.util.List;
import java.util.function.BiFunction;
import org.jspecify.annotations.Nullable;

/** The git repository a command was started in. */
public final class LocalRepository {

    private LocalRepository() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Returns the root of the work tree holding a directory.
     *
     * @param runner Runs git.
     * @param directory Where to look.
     * @return The work tree root, or {@code null} when there is no repository.
     */
    @Nullable
    public static Path topLevel(CommandRunner runner, Path directory) {
        // git answers, so a worktree or submodule - where .git is a file - is recognized too.
        final CommandResult result =
                runner.run(
                        Command.of(
                                List.of(
                                        "git",
                                        "-C",
                                        directory.toString(),
                                        "rev-parse",
                                        "--show-toplevel")));
        if (!result.successful()) {
            return null;
        }
        final String path = result.standardOutput().strip();
        return path.isEmpty() ? null : Path.of(path);
    }

    /**
     * Reads the address of one of a repository's remotes.
     *
     * @param runner Runs git.
     * @param repository The repository.
     * @param name The remote's name.
     * @param form Made of the address git uses and the one the settings name.
     * @param <T> What holds both, and keeps a password in them from being shown.
     * @return Its address, both forms "" when there is no such remote.
     */
    public static <T> T remote(
            final CommandRunner runner,
            final Path repository,
            final String name,
            final BiFunction<String, String, T> form) {
        final CommandResult answered =
                name.startsWith("-")
                        ? null
                        : runner.run(
                                Command.of(
                                        "git",
                                        "-C",
                                        repository.toString(),
                                        "remote",
                                        "get-url",
                                        name));
        final String address =
                answered != null && answered.successful() ? answered.standardOutput().strip() : "";
        return form.apply(address, address.isEmpty() ? "" : configured(runner, repository, name));
    }

    /** The first address the settings name, an empty one taking back those before it, or "". */
    private static String configured(
            final CommandRunner runner, final Path repository, final String name) {
        final CommandResult listed =
                runner.run(
                        Command.of(
                                "git",
                                "-C",
                                repository.toString(),
                                "config",
                                "-z",
                                "--get-all",
                                "remote." + name + ".url"));
        String first = "";
        if (listed.successful()) {
            for (final String each : listed.standardOutput().split("\0")) {
                if (first.isEmpty() || each.isEmpty()) {
                    first = each;
                }
            }
        }
        return first.strip();
    }
}
