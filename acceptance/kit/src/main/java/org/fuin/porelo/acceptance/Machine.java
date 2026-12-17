package org.fuin.porelo.acceptance;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import org.fuin.porelo.machines.Credential;
import org.fuin.porelo.machines.HostKey;
import org.fuin.porelo.machines.Ssh;
import org.jspecify.annotations.Nullable;

/**
 * The machine a scenario runs against.
 *
 * <p><strong>One suite, two targets.</strong> The same feature files run against the local VM while
 * somebody is working and against the rented machines in CI; which one is a property, not a copy of
 * the scenarios.
 *
 * <p><strong>What is here is what a scenario needs and a build tool does not.</strong> Connecting,
 * authenticating and running a command are {@link Ssh}, shared with the code that rents these
 * machines in the first place; the properties, the run-long connection, the terminal and the two
 * wrappers below are this suite's own.
 */
public final class Machine implements AutoCloseable {

    /**
     * The connections the run's scenarios share, one per account.
     *
     * <p><strong>One connection, many channels.</strong> A connection per scenario meant one TCP
     * handshake and one key exchange per scenario - around eighty in two minutes - and CI's sshd
     * answered "Connection refused" to two of them 145 seconds in, with nothing wrong on either
     * side: a client that opens and drops connections that fast looks like something worth
     * refusing. Measured by counting {@code Accepted publickey} in the machine's journal: about 80
     * connections and 15.7s before, 2 and 8.5s after. A terminal stays per scenario; that is a
     * channel on this connection, which is cheap.
     *
     * <p>Cucumber has a scenario scope and the JVM, nothing between, so the run's connections live
     * here as the JVM's scope, reached through {@link #shared()} and closed by an {@code AfterAll}.
     * A {@link World} holds its account's as a member; nothing else touches the field.
     */
    private static final java.util.Map<String, Machine> OPEN = new java.util.LinkedHashMap<>();

    private final Ssh ssh;

    private final String host;

    private final String user;

    private final Credential credential;

    private final HostKey hostKey;

    /**
     * Returns the connection of the account the calling thread acts as, opening it the first time
     * it is asked for.
     *
     * <p>One connection per account for the whole run: a connection per scenario got the suite
     * refused by sshd. Which account a thread acts as is {@link Accounts}'; with one account, as an
     * agent repository's run has, this is the run's one connection it always was.
     *
     * @return The machine, as this thread's account.
     * @throws IOException If it cannot be reached or the key is refused.
     */
    public static Machine shared() throws IOException {
        return forAccount(Accounts.forThisThread());
    }

    /**
     * Returns one account's connection, opening it the first time it is asked for.
     *
     * @param user The account.
     * @return The machine, as that account.
     * @throws IOException If it cannot be reached or the key is refused.
     */
    public static synchronized Machine forAccount(String user) throws IOException {
        Machine open = OPEN.get(user);
        if (open == null) {
            open = new Machine(user);
            OPEN.put(user, open);
        }
        return open;
    }

    /**
     * Closes every connection the run opened, after a last sweep on each account.
     *
     * <p>The sweep after each scenario runs before the run's own end, which may still start an
     * adapter: the last one catches what it left. Each line names its account, with what the sweeps
     * after stopped commands reported and no scenario logged.
     *
     * @throws IOException If one cannot be closed or swept; the others are closed all the same, and
     *     a sweep that did not report its count fails the run once every connection is closed.
     */
    public static synchronized void closeShared() throws IOException {
        final java.util.List<Machine> open = new java.util.ArrayList<>(OPEN.values());
        OPEN.clear();
        IOException failed = null;
        for (final Machine machine : open) {
            for (final String swept : machine.takeSweeps()) {
                System.out.println(machine.user + ": " + swept);
            }
            try {
                final String swept = machine.sweep();
                System.out.println(machine.user + ": " + swept + " at the run's end");
                if (!swept.startsWith(AdapterSweep.ENDED)) {
                    failed = kept(failed, new IOException(machine.user + ": " + swept));
                }
            } catch (IOException ex) {
                failed = kept(failed, ex);
            }
            try {
                machine.close();
            } catch (IOException ex) {
                failed = kept(failed, ex);
            }
        }
        if (failed != null) {
            throw failed;
        }
    }

    /**
     * Keeps the first failure and every later one as suppressed by it.
     *
     * @param first The failure so far, or {@code null} for none.
     * @param next The new one.
     * @return The failure to throw.
     */
    private static IOException kept(@Nullable IOException first, IOException next) {
        if (first == null) {
            return next;
        }
        first.addSuppressed(next);
        return first;
    }

    /**
     * Connects to the machine the properties name, as the account they name.
     *
     * <p>A connection of its own; a scenario wants {@link #shared()} and never this.
     *
     * @throws IOException If it cannot be reached or the key is refused.
     */
    public Machine() throws IOException {
        this(required("porelo.acceptance.user"));
    }

    /**
     * Connects to the machine the properties name, as one account.
     *
     * @param user The account.
     * @throws IOException If it cannot be reached or the key is refused.
     */
    public Machine(String user) throws IOException {
        this.host = required("porelo.acceptance.host");
        this.user = user;
        this.credential = credential();
        this.hostKey = hostKey();
        this.ssh = Ssh.to(host, user, credential, hostKey);
    }

    /**
     * Takes the host key the machine must show from the properties, or any key where none is named.
     *
     * <p>A rented machine's leg names the key it made for it; the local VMs do not have one, and
     * accepting theirs is the risk written in porelo-buildtools' decisions.
     *
     * @return What the connection accepts.
     */
    private static HostKey hostKey() {
        final String pinned = System.getProperty("porelo.acceptance.hostkey");
        return pinned == null || pinned.isBlank()
                ? HostKey.any(
                        "no porelo.acceptance.hostkey named: a local VM on this host's own libvirt"
                                + " bridge, the risk accepted in porelo-buildtools' decisions")
                : HostKey.pinned(pinned);
    }

    /**
     * Takes the key from the environment when there is one and from a file otherwise.
     *
     * <p><strong>The material, not only a path.</strong> On a developer's machine the key is a
     * file. In CI it is a secret deliberately never written to a filesystem: a stray carriage
     * return in a temporary key file fails as "error in libcrypto", naming neither the file nor the
     * reason. Which of the two it is, and the cleaning either needs, is {@link Credential}'s.
     *
     * @return The key this suite authenticates with.
     */
    private static Credential credential() {
        final String material = System.getenv("PORELO_ACCEPTANCE_KEY");
        if (material != null && !material.isBlank()) {
            return Credential.of(material, null);
        }
        return Credential.of(null, Path.of(required("porelo.acceptance.key")));
    }

    /**
     * Tells whether the machine answers, without disturbing the session.
     *
     * <p>Through the same credential the run uses, not a key file: in CI the key is material in the
     * environment and the file property does not exist. Asking for it here once threw inside the
     * probe, was caught as "unreachable", and made every probe answer false forever - so a restart
     * scenario failed with "the machine did not come back within 5 minutes" about a machine that
     * never went anywhere. A message accusing the infrastructure of a fault in this code is the
     * worst shape a failure can take.
     *
     * @return {@code true} if something is listening and authenticating.
     */
    public boolean reachable() {
        try {
            return Ssh.reachable(host, user, credential, hostKey);
        } catch (HostKey.Refused ex) {
            // Another key than the one the machine was made with is no "not up yet": waiting would
            // turn it into a timeout that names the wrong thing.
            throw new java.io.UncheckedIOException(ex);
        }
    }

    /** Drops the session, for a restart that is about to take it away anyway. */
    void disconnect() {
        ssh.disconnect();
    }

    /**
     * Opens a new session after a restart.
     *
     * @throws IOException If the machine cannot be reached.
     */
    void reconnect() throws IOException {
        ssh.reconnect();
    }

    /**
     * Returns how this machine gets restarted.
     *
     * @return The restart.
     */
    public Restart restart() {
        return new SshRestart(this);
    }

    private static String required(String property) {
        final String value = System.getProperty(property);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(
                    "Give "
                            + property
                            + " a value: this suite needs a machine to run against."
                            + " See acceptance/README.md.");
        }
        return value;
    }

    /**
     * Runs a command with no terminal, the way a script would.
     *
     * <p>Half of what this suite is for: a command that is not being watched must not ask
     * questions, must not paint anything, and must fail rather than wait.
     *
     * @param command What to run.
     * @return What it wrote and what it exited with.
     * @throws IOException If the command cannot be run.
     */
    public Ssh.Output run(String command) throws IOException {
        return run(command, null);
    }

    /**
     * Runs a command with no terminal and feeds it standard input, the way a script would.
     *
     * <p><strong>This is how a secret reaches the machine.</strong> A command line is readable by
     * every process there and lands in shell history; standard input is neither. It is the same
     * rule {@code vault put} follows, applied to the suite that tests it.
     *
     * @param command What to run.
     * @param stdin What to feed it, or {@code null} for nothing.
     * @return What it wrote and what it exited with.
     * @throws IOException If the command cannot be run.
     */
    public Ssh.Output run(String command, @Nullable String stdin) throws IOException {
        final java.time.Instant started = java.time.Instant.now();
        final Ssh.Output output = ssh.run(limited(asUser(onPath(command)), COMMAND_LIMIT), stdin);
        // Read before the sweep, which takes seconds of its own.
        final java.time.Instant ended = java.time.Instant.now();
        if (stoppedAtALimit(output.status())) {
            // A signal never reaches the close that ends a command's adapters: they serve on, their
            // parent now init, until something ends them. The output keeps the command's status.
            String swept;
            try {
                swept = sweep();
            } catch (IOException ex) {
                // The command's own answer still goes back; the scenario's hook sweeps again and
                // fails loudly if the machine stays unreachable.
                swept = "adapter sweep could not run: " + ex.getMessage();
            }
            sweeps.add(
                    swept
                            + " after a command stopped with "
                            + output.status()
                            + ": "
                            + command.lines().findFirst().orElse(""));
        }
        if (output.status() == TIMED_OUT && !ended.isBefore(started.plus(COMMAND_LIMIT))) {
            // A scenario's own 'timeout' ends sooner, so a 124 this late is the limit below.
            throw new IOException(
                    "the command did not end within "
                            + COMMAND_LIMIT.toMinutes()
                            + " minutes and was stopped on the machine: "
                            + command.lines().findFirst().orElse(""));
        }
        return output;
    }

    /** How long one command may run on the machine before it is stopped there. */
    static final Duration COMMAND_LIMIT = Duration.ofMinutes(30);

    /** What {@code timeout} exits with when it had to stop the command. */
    private static final int TIMED_OUT = 124;

    /** What {@code timeout -k} exits with when it had to kill the command after the stop. */
    private static final int KILLED = 137;

    /** What each sweep after a stopped command reported, until the scenario's hook logs it. */
    private final java.util.Queue<String> sweeps =
            new java.util.concurrent.ConcurrentLinkedQueue<>();

    /**
     * Tells whether {@code timeout} ended a command, the machine's limit or a scenario's own.
     *
     * @param status What the command exited with.
     * @return {@code true} if it was stopped or killed at a limit.
     */
    static boolean stoppedAtALimit(final int status) {
        return status == TIMED_OUT || status == KILLED;
    }

    /**
     * Ends the account's adapters that serve on with parent init, as {@link AdapterSweep} says.
     *
     * <p>Never through {@link #run(String, String)}: a sweep stopped at its own limit would start
     * another.
     *
     * @return How many it ended, or why it failed, as a line for the scenario's log.
     * @throws IOException If the machine cannot be reached.
     */
    String sweep() throws IOException {
        return AdapterSweep.report(
                ssh.run(limited(asUser(onPath(AdapterSweep.COMMAND)), AdapterSweep.LIMIT), null));
    }

    /**
     * Returns what the sweeps after stopped commands reported since the last call, and forgets it.
     *
     * @return The lines, oldest first.
     */
    java.util.List<String> takeSweeps() {
        final java.util.List<String> taken = new java.util.ArrayList<>();
        for (String line = sweeps.poll(); line != null; line = sweeps.poll()) {
            taken.add(line);
        }
        return taken;
    }

    /**
     * Returns the command stopped on the machine at the limit, the stubborn rest of it ten seconds
     * later.
     *
     * <p>A command had no limit: one hung {@code podman exec} waited for the job's own limit, and
     * the job lost every report of what had already run.
     *
     * @param command The command.
     * @param limit How long it may run.
     * @return The command, limited.
     */
    static String limited(final String command, final Duration limit) {
        return "timeout -k 10 " + limit.toSeconds() + " " + command;
    }

    /**
     * Opens a terminal, the way a person has one.
     *
     * @return The session.
     * @throws IOException If it cannot be opened.
     */
    public Terminal terminal() throws IOException {
        return new Terminal(ssh.client());
    }

    /**
     * Opens a terminal that echoes what is typed, as a person's does - the one a passphrase prompt
     * is checked at.
     *
     * @return The session.
     * @throws IOException If it cannot be opened.
     */
    public Terminal echoingTerminal() throws IOException {
        return new Terminal(ssh.client(), true);
    }

    /**
     * Puts the command where an unprivileged install can be found.
     *
     * <p><strong>Stated rather than inherited</strong>, the same rule the remote build already
     * follows for {@code JAVA_HOME}: an ssh command is neither a login nor an interactive shell, so
     * nothing sources the profile that would add {@code ~/.local/bin}. A packaged install is in
     * {@code /usr/bin} and works either way; the unprivileged install the rented machines use is
     * not, and the whole suite answered 127 on its first run in CI because of it.
     *
     * @param command The command.
     * @return The command, with a path that finds porelo however it was installed.
     */
    private static String onPath(String command) {
        return "bash -c " + Shell.quote("export PATH=\"$HOME/.local/bin:$PATH\"; " + command);
    }

    /**
     * Returns the command as the operator would run it.
     *
     * <p>The suite connects as its own user; the machine's Porelo belongs to whoever installed it.
     * Running as that user rather than reproducing their setup is what makes a scenario a test of
     * the installed thing.
     *
     * @param command The command.
     * @return The command, wrapped.
     */
    private String asUser(String command) {
        final String as = System.getProperty("porelo.acceptance.as", "");
        return as.isBlank() || as.equals(user)
                ? command
                : "sudo -u "
                        + as
                        + " env HOME=/home/"
                        + as
                        + " XDG_RUNTIME_DIR=/run/user/$(id -u "
                        + as
                        + ") bash -lc "
                        + Shell.quote(command);
    }

    @Override
    public void close() throws IOException {
        ssh.close();
    }
}
