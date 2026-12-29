package org.fuin.porelo.app.organization;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import org.fuin.porelo.app.account.AccountContext;
import org.fuin.porelo.app.account.FileLocks;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.organization.ForgeAddress;
import org.fuin.porelo.organization.OrganizationQuestions;
import org.fuin.porelo.organization.OrganizationUnreachable.Cause;
import org.fuin.porelo.organization.access.ProjectFiles;
import org.fuin.porelo.wire.LimitFactors;
import org.fuin.porelo.wire.OwnerOnlyPaths;
import org.jspecify.annotations.Nullable;

/**
 * How many repositories each project of the organization has, as this computer read it last. It is
 * for a display alone: no decision rests on it, so a record that does not read is an empty one.
 */
final class ProjectNumbers {

    /** The project's own file is there and is not to be believed. */
    static final String REFUSED = "refused";

    /** No repository is filed for the project. */
    static final String NOT_OPENED = "not-opened";

    /** Nothing was read of it on this computer yet. */
    static final String NOT_READ_YET = "not-read-yet";

    private static final String FILE = "project-repositories.json";

    /** How long another command may hold the record: it writes one small file under the lock. */
    private static final Duration BUSY = Duration.ofSeconds(2);

    private final Path directory;

    private final LimitFactors limits;

    private ProjectNumbers(final Path directory, final LimitFactors limits) {
        this.directory = directory;
        this.limits = limits;
    }

    /**
     * Returns this account's record.
     *
     * @param machine The machine.
     * @return It, whether anything was recorded yet or not.
     */
    static ProjectNumbers of(final AccountContext machine) {
        return new ProjectNumbers(
                machine.paths().xdg().state().resolve("organization"), machine.limits());
    }

    /**
     * What one read of a project's own repository came to.
     *
     * @param address The repository's address as the organization files it.
     * @param began When the read began.
     * @param count How many repositories the project has, or {@code null} unless read.
     * @param cause Why there is no number, or {@code null} when read.
     */
    record Outcome(String address, Instant began, @Nullable Integer count, @Nullable String cause) {

        /** Takes from a read what the record keeps of it. */
        static Outcome of(final String address, final Instant began, final ProjectFiles.Read read) {
            final Project file = read.project();
            if (ProjectFiles.READ.equals(read.state()) && file != null) {
                return new Outcome(address, began, counted(file), null);
            }
            return new Outcome(
                    address,
                    began,
                    null,
                    ProjectFiles.REFUSED.equals(read.state()) ? REFUSED : causeOf(read).word());
        }

        /** A read that came to nothing. */
        static Outcome failed(final String address, final Instant began, final Cause cause) {
            return new Outcome(address, began, null, cause.word());
        }

        /** Whether an older number says nothing any more: the forge or the file answered no. */
        private boolean drops() {
            return REFUSED.equals(cause)
                    || Cause.NOT_ALLOWED.word().equals(cause)
                    || Cause.MISSING_OR_NOT_ALLOWED.word().equals(cause);
        }
    }

    /**
     * Why a read could not say.
     *
     * @param read The read.
     * @return Its cause, {@link Cause#UNREACHABLE} where it names none.
     */
    static Cause causeOf(final ProjectFiles.Read read) {
        return Objects.requireNonNullElse(read.cause(), Cause.UNREACHABLE);
    }

    /** As many as {@code project show} names: a project of one repository is its own upstream. */
    private static int counted(final Project file) {
        return file.repositories().isEmpty() && file.upstream() != null
                ? 1
                : file.repositories().size();
    }

    /**
     * What is kept of one project.
     *
     * @param address The address read, without what may be a credential in it.
     * @param count The number, or {@code null}.
     * @param readAt When the number was read, or {@code null} without one.
     * @param triedAt When the newest read began.
     * @param cause Why the newest read gave no number, or {@code null}.
     */
    private record Entry(
            String address,
            @Nullable Integer count,
            @Nullable Instant readAt,
            Instant triedAt,
            @Nullable String cause) {

        Map<String, @Nullable Object> written() {
            final Map<String, @Nullable Object> row = new LinkedHashMap<>();
            row.put("address", address);
            row.put("count", count);
            row.put("read_at", readAt == null ? null : readAt.toString());
            row.put("tried_at", triedAt.toString());
            row.put("cause", cause);
            return row;
        }

        static @Nullable Entry read(final @Nullable Object written) {
            if (!(written instanceof Map<?, ?> row)
                    || !(row.get("address") instanceof String address)
                    || !(row.get("tried_at") instanceof String tried)) {
                return null;
            }
            try {
                final Integer count = row.get("count") instanceof Number n ? n.intValue() : null;
                final Instant readAt =
                        row.get("read_at") instanceof String at ? Instant.parse(at) : null;
                final boolean whole = count != null && count >= 0 && readAt != null;
                return new Entry(
                        address,
                        whole ? count : null,
                        whole ? readAt : null,
                        Instant.parse(tried),
                        row.get("cause") instanceof String cause
                                ? cause
                                : whole ? null : NOT_READ_YET);
            } catch (DateTimeParseException ex) {
                return null;
            }
        }
    }

    /** The record as it was read at one moment, for one answer. */
    static final class Kept {

        private final Map<String, Entry> entries;

        private Kept(final Map<String, Entry> entries) {
            this.entries = entries;
        }

        private @Nullable Entry entry(final String project, final @Nullable String address) {
            final Entry entry = entries.get(project);
            return entry != null && address != null && entry.address().equals(kept(address))
                    ? entry
                    : null;
        }

        /**
         * Answers a project's number.
         *
         * @param state The organization.
         * @param project The project.
         * @return {@code count}, {@code read_at} and {@code cause}.
         */
        Map<String, @Nullable Object> answer(
                final OrganizationQuestions state, final OrganizationQuestions.Project project) {
            final Map<String, @Nullable Object> answer = new LinkedHashMap<>();
            final Entry entry =
                    project.filed()
                            ? entry(
                                    project.project(),
                                    state.getProjectRepository(project.project()).orElse(null))
                            : null;
            answer.put("count", entry == null ? null : entry.count());
            answer.put(
                    "read_at",
                    entry == null || entry.readAt() == null ? null : entry.readAt().toString());
            answer.put(
                    "cause",
                    entry != null ? entry.cause() : project.filed() ? NOT_READ_YET : NOT_OPENED);
            return answer;
        }

        /**
         * When a project was read last, whatever came of it.
         *
         * @param project The project.
         * @param address The address the organization files for it.
         * @return When, or {@code null} for never at this address.
         */
        @Nullable Instant tried(final String project, final String address) {
            final Entry entry = entry(project, address);
            return entry == null ? null : entry.triedAt();
        }
    }

    /**
     * Reads the record.
     *
     * @return What it holds; nothing where it is missing, does not read, or is not this account's
     *     alone.
     */
    Kept kept() {
        return new Kept(entries());
    }

    private Map<String, Entry> entries() {
        final Path file = directory.resolve(FILE);
        final Map<String, Entry> entries = new TreeMap<>();
        try {
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
                    || !OwnerOnlyPaths.owned(file)
                    || !OwnerOnlyPaths.holds(file)) {
                return entries;
            }
            if (Json.parse(Files.readString(file)) instanceof Map<?, ?> held) {
                held.forEach(
                        (project, written) -> {
                            final Entry entry = Entry.read(written);
                            if (entry != null) {
                                entries.put(String.valueOf(project), entry);
                            }
                        });
            }
            return entries;
        } catch (IOException | RuntimeException ex) {
            return new TreeMap<>();
        }
    }

    /**
     * Keeps what reads came to. A read that began before the one already kept changes nothing.
     *
     * @param outcomes What each project's read came to.
     * @throws IOException When the record cannot be written.
     */
    void keep(final Map<String, Outcome> outcomes) throws IOException {
        if (outcomes.isEmpty()) {
            return;
        }
        changing(
                entries -> {
                    outcomes.forEach(
                            (project, outcome) ->
                                    entries.merge(
                                            project,
                                            after(null, outcome),
                                            (held, first) -> after(held, outcome)));
                });
    }

    private static Entry after(final @Nullable Entry before, final Outcome outcome) {
        // Whatever address it was read at: the newer read knew the newer one. A time to come is of
        // a clock set back since, and holds nothing up.
        if (before != null
                && before.triedAt().isAfter(outcome.began())
                && !before.triedAt().isAfter(Instant.now())) {
            return before;
        }
        final String address = kept(outcome.address());
        final Entry held = before != null && before.address().equals(address) ? before : null;
        if (outcome.count() != null) {
            return new Entry(address, outcome.count(), outcome.began(), outcome.began(), null);
        }
        return held == null || outcome.drops()
                ? new Entry(address, null, null, outcome.began(), outcome.cause())
                : new Entry(address, held.count(), held.readAt(), outcome.began(), outcome.cause());
    }

    /**
     * Drops what is kept of a project, whose repositories were just changed here.
     *
     * @param project The project.
     * @throws IOException When the record cannot be written.
     */
    void drop(final String project) throws IOException {
        // No address is its own, so it answers nothing; its time keeps out a read begun before.
        changing(
                entries ->
                        entries.put(
                                project, new Entry("", null, null, Instant.now(), NOT_READ_YET)));
    }

    /** A change of the entries. */
    @FunctionalInterface
    private interface Change {
        void of(Map<String, Entry> entries);
    }

    private void changing(final Change change) throws IOException {
        final boolean changed =
                FileLocks.holdingWithin(
                                directory.resolve("project-repositories.lock"),
                                limits.machines(BUSY),
                                limits,
                                () -> {
                                    final Map<String, Entry> entries = entries();
                                    change.of(entries);
                                    final Map<String, @Nullable Object> written =
                                            new LinkedHashMap<>();
                                    entries.forEach(
                                            (project, entry) ->
                                                    written.put(project, entry.written()));
                                    final Path staged =
                                            OwnerOnlyPaths.create(
                                                    directory, ".project-repositories-", ".json");
                                    try {
                                        Files.writeString(staged, Json.write(written));
                                        Files.move(
                                                staged,
                                                directory.resolve(FILE),
                                                StandardCopyOption.ATOMIC_MOVE,
                                                StandardCopyOption.REPLACE_EXISTING);
                                    } finally {
                                        Files.deleteIfExists(staged);
                                    }
                                    return List.of();
                                })
                        .isPresent();
        if (!changed) {
            throw new IOException("another command holds the record of the numbers");
        }
    }

    private static String kept(final String address) {
        return ForgeAddress.withoutUserinfo(address);
    }
}
