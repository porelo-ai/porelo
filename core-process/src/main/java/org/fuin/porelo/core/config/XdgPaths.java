package org.fuin.porelo.core.config;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.function.Supplier;
import org.fuin.porelo.wire.HostSystem;
import org.jspecify.annotations.Nullable;

/**
 * The XDG base directories Porelo uses.
 *
 * <p>Resolved from the environment on construction rather than read on every access, so that a
 * process cannot see the layout change underneath it. Nothing here creates directories: a command
 * that needs one creates it, and a command that only reads must not have the side effect.
 *
 * @param config Where {@code config.yml} lives, {@code $XDG_CONFIG_HOME/porelo}; on Windows {@code
 *     %APPDATA%\porelo}.
 * @param data Installed hooks, images and other durable files, {@code $XDG_DATA_HOME/porelo}.
 * @param state Logs and audit trails, {@code $XDG_STATE_HOME/porelo}.
 * @param runtime Sockets, {@code $XDG_RUNTIME_DIR/porelo}; without that variable a folder below the
 *     state on macOS and Windows, which have no such place.
 */
public record XdgPaths(Path config, Path data, Path state, Path runtime, Path home) {

    private static final String APPLICATION = "porelo";

    /**
     * Returns the combined system and account certificate bundle for host git.
     *
     * @return The generated PEM file, which need not exist.
     */
    public Path gitCaCertificates() {
        return state.resolve("git-ca-certificates.pem");
    }

    /**
     * Resolves the paths from the current environment.
     *
     * @return Paths for this user.
     */
    public static XdgPaths current() {
        if (RealAccount.refused()) {
            throw RealAccount.refusal("XdgPaths.current()");
        }
        return of(System::getenv, home(System::getenv));
    }

    /**
     * Returns this account's home directory, from the environment first.
     *
     * <p><strong>{@code $HOME} before {@code user.home}.</strong> Java reads {@code user.home} from
     * the password database rather than from the environment, and a native image reads it once - so
     * a command run with a different {@code HOME} still answered about the real account. Every
     * other path here follows the environment, and one that did not made a listing of *this
     * machine's* ssh keys answer about somebody else's: measured 2026-09-19, where it listed the
     * operator's own keys while running against a throwaway home.
     *
     * @param environment Where to look, so this can be tested without touching the real one.
     * @return The home directory.
     */
    public static Path home(final java.util.function.Function<String, String> environment) {
        final String said = environment.apply("HOME");
        return said == null || said.isBlank()
                ? Path.of(System.getProperty("user.home"))
                : Path.of(said);
    }

    /**
     * Resolves the paths from a given environment. Exists so the resolution rules can be tested
     * without touching the real environment.
     *
     * @param env Environment lookup.
     * @param home The user's home directory.
     * @return Resolved paths.
     */
    public static XdgPaths of(EnvironmentLookup env, Path home) {
        return of(env, home, HostSystem.current());
    }

    /** Takes the system, for a test. */
    static XdgPaths of(final EnvironmentLookup env, final Path home, final HostSystem system) {
        return new XdgPaths(
                system == HostSystem.WINDOWS
                        ? base(env, "APPDATA", () -> home.resolve("AppData/Roaming"))
                        : base(env, "XDG_CONFIG_HOME", () -> home.resolve(".config")),
                base(env, "XDG_DATA_HOME", () -> home.resolve(".local/share")),
                base(env, "XDG_STATE_HOME", () -> home.resolve(".local/state")),
                base(
                        env,
                        "XDG_RUNTIME_DIR",
                        () ->
                                system == HostSystem.LINUX
                                        ? Path.of("/run/user").resolve(String.valueOf(uid()))
                                        : home.resolve(".local/state/porelo/run")),
                // Kept rather than only consulted. One thing Porelo makes is for a person to open
                // in their own editor, and none of the four directories above is somewhere a person
                // or a file dialog looks.
                home);
    }

    private static Path base(EnvironmentLookup env, String variable, Supplier<Path> fallback) {
        // The specification says a relative value must be ignored, not resolved against the current
        // directory - a container runtime is the last place to want that ambiguity.
        return Optional.ofNullable(env.get(variable))
                .filter(value -> !value.isBlank())
                .map(Path::of)
                .filter(Path::isAbsolute)
                .orElseGet(fallback)
                .resolve(APPLICATION);
    }

    /**
     * Returns the id of the user this process runs as.
     *
     * @return The real user id.
     */
    public static long uid() {
        // Read from /proc rather than through com.sun.security.auth.module.UnixSystem, which needs
        // reflection metadata in a native image, or through FFM, which this package has no other
        // reason to touch. Only used when XDG_RUNTIME_DIR is unset.
        try {
            for (final String line : Files.readAllLines(Path.of("/proc/self/status"))) {
                if (line.startsWith("Uid:")) {
                    return Long.parseLong(line.split("\\s+")[1]);
                }
            }
            throw new IllegalStateException("No 'Uid:' line in /proc/self/status");
        } catch (IOException ex) {
            throw new IllegalStateException("Cannot determine the current user id", ex);
        }
    }

    /** Reads a single environment variable. */
    @FunctionalInterface
    public interface EnvironmentLookup {

        /**
         * Returns the value of a variable.
         *
         * @param name Variable name.
         * @return Value, or {@code null} if unset.
         */
        @Nullable String get(String name);
    }
}
