package org.fuin.porelo.app.task;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.account.FileLocks;
import org.fuin.porelo.app.base.EventLog;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.core.process.MachineBoots;
import org.jspecify.annotations.Nullable;

/**
 * What keeps this account's starts back: after a restart of the host, every start that runs an
 * agent with nobody attached waits until the person says Go on.
 *
 * <p>The account's lasting state keeps the boot the person last let go on, as the kernel's boot id
 * and the start of PID 1. A boot that differs from it, or one that cannot be read, is a hold of
 * kind {@value #RESTART}, computed at every read, so it stands at the first look after a boot. A
 * restart of porelod, or of the account's service manager under the same boot, is the same boot and
 * holds nothing. No record yet: the present boot is written and nothing is held, so the first boot
 * after Porelo came is no restart. A record that does not read, or one that cannot be written,
 * holds.
 *
 * <p>An emergency stop sets a hold of kind {@value #EMERGENCY}, kept in a file of its own until the
 * person lifts it; a file that does not read stands as held, named by a digest of what it holds.
 *
 * <p>The host's administration sets a hold of kind {@value #HOST} while it locks the person or is
 * taken down, kept in a directory of its own with the reasons {@value #LOCK} and {@value #DOWN}; it
 * stands while one reason is left, and no person lifts it. The host writes it as the account, so it
 * stops honest starts and is not proof against the account's own processes.
 *
 * <p>The hold is the account's own: no other account on the host reads or lifts it.
 */
public final class StartsHolds {

    /** The kind of hold a restart of the host sets. */
    public static final String RESTART = "restart";

    /** The kind of hold an emergency stop sets, until the person lifts it. */
    public static final String EMERGENCY = "emergency";

    /** The kind of hold the host's administration sets, which no person lifts. */
    public static final String HOST = "host";

    /** The host's reason while it locks the person. */
    public static final String LOCK = "lock";

    /** The host's reason while it is taken down. */
    public static final String DOWN = "down";

    /** Who sets the host's hold. */
    public static final String HOST_BY = "host:porelo-host";

    /** The host's reasons, in the order they are kept and said. */
    public static final List<String> HOST_REASONS = List.of(LOCK, DOWN);

    /** How long a change of the host's hold waits for its lock before it fails. */
    private static final java.time.Duration HOST_WAIT = java.time.Duration.ofSeconds(5);

    /** The id of a hold whose present boot cannot be read. */
    static final String UNREADABLE = "unreadable";

    /**
     * Read once per process from this machine's own files, "" when it does not read: the kernel's
     * boot time moves with the clock.
     */
    private static volatile @Nullable String bootedAt;

    /** The hold whose event this process wrote, by record: written once even where none is kept. */
    private static final java.util.concurrent.ConcurrentHashMap<Path, String> LOGGED =
            new java.util.concurrent.ConcurrentHashMap<>();

    /** Whether this reads the machine's own files, whose boot time is read once per process. */
    private final boolean machines;

    private final PoreloContext context;

    private final MachineBoots boots;

    /** The tasks this instance's last lift put on the account's list. */
    private List<String> listed = List.of();

    /**
     * One hold.
     *
     * @param kind {@value #RESTART}, {@value #EMERGENCY} or {@value #HOST}.
     * @param id Names this hold: a lift names it, and a hold set anew has another.
     * @param since When it began, ISO-8601 UTC, or "" where that cannot be read.
     * @param by Who set it, as {@code <kind>:<id>}, or {@code null} for a restart.
     * @param reasons Why the host holds, for kind {@value #HOST} only; {@code null} otherwise.
     */
    public record Hold(
            String kind,
            String id,
            String since,
            @Nullable String by,
            @Nullable List<String> reasons) {

        /**
         * A hold without reasons, as every kind but {@value #HOST} is.
         *
         * @param kind Its kind.
         * @param id Its id.
         * @param since When it began, or "".
         * @param by Who set it, or {@code null}.
         */
        public Hold(
                final String kind, final String id, final String since, final @Nullable String by) {
            this(kind, id, since, by, null);
        }

        /**
         * Keeps the reasons as given, unchangeable.
         *
         * @param kind Its kind.
         * @param id Its id.
         * @param since When it began, or "".
         * @param by Who set it, or {@code null}.
         * @param reasons Its reasons, or {@code null}.
         */
        public Hold {
            reasons = reasons == null ? null : List.copyOf(reasons);
        }

        /**
         * Returns the hold as the contract's StartsHold.
         *
         * @return Its fields; {@code by} only where present.
         */
        public Map<String, Object> asMap() {
            final Map<String, Object> map = new LinkedHashMap<>();
            map.put("kind", kind);
            map.put("id", id);
            map.put("since", since);
            if (by != null) {
                map.put("by", by);
            }
            if (reasons != null) {
                map.put("reasons", reasons);
            }
            return map;
        }
    }

    /** A start that runs an agent with nobody attached, refused while a hold stands. */
    public static final class Refused extends RuntimeException {

        private static final long serialVersionUID = 1L;

        /**
         * Constructor.
         *
         * @param message The line a person reads.
         */
        public Refused(final String message) {
            super(message);
        }
    }

    /**
     * Returns the line a refused start says.
     *
     * @param holds The holds that stand, at least one.
     * @return What a person reads, naming the way on.
     */
    public static String said(final List<Hold> holds) {
        final List<String> why = new java.util.ArrayList<>();
        final List<String> lifts = new java.util.ArrayList<>();
        boolean host = false;
        final boolean down = holds.stream().anyMatch(StartsHolds::down);
        for (final Hold hold : holds) {
            final String since = hold.since().isEmpty() ? "" : " (" + hold.since() + ")";
            switch (hold.kind()) {
                case RESTART -> {
                    why.add("after a restart of the host" + since);
                    lifts.add("'porelo lift restart'");
                }
                case EMERGENCY -> {
                    why.add("after an emergency stop" + since);
                    lifts.add("'porelo lift emergency'");
                }
                case HOST -> {
                    why.add(
                            "by the host"
                                    + (hold.reasons() == null || hold.reasons().isEmpty()
                                            ? ""
                                            : " (" + String.join(", ", hold.reasons()) + ")"));
                    host = true;
                }
                default -> why.add("by a hold of kind " + hold.kind() + since);
            }
        }
        final StringBuilder said =
                new StringBuilder(
                                (down ? "starts" : "unattended starts")
                                        + " of this account are held ")
                        .append(String.join(" and ", why))
                        .append("; nothing was made");
        if (!lifts.isEmpty()) {
            said.append(", and ")
                    .append(String.join(" and ", lifts))
                    .append(lifts.size() == 1 ? " lets them go on" : " let them go on");
        }
        if (host) {
            said.append("; the host's hold is lifted only by the host's administration");
        }
        if (down) {
            said.append("; the host is being taken down; starts go on after its up");
        }
        return said.toString();
    }

    private static boolean down(final Hold hold) {
        final List<String> reasons = hold.reasons();
        return HOST.equals(hold.kind()) && reasons != null && reasons.contains(DOWN);
    }

    /**
     * Returns the holds that apply to a start: every hold to one that runs an agent with nobody
     * attached, and only the host's hold for the reason {@value #DOWN} to an attended one.
     *
     * @param unattended Whether the start runs an agent with nobody attached.
     * @return The holds that refuse this start, with their fields unchanged.
     */
    public List<Hold> holds(final boolean unattended) {
        if (unattended) {
            return holds();
        }
        final Hold host = host();
        return host != null && down(host) ? List.of(host) : List.of();
    }

    /** What a lift came to. */
    public enum Lifted {
        /** The hold is lifted; the present boot is the one let go on. */
        LIFTED,
        /** No hold of that kind and id stands: a second restart set another, or none stands. */
        NOT_HELD,
        /** That kind is none a person lifts. */
        NOT_LIFTABLE
    }

    /**
     * Reads this machine's boot.
     *
     * @param context The machine.
     */
    public StartsHolds(final PoreloContext context) {
        this(context, new MachineBoots(), true);
    }

    StartsHolds(final PoreloContext context, final MachineBoots boots) {
        this(context, boots, false);
    }

    private StartsHolds(
            final PoreloContext context, final MachineBoots boots, final boolean machines) {
        this.context = context;
        this.boots = boots;
        this.machines = machines;
    }

    /**
     * Returns the holds that stand for this account now; an empty list is none.
     *
     * @return The holds.
     */
    public List<Hold> holds() {
        final List<Hold> holds = new java.util.ArrayList<>(restartHolds());
        final Hold emergency = emergency();
        if (emergency != null) {
            holds.add(emergency);
        }
        final Hold host = host();
        if (host != null) {
            holds.add(host);
        }
        return List.copyOf(holds);
    }

    /** The restart's hold, computed from the boot, as a list of none or one. */
    private List<Hold> restartHolds() {
        try {
            return FileLocks.holding(
                    lock(),
                    () -> {
                        final Hold hold = standing();
                        if (hold == null) {
                            LOGGED.remove(key());
                            return List.<Hold>of();
                        }
                        noticed(hold);
                        return List.of(hold);
                    });
        } catch (IOException ex) {
            // The lock cannot be had, as on a state directory that cannot be written: held, as
            // an unwritable record is.
            final Hold hold = new Hold(RESTART, UNREADABLE, since(), null);
            logged(hold);
            return List.of(hold);
        }
    }

    /**
     * Lifts the hold kind/id for this account alone: the present boot becomes the one the person
     * let go on.
     *
     * @param kind The hold's kind.
     * @param id The hold's id, as a read answered it.
     * @param by Who lifted it, for the event log.
     * @return What the lift came to.
     * @throws IOException When the lift cannot be kept, or the host's boot cannot be read; then
     *     nothing is lifted.
     */
    public Lifted lift(final String kind, final String id, final String by) throws IOException {
        if (EMERGENCY.equals(kind)) {
            return liftEmergency(id, by);
        }
        if (HOST.equals(kind)) {
            // The host's own commands change it; a person's lift never does.
            return Lifted.NOT_LIFTABLE;
        }
        if (!RESTART.equals(kind)) {
            return Lifted.NOT_LIFTABLE;
        }
        return FileLocks.holding(
                lock(),
                () -> {
                    final Hold hold = standing();
                    if (hold == null || !hold.id().equals(id)) {
                        return Lifted.NOT_HELD;
                    }
                    if (UNREADABLE.equals(id)) {
                        throw new IOException("the boot of this host cannot be read");
                    }
                    final MachineBoots.Boot present = boots.current();
                    // The list first and the lift after it, under the list's lock: a pass that
                    // finds the hold lifted finds the list, and a lift that cannot be kept leaves
                    // none.
                    listed = new RestartReturns(context).lifting(id, () -> write(present, null));
                    LOGGED.remove(key());
                    EventLog.record(
                            context,
                            EventLog.STARTS_LIFTED,
                            "",
                            "",
                            "kind " + kind + ", id " + id + ", by " + by);
                    return Lifted.LIFTED;
                });
    }

    /**
     * Returns the tasks this instance's last lift put on the account's list of tasks to bring back.
     *
     * @return Their container names; empty before a lift or when none was interrupted.
     */
    public List<String> listed() {
        return listed;
    }

    /**
     * Returns the boot the person last let go on, as a hold of it would be named.
     *
     * @return The id a lift of that boot named, or {@code null} when none is kept or it does not
     *     read.
     */
    public @Nullable String liftedBoot() {
        try {
            return idOf(read().boot());
        } catch (IOException ex) {
            return null;
        }
    }

    /**
     * Returns when the host last started, read once per process for this machine's own files.
     *
     * @return ISO-8601 UTC, or {@code null} when it cannot be read.
     */
    public @Nullable String restartedAt() {
        if (!machines) {
            final Instant at = boots.bootedAt();
            return at == null ? null : at.toString();
        }
        String at = bootedAt;
        if (at == null) {
            final Instant read = boots.bootedAt();
            at = read == null ? "" : read.toString();
            bootedAt = at;
        }
        return at.isEmpty() ? null : at;
    }

    /**
     * What setting the emergency hold came to.
     *
     * @param hold The hold that stands, or {@code null} when none could be written.
     * @param failed Why the hold, or its event, could not be written, or {@code null}.
     */
    public record Setting(@Nullable Hold hold, @Nullable String failed) {}

    /**
     * Sets the emergency hold, or keeps the one that stands with its id and since: every start that
     * runs an agent with nobody attached is held from now on, until the person lifts it. A start
     * making its container holds the lock it is set under; past a bound the hold is written without
     * it, so a start that hangs never keeps a stop back.
     *
     * @param by Who sets it, as {@code <kind>:<id>}.
     * @return The hold that stands, or why it could not be written; an event that could not be
     *     written is said beside a hold that stands.
     */
    public Setting holdEmergency(final String by) {
        try {
            final java.util.Optional<Setting> locked =
                    FileLocks.holdingWithin(
                            emergencyLock(),
                            limits().machines(EMERGENCY_WAIT),
                            limits(),
                            () -> setEmergency(by));
            if (locked.isPresent()) {
                return locked.get();
            }
            // A start whose container does not come to be keeps the lock past the bound: the stop
            // does not wait for it. The hold is written without the lock, replacing the file at
            // once, and stands; the stop goes on.
            return setEmergency(by);
        } catch (IOException ex) {
            return new Setting(null, "the hold could not be written: " + ex.getMessage());
        }
    }

    /** How long a stop waits for a start that is making its container, before it holds anyway. */
    static final java.time.Duration EMERGENCY_WAIT = java.time.Duration.ofSeconds(10);

    /** How long a read of the holds waits for that lock, before it reads without it. */
    static final java.time.Duration EMERGENCY_LOOK = java.time.Duration.ofSeconds(1);

    /** Writes the emergency hold unless one stands, and its event. */
    private Setting setEmergency(final String by) throws IOException {
        final Hold standing = readEmergency();
        if (standing != null) {
            return new Setting(standing, null);
        }
        final Instant now = Instant.now();
        final Hold hold =
                new Hold(EMERGENCY, "emergency-" + now.toEpochMilli(), now.toString(), by);
        writeEmergency(hold);
        try {
            EventLog.recordOrRefuse(
                    context,
                    EventLog.STARTS_HELD,
                    "",
                    "",
                    "kind " + EMERGENCY + ", id " + hold.id() + ", by " + by);
        } catch (IOException ex) {
            return new Setting(hold, "its event could not be written: " + ex.getMessage());
        }
        return new Setting(hold, null);
    }

    /** The account's limit factors; settings that do not read wait as by default. */
    private org.fuin.porelo.wire.LimitFactors limits() {
        try {
            return context.limits();
        } catch (RuntimeException ex) {
            return org.fuin.porelo.wire.LimitFactors.DEFAULT;
        }
    }

    /**
     * Returns the emergency hold that stands, read under its lock when that comes free within a
     * moment and without it otherwise.
     *
     * @return The hold, or {@code null} when none stands; one that does not read stands as held.
     */
    public @Nullable Hold emergency() {
        // No hold written: nothing to wait for, and asking makes no lock file, so a start refused
        // later leaves no state behind. A hold written after this look is one a stop sets while
        // the start runs, which the start gate catches.
        if (java.nio.file.Files.notExists(
                emergencyFile(), java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            return null;
        }
        try {
            final java.util.Optional<java.util.Optional<Hold>> locked =
                    FileLocks.holdingWithin(
                            emergencyLock(),
                            limits().machines(EMERGENCY_LOOK),
                            limits(),
                            () -> java.util.Optional.ofNullable(readEmergency()));
            if (locked.isPresent()) {
                return locked.get().orElse(null);
            }
            // A start holds the lock past the bound: read without it, as below, so a list of the
            // tasks never waits on a podman that does not answer.
            return readEmergency();
        } catch (IOException ex) {
            // A lock that cannot be had: the file is read without it, and a file that cannot be
            // read stands as held.
            try {
                return readEmergency();
            } catch (IOException unread) {
                return new Hold(EMERGENCY, UNREADABLE, "", null);
            }
        }
    }

    /**
     * Takes the emergency lock, then the host hold's lock: a stop waits for container creation, and
     * what it makes is there when the stop lists the tasks. The caller reads the applicable holds
     * inside and refuses while one stands.
     *
     * @param <T> What it answers.
     * @param locked What runs.
     * @return Its answer.
     * @throws IOException When the lock cannot be had, or what runs fails.
     */
    public <T> T unlessHeld(final FileLocks.Locked<T> locked) throws IOException {
        return FileLocks.holding(emergencyLock(), () -> FileLocks.holding(hostLock(), locked));
    }

    /**
     * What a change of the host's hold came to.
     *
     * @param reasons The reasons that stand after it, read back; empty when no hold stands.
     * @param changed Whether it changed them.
     */
    public record HostChange(List<String> reasons, boolean changed) {

        /**
         * Keeps the reasons unchangeable.
         *
         * @param reasons The reasons.
         * @param changed Whether they changed.
         */
        public HostChange {
            reasons = List.copyOf(reasons);
        }
    }

    /**
     * Returns the host's hold that stands, read under its lock when that comes free within a moment
     * and without it otherwise.
     *
     * @return The hold, or {@code null} when none stands; one that does not read stands as held.
     */
    public @Nullable Hold host() {
        // No hold written: nothing to wait for, and asking makes no lock file.
        if (Files.notExists(hostFile(), java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            return null;
        }
        try {
            // A start making its container holds this lock: past a moment the file is read
            // without it, as it is written whole, so a read never waits on a podman that does not
            // answer, nor on a hook of the start's own.
            final java.util.Optional<java.util.Optional<Hold>> locked =
                    FileLocks.holdingWithin(
                            hostLock(),
                            limits().machines(EMERGENCY_LOOK),
                            limits(),
                            () -> java.util.Optional.ofNullable(readHost()));
            return locked.isPresent() ? locked.get().orElse(null) : readHost();
        } catch (IOException ex) {
            // A lock that cannot be had: the file is read without it, and a file that cannot be
            // read stands as held.
            try {
                return readHost();
            } catch (IOException unread) {
                return new Hold(HOST, UNREADABLE, "", null);
            }
        }
    }

    /**
     * Sets and takes reasons of the host's hold in one write, under its lock, and reads it back:
     * the hold stands while one reason is left, and goes with the last. Only the host's program
     * calls this, as the account.
     *
     * @param set The reasons to set; those that stand already are kept.
     * @param taken The reasons to take; one that does not stand is no failure.
     * @return The reasons that stand after it, read back, and whether they changed.
     * @throws IOException When its lock is not had within a few seconds, the hold that stands does
     *     not read, or the change cannot be written, traced or read back; then the hold is as it
     *     was, or holds more.
     */
    public HostChange changeHost(final java.util.Set<String> set, final java.util.Set<String> taken)
            throws IOException {
        for (final String reason : set) {
            if (!HOST_REASONS.contains(reason) || taken.contains(reason)) {
                throw new IllegalArgumentException("not a reason to set: " + reason);
            }
        }
        for (final String reason : taken) {
            if (!HOST_REASONS.contains(reason)) {
                throw new IllegalArgumentException("not a reason to take: " + reason);
            }
        }
        final java.util.Optional<HostChange> changed =
                FileLocks.holdingWithin(
                        hostLock(),
                        context.limits().machines(HOST_WAIT),
                        context.limits(),
                        () -> changingHost(set, taken));
        return changed.orElseThrow(
                () -> new IOException("the host's hold is locked by another process"));
    }

    private HostChange changingHost(
            final java.util.Set<String> set, final java.util.Set<String> taken) throws IOException {
        final Hold standing = readHost();
        if (standing != null && standing.reasons() == null) {
            throw new IOException(
                    "the host's hold in "
                            + hostFile()
                            + " does not read; it stands until that file is removed");
        }
        final List<String> before = standing == null ? List.of() : reasonsOf(standing);
        final List<String> after =
                HOST_REASONS.stream()
                        .filter(
                                reason ->
                                        (before.contains(reason) || set.contains(reason))
                                                && !taken.contains(reason))
                        .toList();
        if (after.equals(before)) {
            return new HostChange(before, false);
        }
        if (after.isEmpty()) {
            final Hold gone = java.util.Objects.requireNonNull(standing, "reasons stood");
            // The event first: a lift that cannot be traced does not happen.
            EventLog.recordOrRefuse(
                    context,
                    EventLog.STARTS_LIFTED,
                    "",
                    "",
                    "kind " + HOST + ", id " + gone.id() + ", by " + HOST_BY);
            Files.delete(hostFile());
        } else {
            final Instant now = Instant.now();
            final Hold next =
                    standing == null
                            ? new Hold(
                                    HOST,
                                    "host-" + now.toEpochMilli(),
                                    now.toString(),
                                    HOST_BY,
                                    after)
                            : new Hold(HOST, standing.id(), standing.since(), HOST_BY, after);
            final String detail =
                    "kind "
                            + HOST
                            + ", id "
                            + next.id()
                            + ", by "
                            + HOST_BY
                            + ", reasons "
                            + String.join(" ", after);
            // Held first: an event that cannot be written never keeps a hold from standing, and a
            // hold with a reason left is no lift.
            writeHost(next);
            EventLog.record(context, EventLog.STARTS_HELD, "", "", detail);
        }
        final Hold read = readHost();
        final List<String> found = read == null ? List.of() : reasonsOf(read);
        if (!found.equals(after)) {
            throw new IOException(
                    "the host's hold reads back as " + found + " where " + after + " was written");
        }
        return new HostChange(after, true);
    }

    private static List<String> reasonsOf(final Hold hold) {
        final List<String> reasons = hold.reasons();
        return reasons == null ? List.of() : reasons;
    }

    /**
     * Reads the host's hold. One that does not read stands, named by a digest of what the file
     * holds and without reasons.
     */
    private @Nullable Hold readHost() throws IOException {
        final byte[] bytes;
        try {
            bytes = Files.readAllBytes(hostFile());
        } catch (NoSuchFileException ex) {
            return null;
        }
        try {
            if (Json.parseExact(new String(bytes, StandardCharsets.UTF_8)) instanceof Map<?, ?> map
                    && map.get("id") instanceof String id
                    && !id.isEmpty()
                    && map.get("since") instanceof String since
                    && map.get("by") instanceof String by
                    && map.get("reasons") instanceof List<?> listed
                    && !listed.isEmpty()
                    && listed.stream().allMatch(HOST_REASONS::contains)
                    && listed.stream().distinct().count() == listed.size()) {
                return new Hold(
                        HOST,
                        id,
                        since,
                        by,
                        HOST_REASONS.stream().filter(listed::contains).toList());
            }
        } catch (RuntimeException ex) {
            // Falls through to the unreadable hold below.
        }
        return new Hold(HOST, UNREADABLE + "-" + digest(bytes), "", null);
    }

    private void writeHost(final Hold hold) throws IOException {
        final Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", hold.id());
        map.put("since", hold.since());
        map.put("by", java.util.Objects.requireNonNull(hold.by(), "the host's hold names who"));
        map.put("reasons", reasonsOf(hold));
        final Path file = hostFile();
        Files.createDirectories(file.getParent());
        final Path staged = file.resolveSibling(file.getFileName() + ".new");
        Files.writeString(staged, Json.write(map), StandardCharsets.UTF_8);
        Files.move(
                staged, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }

    private Path hostFile() {
        return context.paths().tasks().startsHost();
    }

    private Path hostLock() {
        return hostFile().resolveSibling(hostFile().getFileName() + ".lock");
    }

    private Lifted liftEmergency(final String id, final String by) throws IOException {
        return FileLocks.holding(
                emergencyLock(),
                () -> {
                    final Hold standing = readEmergency();
                    if (standing == null || !standing.id().equals(id)) {
                        return Lifted.NOT_HELD;
                    }
                    // The event first: a lift that cannot be traced does not happen.
                    EventLog.recordOrRefuse(
                            context,
                            EventLog.STARTS_LIFTED,
                            "",
                            "",
                            "kind " + EMERGENCY + ", id " + id + ", by " + by);
                    try {
                        Files.delete(emergencyFile());
                    } catch (IOException ex) {
                        // The log says it was lifted, and the file says it stands: the log is
                        // told, as far as it can be, and the lift fails.
                        EventLog.record(
                                context,
                                EventLog.STARTS_HELD,
                                "",
                                "",
                                "kind "
                                        + EMERGENCY
                                        + ", id "
                                        + id
                                        + ", by "
                                        + by
                                        + ": the lift failed and the hold stands");
                        throw new IOException(
                                "the lift failed and the hold stands: " + ex.getMessage(), ex);
                    }
                    return Lifted.LIFTED;
                });
    }

    /**
     * Reads the emergency hold. One that does not read stands, named by a digest of what the file
     * holds, so a lift of it never removes a newer hold written since.
     */
    private @Nullable Hold readEmergency() throws IOException {
        final byte[] bytes;
        try {
            bytes = Files.readAllBytes(emergencyFile());
        } catch (NoSuchFileException ex) {
            return null;
        }
        try {
            if (Json.parseExact(new String(bytes, StandardCharsets.UTF_8)) instanceof Map<?, ?> map
                    && map.get("id") instanceof String id
                    && !id.isEmpty()
                    && map.get("since") instanceof String since
                    && map.get("by") instanceof String by) {
                return new Hold(EMERGENCY, id, since, by);
            }
        } catch (RuntimeException ex) {
            // Falls through to the unreadable hold below.
        }
        return new Hold(EMERGENCY, UNREADABLE + "-" + digest(bytes), "", null);
    }

    private void writeEmergency(final Hold hold) throws IOException {
        final Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", hold.id());
        map.put("since", hold.since());
        map.put("by", java.util.Objects.requireNonNull(hold.by(), "an emergency hold names who"));
        final Path file = emergencyFile();
        Files.createDirectories(file.getParent());
        // A name of its own: a stop that writes without the lock never shares one with another.
        final Path staged =
                Files.createTempFile(file.getParent(), file.getFileName() + ".", ".new");
        try {
            Files.writeString(staged, Json.write(map), StandardCharsets.UTF_8);
            Files.move(
                    staged,
                    file,
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(staged);
        }
    }

    private static String digest(final byte[] bytes) {
        try {
            return java.util.HexFormat.of()
                    .formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes))
                    .substring(0, 16);
        } catch (java.security.NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is part of every JDK", ex);
        }
    }

    private Path emergencyFile() {
        return context.paths().tasks().startsEmergency();
    }

    private Path emergencyLock() {
        return emergencyFile().resolveSibling(emergencyFile().getFileName() + ".lock");
    }

    private String since() {
        final String at = restartedAt();
        return at == null ? "" : at;
    }

    private @Nullable Hold standing() {
        final MachineBoots.Boot present;
        try {
            present = boots.current();
        } catch (IOException ex) {
            // A boot that cannot be read is a hold, record or none: nothing says it is the same.
            return new Hold(RESTART, UNREADABLE, since(), null);
        }
        final Kept kept;
        try {
            kept = read();
        } catch (NoSuchFileException ex) {
            try {
                write(present, null);
                return null;
            } catch (IOException unwritten) {
                return new Hold(RESTART, idOf(present), since(), null);
            }
        } catch (IOException ex) {
            return new Hold(RESTART, idOf(present), since(), null);
        }
        if (present.equals(kept.boot())) {
            return null;
        }
        return new Hold(RESTART, idOf(present), since(), null);
    }

    /** Writes the event that sets a hold once per hold, the first time it is read. */
    private void noticed(final Hold hold) {
        if (hold.id().equals(LOGGED.get(key()))) {
            return;
        }
        try {
            final Kept kept = read();
            if (hold.id().equals(kept.noticed())) {
                LOGGED.put(key(), hold.id());
                return;
            }
            write(kept.boot(), hold.id());
        } catch (IOException ex) {
            // Unreadable or unwritable: the hold stands as read; this process writes its event
            // once all the same.
        }
        logged(hold);
    }

    /** Writes a hold's event unless this process wrote it already. */
    private void logged(final Hold hold) {
        if (hold.id().equals(LOGGED.put(key(), hold.id()))) {
            return;
        }
        EventLog.record(
                context,
                EventLog.STARTS_HELD,
                "",
                "",
                "kind " + hold.kind() + ", id " + hold.id() + ", since " + hold.since());
    }

    private static String idOf(final MachineBoots.Boot boot) {
        return boot.initStart() == null ? boot.id() : boot.id() + "/" + boot.initStart();
    }

    private Path file() {
        return context.paths().tasks().startsLetGo();
    }

    private Path lock() {
        return file().resolveSibling(file().getFileName() + ".lock");
    }

    private Path key() {
        return file().toAbsolutePath().normalize();
    }

    /** The boot the person last let go on, and the hold whose event was written. */
    private record Kept(MachineBoots.Boot boot, @Nullable String noticed) {}

    private Kept read() throws IOException {
        final Object parsed;
        try {
            parsed = Json.parseExact(Files.readString(file(), StandardCharsets.UTF_8));
        } catch (NoSuchFileException ex) {
            throw ex;
        } catch (IOException | RuntimeException ex) {
            throw new IOException("the boot let go on does not read", ex);
        }
        if (!(parsed instanceof Map<?, ?> map) || !(map.get("boot") instanceof String id)) {
            throw new IOException("the boot let go on does not read");
        }
        final Object start = map.get("initStart");
        final Long initStart;
        if (start == null) {
            initStart = null;
        } else if (start instanceof Long whole) {
            initStart = whole;
        } else {
            throw new IOException("the start of PID 1 let go on does not read");
        }
        final MachineBoots.Boot boot;
        try {
            boot = new MachineBoots.Boot(id, initStart);
        } catch (IllegalArgumentException ex) {
            throw new IOException("the boot let go on does not read", ex);
        }
        return new Kept(boot, map.get("noticed") instanceof String noticed ? noticed : null);
    }

    private void write(final MachineBoots.Boot boot, final @Nullable String noticed)
            throws IOException {
        final Map<String, Object> map = new LinkedHashMap<>();
        map.put("boot", boot.id());
        if (boot.initStart() != null) {
            map.put("initStart", boot.initStart());
        }
        if (noticed != null) {
            map.put("noticed", noticed);
        }
        final Path file = file();
        Files.createDirectories(file.getParent());
        final Path staged = file.resolveSibling(file.getFileName() + ".new");
        Files.writeString(staged, Json.write(map), StandardCharsets.UTF_8);
        Files.move(
                staged, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }
}
