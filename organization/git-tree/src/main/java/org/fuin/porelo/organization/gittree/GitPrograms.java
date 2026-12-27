package org.fuin.porelo.organization.gittree;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import org.fuin.porelo.organization.OrganizationQuestions.Refused;
import org.fuin.porelo.organization.access.Refusals;
import org.fuin.porelo.wire.HostSystem;
import org.jspecify.annotations.Nullable;

/**
 * Says that a computer has no Git, or not the {@code ssh-keygen} Git checks signatures with, before
 * either is started: a program that does not start reads like a forge that does not answer.
 */
final class GitPrograms {

    /** Where macOS has a git that only offers to install the real one. */
    private static final Path OFFERING = Path.of("/usr/bin", TreeRepository.GIT);

    private GitPrograms() {}

    /**
     * Refuses a computer without the programs. The {@code ssh-keygen} of Windows' git is on no path
     * and is looked for by {@link #requireOfWindows}.
     *
     * @param system The system.
     * @param machine Its variables, by name.
     * @param toolsMissing Whether macOS has no command line tools, asked only where it matters.
     * @throws Refused {@code git-missing}, naming what to install.
     */
    static void require(
            final HostSystem system,
            final Function<String, @Nullable String> machine,
            final BooleanSupplier toolsMissing) {
        require(system, machine, toolsMissing, OFFERING);
    }

    /** As above, with the git that only offers to install the real one given, for a test. */
    static void require(
            final HostSystem system,
            final Function<String, @Nullable String> machine,
            final BooleanSupplier toolsMissing,
            final Path offering) {
        final String path = machine.apply("PATH");
        final String all = path == null ? "/usr/bin:/bin" : path;
        final Path git = found(system, all, TreeRepository.GIT);
        if (git == null
                || system == HostSystem.MACOS
                        && leadsTo(git, offering)
                        && toolsMissing.getAsBoolean()) {
            throw missing(
                    "Git is not installed on this computer, and Porelo reads the organization with"
                            + " it. "
                            + install(system, TreeRepository.GIT));
        }
        if (system != HostSystem.WINDOWS && found(system, all, TreeRepository.SSH_KEYGEN) == null) {
            throw missing(
                    "ssh-keygen is not installed on this computer, and Porelo checks the"
                            + " organization's signatures with it. "
                            + install(system, "the OpenSSH client"));
        }
    }

    /**
     * Refuses a git of Windows that has no {@code ssh-keygen} of its own.
     *
     * @param keygen Where it would be.
     * @throws Refused {@code git-missing}, naming what to install.
     */
    static void requireOfWindows(final Path keygen) {
        if (!Files.isRegularFile(keygen)) {
            throw missing(
                    "The Git on this computer has no ssh-keygen of its own, and Porelo checks the"
                            + " organization's signatures with it. "
                            + install(HostSystem.WINDOWS, TreeRepository.GIT));
        }
    }

    /** Whether a git is that one, or a link to it from another folder. */
    private static boolean leadsTo(final Path git, final Path offering) {
        try {
            return git.toRealPath().equals(offering);
        } catch (final IOException ex) {
            // Not known to be another: xcode-select is asked, which opens nothing.
            return true;
        }
    }

    private static @Nullable Path found(
            final HostSystem system, final String path, final String program) {
        final boolean windows = system == HostSystem.WINDOWS;
        for (final String folder : path.split(windows ? ";" : ":")) {
            // Windows takes a folder in quotes too.
            final String plain = windows ? folder.replace("\"", "") : folder;
            if (plain.isBlank()) {
                continue;
            }
            try {
                final Path at = Path.of(plain).resolve(windows ? program + ".exe" : program);
                // Git starts in a folder of its own, where a relative one names another place.
                if (at.isAbsolute() && Files.isRegularFile(at) && Files.isExecutable(at)) {
                    return at;
                }
            } catch (final InvalidPathException ex) {
                // No folder, so no program in it.
            }
        }
        return null;
    }

    private static String install(final HostSystem system, final String named) {
        return switch (system) {
            case WINDOWS -> "Install Git for Windows, then try again.";
            case MACOS ->
                    "Install Apple's command line tools with 'xcode-select --install', then try"
                            + " again.";
            case LINUX -> "Install " + named + ", then try again.";
        };
    }

    private static Refused missing(final String words) {
        return new Refused(Refusals.GIT_MISSING, words, null);
    }
}
