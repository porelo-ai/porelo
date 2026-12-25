package org.fuin.porelo.daemon;

import java.io.IOException;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.SocketChannel;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import org.fuin.porelo.core.process.CalledOff;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.wire.LimitFactors;
import org.jspecify.annotations.Nullable;

/**
 * The daemon's environment with the person's SSH agent as it is now.
 *
 * <p>The daemon can start before the desktop names an agent, and keeps the environment it started
 * with. So where {@code SSH_AUTH_SOCK} is asked for, the person's systemd is asked each time, and
 * that one variable alone is taken from it: only while it names a socket of this account that takes
 * a connection. Otherwise the answer is the one the daemon started with.
 */
final class AgentSocket implements UnaryOperator<String> {

    static final String VARIABLE = "SSH_AUTH_SOCK";

    private static final Duration ASKING = Duration.ofSeconds(3);

    private final CommandRunner runner;

    private final Supplier<LimitFactors> limits;

    private final UnaryOperator<String> started;

    private final LongSupplier uid;

    /**
     * Constructor.
     *
     * @param runner Asks systemd.
     * @param limits The account's factors.
     * @param started The environment the daemon started with.
     * @param uid This account.
     */
    AgentSocket(
            final CommandRunner runner,
            final Supplier<LimitFactors> limits,
            final UnaryOperator<String> started,
            final LongSupplier uid) {
        this.runner = runner;
        this.limits = limits;
        this.started = started;
        this.uid = uid;
    }

    @Override
    public @Nullable String apply(final String name) {
        if (VARIABLE.equals(name)) {
            final String now = named();
            if (now != null && answers(now)) {
                return now;
            }
        }
        return started.apply(name);
    }

    private @Nullable String named() {
        final CommandResult asked;
        try {
            asked =
                    runner.run(
                            Command.of("systemctl", "--user", "show-environment")
                                    .withTimeout(limits.get().machines(ASKING)));
        } catch (final CommandException ex) {
            CalledOff.passOn(ex);
            return null;
        }
        if (!asked.successful()) {
            return null;
        }
        // A value systemd had to quote is no path an agent has: it names none that answers.
        return asked.standardOutput()
                .lines()
                .filter(line -> line.startsWith(VARIABLE + "="))
                .map(line -> line.substring(VARIABLE.length() + 1))
                .findFirst()
                .orElse(null);
    }

    private boolean answers(final String socket) {
        try {
            final Path path = Path.of(socket);
            if (!path.isAbsolute()
                    || !(Files.getAttribute(path, "unix:uid") instanceof Integer owner)
                    || Integer.toUnsignedLong(owner) != uid.getAsLong()) {
                return false;
            }
            try (SocketChannel channel = SocketChannel.open(StandardProtocolFamily.UNIX)) {
                // An agent that takes no connection now is none to wait for.
                channel.configureBlocking(false);
                return channel.connect(UnixDomainSocketAddress.of(path));
            }
        } catch (final IOException | InvalidPathException ex) {
            return false;
        }
    }
}
