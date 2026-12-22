package org.fuin.porelo.app.messaging;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.HostCentral;
import org.fuin.porelo.app.model.HostForgeLending;
import org.fuin.porelo.app.model.MachineInstallation;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.vault.CardException;
import org.fuin.porelo.vault.SshCertificate;
import org.fuin.porelo.wire.RootOwnedFile;
import org.jspecify.annotations.Nullable;

/**
 * A task's start and end told to the host it runs on, through the host's own helper for its
 * persons, {@code porelo-host}.
 *
 * <p>A host records every task's certificate and makes the task's forge token itself; the token
 * goes to the task's gate, never into its container. A machine is a host only when its
 * installation's record says so ({@link MachineInstallation#host}); every other machine starts
 * tasks as before, and a host requires the installed tool. The contract is the host's: the
 * certificate on the helper's input, the token alone on its output, and exit 64, 65, 69 or 73 for
 * wrong use, a refusal, an unreachable forge and a host file.
 */
public final class HostPerson {

    private final PoreloContext context;

    /** The exit code of a refusal for a machine whose installation kind cannot be read. */
    public static final int KIND_UNREAD = 78;

    private final Path program;
    private final Path hostDirectory;
    private final RootOwnedFile.Attributes attributes;

    /**
     * Constructor for the host's helper.
     *
     * @param context The machine.
     */
    public HostPerson(PoreloContext context) {
        this(context, context.paths().hostProgram());
    }

    /**
     * Constructor.
     *
     * @param context The machine.
     * @param program The helper.
     */
    public HostPerson(PoreloContext context, Path program) {
        this(context, program, context.paths().hostDirectory());
    }

    /** Public for the tests that use it, which live in another package. */
    public HostPerson(PoreloContext context, Path program, Path hostDirectory) {
        this(context, program, hostDirectory, HostCentral.ATTRIBUTES);
    }

    /**
     * Public for the tests that use it, which live in another package: their files are their own
     * account's, and {@code attributes} reads them as root's.
     */
    public HostPerson(
            PoreloContext context,
            Path program,
            Path hostDirectory,
            RootOwnedFile.Attributes attributes) {
        this.context = context;
        this.program = program;
        this.hostDirectory = hostDirectory;
        this.attributes = attributes;
    }

    /**
     * Whether this machine is a host whose persons start tasks: its installation's record says
     * {@code installation: host}, as {@link MachineInstallation#host} reads it.
     *
     * <p>Neither the helper nor the host's configuration directory alone makes a host: a local
     * installation carries both. Whether the helper may be run is not asked either: a host keeps it
     * root's alone, mode {@code 0700}, and reaches it through sudo.
     *
     * @return {@code true} on a host; {@code false} on a machine without the host's configuration
     *     directory, with that directory but no {@code host.yml}, or with a local installation.
     * @throws Refused With {@link #KIND_UNREAD} when {@code host.yml} is there and the kind cannot
     *     be read, or the directory's attributes cannot be, naming why: never answered as no host,
     *     nor as a host.
     */
    public boolean present() {
        try {
            return MachineInstallation.host(hostDirectory, attributes);
        } catch (MachineInstallation.Unread ex) {
            throw new Refused(
                    KIND_UNREAD,
                    "whether this machine is a host cannot be said: " + ex.getMessage());
        }
    }

    /**
     * Records a task's start on the host and takes its forge token.
     *
     * @param task The task's name.
     * @param certificate Its certificate line.
     * @param goesOnIn The branch of the pull request it goes on in, or {@code null}.
     * @return The forge token, or {@code ""} on a host without a forge.
     * @throws Refused If the host refused it, or could not be asked.
     */
    public String start(String task, String certificate, @Nullable String goesOnIn) {
        final CommandResult started = run(startOf(task, goesOnIn).withInput(certificate + "\n"));
        final String token = started.standardOutput();
        // One line end a helper may print after the token is no part of it.
        return token.endsWith("\n") ? token.substring(0, token.length() - 1) : token;
    }

    /**
     * Records a task's start without a certificate, which a host accepts only while root's test
     * switch {@code start-uncertified} holds: the empty input is how it is asked.
     *
     * @param task The task's name.
     * @param goesOnIn The branch of the pull request it goes on in, or {@code null}.
     * @return The forge token, or {@code ""} on a host without a forge.
     * @throws Refused If the host refused it, or could not be asked.
     */
    public String startUncertified(String task, @Nullable String goesOnIn) {
        final CommandResult started = run(startOf(task, goesOnIn).withInput(""));
        final String token = started.standardOutput();
        return token.endsWith("\n") ? token.substring(0, token.length() - 1) : token;
    }

    private Command startOf(final String task, final @Nullable String goesOnIn) {
        return goesOnIn == null
                ? HostForgeLending.onHost(program, "task", "start", task)
                : HostForgeLending.onHost(program, "task", "start", "--goes-on-in", goesOnIn, task);
    }

    /** The one test switch Porelo acts on: a task may start without a certificate. */
    public static final String START_UNCERTIFIED = "start-uncertified";

    /**
     * The test switches root's role holds on this host, as {@code porelo-host test-switches}
     * answers them.
     *
     * <p>A host that cannot be asked, a helper that does not know the question, and an answer that
     * does not read all hold none: never more than the host said.
     *
     * @return The switches the host named.
     */
    public java.util.Set<String> switches() {
        if (!Files.isRegularFile(program)) {
            return java.util.Set.of();
        }
        final CommandResult asked;
        try {
            asked =
                    context.runner()
                            .run(HostForgeLending.onHost(program, "test-switches", "--json"));
        } catch (CommandException ex) {
            return java.util.Set.of();
        }
        if (!asked.successful()) {
            return java.util.Set.of();
        }
        try {
            if (!(Json.parse(asked.standardOutput().strip()) instanceof Map<?, ?> answer)
                    || !(answer.get("switches") instanceof java.util.List<?> names)) {
                return java.util.Set.of();
            }
            final java.util.Set<String> held = new java.util.TreeSet<>();
            for (final Object name : names) {
                if (!(name instanceof String text)) {
                    return java.util.Set.of();
                }
                held.add(text);
            }
            return java.util.Set.copyOf(held);
        } catch (IllegalArgumentException | org.fuin.porelo.contracts.base.JsonException ex) {
            return java.util.Set.of();
        }
    }

    /**
     * Tells the host a project's task ended, so its forge token goes: the host keeps a task by
     * project and name, so another project's task of that name keeps its own.
     *
     * @param project The task's project, as its certificate names it.
     * @param task The task's name.
     * @return Whether the host answered that this task ended.
     * @throws Refused If the host refused it, or could not be asked.
     */
    public boolean end(String project, String task) {
        final CommandResult ended =
                run(HostForgeLending.onHost(program, "task", "end", project, task));
        try {
            return Json.parse(ended.standardOutput().strip()) instanceof Map<?, ?> answer
                    && task.equals(answer.get("task"))
                    && Boolean.TRUE.equals(answer.get("ended"));
        } catch (IllegalArgumentException | org.fuin.porelo.contracts.base.JsonException ex) {
            // No answer, or one that does not read, says no task ended; it ends no removal.
            return false;
        }
    }

    /**
     * The host's record of a task key's certificate, as {@code porelo task certificate} answers it.
     *
     * @param fingerprint The key's fingerprint, {@code SHA256:...}.
     * @return The record, or {@code null} when the host keeps none or could not be asked.
     * @throws IllegalArgumentException If it answered something else than a record of this key.
     */
    @org.jspecify.annotations.Nullable
    public Map<?, ?> show(String fingerprint) {
        if (!present()) {
            return null;
        }
        requireProgram();
        final CommandResult shown;
        try {
            // The records are root's: sudo, which allows any admitted person.
            shown =
                    context.runner()
                            .run(HostForgeLending.onHost(program, "task", "show", fingerprint));
        } catch (CommandException ex) {
            return null;
        }
        if (!shown.successful() || shown.standardOutput().isBlank()) {
            return null;
        }
        final Object answer = Json.parse(shown.standardOutput().strip());
        if (!(answer instanceof Map<?, ?> map)
                || !fingerprint.equals(map.get("fingerprint"))
                || !(map.get("certificate") instanceof String line)
                || !certifies(line, fingerprint)) {
            throw new IllegalArgumentException("not a record of " + fingerprint);
        }
        return map;
    }

    /** Whether a line is a certificate, its own signature checked, of exactly this key. */
    private static boolean certifies(String line, String fingerprint) {
        try {
            return SshCertificate.read(line).fingerprint().equals(fingerprint);
        } catch (CardException ex) {
            return false;
        }
    }

    private CommandResult run(Command command) {
        requireProgram();
        final CommandResult result;
        try {
            result = context.runner().run(command);
        } catch (CommandException ex) {
            throw new Refused(69, "the host's helper could not be run");
        }
        if (!result.successful()) {
            // Its error output only: its standard output may hold a token.
            throw new Refused(
                    result.exitCode(),
                    "the host refused (exit "
                            + result.exitCode()
                            + "): "
                            + result.standardError().strip().replaceAll("\\p{Cntrl}", "?"));
        }
        return result;
    }

    private void requireProgram() {
        if (!Files.isRegularFile(program)) {
            throw new Refused(
                    69,
                    "the host's /usr/sbin/porelo-host is missing; install the porelo-host package");
        }
    }

    /** The host refused, or could not be asked. */
    public static final class Refused extends RuntimeException {

        private static final long serialVersionUID = 1L;

        private final int code;

        Refused(int code, String message) {
            super(message);
            this.code = code;
        }

        /**
         * Returns the helper's exit code.
         *
         * @return It, 69 when it could not be run, or {@link #KIND_UNREAD} when whether this
         *     machine is a host cannot be read.
         */
        public int code() {
            return code;
        }
    }
}
