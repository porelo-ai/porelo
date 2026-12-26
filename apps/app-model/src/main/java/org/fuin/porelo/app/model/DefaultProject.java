package org.fuin.porelo.app.model;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.account.AccountPaths;
import org.fuin.porelo.app.account.FileLocks;
import org.fuin.porelo.app.account.RepositoryAddress;
import org.fuin.porelo.app.account.UnclearAddress;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.core.project.AddressCredential;
import org.fuin.porelo.core.project.Repository;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.fuin.porelo.wire.Directories;
import org.jspecify.annotations.Nullable;

/**
 * The project {@code default}: where work on a repository goes that no followed project names.
 *
 * <p><strong>The one project that does not come from a repository</strong> (decided on 2026-10-01):
 * every machine has it, it is kept on this machine alone, and no repository, signature or follow is
 * involved. Its settings are Porelo's and cannot be changed - security class {@code guarded}, the
 * default base image, no egress beyond what a task's agent needs, no conversation. Whoever needs
 * anything else makes a project repository and follows it.
 *
 * <p><strong>What a person adds is only which repositories are in it.</strong> They are kept in a
 * record of this machine's own; the project file every other part of Porelo reads is written from
 * that record and Porelo's settings each time it is asked for, so an edit to it never lasts and
 * nothing a task or a forge can write reaches it.
 */
public final class DefaultProject {

    /** Its name, fixed and reserved: no other project may take it. */
    public static final String NAME = "default";

    /** The base image a task in it runs on. */
    static final String BASE_IMAGE = "ubuntu:24.04";

    /** Where a repository's history comes from and its approved work goes: one place, both ways. */
    public enum Source {

        /**
         * The checkout a task was started in. Its remote is the person's own to pull and push;
         * Porelo never reaches it.
         */
        CHECKOUT,

        /**
         * A remote's address. No checkout is part of it; the approved work is pulled from the
         * remote.
         */
        REMOTE
    }

    /**
     * Whether a proposal is still to be offered for a repository in it.
     *
     * <p>Only {@link #UNASKED} and {@link #ASKED} are recorded; {@link #CONFIGURED} is worked out
     * from what is there each time it is asked, so a file added or removed by hand is seen at once.
     */
    public enum Proposal {

        /** Never answered: an interface offers the proposal. */
        UNASKED,

        /** The person answered, whichever way: nothing asks again. */
        ASKED,

        /** The repository has settings of its own, or a project names it: nothing to propose. */
        CONFIGURED
    }

    /**
     * One repository in it.
     *
     * @param name What {@code --repository} takes.
     * @param upstream Where its history comes from and approved work goes: the checkout's path, or
     *     a remote's address.
     * @param checkout The checkout it was added from, or "" when it was named or picked in an
     *     interface.
     * @param remote The checkout's {@code origin} when it was added from one, shown and never used;
     *     else the address.
     * @param proposal What is recorded of a proposal for it: {@link Proposal#UNASKED} or {@link
     *     Proposal#ASKED}, never {@link Proposal#CONFIGURED}.
     */
    public record Entry(
            String name, String upstream, String checkout, String remote, Proposal proposal) {

        /**
         * Constructor.
         *
         * @param name What {@code --repository} takes.
         * @param upstream Where its history comes from and approved work goes.
         * @param checkout The checkout it was added from, or "".
         * @param remote The checkout's {@code origin}, or the address.
         * @param proposal What is recorded of a proposal for it.
         */
        public Entry {
            if (proposal == Proposal.CONFIGURED) {
                throw new IllegalArgumentException("a proposal is never recorded as configured");
            }
        }

        /**
         * Constructor for an entry no proposal was answered for.
         *
         * @param name What {@code --repository} takes.
         * @param upstream Where its history comes from and approved work goes.
         * @param checkout The checkout it was added from, or "".
         * @param remote The checkout's {@code origin}, or the address.
         */
        public Entry(
                final String name,
                final String upstream,
                final String checkout,
                final String remote) {
            this(name, upstream, checkout, remote, Proposal.UNASKED);
        }

        /**
         * Constructor for an entry by address, or one recorded before the checkout was a source.
         *
         * @param name What {@code --repository} takes.
         * @param upstream The address.
         * @param checkout The checkout it was added from, or "".
         */
        public Entry(final String name, final String upstream, final String checkout) {
            this(name, upstream, checkout, upstream);
        }

        /**
         * Returns where its history comes from and its work goes.
         *
         * @return The checkout when the upstream is the checkout it was added from, else the
         *     remote.
         */
        public Source source() {
            return !checkout.isEmpty() && RepositoryAddress.same(upstream, checkout)
                    ? Source.CHECKOUT
                    : Source.REMOTE;
        }

        /**
         * Returns this as plain values, for a wire.
         *
         * @return The entry.
         */
        public Map<String, Object> asMap() {
            final Map<String, Object> map = new LinkedHashMap<>();
            map.put("name", name);
            map.put("upstream", upstream);
            map.put("checkout", checkout);
            map.put("source", source().name());
            map.put("remote", remote);
            return map;
        }
    }

    /** Why a repository could not be added or removed. */
    public static final class Refused extends Exception {

        private static final long serialVersionUID = 1L;

        /**
         * Constructor.
         *
         * @param message What to tell the person.
         */
        public Refused(final String message) {
            super(message);
        }
    }

    /** The local record and the actions used when a repository is removed or proposed. */
    public record Parts(
            java.util.function.Supplier<AccountPaths> paths,
            java.util.function.BiFunction<
                            org.fuin.porelo.core.project.Project, String, List<LeftDeployKeys.Key>>
                    forgetKeys,
            java.util.function.Predicate<Entry> configured,
            java.util.function.Supplier<ProjectReader> projectReader,
            java.util.function.Consumer<Entry> forgetSources) {

        /** Requires each dependency at the composition boundary without reading it. */
        public Parts {
            java.util.Objects.requireNonNull(paths, "paths");
            java.util.Objects.requireNonNull(forgetKeys, "forgetKeys");
            java.util.Objects.requireNonNull(configured, "configured");
            java.util.Objects.requireNonNull(projectReader, "projectReader");
            java.util.Objects.requireNonNull(forgetSources, "forgetSources");
        }

        /** Composes the built-in project's dependencies for a machine. */
        public static Parts of(final PoreloContext context) {
            return new Parts(
                    context::paths,
                    (project, repository) -> LeftDeployKeys.forget(context, project, repository),
                    entry ->
                            !RepositoryOwnSettings.ownFiles(context, entry).isEmpty()
                                    || WorkOrigin.placedNaming(context, entry.upstream()) != null,
                    context::projectReader,
                    entry ->
                            new SubtreeSources(context)
                                    .forgetAll(SubtreeSources.place(context, entry)));
        }
    }

    private final Parts parts;

    /**
     * Constructor.
     *
     * @param context This machine.
     */
    public DefaultProject(final PoreloContext context) {
        this(Parts.of(context));
    }

    /** Creates the built-in project from its record and repository actions. */
    public DefaultProject(final Parts parts) {
        this.parts = parts;
    }

    /**
     * Returns whether a name is the built-in project's.
     *
     * @param name A project name.
     * @return {@code true} for {@value #NAME}.
     */
    public static boolean is(final @Nullable String name) {
        return NAME.equals(name);
    }

    /**
     * Returns the repositories in it, in the order they were added.
     *
     * @return The entries; empty before the first.
     */
    public List<Entry> entries() {
        final Path file = record();
        if (!Files.isRegularFile(file)) {
            return List.of();
        }
        try {
            final List<Entry> entries = new ArrayList<>();
            if (Json.parse(Files.readString(file, StandardCharsets.UTF_8))
                    instanceof List<?> listed) {
                for (final Object each : listed) {
                    if (each instanceof Map<?, ?> entry
                            && entry.get("name") instanceof String name
                            && entry.get("upstream") instanceof String upstream) {
                        final String checkout =
                                entry.get("checkout") instanceof String given ? given : "";
                        // Anything but a recorded ASKED, an older record's absent field among
                        // them, reads as never asked.
                        entries.add(
                                new Entry(
                                        name,
                                        upstream,
                                        checkout,
                                        entry.get("remote") instanceof String remote
                                                ? remote
                                                : upstream,
                                        Proposal.ASKED.name().equals(entry.get("proposal"))
                                                ? Proposal.ASKED
                                                : Proposal.UNASKED));
                    }
                }
            }
            return List.copyOf(entries);
        } catch (IOException | RuntimeException ex) {
            throw new IllegalStateException(
                    "the repositories of '"
                            + NAME
                            + "' cannot be read from "
                            + file
                            + ": "
                            + ex.getMessage(),
                    ex);
        }
    }

    /**
     * Returns the entry whose upstream is this one, or {@code null}.
     *
     * @param upstream A repository's address.
     * @return The entry, or {@code null}.
     * @throws UnclearAddress When that entry keeps an address whose password cannot be told apart.
     */
    public @Nullable Entry withUpstream(final String upstream) {
        entries().stream()
                .filter(entry -> unclear(entry) && nameFits(entry.name()))
                .filter(entry -> RepositoryAddress.same(entry.upstream(), upstream))
                .findFirst()
                .ifPresent(
                        entry -> {
                            throw UnclearAddress.kept(NAME, entry.name());
                        });
        return usableEntries().stream()
                .filter(entry -> RepositoryAddress.same(entry.upstream(), upstream))
                .findFirst()
                .orElse(null);
    }

    /**
     * Returns the name a checkout has in it, or the one a start from it would add it under: its
     * directory's, spelled as a repository name, the next free one when another has it.
     *
     * @param checkout The checkout's top directory, as a start in it records it.
     * @return The name.
     * @throws UnclearAddress As {@link #withUpstream} does.
     */
    public String nameFor(final String checkout) {
        final Entry entry = withUpstream(checkout);
        return entry != null ? entry.name() : unused(RepositoryAddress.nameOf(checkout), entries());
    }

    /**
     * Adds a repository, or returns the one already there for the same upstream.
     *
     * @param upstream Where approved work goes.
     * @param name What to call it, or {@code null} to name it after the repository.
     * @param checkout The checkout it is added from, or "".
     * @return What is in it now for that upstream.
     * @throws Refused If the name is taken by another repository or is not a repository name, or a
     *     password in an address cannot be told apart from the rest.
     */
    public Entry add(final String address, final @Nullable String name, final String checkout)
            throws Refused {
        return add(address, name, checkout, address);
    }

    /**
     * Adds a repository, or returns the one already there for the same upstream.
     *
     * @param address Where its history comes from and approved work goes: a checkout's path, or a
     *     remote's address.
     * @param name What to call it, or {@code null} to name it after the checkout's directory, else
     *     after {@code remote}, else after the address.
     * @param checkout The checkout it is added from, or "".
     * @param remote The checkout's {@code origin}, shown only, or "".
     * @return What is in it now for that upstream.
     * @throws Refused If the name is taken by another repository or is not a repository name, or a
     *     password in an address cannot be told apart from the rest.
     */
    public Entry add(
            final String address,
            final @Nullable String name,
            final String checkout,
            final String remote)
            throws Refused {
        // Never kept with a credential in it: what is written here is listed, printed and answered.
        // Before the lock, which makes the project's folder.
        final String upstream = plain(address);
        final String shown = plain(remote);
        final Refused[] refused = new Refused[1];
        final Entry added =
                locked(
                        () -> {
                            try {
                                return addHeld(upstream, name, checkout, shown);
                            } catch (Refused ex) {
                                refused[0] = ex;
                                return null;
                            } catch (UnclearAddress ex) {
                                refused[0] = new Refused(String.valueOf(ex.getMessage()));
                                return null;
                            }
                        });
        if (refused[0] != null) {
            throw refused[0];
        }
        return java.util.Objects.requireNonNull(added);
    }

    private static String plain(final String address) throws Refused {
        try {
            return RepositoryAddress.withoutCredential(address);
        } catch (UnclearAddress ex) {
            throw new Refused(String.valueOf(ex.getMessage()));
        }
    }

    private Entry addHeld(
            final String upstream,
            final @Nullable String name,
            final String checkout,
            final String remote)
            throws Refused {
        if (upstream.isBlank()) {
            throw new Refused(
                    "a repository in '" + NAME + "' needs an address its approved work goes to");
        }
        final Entry existing = withUpstream(upstream);
        if (existing != null) {
            return existing;
        }
        final List<Entry> entries = new ArrayList<>(entries());
        final String chosen =
                name != null && !name.isBlank()
                        ? name
                        : unused(
                                RepositoryAddress.nameOf(
                                        !checkout.isBlank()
                                                ? checkout
                                                : remote.isBlank() ? upstream : remote),
                                entries);
        if (!chosen.matches(Repository.NAME_PATTERN) || chosen.equals(NAME)) {
            throw new Refused(
                    "'"
                            + chosen
                            + "' is not a repository name: lower-case letters, digits, hyphens"
                            + " and dots between them, starting and ending with a letter or"
                            + " digit, at most 63 characters,"
                            + " and not '"
                            + NAME
                            + "'");
        }
        if (entries.stream().anyMatch(entry -> entry.name().equals(chosen))) {
            throw new Refused(
                    "'"
                            + NAME
                            + "' has a repository called '"
                            + chosen
                            + "' already; name this one"
                            + " differently");
        }
        final Entry added = new Entry(chosen, upstream.strip(), checkout, remote.strip());
        entries.add(added);
        write(entries);
        return added;
    }

    /**
     * Takes a repository out. The mirror of its work stays, so nothing reviewed or waiting is lost
     * by it; this machine's deploy key for it goes, and is answered, so whoever registered it at
     * the forge removes it there. Where its subtrees come from is forgotten too.
     *
     * @param name The repository.
     * @return The deploy keys forgotten, or {@code null} when it was not there.
     */
    public @Nullable List<LeftDeployKeys.Key> remove(final String name) {
        return locked(() -> removeHeld(name));
    }

    private @Nullable List<LeftDeployKeys.Key> removeHeld(final String name) {
        final List<Entry> entries = new ArrayList<>(entries());
        if (entries.stream().noneMatch(entry -> entry.name().equals(name))) {
            return null;
        }
        // First: a record that does not read stops the removal while nothing is changed yet.
        entries.stream().filter(entry -> entry.name().equals(name)).forEach(parts.forgetSources());
        // While the repository is still in the file the key is found by.
        final List<LeftDeployKeys.Key> forgotten =
                parts.forgetKeys().apply(parts.projectReader().get().read(file()), name);
        entries.removeIf(entry -> entry.name().equals(name));
        write(entries);
        return forgotten;
    }

    /**
     * Writes the project file the rest of Porelo reads, from Porelo's settings and the repositories
     * in it, and returns where it is. Whatever else stands in it is written over each time, so an
     * edit to it never lasts; a file that says just this is left as it is, so that its time tells
     * when the project changed.
     *
     * @return The file.
     */
    public Path file() {
        return java.util.Objects.requireNonNull(locked(this::fileHeld));
    }

    /**
     * Returns the entries that can stand in the project's file, the first of each name.
     *
     * <p>A name goes into the file as it stands, so one that is no name could write a section of
     * its own there: a room, for a project with none. An upstream the reader refuses, or a name
     * twice, stops the whole file being read. Such an entry is left out, not refused: this project
     * is read for every project a machine lists, so one bad entry must not stop them all, and it
     * can still be listed and removed. An older name no longer taken, ending in a hyphen, goes the
     * same way, and so does an entry kept with an address whose password cannot be told apart,
     * which must not go into that file.
     *
     * @return The entries a task can use.
     */
    public List<Entry> usableEntries() {
        final java.util.Set<String> names = new java.util.HashSet<>();
        return entries().stream()
                .filter(entry -> nameFits(entry.name()) && upstreamFits(entry.upstream()))
                .filter(entry -> !unclear(entry))
                .filter(entry -> names.add(entry.name()))
                .toList();
    }

    /**
     * Refuses a repository of this name kept with an address whose password cannot be told apart.
     *
     * @param name The repository.
     * @throws UnclearAddress When it is one, saying how to take it out.
     */
    public void refuseUnclear(final String name) {
        if (entries().stream().anyMatch(entry -> entry.name().equals(name) && unclear(entry))) {
            throw UnclearAddress.kept(NAME, name);
        }
    }

    /**
     * Returns whether an entry keeps an address whose password cannot be told apart, so neither of
     * its addresses may be shown.
     *
     * @param entry The entry.
     * @return Whether it does.
     */
    public static boolean unclear(final Entry entry) {
        return AddressCredential.of(entry.upstream()) == AddressCredential.UNCLEAR
                || AddressCredential.of(entry.remote()) == AddressCredential.UNCLEAR;
    }

    private static boolean nameFits(final String name) {
        return name.matches(Repository.NAME_PATTERN) && !NAME.equals(name);
    }

    private static boolean upstreamFits(final String upstream) {
        try {
            Repository.refuseAsOption(upstream, "upstream");
            return !upstream.isBlank();
        } catch (org.fuin.porelo.core.project.ProjectException ex) {
            return false;
        }
    }

    /**
     * Writes the project's file from Porelo's own settings and the repositories added here. It is
     * not to be edited: an edit is written over whenever it is read, and a project with settings of
     * its own is a project repository that this machine follows.
     */
    private Path fileHeld() {
        final java.util.Map<String, org.fuin.porelo.core.project.file.RepositoryEntry>
                repositories = new java.util.LinkedHashMap<>();
        for (final Entry entry : usableEntries()) {
            repositories.put(
                    entry.name(),
                    new org.fuin.porelo.core.project.file.RepositoryEntry(
                            entry.upstream(),
                            entry.upstream(),
                            null,
                            null,
                            null,
                            null,
                            null,
                            null));
        }
        final String text =
                org.fuin.porelo.core.project.file.ProjectFileWriter.write(
                        new org.fuin.porelo.core.project.file.ProjectFile(
                                new org.fuin.porelo.core.project.file.ProjectInfo(
                                        NAME,
                                        "Work on a repository no project names",
                                        "guarded",
                                        null,
                                        null,
                                        null),
                                new org.fuin.porelo.core.project.file.Image(
                                        BASE_IMAGE, java.util.Map.of(), null, null),
                                null,
                                null,
                                null,
                                null,
                                null,
                                java.util.Map.of(),
                                null,
                                java.util.Map.of(),
                                repositories));
        final Path file = record().resolveSibling("project.yml");
        try {
            if (Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
                    && java.util.Arrays.equals(
                            Files.readAllBytes(file), text.getBytes(StandardCharsets.UTF_8))) {
                return file;
            }
            Directories.create(file.getParent());
            final Path staged = Files.createTempFile(file.getParent(), ".project.yml.", ".new");
            Files.writeString(staged, text, StandardCharsets.UTF_8);
            Files.move(
                    staged,
                    file,
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException ex) {
            throw new IllegalStateException(
                    "the project file of '" + NAME + "' cannot be written: " + ex.getMessage(), ex);
        }
        return file;
    }

    private Path record() {
        return parts.paths().get().xdg().state().resolve(NAME).resolve("repositories.json");
    }

    private void write(final List<Entry> entries) {
        final Path file = record();
        try {
            Directories.create(file.getParent());
            final Path staged =
                    Files.createTempFile(file.getParent(), ".repositories.json.", ".new");
            Files.writeString(
                    staged,
                    Json.write(entries.stream().map(DefaultProject::recorded).toList()),
                    StandardCharsets.UTF_8);
            Files.move(
                    staged,
                    file,
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException ex) {
            throw new IllegalStateException(
                    "the repositories of '" + NAME + "' cannot be written: " + ex.getMessage(), ex);
        }
    }

    /** An entry as its record keeps it: as the wire has it, with what was asked of it. */
    private static Map<String, Object> recorded(final Entry entry) {
        final Map<String, Object> map = new LinkedHashMap<>(entry.asMap());
        map.put("proposal", entry.proposal().name());
        return map;
    }

    /**
     * Records that the person answered a proposal for a repository, whichever way.
     *
     * @param name The repository.
     * @return The entry as it is now, or {@code null} when it is not there.
     */
    public @Nullable Entry asked(final String name) {
        return locked(
                () -> {
                    final List<Entry> entries = new ArrayList<>(entries());
                    for (int index = 0; index < entries.size(); index++) {
                        final Entry each = entries.get(index);
                        if (each.name().equals(name)) {
                            final Entry asked =
                                    new Entry(
                                            each.name(),
                                            each.upstream(),
                                            each.checkout(),
                                            each.remote(),
                                            Proposal.ASKED);
                            entries.set(index, asked);
                            write(entries);
                            return asked;
                        }
                    }
                    return null;
                });
    }

    /**
     * Returns whether a proposal is still to be offered for a repository: {@link
     * Proposal#CONFIGURED} when it has a {@code porelo.yml} or {@code .porelo.yml} where its image
     * reads them ({@link RepositoryOwnSettings#ownFiles}), or a placed project names it; else what
     * is recorded.
     *
     * @param entry The repository.
     * @return Its state, worked out now.
     */
    public Proposal proposal(final Entry entry) {
        if (parts.configured().test(entry)) {
            return Proposal.CONFIGURED;
        }
        return entry.proposal();
    }

    private static String unused(final String wanted, final List<Entry> entries) {
        String candidate = wanted;
        for (int number = 2; candidate.equals(NAME) || taken(candidate, entries); number++) {
            candidate = numbered(wanted, number);
        }
        return candidate;
    }

    /** A name with its number, the name cut so both fit in a repository name's 63 characters. */
    private static String numbered(final String wanted, final int number) {
        final String suffix = "-" + number;
        final String base =
                wanted.substring(0, Math.min(wanted.length(), 63 - suffix.length()))
                        // A cut may leave a '.' or '-' the number would follow, which no name
                        // holds.
                        .replaceAll("[.-]+$", "");
        return base + suffix;
    }

    private static boolean taken(final String name, final List<Entry> entries) {
        return entries.stream().anyMatch(entry -> entry.name().equals(name));
    }

    /**
     * Runs a read and write of this project's record under one lock, across processes.
     *
     * <p>The daemon and a command write it alike; through one staged name and without a lock, the
     * second writer found its file moved away and a repository could be lost between a read and a
     * write.
     */
    private <T> @Nullable T locked(final java.util.function.Supplier<@Nullable T> body) {
        try {
            return FileLocks.holding(record().resolveSibling(".default.lock"), body::get);
        } catch (IOException ex) {
            throw new IllegalStateException(
                    "the record of '" + NAME + "' cannot be locked: " + ex.getMessage(), ex);
        }
    }
}
