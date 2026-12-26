package org.fuin.porelo.app.task;

import static org.fuin.porelo.app.task.FirstStartDraft.REPOSITORY_FILE;
import static org.fuin.porelo.app.task.FirstStartProjectFile.FILE_NAME;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.fuin.porelo.app.account.EcosystemDetector;
import org.fuin.porelo.app.account.RepositoryAddress;
import org.fuin.porelo.app.base.AdapterRows;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.DefaultProject;
import org.fuin.porelo.app.model.LocalGit;
import org.fuin.porelo.app.model.ProjectApprovals;
import org.fuin.porelo.app.model.UnclearAddress;
import org.fuin.porelo.app.model.WorkOrigin;
import org.fuin.porelo.ecosystem.api.Detection;
import org.fuin.porelo.ecosystem.api.EcosystemException;
import org.fuin.porelo.ecosystem.api.File;
import org.fuin.porelo.ecosystem.api.Finding;
import org.fuin.porelo.ecosystem.api.InstalledEcosystems;
import org.fuin.porelo.ecosystem.api.Unplaced;
import org.fuin.porelo.gate.LocalRepository;
import org.fuin.porelo.shield.EgressSet;
import org.fuin.porelo.vault.RegistryText;
import org.jspecify.annotations.Nullable;

/**
 * What a first start in a checkout on the {@code default} path may take from the repository.
 *
 * <p><strong>A repository decides nothing by itself.</strong> A plugin's answer and a {@code
 * project.yml} are a stranger's input: a draft opens no host or chooses a package without a
 * person's yes to exactly that text, by its hash. A No has no call and keeps nothing. A new draft
 * is a repository's {@code porelo.yml} in {@code default}; existing local projects stay projects.
 *
 * <p>One question, one implementation: the terminal and the daemon only render it. An
 * organization's project is not asked about, since it takes its signed file.
 */
public final class FirstStart {

    /** What a checkout's first start is to do. */
    public enum Outcome {
        /** Nothing is configured and something was recognized. */
        ASK_NEW,
        /** A {@code project.yml} this machine has not approved. */
        ASK_UNKNOWN_FILE,
        /** Nothing to ask. */
        KNOWN,
        /** A repository of an organization's project. */
        NOT_DEFAULT,
        /** No usable plugin is installed. */
        NO_PLUGIN,
        /** The plugins recognized nothing. */
        NOTHING_RECOGNIZED
    }

    /** Why a yes cannot be taken. */
    public enum Reason {
        /** The directory is in no git checkout. */
        NOT_A_CHECKOUT,
        /** The name is {@code default} or another local project's. */
        NAME_TAKEN,
        /** The repository or its file gives no name a project can have. */
        NO_NAME,
        /** The file does not read as a project, is a link, or is too large. */
        FILE_UNREADABLE,
        /** The text is no longer what the hash named. */
        MOVED_ON,
        /** There is nothing here to say yes to. */
        NOTHING_ASKED,
        /** What the yes keeps could not be written. */
        NOT_WRITTEN
    }

    /** A yes that cannot be taken, as a named value. */
    public static final class Refused extends Exception {

        private static final long serialVersionUID = 1L;

        private final Reason reason;

        /**
         * Constructor.
         *
         * @param reason The named value.
         * @param detail What to tell the person.
         */
        public Refused(final Reason reason, final String detail) {
            super(detail);
            this.reason = reason;
        }

        /**
         * Returns the named value.
         *
         * @return It.
         */
        public Reason reason() {
            return reason;
        }

        /**
         * Returns what to tell the person.
         *
         * @return It.
         */
        public String detail() {
            return String.valueOf(getMessage());
        }
    }

    /**
     * One thing found.
     *
     * @param what A package, tool or other setting, by name.
     * @param value What it says; printable.
     * @param source The file it was read from; printable.
     * @param unknown Whether it is set where nothing can read it without running something; {@code
     *     value} then says why.
     * @param note What a plugin says of it, or ""; printable.
     */
    public record Found(String what, String value, String source, boolean unknown, String note) {

        /**
         * Returns this as the wire has it.
         *
         * @return Its fields.
         */
        public Map<String, Object> asMap() {
            final Map<String, Object> map = new LinkedHashMap<>();
            map.put("what", what);
            map.put("value", unknown ? "unknown: " + value : value);
            map.put("source", source);
            map.put("note", note);
            return map;
        }
    }

    /**
     * What is missing in an answer: adapters that failed or are not used, and keys two of them gave
     * different values.
     *
     * @param said One clause for each adapter, with its name and why; printable.
     * @param othersAnswered Whether any other adapter answered.
     * @param disagreements One line for each key none of whose values was taken; printable.
     */
    public record Unanswered(
            List<String> said, boolean othersAnswered, List<String> disagreements) {

        /** Every adapter answered. */
        static final Unanswered NONE = new Unanswered(List.of(), true, List.of());

        /** Constructor. */
        public Unanswered {
            said = List.copyOf(said);
            disagreements = List.copyOf(disagreements);
        }
    }

    /**
     * What a look at a checkout answers.
     *
     * @param outcome What to do.
     * @param found What was found; printable.
     * @param hosts Each host it opens; printable.
     * @param marked The hosts only the checkout names, in no curated set.
     * @param file The text that would be written; for a file already there, every line of it and of
     *     each file it names, made printable.
     * @param project The project's name, or "".
     * @param hash What the answer names, or "".
     * @param repository The repository in the project this checkout is, or "".
     * @param target The file's path, or {@code null} when there is none to approve.
     * @param refusal Why a yes cannot be taken, or {@code null}.
     * @param notes What else a person should read, such as a plugin that failed; printable.
     * @param staged This machine's copy of what is asked about, or {@code null}.
     * @param upstream The checkout's origin, or its own path when it has no usable one; or "".
     * @param unanswered The adapters that gave no answer, which {@code notes} name too; the wire
     *     has the notes alone.
     */
    public record Answer(
            Outcome outcome,
            List<Found> found,
            List<String> hosts,
            List<String> marked,
            String file,
            String project,
            String hash,
            String repository,
            @Nullable Path target,
            @Nullable Refused refusal,
            List<String> notes,
            @Nullable StagedProject staged,
            String upstream,
            Unanswered unanswered) {

        /** An answer every adapter asked for it gave its part to, or none was asked for. */
        Answer(
                final Outcome outcome,
                final List<Found> found,
                final List<String> hosts,
                final List<String> marked,
                final String file,
                final String project,
                final String hash,
                final String repository,
                final @Nullable Path target,
                final @Nullable Refused refusal,
                final List<String> notes,
                final @Nullable StagedProject staged,
                final String upstream) {
            this(
                    outcome,
                    found,
                    hosts,
                    marked,
                    file,
                    project,
                    hash,
                    repository,
                    target,
                    refusal,
                    notes,
                    staged,
                    upstream,
                    Unanswered.NONE);
        }

        /** As this, naming the adapters that gave no answer. */
        Answer without(final Unanswered missing) {
            return new Answer(
                    outcome,
                    found,
                    hosts,
                    marked,
                    file,
                    project,
                    hash,
                    repository,
                    target,
                    refusal,
                    notes,
                    staged,
                    upstream,
                    missing);
        }

        static Answer plain(
                final Outcome outcome,
                final String project,
                final String repository,
                final List<String> notes) {
            return new Answer(
                    outcome,
                    List.of(),
                    List.of(),
                    List.of(),
                    "",
                    project,
                    "",
                    repository,
                    null,
                    null,
                    List.copyOf(notes),
                    null,
                    "");
        }

        /** Ends the question; a yes has already moved the copy away. */
        public void discard() {
            if (staged != null) {
                staged.discard();
            }
        }

        /**
         * Returns this as the wire has it.
         *
         * @return Its fields.
         */
        public Map<String, Object> asMap() {
            final Map<String, Object> map = new LinkedHashMap<>();
            map.put("outcome", outcome.name());
            map.put("found", found.stream().map(Found::asMap).toList());
            map.put("hosts", hosts);
            map.put("marked", marked);
            map.put("file", file);
            map.put("fileName", target == null ? "" : target.getFileName().toString());
            map.put("project", project);
            map.put("hash", hash);
            map.put("notes", notes);
            map.put("refusal", refusal == null ? "" : printable(refusal.detail()));
            return map;
        }
    }

    /** What one plugin's answer for a checkout is. */
    public enum Asking {
        /** It recognized something, which its detection holds. */
        DETECTED,
        /** It holds nothing of its tool there. */
        NOT_RECOGNIZED,
        /** A file it needs cannot be read. */
        UNREADABLE,
        /** It did not answer, or answered something that is no detection. */
        FAILED
    }

    /**
     * What one usable plugin answers for a checkout at a first start, before anything is looked up.
     *
     * @param plugin The plugin.
     * @param outcome What its answer is.
     * @param detection What it recognized; empty unless {@link Asking#DETECTED}.
     * @param files The settings files a first start places from it.
     * @param note What a person reads of a refusal or a failure, printable; or "".
     */
    public record Placing(
            InstalledEcosystems.Description plugin,
            Asking outcome,
            Detection detection,
            List<File> files,
            String note) {

        /** Constructor. */
        public Placing {
            files = List.copyOf(files);
        }

        /**
         * Returns this as the wire has it: a file by its path and whether it is owner-only, never
         * what it holds, which may be a credential.
         *
         * @return Its fields.
         */
        public Map<String, Object> asMap() {
            final Map<String, Object> map = new LinkedHashMap<>();
            map.put("ecosystem", plugin.name());
            map.put("outcome", outcome.name());
            map.put("findings", detection.findings().stream().map(FirstStart::finding).toList());
            map.put("unplaced", detection.unplaced().stream().map(FirstStart::unplaced).toList());
            map.put("files", files.stream().map(FirstStart::file).toList());
            map.put("note", note);
            return map;
        }
    }

    /**
     * The installed plugins and, for a checkout, what each answers there as a first start asks it.
     *
     * @param plugins Every installed plugin, a refused one with its refusal.
     * @param placing For a checkout, one entry per usable plugin in the order a first start asks
     *     them; {@code null} when no checkout was named.
     */
    public record Ecosystems(
            List<InstalledEcosystems.Description> plugins, @Nullable List<Placing> placing) {

        /** Constructor. */
        public Ecosystems {
            plugins = List.copyOf(plugins);
            placing = placing == null ? null : List.copyOf(placing);
        }

        /**
         * Returns this as the wire has it.
         *
         * @return Its fields; {@code placing} is absent without a checkout.
         */
        public Map<String, Object> asMap() {
            final Map<String, Object> map = new LinkedHashMap<>();
            map.put("ecosystems", plugins.stream().map(FirstStart::plugin).toList());
            if (placing != null) {
                map.put("placing", placing.stream().map(Placing::asMap).toList());
            }
            return map;
        }
    }

    private final PoreloContext context;

    /** A new repository's {@code porelo.yml}. */
    private final FirstStartDraft draft;

    /** A checkout's existing {@code project.yml}. */
    private final FirstStartProjectFile projectFile;

    /** The plugins, and the lookups this instance's questions made. */
    private final FirstStartDetection detection;

    /**
     * Constructor.
     *
     * @param context This machine.
     * @param detector Who asks a plugin.
     */
    public FirstStart(final PoreloContext context, final EcosystemDetector detector) {
        this.context = context;
        this.draft = new FirstStartDraft(context);
        this.projectFile = new FirstStartProjectFile(context);
        // One detection per first start, made here once: the lookups it keeps answer the yes
        // this same instance is given, and the detector is limited once, here, and kept only
        // there.
        this.detection =
                new FirstStartDetection(context, detector.limitedBy(context.limits()), draft);
    }

    /**
     * Looks at a checkout, changing nothing there. A question about an existing project holds a
     * staged copy, which {@link Answer#discard()} or {@link #take(Answer)} ends; a new repository's
     * draft holds its text alone. Advice already said is remembered in this machine's state.
     *
     * @param directory Where the person stands.
     * @return What to do.
     * @throws Refused When it is in no checkout, or a password in its origin's address cannot be
     *     told apart from the rest.
     */
    public Answer look(final Path directory) throws Refused {
        return look(directory, null);
    }

    /**
     * Looks at a checkout as {@link #look(Path)} does and, where a file would be made, has each
     * plugin look up what it read, which a person then answers: the one time a plugin may open a
     * connection. A start with a file asks none.
     *
     * @param directory Where the person stands.
     * @param proxies The asking person's proxy settings, which only the plugin's process gets; or
     *     {@code null} for a question nobody answers, which looks nothing up.
     * @return What to do.
     * @throws Refused When it is in no checkout, or a password in its origin's address cannot be
     *     told apart from the rest.
     */
    public Answer look(final Path directory, final @Nullable Map<String, String> proxies)
            throws Refused {
        try {
            return lookHere(directory, proxies);
        } catch (UnclearAddress ex) {
            // Before anything is written or a name is made from the address.
            throw new Refused(Reason.NOT_WRITTEN, String.valueOf(ex.getMessage()));
        }
    }

    private Answer lookHere(final Path directory, final @Nullable Map<String, String> proxies)
            throws Refused {
        final Path here = real(directory);
        final Path top = topLevel(here);
        final String origin = origin(context, top);
        if (!origin.isEmpty()) {
            // Before any file in the checkout is read: a project.yml decides nothing for such a
            // project.
            final WorkOrigin.Choice placed = WorkOrigin.organizationNaming(context, origin);
            if (placed != null) {
                return Answer.plain(
                        Outcome.NOT_DEFAULT, placed.project(), placed.repository(), List.of());
            }
        }
        for (final Path place : List.of(here, top)) {
            final Path file = place.resolve(FILE_NAME);
            if (Files.exists(file, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                return projectFile.ofFile(file, origin, top);
            }
        }
        if (!origin.isEmpty()) {
            final WorkOrigin.Choice recorded = new ProjectApprovals(context).naming(origin);
            if (recorded != null) {
                return Answer.plain(
                        Outcome.KNOWN,
                        recorded.project(),
                        recorded.repository(),
                        projectFile.localProjectNote(top));
            }
        }
        final Path own = top.resolve(REPOSITORY_FILE);
        if (Files.exists(own, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            return draft.knownRepository(own, top, origin);
        }
        return detection.detected(here, top, origin, proxies);
    }

    /**
     * Lists the installed plugins and, for a checkout, asks each usable one what it finds there as
     * a first start asks it: the same plugins, directory and home, nothing looked up, and nothing
     * written. Whatever project the checkout belongs to, it is asked.
     *
     * @param directory The checkout, or {@code null} to list the plugins alone.
     * @return What they are and answer.
     * @throws Refused When the directory is in no checkout.
     * @throws EcosystemException When a plugin directory cannot be listed.
     */
    public Ecosystems ecosystems(final @Nullable Path directory) throws Refused {
        final Path here = directory == null ? null : real(directory);
        if (here != null) {
            topLevel(here);
        }
        return detection.ecosystems(here);
    }

    private static Path real(final Path directory) throws Refused {
        try {
            return directory.toRealPath();
        } catch (IOException ex) {
            throw new Refused(Reason.NOT_A_CHECKOUT, "that directory cannot be read");
        }
    }

    private Path topLevel(final Path here) throws Refused {
        final Path top = LocalRepository.topLevel(context.runner(), here);
        if (top == null) {
            throw new Refused(Reason.NOT_A_CHECKOUT, "that directory is in no git checkout");
        }
        return top;
    }

    /**
     * Registers the checkout on the default path when the terminal proceeds with an existing
     * repository file, as a start without a draft already does.
     *
     * @param directory The checkout the person starts in.
     * @return Its entry in default.
     */
    WorkOrigin.Choice defaultChoice(final Path directory) {
        return WorkOrigin.withoutApproved(context, directory);
    }

    /**
     * Takes a yes the daemon was given by hash.
     *
     * @param directory Where the person stands.
     * @param hash What they answered to.
     * @return The project.
     * @throws Refused When it cannot be taken.
     */
    public String confirm(final Path directory, final String hash) throws Refused {
        return confirm(directory, hash, null);
    }

    /**
     * Takes a yes the daemon was given by hash, to a question that looked up what the plugins read:
     * the lookup the question made answers it, and one no longer kept is made anew.
     *
     * @param directory Where the person stands.
     * @param hash What they answered to.
     * @param proxies The asking person's proxy settings, or {@code null} for a question that looked
     *     nothing up.
     * @return The project.
     * @throws Refused When it cannot be taken.
     */
    public String confirm(
            final Path directory, final String hash, final @Nullable Map<String, String> proxies)
            throws Refused {
        final Answer answer = look(directory, proxies);
        try {
            if (answer.outcome() == Outcome.KNOWN && answer.target() != null) {
                if (answer.hash().equals(hash)) {
                    return answer.project();
                }
                throw new Refused(Reason.MOVED_ON, "the file is not what that hash named");
            }
            if (answer.outcome() != Outcome.ASK_NEW
                    && answer.outcome() != Outcome.ASK_UNKNOWN_FILE) {
                throw new Refused(Reason.NOTHING_ASKED, "there is nothing to say yes to here");
            }
            if (!answer.hash().equals(hash)) {
                throw new Refused(Reason.MOVED_ON, "the file is not what that hash named");
            }
            return take(answer);
        } finally {
            answer.discard();
        }
    }

    /**
     * Takes a yes to what a look answered: a new repository file is written and allowed in {@code
     * default}; an existing project file's staged copy becomes the local project.
     *
     * @param answer What the person read.
     * @return The project.
     * @throws Refused When it cannot be taken: the name is checked again, as another yes may have
     *     taken it while this question waited.
     */
    public String take(final Answer answer) throws Refused {
        if (answer.refusal() != null) {
            throw answer.refusal();
        }
        final Path file = Objects.requireNonNull(answer.target(), "a question names its file");
        if (answer.outcome() == Outcome.ASK_NEW) {
            draft.takeRepository(answer, file);
            detection.forgetLookup(file);
            return DefaultProject.NAME;
        }
        projectFile.take(answer);
        detection.forgetLookup(file);
        return answer.project();
    }

    /** Hashes named texts, name then text, with the same framing as a project approval. */
    static String hash(final String... namesAndTexts) {
        try {
            final java.security.MessageDigest digest =
                    java.security.MessageDigest.getInstance("SHA-256");
            for (int at = 0; at + 1 < namesAndTexts.length; at += 2) {
                final byte[] named = namesAndTexts[at].getBytes(StandardCharsets.UTF_8);
                final byte[] bytes = namesAndTexts[at + 1].getBytes(StandardCharsets.UTF_8);
                digest.update((named.length + ":").getBytes(StandardCharsets.UTF_8));
                digest.update(named);
                digest.update((":" + bytes.length + ":").getBytes(StandardCharsets.UTF_8));
                digest.update(bytes);
            }
            return java.util.HexFormat.of().formatHex(digest.digest());
        } catch (java.security.NoSuchAlgorithmException ex) {
            throw new IllegalStateException("every Java has SHA-256", ex);
        }
    }

    static String origin(final PoreloContext context, final Path top) {
        return LocalGit.plain(LocalGit.origin(context.runner(), top));
    }

    static List<String> outsideCuratedSets(final PoreloContext context, final List<String> hosts) {
        final Set<String> curated = new LinkedHashSet<>();
        for (final EgressSet set : context.paths().egress().egressSets().all().values()) {
            set.domains().forEach(each -> curated.add(each.toLowerCase(Locale.ROOT)));
        }
        return hosts.stream()
                .filter(each -> !curated.contains(each.toLowerCase(Locale.ROOT)))
                .toList();
    }

    private static Map<String, Object> plugin(final InstalledEcosystems.Description plugin) {
        final Map<String, Object> map = new LinkedHashMap<>();
        map.put("name", plugin.name());
        map.put("executable", printable(plugin.executable().toString()));
        if (plugin.description() != null) {
            map.putAll(
                    org.fuin.porelo.wire.AdapterWords.shownMap(
                            AdapterRows.of(plugin.description())));
        }
        if (plugin.refusal() != null) {
            map.put("refusal", printable(plugin.refusal()));
        }
        return map;
    }

    /** A plugin's words are a stranger's input: every text of a finding is made printable. */
    private static Map<String, Object> finding(final Finding finding) {
        final Map<String, Object> map = new LinkedHashMap<>();
        map.put("part", finding.part().name());
        map.put("key", printable(finding.key()));
        map.put("value", printable(finding.value()));
        map.put("file", printable(finding.file()));
        map.put("line", Integer.valueOf(finding.line()));
        map.put("origin", finding.origin().name());
        map.put("unknown", Boolean.valueOf(finding.unknown()));
        map.put("note", printable(finding.note()));
        return map;
    }

    private static Map<String, Object> unplaced(final Unplaced unplaced) {
        final Map<String, Object> map = new LinkedHashMap<>();
        map.put("file", printable(unplaced.file()));
        map.put("line", Integer.valueOf(unplaced.line()));
        map.put("note", printable(unplaced.note()));
        return map;
    }

    private static Map<String, Object> file(final File file) {
        final Map<String, Object> map = new LinkedHashMap<>();
        map.put("path", printable(file.path()));
        map.put("ownerOnly", Boolean.valueOf(file.ownerOnly()));
        return map;
    }

    static String printable(final String text) {
        return RegistryText.printable(text);
    }
}
