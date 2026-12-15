package org.fuin.porelo.app.gate;

import static org.fuin.porelo.app.gate.HostArrivals.QUARANTINE;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;
import org.fuin.porelo.app.signing.AllowedSigner;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.CommandRunner;
import org.jspecify.annotations.Nullable;

/**
 * Runs arrival checks with only their chosen environment and removes their public scratch material.
 */
final class ArrivalProcesses {

    private final CommandRunner runner;

    private final Path repository;

    private final UnaryOperator<String> environment;

    ArrivalProcesses(CommandRunner runner, Path repository, UnaryOperator<String> environment) {
        this.runner = runner;
        this.repository = repository;
        this.environment = environment;
    }

    CommandResult keygen(String... arguments) {
        final List<String> all = new ArrayList<>(List.of("ssh-keygen"));
        all.addAll(List.of(arguments));
        return runner.run(Command.of(all).withChosenEnvironment(keygenEnvironment(environment)));
    }

    /**
     * Runs git on the repository: the quarantine passed on, none of the account's or the system's
     * configuration, no replacements, no prompt.
     */
    CommandResult git(String... arguments) {
        return gitWithInput(null, arguments);
    }

    /** Runs git as {@link #git(String...)} does, writing the given text to its standard input. */
    CommandResult gitWithInput(@Nullable String input, String... arguments) {
        final List<String> all =
                new ArrayList<>(
                        List.of(
                                "git",
                                "--no-replace-objects",
                                "-c",
                                "core.hooksPath=/dev/null",
                                "--git-dir",
                                repository.toAbsolutePath().toString()));
        all.addAll(List.of(arguments));
        final Map<String, String> chosen = new LinkedHashMap<>(base(environment));
        chosen.put("GIT_CONFIG_NOSYSTEM", "1");
        chosen.put("GIT_CONFIG_GLOBAL", "/dev/null");
        chosen.put("GIT_ATTR_NOSYSTEM", "1");
        chosen.put("GIT_NO_REPLACE_OBJECTS", "1");
        chosen.put("GIT_TERMINAL_PROMPT", "0");
        for (final String each : QUARANTINE) {
            final String value = environment.apply(each);
            if (value != null && !value.isEmpty()) {
                chosen.put(each, value);
            }
        }
        final Command command = Command.of(all).withChosenEnvironment(chosen);
        return runner.run(input == null ? command : command.withInput(input));
    }

    static Map<String, String> base(UnaryOperator<String> environment) {
        final String path = environment.apply("PATH");
        return Map.of(
                "PATH", path == null || path.isEmpty() ? "/usr/bin:/bin" : path, "LC_ALL", "C");
    }

    /**
     * ssh-keygen's: a time without {@code Z} is read as UTC here, on every OpenSSH; one ending in
     * {@code Z} is refused before 9.1.
     */
    static Map<String, String> keygenEnvironment(UnaryOperator<String> environment) {
        final Map<String, String> chosen = new LinkedHashMap<>(base(environment));
        chosen.put("TZ", "UTC");
        return chosen;
    }

    /** {@code TMPDIR} as the hook has it, else the system's temporary directory. */
    static Path scratchRoot(UnaryOperator<String> environment) {
        final String named = environment.apply("TMPDIR");
        return named != null && named.startsWith("/")
                ? Path.of(named)
                : Path.of(System.getProperty("java.io.tmpdir"));
    }

    static Path scratchDirectory(Path root) {
        try {
            return Files.createTempDirectory(root, "porelo-arrival-");
        } catch (IOException ex) {
            throw new UncheckedIOException(
                    "no scratch directory for ssh-keygen can be made in " + root, ex);
        }
    }

    static Path scratchFile(Path directory, String prefix, String content) {
        try {
            final Path file = Files.createTempFile(directory, prefix, "");
            Files.writeString(file, content, StandardCharsets.UTF_8);
            return file;
        } catch (IOException ex) {
            throw new UncheckedIOException(
                    "a scratch file for ssh-keygen cannot be written in " + directory, ex);
        }
    }

    static void remove(Path scratch) {
        try (var files = Files.newDirectoryStream(scratch)) {
            for (final Path file : files) {
                Files.deleteIfExists(file);
            }
            Files.deleteIfExists(scratch);
        } catch (IOException ex) {
            throw new UncheckedIOException("the scratch directory " + scratch + " stays", ex);
        }
    }

    static List<AllowedSigner> signerLines(
            CommandRunner runner, Path file, UnaryOperator<String> environment, Path scratch)
            throws IOException {
        try {
            return AllowedSigner.read(runner, file, keygenEnvironment(environment), scratch);
        } catch (IOException ex) {
            throw new IOException(file + ": " + ex.getMessage(), ex);
        }
    }
}
