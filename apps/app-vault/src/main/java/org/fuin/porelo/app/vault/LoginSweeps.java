package org.fuin.porelo.app.vault;

import static org.fuin.porelo.app.vault.AgentLogin.AGENT_LABEL;
import static org.fuin.porelo.app.vault.AgentLogin.lockFile;
import static org.fuin.porelo.app.vault.AgentLogin.ownName;

import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.app.account.FileLocks;
import org.fuin.porelo.app.base.PoreloContext;

/** Removes only abandoned login containers and copies belonging to this account. */
final class LoginSweeps {

    private LoginSweeps() {}

    /** The file in a login's temporary directory whose lock that login holds while it runs. */
    static final String HELD = ".held";

    /**
     * Where a login makes its copies: under {@code $XDG_RUNTIME_DIR}, which is memory, never the
     * system's temporary directory, which may be a disk.
     *
     * @param context The machine.
     * @return The directory, made by the login that needs it.
     */
    static Path copiesBase(final PoreloContext context) {
        return context.paths().xdg().runtime().resolve("login");
    }

    /** The prefix of a login's temporary directory. */
    static final String COPIES = "porelo-login";

    /**
     * The name {@link Files#createTempDirectory} gives a login's temporary directory: the prefix, a
     * dash and digits. The versions before made {@code porelo-login-watch...} and {@code
     * porelo-login...}, without a lock file, and a login of theirs may still run.
     */
    private static final java.util.regex.Pattern COPIES_NAME =
            java.util.regex.Pattern.compile(java.util.regex.Pattern.quote(COPIES) + "-[0-9]+");

    /**
     * How young a login's temporary directory is spared though nobody holds it: one is made a
     * moment before its lock is taken.
     */
    private static final java.time.Duration COPIES_SETTLE = java.time.Duration.ofSeconds(10);

    /**
     * Deletes the temporary directories logins of this account left behind and no running login
     * holds: what a {@code SIGKILL} leaves, which no teardown can cover.
     *
     * <p>Only one made as this version makes it: named so and holding its lock file, whose lock is
     * free. Anything else - an older binary's copies above all, which carry no lock file and may
     * belong to a login still running - is left alone.
     *
     * @param temporary The temporary directory logins make theirs in.
     * @param out Where a deletion is reported.
     */
    static void sweepLeftoverCopies(final Path temporary, final PrintWriter out) {
        final String account = System.getProperty("user.name", "");
        final java.time.Instant settled = java.time.Instant.now().minus(COPIES_SETTLE);
        final List<Path> left = new ArrayList<>();
        try (java.util.stream.Stream<Path> entries = Files.list(temporary)) {
            entries.filter(entry -> COPIES_NAME.matcher(entry.getFileName().toString()).matches())
                    .forEach(
                            entry -> {
                                try {
                                    if (Files.isDirectory(
                                                    entry, java.nio.file.LinkOption.NOFOLLOW_LINKS)
                                            && Files.getOwner(
                                                            entry,
                                                            java.nio.file.LinkOption.NOFOLLOW_LINKS)
                                                    .getName()
                                                    .equals(account)
                                            && Files.getLastModifiedTime(
                                                            entry,
                                                            java.nio.file.LinkOption.NOFOLLOW_LINKS)
                                                    .toInstant()
                                                    .isBefore(settled)
                                            && Files.isRegularFile(
                                                    entry.resolve(HELD),
                                                    java.nio.file.LinkOption.NOFOLLOW_LINKS)
                                            && FileLocks.free(entry.resolve(HELD))) {
                                        left.add(entry);
                                    }
                                } catch (java.io.IOException ex) {
                                    // Gone meanwhile, or another's: not this sweep's.
                                }
                            });
        } catch (java.io.IOException | RuntimeException ex) {
            out.println("note      could not check for leftover login copies: " + ex.getMessage());
            return;
        }
        for (final Path entry : left) {
            deleteTree(entry);
            out.println("removed   " + entry + ", left behind by an earlier login");
        }
    }

    /** How often a detached login's terminal is looked for. */
    private static final java.time.Duration LOOK = java.time.Duration.ofMillis(500);

    /** What ended the wait for a detached login. */
    enum Waited {

        /** Its container ended. */
        ENDED,

        /** Its terminal was closed. The container still runs, so what it wrote can be read. */
        CLOSED,

        /** Nobody finished it in time, so it was stopped. */
        LIMIT
    }

    /**
     * Waits until a detached login's first process ends or its terminal is closed, at most for its
     * limit, and stops it then.
     *
     * @param context The machine.
     * @param podman The runtime.
     * @param host The runtime's host, which runs its command on this machine.
     * @param container The login container.
     * @param detached How long it may run, and whether a terminal is attached to it.
     * @return What ended the wait.
     */
    static Waited waited(
            final PoreloContext context,
            final org.fuin.porelo.runtime.container.ContainerRuntime podman,
            final org.fuin.porelo.runtime.container.RuntimeHost host,
            final String container,
            final AgentLogin.Detached detached) {
        final Thread waiting =
                Thread.ofVirtual()
                        .start(
                                () ->
                                        context.exec()
                                                .applyAsInt(
                                                        host.commandLine(
                                                                List.of("wait", container))));
        try {
            final LoginTerminal terminal =
                    new LoginTerminal(context.limits().machines(LoginTerminal.ANEW));
            final java.time.Duration look = context.limits().polling(LOOK);
            final long deadline = System.nanoTime() + detached.limit().toNanos();
            while (deadline - System.nanoTime() > 0) {
                final java.time.Duration left =
                        java.time.Duration.ofNanos(Math.max(1, deadline - System.nanoTime()));
                if (waiting.join(look.compareTo(left) < 0 ? look : left)) {
                    return Waited.ENDED;
                }
                if (terminal.closed(detached.attached().test(container), System.nanoTime())) {
                    return Waited.CLOSED;
                }
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
        // A login nobody attached to, or nobody finished, waits on its terminal for ever, holding
        // the agent's lock and a container on the host's network.
        podman.containers().stop(container);
        try {
            if (!waiting.join(context.limits().machines(java.time.Duration.ofSeconds(15)))) {
                waiting.interrupt();
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
        return Waited.LIMIT;
    }

    /**
     * Removes login containers whose sign-in no longer runs.
     *
     * <p>Reported from a machine carrying one thirteen hours old: it had outlived an interrupted
     * login from before the teardown existed. Sweeping here rather than only tearing down at the
     * end covers what a teardown structurally cannot - a {@code SIGKILL}, a power cut, or a version
     * that had no teardown at all.
     *
     * <p>A container whose agent's lock is held by another sign-in is that sign-in's, live, and
     * kept: removing it ended a person's login half way. One of this login's own agent is litter,
     * since this login holds that lock; one without an agent label predates the label.
     *
     * @param context The machine.
     * @param runtime The runtime, acquired before the sweep starts.
     * @param agent The agent this login is for, whose lock it holds.
     * @param out Where a removal is reported.
     */
    static void sweepLeftoverLogins(
            final PoreloContext context,
            final java.util.function.Supplier<org.fuin.porelo.runtime.container.ContainerRuntime>
                    runtime,
            final String agent,
            final PrintWriter out) {
        final org.fuin.porelo.runtime.container.ContainerRuntime podman = runtime.get();
        try {
            for (final java.util.Map.Entry<String, String> login :
                    podman.containers().loginContainers(AGENT_LABEL).entrySet()) {
                final String owner = login.getValue();
                final boolean leftover =
                        owner.isEmpty()
                                || !ownName(owner)
                                || owner.equals(agent)
                                || FileLocks.free(lockFile(context, owner));
                if (leftover) {
                    podman.containers().remove(login.getKey());
                    out.println(
                            "removed   " + login.getKey() + ", left behind by an earlier login");
                }
            }
        } catch (RuntimeException ex) {
            // A sweep that cannot run is not a reason to refuse a login. The worst case is the
            // container somebody already has staying where it is.
            out.println(
                    "note      could not check for leftover login containers: " + ex.getMessage());
        }
    }

    /**
     * Removes a copy of an agent's files with all that is in it, and nothing a link in it names. A
     * folder is opened to its owner first, since the agent may have made it read-only.
     *
     * @param copy The copy, which may be missing.
     * @throws java.io.IOException When something of it stays.
     */
    static void removeCopy(final Path copy) throws java.io.IOException {
        if (Files.isDirectory(copy, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            Files.setPosixFilePermissions(
                    copy, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
            final List<Path> inside;
            try (java.util.stream.Stream<Path> entries = Files.list(copy)) {
                inside = entries.toList();
            } catch (final java.io.UncheckedIOException ex) {
                throw ex.getCause();
            }
            for (final Path each : inside) {
                removeCopy(each);
            }
        }
        Files.deleteIfExists(copy);
    }

    static void deleteTree(Path directory) {
        try (var walk = Files.walk(directory)) {
            walk.sorted(java.util.Comparator.reverseOrder())
                    .forEach(
                            path -> {
                                try {
                                    Files.deleteIfExists(path);
                                } catch (java.io.IOException ignored) {
                                    // Best effort: what matters is that the vault has it, and a
                                    // temporary directory that outlives this is a smaller problem
                                    // than failing here.
                                }
                            });
        } catch (java.io.IOException ignored) {
            // Same.
        }
    }
}
