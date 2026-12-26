package org.fuin.porelo.app.certify;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.fuin.porelo.app.account.AccountContext;
import org.fuin.porelo.app.account.HostKeys;
import org.fuin.porelo.app.account.PinnedHostSsh;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.core.process.BoundedPrograms;
import org.fuin.porelo.wire.OwnerOnlyPaths;
import org.jspecify.annotations.Nullable;

/**
 * Starts a task on a host from the person's own machine, certifying its key there.
 *
 * <p>The host's Porelo runs the start with {@code --certify-stdin}: it makes the task's key, asks
 * on one line of its output for a certificate ({@link StdinCertifier}), and reads it from its
 * input. Here the person's own agent signs it - the agent is never forwarded - and the rest of the
 * host's output is shown as it comes. What is certified is checked first: an Ed25519 key, the one
 * principal of the task asked for, and at most as long as the person's {@code
 * task.certificate_days}.
 */
public final class RemoteStart {

    /** Why a start on a host has no answer of the host's to pass on. */
    public enum Refusal {
        /** The host showed another key than its organization's card pins. */
        HOST_KEY_MISMATCH,

        /** What the host asked for was not certified. */
        HOST_NOT_CERTIFIED,

        /** The host's output held no one answer alone. */
        HOST_ANSWER_UNREADABLE
    }

    /** Who gives the one answer of a start under {@code --json}. */
    public interface Answer {

        /**
         * Whether a line of the host's is one answer that agrees with its exit code.
         *
         * @param line The line.
         * @param exit The exit code.
         * @return {@code true} for one that reads and agrees.
         */
        boolean reads(String line, int exit);

        /**
         * Passes on the host's answer as it came.
         *
         * @param answer One JSON object on one line.
         */
        void passed(String answer);

        /**
         * Answers a refusal of this machine's.
         *
         * @param reason Why.
         * @param exit The exit code the start answers.
         * @param lines The lines a person reads about it.
         */
        void refused(Refusal reason, int exit, List<String> lines);
    }

    /** The exit code of a start whose host answered nothing that reads. */
    private static final int UNREADABLE = 69;

    /** How an SSH connection to a host is opened for a start: no forwarding, no shared master. */
    public static final List<String> SSH =
            List.of(
                    PinnedHostSsh.program(),
                    "-T",
                    "-o",
                    "ForwardAgent=no",
                    "-o",
                    "ClearAllForwardings=yes",
                    "-o",
                    "ControlPath=none",
                    "-o",
                    "ControlMaster=no",
                    "-o",
                    "StrictHostKeyChecking=yes",
                    "-o",
                    "BatchMode=yes",
                    // ClearAllForwardings leaves X forwarding to the person's ssh configuration.
                    "-o",
                    "ForwardX11=no");

    /**
     * Opens a connection to a host: a key the person trusted through Porelo counts beside their own
     * ssh's, so that {@code porelo credentials trust-host} is all a start needs.
     *
     * @param context The machine.
     * @param host The host, as {@code --host} names it.
     * @return The command.
     */
    public static List<String> connection(final AccountContext context, final String host) {
        final List<String> connection = new java.util.ArrayList<>(SSH);
        connection.add("-o");
        connection.add(
                "UserKnownHostsFile=\""
                        + PinnedHostSsh.path(HostKeys.knownHostsFile(context.paths().xdg()))
                        + "\" ~/.ssh/known_hosts");
        connection.add(host);
        return connection;
    }

    /**
     * What {@code --host} takes: neither part may begin as one of ssh's options, and the host is a
     * name or an address as ssh takes it on its command line, without brackets.
     */
    public static final String HOST = "[A-Za-z0-9][A-Za-z0-9._-]*@[A-Za-z0-9][A-Za-z0-9.:-]*";

    /**
     * What a project's name may be, as the project file enforces it: ssh-keygen reads a comma in a
     * principal as the end of one principal and the start of another.
     */
    public static final String PROJECT = "[a-z0-9][a-z0-9-]{0,62}";

    /** The longest line of the host's output shown; a longer one is cut there. */
    private static final int MAX_LINE = 16 * 1024;

    private static final Pattern ED25519 = Pattern.compile("ssh-ed25519 [A-Za-z0-9+/]+=*");

    private static final String REQUEST = "{\"" + StdinCertifier.REQUEST + "\":";

    /** The one name a pinned connection's known-hosts file holds its key under. */
    static final String PINNED_ALIAS = "porelo-pinned-host";

    /** The exit when a host showed another key than the organization's card pins. */
    public static final int PIN_MISMATCH = 77;

    /**
     * A connection to a host, and the file that pins its key while the connection is used.
     *
     * @param command The command that reaches the host, the remote command left out.
     * @param pin The known-hosts file holding the organization's pin, or {@code null}.
     */
    public record Connection(List<String> command, @Nullable Path pin) implements AutoCloseable {

        /** Compact constructor: the command is copied. */
        public Connection {
            command = List.copyOf(command);
        }

        @Override
        public void close() throws IOException {
            if (pin != null) {
                Files.deleteIfExists(pin);
            }
        }
    }

    /**
     * Opens a connection to a host: one the organization pins trusts its card's key alone, any
     * other as {@link #connection(AccountContext, String)} does.
     *
     * <p>Options on ssh's command line win over the person's own ssh configuration: their keys and
     * jumps still apply, but no known-hosts file or command of theirs can make another key good.
     *
     * @param context The machine.
     * @param host The host, as {@code --host} names it.
     * @param pin The organization's pin of it, or {@code null}.
     * @return The connection, to be closed when the start ends.
     * @throws IOException If the pin cannot be written.
     */
    public static Connection connection(
            final AccountContext context,
            final String host,
            final OrganizationHostPin.@Nullable Pin pin)
            throws IOException {
        if (pin == null) {
            return new Connection(connection(context, host), null);
        }
        final Path file =
                OwnerOnlyPaths.create(
                        Path.of(System.getProperty("java.io.tmpdir")),
                        "porelo-host-",
                        ".known-hosts");
        try {
            Files.writeString(file, PINNED_ALIAS + " " + pin.key() + "\n");
            final String path = PinnedHostSsh.path(file);
            if (path.contains("\"") || path.contains("\n") || path.contains("\r")) {
                throw new IOException("the temporary directory's path holds a quote or a newline");
            }
            final List<String> connection = new ArrayList<>(SSH);
            connection.addAll(
                    List.of(
                            "-o",
                            "UserKnownHostsFile=\"" + path + "\"",
                            "-o",
                            "GlobalKnownHostsFile=/dev/null",
                            "-o",
                            "KnownHostsCommand=none",
                            "-o",
                            "HostKeyAlias=" + PINNED_ALIAS,
                            "-o",
                            "HostKeyAlgorithms=" + pin.algorithms(),
                            "-o",
                            "UpdateHostKeys=no",
                            "-o",
                            "VerifyHostKeyDNS=no",
                            "-o",
                            "CheckHostIP=no",
                            "-p",
                            Integer.toString(pin.port()),
                            host.substring(0, host.lastIndexOf('@')) + "@" + pin.address()));
            return new Connection(connection, file);
        } catch (IOException | RuntimeException ex) {
            Files.deleteIfExists(file);
            throw ex;
        }
    }

    private final List<String> connection;

    private final Path agent;

    private final OrganizationHostPin.@Nullable Pin pin;

    private final org.fuin.porelo.wire.LimitFactors limits;
    private final Duration validity;

    /** The one answer under {@code --json}, or {@code null} when the host's output is shown. */
    private @Nullable Answer answer;

    /**
     * What the keys of a stock are released for, as the person typed it here, or {@code null}
     * outside a stock's filling.
     */
    private @Nullable KeyRelease release;

    /** Whether the sentence before the first signature of a stock's keys was printed. */
    private boolean signingSaid;

    /**
     * Constructor for a host no organization pins, the person's settings at their defaults.
     *
     * @param connection The command that reaches the host, the remote command left out.
     * @param agent The person's agent.
     */
    public RemoteStart(List<String> connection, Path agent) {
        this(
                connection,
                agent,
                null,
                TaskCertification.DEFAULT_VALIDITY,
                org.fuin.porelo.wire.LimitFactors.DEFAULT);
    }

    /**
     * Constructor.
     *
     * @param connection The command that reaches the host, the remote command left out.
     * @param agent The person's agent.
     * @param pin The organization's pin of the host, or {@code null}: a verification failure on a
     *     pinned connection is the host showing another key.
     * @param validity The longest the person certifies a task's key for.
     * @param limits The account's time factors.
     */
    public RemoteStart(
            List<String> connection,
            Path agent,
            OrganizationHostPin.@Nullable Pin pin,
            Duration validity,
            org.fuin.porelo.wire.LimitFactors limits) {
        this.connection = List.copyOf(connection);
        this.agent = agent;
        this.pin = pin;
        this.validity = validity;
        this.limits = limits;
    }

    /**
     * Has a start under {@code --json} answer one object: the host's own, when its standard output
     * held that one line alone, else a refusal of this machine's.
     *
     * @param answering The answer, or {@code null} to show the host's output as it comes.
     * @return This start.
     */
    public RemoteStart answering(final @Nullable Answer answering) {
        this.answer = answering;
        return this;
    }

    /**
     * Runs a start on the host.
     *
     * @param arguments The host's Porelo arguments, {@code task run ...}.
     * @param project The task's project, which the certificate must name.
     * @param task The task's name, which the certificate must name.
     * @param out Where the host's output goes.
     * @param err Where its errors and refusals go.
     * @return The host's exit code, or 65 when its request was not certified.
     * @throws IOException If the connection cannot be run.
     */
    public int run(
            List<String> arguments, String project, String task, PrintWriter out, PrintWriter err)
            throws IOException {
        return run(arguments, project, task, 1, null, out, err);
    }

    /**
     * Runs the filling of a key stock on the host: the host asks for a certificate of each key it
     * made, each for a name of a stock's form, and the person's own agent certifies them.
     *
     * <p>The release each certificate carries is the one built here from what the person typed;
     * nothing the host sends reaches the signature. The sentence of what the keys may start is
     * printed before the first is signed.
     *
     * @param arguments The host's Porelo arguments, {@code task certify --stock ...}.
     * @param project The stock's project, which every certificate must name.
     * @param release What the keys are released for, or {@code null} when nothing is signed.
     * @param most The most certificates the host may ask for.
     * @param until The end the person chose: no certificate is asked to hold longer.
     * @param out Where the host's output goes.
     * @param err Where its errors and refusals go.
     * @return The host's exit code, or 65 when a request was not certified.
     * @throws IOException If the connection cannot be run.
     */
    public int runStock(
            List<String> arguments,
            String project,
            @Nullable KeyRelease release,
            int most,
            Instant until,
            PrintWriter out,
            PrintWriter err)
            throws IOException {
        this.release = release;
        this.signingSaid = false;
        return run(arguments, project, null, most, until, out, err);
    }

    private int run(
            List<String> arguments,
            String project,
            @Nullable String task,
            int most,
            @Nullable Instant until,
            PrintWriter out,
            PrintWriter err)
            throws IOException {
        final List<String> command = new ArrayList<>(connection);
        command.add(remoteCommand(arguments));
        final ProcessBuilder builder = new ProcessBuilder(BoundedPrograms.held(command));
        // A desktop never asks: a start's ssh takes the agent's keys or none.
        builder.environment().put("SSH_ASKPASS_REQUIRE", "never");
        final Process process = builder.start();
        final java.util.concurrent.atomic.AtomicBoolean verificationFailed =
                new java.util.concurrent.atomic.AtomicBoolean();
        final Thread errors =
                Thread.ofVirtual()
                        .start(
                                () -> {
                                    try (BufferedReader said =
                                            new BufferedReader(
                                                    new InputStreamReader(
                                                            process.getErrorStream(),
                                                            StandardCharsets.UTF_8))) {
                                        String line;
                                        while ((line = line(said)) != null) {
                                            if (line.startsWith("Host key verification failed")) {
                                                verificationFailed.set(true);
                                            }
                                            synchronized (err) {
                                                err.println(Printable.text(line));
                                                err.flush();
                                            }
                                        }
                                    } catch (IOException ex) {
                                        // The connection is gone; its exit code says so.
                                    }
                                });
        boolean refused = false;
        final List<String> notCertified = new ArrayList<>();
        // Under --json: the host's lines kept, at most two, since a second one makes it unreadable.
        final List<String> kept = new ArrayList<>(2);
        final Writer answer =
                new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8);
        try (BufferedReader lines =
                new BufferedReader(
                        new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
            int asked = 0;
            String line;
            while ((line = line(lines)) != null) {
                if (asked >= most || !line.startsWith(REQUEST)) {
                    if (this.answer == null) {
                        out.println(Printable.text(line));
                        out.flush();
                    } else if (kept.size() < 2) {
                        kept.add(line);
                    } else {
                        // Beyond what is read for the answer: shown to the person as it comes.
                        synchronized (err) {
                            err.println(Printable.text(line));
                            err.flush();
                        }
                    }
                    continue;
                }
                // Asked as often as the start allows: a request that does not read is refused,
                // never shown, since the host waits for an answer to it.
                asked++;
                String certificate = "";
                try {
                    certificate = certify(request(line), project, task, most, until, out);
                } catch (TaskCertification.Refused ex) {
                    refused = true;
                    final String said = "porelo: not certified: " + ex.getMessage();
                    notCertified.add(said);
                    synchronized (err) {
                        err.println(said);
                        err.flush();
                    }
                }
                try {
                    answer.write(certificate + "\n");
                    answer.flush();
                } catch (IOException ex) {
                    // The host has gone; its exit code says so, and a refusal stays one.
                }
            }
        } finally {
            try {
                answer.close();
            } catch (IOException ex) {
                // As above: the host closed its input first.
            }
        }
        try {
            final int code = process.waitFor();
            errors.join();
            if (pin != null && code == 255 && verificationFailed.get()) {
                final String said =
                        "porelo: "
                                + pin.host()
                                + " showed another ssh host key than the one your"
                                + " organization's card of it pins; nothing was trusted and"
                                + " nothing started. Tell its admins: "
                                + String.join(", ", pin.admins());
                synchronized (err) {
                    err.println(said);
                    err.flush();
                }
                return answered(Refusal.HOST_KEY_MISMATCH, PIN_MISMATCH, List.of(said));
            }
            if (refused) {
                return answered(Refusal.HOST_NOT_CERTIFIED, 65, notCertified);
            }
            return this.answer == null ? code : passedOn(kept, code, err);
        } catch (InterruptedException ex) {
            process.destroy();
            Thread.currentThread().interrupt();
            return 130;
        }
    }

    /** Answers a refusal of this machine's under {@code --json}; without it, nothing. */
    private int answered(final Refusal reason, final int exit, final List<String> lines) {
        if (answer != null) {
            answer.refused(reason, exit, lines);
        }
        return exit;
    }

    /**
     * Passes on the host's answer under {@code --json}, with its exit code, when its standard
     * output held one started or refusal object alone and the object agrees with the code - a
     * started one with 0, a refusal with the non-zero code it names; anything else - more lines, a
     * line cut, no object - is shown to the person and refused as {@link
     * Refusal#HOST_ANSWER_UNREADABLE}.
     */
    private int passedOn(final List<String> kept, final int code, final PrintWriter err) {
        final Answer answering = java.util.Objects.requireNonNull(answer);
        if (kept.size() == 1 && answering.reads(kept.getFirst(), code)) {
            answering.passed(kept.getFirst());
            return code;
        }
        final String said =
                "porelo: the host's start answered no one JSON object alone, so what it did"
                        + " cannot be told; it exited with "
                        + code;
        synchronized (err) {
            kept.forEach(line -> err.println(Printable.text(line)));
            err.println(said);
            err.flush();
        }
        answering.refused(Refusal.HOST_ANSWER_UNREADABLE, UNREADABLE, List.of(said));
        return UNREADABLE;
    }

    /**
     * The next line of the host's output, cut at {@link #MAX_LINE}, or {@code null} at its end. A
     * host that never ends a line holds no more of this machine's memory than one line's worth.
     */
    private static @Nullable String line(BufferedReader in) throws IOException {
        final StringBuilder line = new StringBuilder();
        boolean cut = false;
        int read;
        while ((read = in.read()) != -1 && read != '\n') {
            if (line.length() < MAX_LINE) {
                line.append((char) read);
            } else {
                cut = true;
            }
        }
        if (read == -1 && line.isEmpty()) {
            return null;
        }
        // A cut between the two halves of a character would leave half of one.
        if (cut && Character.isHighSurrogate(line.charAt(line.length() - 1))) {
            line.setLength(line.length() - 1);
        }
        return line.toString();
    }

    /** The host's request, read from the line that begins as one. */
    private static Map<?, ?> request(String line) {
        try {
            if (Json.parse(line) instanceof Map<?, ?> map
                    && map.get(StdinCertifier.REQUEST) instanceof Map<?, ?> request) {
                return request;
            }
        } catch (RuntimeException ex) {
            // Below: what does not read is no request this certifies.
        }
        throw new TaskCertification.Refused("the host's request does not read");
    }

    /**
     * Whether a key id is the one a task's certificate carries for this name, by a login that is
     * one: the host's login is not known here, and nothing else may ride in the key id.
     */
    public static boolean stockKeyId(final String name, final String keyId) {
        final String prefix = TaskCertification.keyId(name, "");
        return keyId.startsWith(prefix)
                && keyId.substring(prefix.length()).matches("[a-z_][a-z0-9_.-]{0,31}");
    }

    /** Checks what the host asks to have certified, and has the agent certify it. */
    private String certify(
            Map<?, ?> request,
            String project,
            @Nullable String task,
            int most,
            @Nullable Instant until,
            PrintWriter out) {
        final String key = String.valueOf(request.get("key"));
        final String principal = String.valueOf(request.get("principal"));
        final String keyId = String.valueOf(request.get("key_id"));
        final Instant before;
        try {
            before = Instant.parse(String.valueOf(request.get("valid_before")));
        } catch (java.time.format.DateTimeParseException ex) {
            throw new TaskCertification.Refused("the host asked for no valid end");
        }
        if (!ED25519.matcher(key).matches()) {
            throw new TaskCertification.Refused(
                    "the host asked to certify a key that is not Ed25519");
        }
        // The project too: a host asking for another project's task would be certified for it.
        // Both are checked by name, since ssh-keygen reads a comma as a second principal.
        if (!project.matches(PROJECT) || !named(project, task, principal)) {
            throw new TaskCertification.Refused(
                    "the host asked for "
                            + Printable.text(principal)
                            + ", not for "
                            + (task == null ? "a key of a stock" : "task " + task)
                            + " of "
                            + Printable.text(project));
        }
        if (task == null) {
            // A key of a stock: only a project that names certifiers has a stock that takes the
            // certificate, its key id is a task's, of its name and the login that starts it, and
            // the person's end bounds the host's ask.
            if (TaskCertification.NO_PROJECT.equals(project)) {
                throw new TaskCertification.Refused(
                        "a stock needs a project that names the keys that may certify it");
            }
            final String name = principal.substring(principal.lastIndexOf(':') + 1);
            if (!stockKeyId(name, keyId)) {
                throw new TaskCertification.Refused(
                        "the host asked for a key id other than 'porelo task "
                                + Printable.text(name)
                                + " by <login>'");
            }
            if (until != null && before.isAfter(until)) {
                throw new TaskCertification.Refused(
                        "the host asked for a certificate longer than you chose, until " + until);
            }
            if (release == null) {
                throw new TaskCertification.Refused(
                        "the host asked for a key of a stock, and you chose no release for it");
            }
        }
        if (!before.isAfter(Instant.now())) {
            throw new TaskCertification.Refused("the host asked for an end already past");
        }
        if (before.isAfter(Instant.now().plus(validity).plus(TaskCertification.SLACK))) {
            throw new TaskCertification.Refused(
                    "the host asked for a certificate longer than " + validity.toDays() + " days");
        }
        // The host names the keys its project lets certify; none named is no leave to sign with
        // whatever key the agent holds first.
        final List<String> certifiers = new ArrayList<>();
        if (request.get("certifiers") instanceof List<?> listed) {
            for (final Object each : listed) {
                final String certifier = String.valueOf(each);
                if (!ED25519.matcher(certifier).matches()) {
                    throw new TaskCertification.Refused(
                            "the host named a certifier that is not an Ed25519 key");
                }
                certifiers.add(certifier);
            }
        }
        // A task without a project is certified by the agent's first Ed25519 key, as at a start
        // here.
        final boolean projectless = TaskCertification.NO_PROJECT.equals(project);
        if (certifiers.isEmpty() && !projectless) {
            throw new TaskCertification.Refused(
                    "the host named no key of the project's members to certify with");
        }
        final String held =
                AgentCertifier.held(agent, certifiers.isEmpty() ? null : certifiers, limits);
        if (held == null) {
            throw new TaskCertification.Refused(
                    "your agent holds no key the project's members may certify with (ssh-add it)");
        }
        final KeyRelease released = task == null ? release : null;
        if (released == null) {
            return new AgentCertifier(held, agent, limits)
                    .certify(key, principal, Printable.text(keyId), before);
        }
        if (!signingSaid) {
            signingSaid = true;
            out.println(released.signingSentence(most, until == null ? before : until));
            out.flush();
        }
        return new AgentCertifier(held, agent, limits, released)
                .certify(key, principal, Printable.text(keyId), before);
    }

    /**
     * Whether a principal is the one asked for: a task's own, or with no task named the principal
     * of a name of a stock's form, {@link TaskCertification#STOCK_NAME}, in the project.
     */
    private static boolean named(String project, @Nullable String task, String principal) {
        final String prefix = "task:" + project + ":";
        if (task != null) {
            return org.fuin.porelo.core.project.ContainerName.refusal(project, task).isEmpty()
                    && principal.equals(prefix + task);
        }
        return principal.startsWith(prefix)
                && TaskCertification.STOCK_NAME
                        .matcher(principal.substring(prefix.length()))
                        .matches();
    }

    /**
     * The person's agent as the context names it, or {@code null} when none is named or the name is
     * no path.
     */
    public static @Nullable Path agent(AccountContext context) {
        final String socket = context.environment().apply("SSH_AUTH_SOCK");
        if (socket == null || socket.isBlank()) {
            return null;
        }
        try {
            return Path.of(socket);
        } catch (java.nio.file.InvalidPathException ex) {
            return null;
        }
    }

    /** One word per argument, each quoted for the host's shell, which ssh hands it to. */
    public static String remoteCommand(List<String> arguments) {
        final StringBuilder command = new StringBuilder("porelo");
        for (final String argument : arguments) {
            command.append(" '").append(argument.replace("'", "'\\''")).append('\'');
        }
        return command.toString();
    }
}
