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
import org.fuin.porelo.app.base.EventLog;
import org.fuin.porelo.app.base.FileLocks;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.core.process.MachineBoots;
import org.fuin.porelo.wire.Json;
import org.jspecify.annotations.Nullable;

/**
 * What keeps this account's unattended starts back: after a restart of the host, every start that
 * runs an agent with nobody attached waits until the person says Go on.
 *
 * <p>The account's lasting state keeps the boot the person last let go on, as the kernel's boot id
 * and the start of PID 1. A boot that differs from it, or one that cannot be read, is a hold of
 * kind {@value #RESTART}, computed at every read, so it stands at the first look after a boot. A
 * restart of porelod, or of the account's service manager under the same boot, is the same boot and
 * holds nothing. No record yet: the present boot is written and nothing is held, so the first boot
 * after Porelo came is no restart. A record that does not read, or one that cannot be written,
 * holds.
 *
 * <p>The hold is the account's own: no other account on the host reads or lifts it.
 */
public final class StartsHolds {

    /** The kind of hold a restart of the host sets. */
    public static final String RESTART = "restart";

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
     * @param kind {@value #RESTART}.
     * @param id Names this hold: a lift names it, and a hold set anew has another.
     * @param since When it began, ISO-8601 UTC, or "" where that cannot be read.
     * @param by Who set it, or {@code null} for a restart.
     */
    public record Hold(String kind, String id, String since, @Nullable String by) {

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
        final Hold first = holds.getFirst();
        return "unattended starts of this account are held after a restart of the host"
                + (first.since().isEmpty() ? "" : " (" + first.since() + ")")
                + "; nothing was made, and 'porelo lift restart' lets them go on";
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
