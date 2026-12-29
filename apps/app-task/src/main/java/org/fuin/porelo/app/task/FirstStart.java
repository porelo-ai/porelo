package org.fuin.porelo.app.task;

import static org.fuin.porelo.app.task.FirstStartDraft.REPOSITORY_FILE;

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
import org.fuin.porelo.app.account.AdapterRows;
import org.fuin.porelo.app.account.DefaultProject;
import org.fuin.porelo.app.account.EcosystemDetector;
import org.fuin.porelo.app.account.LocalGit;
import org.fuin.porelo.app.account.UnclearAddress;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.WorkOrigin;
import org.fuin.porelo.core.process.LocalRepository;
import org.fuin.porelo.ecosystem.api.Detection;
import org.fuin.porelo.ecosystem.api.EcosystemException;
import org.fuin.porelo.ecosystem.api.File;
import org.fuin.porelo.ecosystem.api.Finding;
import org.fuin.porelo.ecosystem.api.InstalledEcosystems;
import org.fuin.porelo.ecosystem.api.ProjectKind;
import org.fuin.porelo.ecosystem.api.Unplaced;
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
        /** Nothing to ask. */
        KNOWN,
        /** No usable plugin is installed. */
        NO_PLUGIN,
        /** The plugins recognized nothing. */
        NOTHING_RECOGNIZED
    }

    /** Why a yes cannot be taken. */
    public enum Reason {
        /** The directory is in no git checkout. */
        NOT_A_CHECKOUT,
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

    /** A project's request for a tool, with its printable source. */
    public record Ask(String value, String source) {
        Map<String, Object> asMap() {
            return Map.of("value", value, "source", source);
        }
    }

    /** A tool a task gets, or the failure that prevents its setup. */
    public record Tool(String key, String name, String version, String failure, List<Ask> asks) {
        /** Constructor. */
        public Tool {
            asks = List.copyOf(asks);
        }

        /** Returns the tool's wire members, omitting unknown versions and absent failures. */
        public Map<String, Object> asMap() {
            final Map<String, Object> map = new LinkedHashMap<>();
            map.put("key", key);
            map.put("name", name);
            if (!version.isEmpty()) {
                map.put("version", version);
            }
            if (!failure.isEmpty()) {
                map.put("failure", failure);
            }
            map.put("asks", asks.stream().map(Ask::asMap).toList());
            return map;
        }
    }

    /**
     * What a look at a checkout answers. Kinds, tools, failures and remarks are informational; the
     * hash names only the files a yes allows.
     *
     * @param outcome What to do.
     * @param found What was found; printable.
     * @param hosts Each host it opens; printable.
     * @param marked The hosts only the checkout names, in no curated set.
     * @param file The text that would be written, or "".
     * @param hash What the answer names, or "".
     * @param repository The repository in {@code default} this checkout is, or "".
     * @param target The file's path, or {@code null} when there is none to approve.
     * @param notes Remarks only; printable.
     * @param upstream The checkout's origin, or its own path when it has no usable one; or "".
     * @param kinds The kinds recognized, each key once, in adapter order; printable.
     * @param tools The tools, merged by key, version and failure, in adapter order; printable.
     * @param failures What went wrong and belongs to no tool; printable.
     */
    public record Answer(
            Outcome outcome,
            List<Found> found,
            List<String> hosts,
            List<String> marked,
            String file,
            String hash,
            String repository,
            @Nullable Path target,
            List<String> notes,
            String upstream,
            List<ProjectKind> kinds,
            List<Tool> tools,
            List<String> failures) {

        /** Constructor. */
        public Answer {
            found = List.copyOf(found);
            hosts = List.copyOf(hosts);
            marked = List.copyOf(marked);
            notes = notes.stream().distinct().toList();
            kinds = List.copyOf(kinds);
            tools = List.copyOf(tools);
            failures = List.copyOf(failures);
        }

        /** An answer made without asking adapters. */
        Answer(
                final Outcome outcome,
                final List<Found> found,
                final List<String> hosts,
                final List<String> marked,
                final String file,
                final String hash,
                final String repository,
                final @Nullable Path target,
                final List<String> notes,
                final String upstream) {
            this(
                    outcome,
                    found,
                    hosts,
                    marked,
                    file,
                    hash,
                    repository,
                    target,
                    notes,
                    upstream,
                    List.of(),
                    List.of(),
                    List.of());
        }

        /** Adds the adapter reports, including to an answer that cannot propose a file. */
        Answer reported(
                final List<ProjectKind> recognized,
                final List<Tool> needed,
                final List<String> failed) {
            return new Answer(
                    outcome,
                    found,
                    hosts,
                    marked,
                    file,
                    hash,
                    repository,
                    target,
                    notes,
                    upstream,
                    recognized,
                    needed,
                    failed);
        }

        static Answer plain(
                final Outcome outcome, final String repository, final List<String> notes) {
            return new Answer(
                    outcome, List.of(), List.of(), List.of(), "", "", repository, null, notes, "");
        }

        /** Returns the answer's wire members. */
        public Map<String, Object> asMap() {
            final Map<String, Object> map = new LinkedHashMap<>();
            map.put("outcome", outcome.name());
            map.put("found", found.stream().map(Found::asMap).toList());
            map.put("hosts", hosts);
            map.put("marked", marked);
            map.put("file", file);
            map.put("fileName", target == null ? "" : target.getFileName().toString());
            map.put("project", DefaultProject.NAME);
            map.put("hash", hash);
            map.put("notes", notes);
            map.put(
                    "kinds",
                    kinds.stream()
                            .map(kind -> Map.of("key", kind.key(), "name", kind.name()))
                            .toList());
            map.put("tools", tools.stream().map(Tool::asMap).toList());
            map.put("failures", failures);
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
        return WorkOrigin.fromCheckout(context, directory);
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
        if (answer.outcome() == Outcome.KNOWN) {
            if (answer.hash().equals(hash)) {
                return DefaultProject.NAME;
            }
            throw new Refused(Reason.MOVED_ON, "the file is not what that hash named");
        }
        if (answer.outcome() != Outcome.ASK_NEW) {
            throw new Refused(Reason.NOTHING_ASKED, "there is nothing to say yes to here");
        }
        if (!answer.hash().equals(hash)) {
            throw new Refused(Reason.MOVED_ON, "the file is not what that hash named");
        }
        return take(answer);
    }

    /**
     * Takes a yes: writes the draft and allows its settings.
     *
     * @param answer The question.
     * @return {@code default}, which a start in a checkout goes into.
     * @throws Refused When it cannot be kept.
     */
    public String take(final Answer answer) throws Refused {
        final Path file = Objects.requireNonNull(answer.target(), "a question names its file");
        draft.takeRepository(answer, file);
        detection.forgetLookup(file);
        return DefaultProject.NAME;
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
