package org.fuin.porelo.app.account;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.WindowsFolders;
import org.fuin.porelo.wire.HostSystem;
import org.fuin.porelo.wire.ProgramWriters;
import org.fuin.porelo.wire.SystemProgram;
import org.jspecify.annotations.Nullable;

/**
 * KeePassXC's two programs at the one place each system has them. They get the master password, so
 * neither is searched in {@code PATH}, and neither is started where another account could change
 * it.
 *
 * @param system The system they are for.
 * @param cli {@code keepassxc-cli}, which opens the database.
 * @param window KeePassXC itself: locked and asked to show a database.
 * @param writers Who else could change one of them.
 */
public record KeePassXcPrograms(HostSystem system, Path cli, Path window, Writers writers) {

    /** What KeePassXC and the libraries of Windows look for: its folders and the person's. */
    private static final List<String> NEEDED =
            List.of(
                    "SystemRoot",
                    "SystemDrive",
                    "USERPROFILE",
                    "APPDATA",
                    "LOCALAPPDATA",
                    "TEMP",
                    "TMP");

    /** Says who else could change a program that is there. */
    @FunctionalInterface
    public interface Writers {

        /**
         * Judges one of the programs.
         *
         * @param program Its whole path.
         * @return Why it may not be started, or {@code null} when it may.
         */
        @Nullable String refusal(Path program);
    }

    /**
     * Returns the place of a system.
     *
     * @param system The system.
     * @param programFolder On Windows the program folder Windows itself names; unused elsewhere.
     * @return The programs there.
     */
    public static KeePassXcPrograms of(final HostSystem system, final Path programFolder) {
        return switch (system) {
            case LINUX ->
                    new KeePassXcPrograms(
                            system,
                            Path.of("/usr/bin/keepassxc-cli"),
                            Path.of("/usr/bin/keepassxc"),
                            KeePassXcPrograms::notRoots);
            case MACOS -> {
                final Path inside = Path.of("/Applications/KeePassXC.app/Contents/MacOS");
                yield new KeePassXcPrograms(
                        system,
                        inside.resolve("keepassxc-cli"),
                        inside.resolve("KeePassXC"),
                        ProgramWriters::refusal);
            }
            case WINDOWS -> {
                final Path inside = programFolder.resolve("KeePassXC");
                yield new KeePassXcPrograms(
                        system,
                        inside.resolve("keepassxc-cli.exe"),
                        inside.resolve("KeePassXC.exe"),
                        ProgramWriters::refusal);
            }
        };
    }

    /**
     * Returns the programs of this machine.
     *
     * @return The programs at their one place here.
     */
    public static KeePassXcPrograms here() {
        final HostSystem system = HostSystem.current();
        if (system != HostSystem.WINDOWS) {
            return of(system, Path.of("/"));
        }
        try {
            return of(system, WindowsFolders.programs());
        } catch (IOException ex) {
            final KeePassXcPrograms usual = of(system, Path.of("C:\\Program Files"));
            return new KeePassXcPrograms(
                    system, usual.cli(), usual.window(), each -> String.valueOf(ex.getMessage()));
        }
    }

    /**
     * Prepares a call that is not run to its end by a runner.
     *
     * @param command The call.
     * @return What starts it, in the command's folder and environment.
     */
    public static ProcessBuilder builder(final Command command) {
        final ProcessBuilder builder = new ProcessBuilder(command.arguments());
        final Path folder = command.workingDirectory();
        if (folder != null) {
            builder.directory(folder.toFile());
        }
        if (!command.inheritsEnvironment()) {
            builder.environment().clear();
        }
        builder.environment().putAll(command.environment());
        return builder;
    }

    /**
     * Judges a program of Linux: every step to it is root's, and nobody else may write it.
     *
     * @param program Its whole path.
     * @return Why it may not be started, or {@code null} when it may.
     */
    public static @Nullable String notRoots(final Path program) {
        try {
            SystemProgram.at(program);
            return null;
        } catch (UncheckedIOException ex) {
            return ex.getMessage();
        }
    }

    /**
     * Returns the call of one of the two. On Windows it starts in KeePassXC's own folder and gets
     * the few variables it needs, so that neither a folder nor a {@code PATH} of the person's
     * chooses a library it loads.
     *
     * @param context The machine.
     * @param program One of the two.
     * @param arguments Its arguments.
     * @return The command.
     */
    public Command call(
            final AccountContext context, final Path program, final String... arguments) {
        final List<String> words = new ArrayList<>(List.of(program.toString()));
        words.addAll(List.of(arguments));
        final Command plain = Command.of(words);
        if (system != HostSystem.WINDOWS) {
            return plain.withEnvironment(Map.of("LC_ALL", "C"));
        }
        final Map<String, String> chosen = new LinkedHashMap<>();
        for (final String name : NEEDED) {
            final String value = context.environment().apply(name);
            if (value != null) {
                chosen.put(name, value);
            }
        }
        // The password goes over a pipe, whose bytes KeePassXC reads in the console's own code.
        chosen.put("ENCODING_OVERRIDE", "UTF-8");
        // Its words are read in English where its own settings choose no language.
        chosen.put("LANG", "C");
        return plain.in(folder()).withChosenEnvironment(chosen);
    }

    /** Returns the folder both lie in. */
    private Path folder() {
        return Objects.requireNonNull(cli.getParent(), "a program is named by its whole path");
    }

    /**
     * Looks whether both are there.
     *
     * @return The first of the two that is not, or {@code null}.
     */
    public @Nullable Path missing() {
        for (final Path each : List.of(cli, window)) {
            if (Files.notExists(each, LinkOption.NOFOLLOW_LINKS)) {
                return each;
            }
        }
        return null;
    }

    /**
     * Judges both.
     *
     * @return Why one of the two may not be started, or {@code null} when both may.
     */
    public @Nullable String refusal() {
        final String refused = writers.refusal(cli);
        return refused != null ? refused : writers.refusal(window);
    }
}
