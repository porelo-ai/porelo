package org.fuin.porelo.app.model;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.taskstate.TaskCertificates;
import org.fuin.porelo.app.taskstate.TaskDone;
import org.fuin.porelo.app.taskstate.TaskHelpers;
import org.fuin.porelo.app.taskstate.TaskIdentities;
import org.fuin.porelo.app.taskstate.TaskLacks;
import org.fuin.porelo.app.taskstate.TaskReservations;
import org.fuin.porelo.app.taskstate.TaskRunner;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.wire.Directories;

/**
 * The part of a task's state that is knowledge about the task, kept where a reboot does not reach
 * it.
 *
 * <p><strong>One rule for where a file lives</strong>: what describes something live - a socket, a
 * pid file, a log - is volatile and stays in the runtime directory; what is knowledge about the
 * task is durable. The runtime directory is still where everything is used from: the container's
 * annotation and mounts name its paths, fixed when the container was created. So the durable files
 * are <em>copies</em>, saved whenever they change and put back when a reboot left the runtime
 * directory empty. The host's completion declaration ({@link TaskDone}) stays only in the durable
 * record, outside every task mount; it is neither copied from nor restored into runtime state.
 *
 * <p><strong>Nothing secret is saved here.</strong> The resume record is saved without the gate
 * token, and the phantom provider token's file is not saved at all; both are in the vault ({@link
 * TaskSecrets}).
 */
public final class TaskState {

    /**
     * The durable files: what the task is, how its helpers are started, the work it held when it
     * stopped, and the egress it was given - the resolver's files, the firewall ruleset, the hooks'
     * description and the run-scope grants - which cannot be rebuilt exactly from anything else.
     */
    /** The keys a certified task's gate accepts its certificate from, as allowed signers. */
    public static final String CERTIFIERS = "certifiers";

    /** When a certified task's current certificate ends, an instant; read with no vault open. */
    public static final String CERTIFIED_UNTIL = "certified-until";

    /**
     * The end a certified task's certificate is meant to have, an instant, where its start said so.
     * It holds only while it is the end of the current certificate, so a new one ends it even where
     * this file could not be taken away.
     */
    static final String MEANT_TO_END = "certificate-meant-to-end";

    static final List<String> DURABLE =
            List.of(
                    // The limits before the id: a save that breaks off otherwise leaves a task that
                    // comes back with a default in place of a smaller limit.
                    TaskRunner.HAND_IN_LIMIT_FILE,
                    TaskRunner.TAKE_OUT_LIMIT_FILE,
                    org.fuin.porelo.wire.Sidecar.RECORDED_ID,
                    "task.json",
                    TaskBase.FILE,
                    TaskSources.FILE,
                    WorkTarget.FILE,
                    TaskInventory.CREDENTIALS_FILE,
                    TaskInventory.PARAMETERS_FILE,
                    TaskInventory.CALLER_KEY_FILE,
                    TaskInventory.READABLE_FILE,
                    RunPlace.FILE,
                    TaskInventory.GRANTS_FILE,
                    TaskHelpers.FILE,
                    TaskBuilds.READER_FILE,
                    UnhandedWork.FILE,
                    TaskLacks.FILE,
                    org.fuin.porelo.app.taskstate.CarriedFolders.FILE,
                    TaskRunner.HOST_ADDRESS_FILE,
                    TaskRunner.CONTAINERS_FILE,
                    TaskCertificates.FILE,
                    CERTIFIERS,
                    CERTIFIED_UNTIL,
                    MEANT_TO_END,
                    RunLimit.RECORDED,
                    "ruleset.nft",
                    "sidecar.json",
                    "granted",
                    org.fuin.porelo.wire.GrantedNames.SEQUENCE,
                    org.fuin.porelo.wire.GrantedNames.WITHDRAWALS);

    /**
     * The environment entry of the gate helper that is a secret, and is kept in the vault instead.
     */
    public static final String GATE_TOKEN = "PORELO_GATE_TOKEN";

    private final java.util.function.Supplier<PoreloPaths> paths;

    /**
     * Constructor.
     *
     * @param context Where the paths come from.
     */
    public TaskState(PoreloContext context) {
        this(context::paths);
    }

    /** Creates a state reader from the paths used by its inventory. */
    public TaskState(final PoreloPaths paths) {
        this(() -> paths);
    }

    /** Creates a state reader without resolving the account paths until they are read. */
    public TaskState(final java.util.function.Supplier<PoreloPaths> paths) {
        this.paths = java.util.Objects.requireNonNull(paths, "paths");
    }

    /**
     * Notes when a task's current certificate ends.
     *
     * @param state The task's state directory.
     * @param until When it ends.
     * @throws IOException If it cannot be written.
     */
    public static void certifiedUntil(final Path state, final java.time.Instant until)
            throws IOException {
        Files.writeString(state.resolve(CERTIFIED_UNTIL), until.toString());
    }

    /**
     * Notes whether a task's first certificate is meant to end, beside its end.
     *
     * @param state The task's state directory.
     * @param until When the released certificate it drew ends, or {@code null} where its start did
     *     not say that it is meant to end, whatever an earlier task of the name left.
     * @throws IOException If it cannot be written.
     */
    public static void meantToEnd(
            final Path state, final java.time.@org.jspecify.annotations.Nullable Instant until)
            throws IOException {
        if (until == null) {
            Files.deleteIfExists(state.resolve(MEANT_TO_END));
        } else {
            Files.writeString(state.resolve(MEANT_TO_END), until.toString());
        }
    }

    /**
     * Says whether a task's current certificate is meant to end when it does.
     *
     * @param state The task's state directory.
     * @return {@code true} only where its start said so and the certificate is still the one it
     *     drew.
     */
    public static boolean meantToEnd(final Path state) {
        try {
            return Files.readString(state.resolve(MEANT_TO_END))
                    .strip()
                    .equals(certifiedUntil(state));
        } catch (IOException ex) {
            return false;
        }
    }

    /**
     * Says whether a task's current certificate is meant to end when it does, wherever the task's
     * state is.
     *
     * @param container The task's container.
     * @return As {@link #meantToEnd(Path)}, in its running state or its saved copy.
     */
    public boolean meantToEnd(final String container) {
        return meantToEnd(paths.get().tasks().containerState(container))
                || meantToEnd(paths.get().tasks().taskRecord(container));
    }

    /**
     * Notes that a renewed certificate is meant to end, as the one before it was, wherever the
     * task's state is.
     *
     * @param container The task's container.
     * @param until When the renewed certificate ends.
     * @throws IOException If it cannot be written.
     */
    public void meantToEnd(final String container, final java.time.Instant until)
            throws IOException {
        for (final Path state :
                List.of(
                        paths.get().tasks().containerState(container),
                        paths.get().tasks().taskRecord(container))) {
            if (Files.isDirectory(state)) {
                meantToEnd(state, until);
            }
        }
    }

    /**
     * Takes back that a task's certificate is meant to end, wherever the task's state is, before
     * another certificate takes its place.
     *
     * @param container The task's container.
     * @throws IOException If it cannot be taken back.
     */
    public void notMeantToEnd(final String container) throws IOException {
        Files.deleteIfExists(paths.get().tasks().containerState(container).resolve(MEANT_TO_END));
        Files.deleteIfExists(paths.get().tasks().taskRecord(container).resolve(MEANT_TO_END));
    }

    /**
     * Notes a renewed certificate's end wherever the task's state is: after a reboot only its saved
     * copy is, which a list reads and a resume restores.
     *
     * @param container The task's container.
     * @param until When it ends.
     * @throws IOException If it cannot be written.
     */
    public void certified(final String container, final java.time.Instant until)
            throws IOException {
        for (final Path state :
                List.of(
                        paths.get().tasks().containerState(container),
                        paths.get().tasks().taskRecord(container))) {
            if (Files.isDirectory(state)) {
                certifiedUntil(state, until);
            }
        }
    }

    /**
     * Reads when a task's current certificate ends.
     *
     * @param state The task's state directory.
     * @return When, or {@code ""} when it has none or the note does not read.
     */
    public static String certifiedUntil(final Path state) {
        try {
            return java.time.Instant.parse(Files.readString(state.resolve(CERTIFIED_UNTIL)).strip())
                    .toString();
        } catch (IOException | java.time.format.DateTimeParseException ex) {
            return "";
        }
    }

    /**
     * Says when a task's certificate ended, if it has.
     *
     * @param container The task's container.
     * @return When it ended, or {@code null} when the task has no certificate or it has not ended.
     */
    public @org.jspecify.annotations.Nullable String certificateEnd(final String container) {
        for (final Path state :
                List.of(
                        paths.get().tasks().containerState(container),
                        paths.get().tasks().taskRecord(container))) {
            final String until = certifiedUntil(state);
            if (!until.isEmpty()) {
                return java.time.Instant.parse(until).isBefore(java.time.Instant.now())
                        ? until
                        : null;
            }
        }
        return null;
    }

    /**
     * Saves a task's durable files as they are now. Never fails the caller: a task whose state
     * could not be saved runs, and only its return after a reboot is lost.
     *
     * @param container The task's container.
     */
    public void save(String container) {
        final Path runtime = paths.get().tasks().containerState(container);
        if (!Files.isDirectory(runtime)) {
            return;
        }
        final Path durable = paths.get().tasks().taskRecord(container);
        try {
            createPrivate(durable);
            for (final String name : DURABLE) {
                final Path from = runtime.resolve(name);
                final Path to = durable.resolve(name);
                if (!Files.isRegularFile(from)) {
                    Files.deleteIfExists(to);
                    continue;
                }
                final Path written = to.resolveSibling(name + ".new");
                if (TaskHelpers.FILE.equals(name)) {
                    Files.writeString(
                            written,
                            withoutSecrets(Files.readString(from, StandardCharsets.UTF_8)),
                            StandardCharsets.UTF_8);
                } else {
                    Files.copy(from, written, StandardCopyOption.REPLACE_EXISTING);
                }
                Files.setPosixFilePermissions(
                        written, PosixFilePermissions.fromString("rw-------"));
                Files.move(
                        written,
                        to,
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            }
        } catch (IOException | RuntimeException ex) {
            // Reported by the start after a reboot that finds nothing to bring back, not by the
            // run.
        }
    }

    /**
     * Whether a task's state was saved.
     *
     * @param container The task's container.
     * @return true when there is a description or a resume record to bring it back from
     */
    public boolean saved(String container) {
        final Path durable = paths.get().tasks().taskRecord(container);
        return Files.isRegularFile(durable.resolve("task.json"))
                || Files.isRegularFile(durable.resolve(TaskHelpers.FILE));
    }

    /**
     * Puts a task's saved files back into its runtime directory, which a reboot emptied.
     *
     * @param container The task's container.
     * @return The runtime directory, filled.
     * @throws IOException If it cannot be made or filled.
     */
    public Path restore(String container) throws IOException {
        if (!(TaskIdentities.retained(paths.get(), container) instanceof TaskIdentities.Found found)
                || !TaskReservations.matches(paths.get(), found.identity())) {
            throw new IOException(
                    "The task's identity cannot be verified; no runtime files were restored");
        }
        final Path runtime = paths.get().tasks().containerState(container);
        final Path durable = paths.get().tasks().taskRecord(container);
        createPrivate(runtime);
        for (final String name : DURABLE) {
            final Path from = durable.resolve(name);
            if (Files.isRegularFile(from)) {
                final Path to = runtime.resolve(name);
                Files.copy(from, to, StandardCopyOption.REPLACE_EXISTING);
                Files.setPosixFilePermissions(
                        to,
                        PosixFilePermissions.fromString(
                                TaskCertificates.FILE.equals(name) ? "rw-r--r--" : "rw-------"));
            }
        }
        return runtime;
    }

    /**
     * Forgets a task's saved state, as removing the task does.
     *
     * @param container The task's container.
     */
    public void forget(String container) {
        try {
            delete(paths.get().tasks().taskRecord(container));
        } catch (IOException ex) {
            throw new UncheckedIOException("could not forget the saved state of " + container, ex);
        }
    }

    /**
     * Takes back a restore that did not come to its end: a later start restores only where the
     * runtime directory is missing, and would take a half restored one for whole.
     *
     * @param container The task's container.
     * @throws IOException If it cannot be deleted.
     */
    public void dropRestored(String container) throws IOException {
        delete(paths.get().tasks().containerState(container));
    }

    private static void delete(Path directory) throws IOException {
        if (!Files.isDirectory(directory)) {
            return;
        }
        try (var walk = Files.walk(directory)) {
            for (final Path path : walk.sorted(java.util.Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }

    /**
     * Removes the gate token from a resume record's text.
     *
     * @param resume The record as written.
     * @return The same record without the secret.
     */
    static String withoutSecrets(String resume) {
        if (!(Json.parse(resume) instanceof Map<?, ?> document)
                || !(document.get("helpers") instanceof List<?> helpers)) {
            return resume;
        }
        final List<Object> stripped = new java.util.ArrayList<>();
        for (final Object each : helpers) {
            if (each instanceof Map<?, ?> helper
                    && helper.get("environment") instanceof Map<?, ?> environment) {
                final Map<Object, Object> copy = new LinkedHashMap<>(helper);
                final Map<Object, Object> kept = new LinkedHashMap<>(environment);
                kept.remove(GATE_TOKEN);
                copy.put("environment", kept);
                stripped.add(copy);
            } else {
                stripped.add(each);
            }
        }
        final Map<Object, Object> copy = new LinkedHashMap<>(document);
        copy.put("helpers", stripped);
        return Json.write(copy);
    }

    private static void createPrivate(Path directory) throws IOException {
        if (!Files.isDirectory(directory)) {
            Directories.create(directory);
            Files.setPosixFilePermissions(directory, PosixFilePermissions.fromString("rwx------"));
        }
    }
}
