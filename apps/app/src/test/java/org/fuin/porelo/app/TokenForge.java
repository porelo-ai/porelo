package org.fuin.porelo.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import org.fuin.porelo.app.account.GivenToken;
import org.fuin.porelo.app.account.KeePassXcPrograms;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.organization.ForgeDirectory;
import org.fuin.porelo.organization.IdentitySource;
import org.fuin.porelo.testing.OpeningRunner;
import org.jspecify.annotations.Nullable;

/** A forge that says who owns an organization only to a token, and the terminal it is typed at. */
public final class TokenForge implements GivenToken.Terminal {

    /** What the person types. */
    public static final String TYPED = "typed-test-token";

    private final IdentitySource says;

    /** Whether it answers to nobody without a token, as for a private organization. */
    public boolean closed = true;

    /** What a test looks at before the token is typed. */
    public Runnable before = () -> {};

    /** How often the person was asked. */
    public int asked;

    /** Every program started, with its environment. */
    public final List<Command> commands = new ArrayList<>();

    public TokenForge(final IdentitySource says) {
        this.says = says;
    }

    /** The forge as it answers to a token, or to none. */
    public IdentitySource asks(final @Nullable String token) {
        return new IdentitySource() {
            private boolean silent;

            @Override
            public Optional<Keys> keys(final String login) {
                return says.keys(login);
            }

            @Override
            public Optional<Boolean> owns(final String organisation, final String login) {
                silent = closed && !TYPED.equals(token);
                return silent ? Optional.empty() : says.owns(organisation, login);
            }

            @Override
            public Optional<String> cannotSay() {
                return silent ? Optional.of(ForgeDirectory.NO_TOKEN) : Optional.empty();
            }
        };
    }

    /** Runs what a machine runs, the organization's address standing for a folder. */
    public CommandRunner serving(
            final CommandRunner runner, final String address, final Path repository) {
        return new OpeningRunner(
                runner,
                command -> {
                    commands.add(command);
                    return runner.run(
                            new Command(
                                    command.arguments().stream()
                                            .map(
                                                    each ->
                                                            each.equals(address)
                                                                    ? repository.toString()
                                                                    : each)
                                            .toList(),
                                    command.workingDirectory(),
                                    command.environment(),
                                    command.input(),
                                    command.inheritsEnvironment(),
                                    command.binaryInput(),
                                    command.timeout(),
                                    command.limitInstead()));
                });
    }

    /** The files under a folder that hold the token. */
    public static List<Path> holdingTheToken(final Path folder) throws IOException {
        try (Stream<Path> files = Files.walk(folder)) {
            final List<Path> found = new ArrayList<>();
            for (final Path file : files.filter(Files::isRegularFile).toList()) {
                if (new String(Files.readAllBytes(file), StandardCharsets.ISO_8859_1)
                        .contains(TYPED)) {
                    found.add(file);
                }
            }
            return found;
        }
    }

    @Override
    public boolean there() {
        return true;
    }

    @Override
    public char[] secret(final String prompt) {
        before.run();
        asked++;
        return TYPED.toCharArray();
    }

    @Override
    public KeePassXcPrograms programs() {
        throw new AssertionError("no KeePassXC was named");
    }

    @Override
    public byte[] answer(final ProcessBuilder program) {
        throw new AssertionError("no KeePassXC was named");
    }
}
