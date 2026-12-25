package org.fuin.porelo.app.task;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.app.model.TaskSecrets;
import org.fuin.porelo.app.taskstate.TaskHelpers;
import org.fuin.porelo.wire.Directories;
import org.jspecify.annotations.Nullable;

/**
 * The files a task's brokers read its tokens from. The container holds the same tokens in its
 * environment and its build tools' settings for as long as it exists, so a token is only ever put
 * back, never made anew.
 */
final class BrokerTokens {

    /** What a token stands for. */
    enum Kind {
        /** The credential broker's first credential. */
        FIRST,
        /** A further credential of it. */
        ROUTE,
        /** The task's package repositories, all of them. */
        REPOSITORIES
    }

    /**
     * One token a recorded broker answers to.
     *
     * @param credential The credential it stands for, empty for the package repositories'.
     * @param file Its file.
     * @param kind What it stands for.
     */
    record Needed(String credential, Path file, Kind kind) {

        /** The token as the vault kept it, or {@code null} when it did not. */
        @Nullable String kept(final TaskSecrets.Tokens tokens) {
            final String token =
                    switch (kind) {
                        case FIRST -> tokens.provider();
                        case ROUTE -> tokens.routes().get(credential);
                        case REPOSITORIES -> tokens.repositories();
                    };
            return token == null || token.isBlank() ? null : token;
        }

        /** Whether the file is missing or empty. One that cannot be read the broker refuses. */
        private boolean missing() {
            try {
                return Files.readString(file, StandardCharsets.UTF_8).isBlank();
            } catch (NoSuchFileException ex) {
                return true;
            } catch (IOException ex) {
                return false;
            }
        }

        /** Names it, never the token. */
        String said() {
            return kind == Kind.REPOSITORIES
                    ? "the task's token for its package repositories (" + file + ")"
                    : "the task's token for the credential '" + credential + "' (" + file + ")";
        }
    }

    private BrokerTokens() {}

    /**
     * Returns the tokens the recorded brokers need.
     *
     * @param recorded The helpers the task's start recorded.
     * @param state The task's state directory.
     * @return Them, none for a task without a broker.
     */
    static List<Needed> of(final TaskHelpers recorded, final Path state) {
        final List<Needed> needed = new ArrayList<>();
        for (final TaskHelpers.Helper helper : recorded.helpers()) {
            if (CredentialWiring.REPOSITORY_BROKER.equals(helper.name())) {
                needed.add(
                        new Needed(
                                "", state.resolve(TaskSecrets.REPOSITORY_FILE), Kind.REPOSITORIES));
            }
            if (!CredentialWiring.BROKER.equals(helper.name())) {
                continue;
            }
            final List<String> command = helper.command();
            needed.add(
                    new Needed(
                            after(command, "--credential"),
                            state.resolve(TaskSecrets.PROVIDER_FILE),
                            Kind.FIRST));
            for (int at = 0; at + 1 < command.size(); at++) {
                if ("--route".equals(command.get(at))) {
                    final String name = command.get(at + 1).split("=", 2)[0];
                    needed.add(
                            new Needed(
                                    name,
                                    state.resolve(TaskSecrets.ROUTES_DIRECTORY)
                                            .resolve(name + ".token"),
                                    Kind.ROUTE));
                }
            }
        }
        return List.copyOf(needed);
    }

    private static String after(final List<String> command, final String option) {
        final int at = command.indexOf(option);
        return at < 0 || at + 1 >= command.size() ? "" : command.get(at + 1);
    }

    /**
     * Returns those whose file is missing or empty.
     *
     * @param recorded The helpers the task's start recorded.
     * @param state The task's state directory.
     * @return Them.
     */
    static List<Needed> missing(final TaskHelpers recorded, final Path state) {
        return of(recorded, state).stream().filter(Needed::missing).toList();
    }

    /**
     * Writes one token through a file beside it, so a reader finds the whole token or none.
     *
     * @param file The token's file.
     * @param token The token.
     * @throws IOException When it cannot be written.
     */
    static void write(final Path file, final String token) throws IOException {
        final Path folder = java.util.Objects.requireNonNull(file.getParent(), "folder");
        if (!Files.isDirectory(folder)) {
            Directories.create(folder);
            Files.setPosixFilePermissions(folder, PosixFilePermissions.fromString("rwx------"));
        }
        // Made owner-only before the token is in it.
        final Path beside = Files.createTempFile(folder, ".token", "");
        try {
            Files.writeString(beside, token, StandardCharsets.UTF_8);
            Files.move(beside, file, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(beside);
        }
    }
}
