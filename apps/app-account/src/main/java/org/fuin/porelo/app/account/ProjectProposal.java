package org.fuin.porelo.app.account;

import java.io.StringReader;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.fuin.porelo.core.project.ContainerImage;
import org.fuin.porelo.core.project.Repository;
import org.fuin.porelo.core.project.ToolRepository;
import org.fuin.porelo.core.project.file.Containers;
import org.fuin.porelo.core.project.file.Egress;
import org.fuin.porelo.core.project.file.Image;
import org.fuin.porelo.core.project.file.ProjectFile;
import org.fuin.porelo.core.project.file.ProjectFileWriter;
import org.fuin.porelo.core.project.file.ProjectInfo;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.fuin.porelo.core.project.file.RepositoryEntry;
import org.fuin.porelo.core.project.file.RepositoryFile;
import org.fuin.porelo.core.project.file.ToolRepositoryEntry;
import org.fuin.porelo.core.project.file.View;
import org.fuin.porelo.ecosystem.api.Detection;
import org.fuin.porelo.ecosystem.api.Finding;
import org.jspecify.annotations.Nullable;

/** Combines detected settings into a draft without touching the checkout. */
public final class ProjectProposal {
    private record Key(Finding.Part part, String key) {}

    /** The most of a repository's name a proposed project's name takes. */
    private static final int PROPOSED_REPOSITORY_PART = 32;

    /** The image lines a plugin gives, joined in the order of the names. */
    private static final String RUN = "run.";

    /** A variable a plugin sets in the image. */
    private static final String ENV = "env.";

    /** A repository a plugin's tool reaches, its value the URL. */
    private static final String REPOSITORY = "repository.";

    /** A setting for the plugin's own block, the key's dots nesting. */
    private static final String EXTENSION = "extension.";

    /** The one key of a view, in a finding and in the file. */
    private static final String BROWSER = "browser";

    private static final String BASE = "ubuntu:24.04";

    private static final java.util.regex.Pattern RUN_NAME =
            java.util.regex.Pattern.compile("[a-z0-9][a-z0-9._-]*");

    /** What a line may not hold beside its text: line breaks and tabs only. */
    private static final java.util.regex.Pattern HIDDEN =
            java.util.regex.Pattern.compile("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}&&[^\\n\\t]]");

    /**
     * What fetched image lines may not hold: a tab too, as the question shows it as another
     * character and a person would say yes to a line other than the one that runs.
     */
    private static final java.util.regex.Pattern HIDDEN_IN_RUN =
            java.util.regex.Pattern.compile("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}&&[^\\n]]");

    private final String repository;
    private final String project;
    private final @Nullable String upstream;

    /** A host's own forge: nothing else proposes an online project unasked. */
    private static final java.util.regex.Pattern HOST_FORGE =
            java.util.regex.Pattern.compile("http://127\\.0\\.0\\.1:[1-9][0-9]{0,4}/");

    private final Map<String, Object> row = new LinkedHashMap<>();
    private final List<Map<String, Object>> values = new ArrayList<>();

    /** Each value's part, kept beside it so the command's own answer stays as it was. */
    private final Map<Map<String, Object>, Finding.Part> parts = new java.util.IdentityHashMap<>();

    private final Map<Key, List<Map<String, Object>>> groups = new LinkedHashMap<>();
    private final List<Map<String, Object>> unplaced = new ArrayList<>();
    private final List<Map<String, Object>> unplacedNotes = new ArrayList<>();
    private final List<Map<String, Object>> unplacedFailures = new ArrayList<>();
    private final List<OfferedCredentials.Proposed> offered = new ArrayList<>();
    private final List<OfferedCredentials.Left> notOffered = new ArrayList<>();

    private final List<Map<String, Object>> extensionValues = new ArrayList<>();
    private final List<Map<String, Object>> viewValues = new ArrayList<>();
    private List<ToolRepositoryEntry> toolRepositories = List.of();
    private Map<String, Object> extensions = Map.of();
    private List<Placed> tools = List.of();
    private List<Placed> unknowns = List.of();
    private List<String> hosts = List.of();
    private List<String> checkoutHosts = List.of();
    private List<Placed> imageLines = List.of();
    private List<NotTaken> refusals = List.of();
    private final List<NotTaken> ignored = new ArrayList<>();
    private final List<NotTaken> dropped = new ArrayList<>();
    private Map<String, String> env = Map.of();
    private ProposedContainers containers = new ProposedContainers();
    private @Nullable Placed view;
    private boolean applied;
    private String run = "";

    /**
     * A package or tool the last {@link #answer()} kept.
     *
     * @param what Its name, as the plugin keyed it.
     * @param value What it read, or "" when the name says all.
     * @param source The file it was read from.
     * @param note What the plugin says of it, or "".
     */
    public record Placed(String what, String value, String source, String note) {}

    /**
     * A value left out for its supplying adapter; failure distinguishes invalid data from hand
     * placement.
     */
    public record NotTaken(String plugin, String key, String text, boolean failure) {}

    /**
     * Returns the name a project on one repository is proposed under. It differs from the
     * repository's: {@code OwnRepository} says why.
     *
     * @param repository The repository's name.
     * @return The project's name.
     */
    static String projectName(final String repository) {
        // At most 40 characters, so a task named after the repository still has 16 beside it.
        final String word = repository.replace('.', '-');
        final String atWord =
                org.fuin.porelo.core.project.ContainerName.shortened(word, PROPOSED_REPOSITORY_PART)
                        + "-project";
        // A cut back to a word can drop the repository's own '-project' and so take its name.
        return atWord.equals(word)
                ? word.substring(0, PROPOSED_REPOSITORY_PART).replaceAll("-+$", "") + "-project"
                : atWord;
    }

    /** The most of one value a line shows. */
    private static final int SHOWN = 120;

    private static final java.util.regex.Pattern USER_IN_ADDRESS =
            java.util.regex.Pattern.compile("(://)[^/?#\\s]*@");

    /** What reads as a user and a password before an {@code @} where no address is well formed. */
    private static final java.util.regex.Pattern USER_BEFORE_AT =
            java.util.regex.Pattern.compile("(^|://|[\\s=,;])[^\\s/@:]+:[^\\s@]*@");

    /** The name a second unnamed task gets, the least a project's name must leave room for. */
    static final String SECOND_UNNAMED = "work-2";

    /**
     * Says why a project's name leaves a task too little room, or {@code null} when it leaves
     * enough: written by hand, a long one left even 'work-2' no room, and every start refused.
     *
     * @param project The project's name.
     * @return The refusal, naming the room, or {@code null}.
     */
    public static @Nullable String crampedProject(final String project) {
        final int room = org.fuin.porelo.core.project.ContainerName.taskRoom(project);
        if (room >= SECOND_UNNAMED.length()) {
            return null;
        }
        return "'"
                + project
                + "' leaves a task "
                + Math.max(0, room)
                + " characters of a container name's "
                + org.fuin.porelo.core.project.ContainerName.MAX_LENGTH
                + ", too few for '"
                + SECOND_UNNAMED
                + "': give the project a name of at most "
                + (project.length() + room - SECOND_UNNAMED.length())
                + " characters";
    }

    /** Public for {@code app.task}, which uses it from its own package. */
    public ProjectProposal(
            String repository,
            @Nullable String upstream,
            @Nullable String central,
            @Nullable String review) {
        this(repository, upstream, central, review, null);
    }

    /** Public for {@code app.organization}, which uses it from its own package. */
    public ProjectProposal(
            String repository,
            @Nullable String upstream,
            @Nullable String central,
            @Nullable String review,
            @Nullable String project) {
        if (!repository.matches(Repository.NAME_PATTERN))
            throw new IllegalArgumentException("invalid repository name");
        this.project = project == null ? projectName(repository) : project;
        this.repository = repository;
        this.upstream = upstream;
        if (upstream != null) row.put("upstream", upstream);
        if (central != null) row.put("central", central);
        if (review != null) row.put("review", review);
    }

    /**
     * What a proposal takes of the machine it is made on.
     *
     * @param environment Reads a variable, {@code null} when unset.
     * @param home The person's home.
     * @param adapterRoots The adapter directories, the account's own first.
     * @param limits The factors of the account's time limits.
     * @param credentialIds Reads the ids of the credentials recorded, when an adapter is asked for
     *     its offers.
     */
    public record Machine(
            java.util.function.UnaryOperator<String> environment,
            java.nio.file.Path home,
            List<java.nio.file.Path> adapterRoots,
            org.fuin.porelo.wire.LimitFactors limits,
            java.util.function.Supplier<List<String>> credentialIds) {}

    /** Said where no adapter is asked: the answer otherwise looks as if nothing were needed. */
    private static final String NO_ADAPTER =
            "No build-tool adapter is installed here, so nothing about the project's tools is"
                    + " proposed.";

    /**
     * Asks every installed adapter about a directory and adds what each recognizes: the one loop
     * {@code porelo project init} prints and the daemon's {@code ProposeProject} streams.
     *
     * @param machine What it takes of this machine.
     * @param checkout The directory the adapters read, never written.
     * @param detector Who asks them.
     * @param lookUp Whether each adapter looks up what it read, through the person's proxy.
     * @param done Takes each adapter's answer as it comes.
     * @return What an adapter could not look up, one sentence each.
     * @throws IOException When an adapter cannot be asked at all.
     * @throws org.fuin.porelo.ecosystem.api.EcosystemException When the adapters cannot be listed.
     */
    public List<String> propose(
            final Machine machine,
            final java.nio.file.Path checkout,
            final EcosystemDetector detector,
            final boolean lookUp,
            final java.util.function.Consumer<AdapterDone> done)
            throws java.io.IOException {
        final List<String> notes = new ArrayList<>();
        // A draft is made: each plugin looks up what it read, through this person's proxy.
        final Map<String, String> proxies = EcosystemLookup.proxies(machine.environment());
        final java.nio.file.Path home = machine.home();
        final EcosystemDetector asking = detector.limitedBy(machine.limits());
        final var installed =
                org.fuin.porelo.ecosystem.api.InstalledEcosystems.all(
                        machine.adapterRoots(), machine.limits());
        if (installed.isEmpty()) {
            notes.add(NO_ADAPTER);
        }
        for (var description : installed) {
            final String refusal = description.refusal();
            if (refusal != null) {
                done.accept(new AdapterDone(description.name(), AdapterDone.REFUSED, refusal));
                continue;
            }
            AdapterDone answered;
            try {
                final Detection detected = asking.detect(description, checkout, home);
                final EcosystemLookup.Looked looked =
                        lookUp
                                ? EcosystemLookup.resolve(
                                        asking, description, checkout, home, detected, proxies)
                                : new EcosystemLookup.Looked(detected, null);
                if (looked.note() != null) {
                    notes.add(looked.note());
                }
                add(description.name(), looked.detection());
                if (lookUp) {
                    notes.addAll(offers(machine, asking, description, checkout, home));
                }
                answered = new AdapterDone(description.name(), AdapterDone.RECOGNIZED, "");
            } catch (org.fuin.porelo.ecosystem.api.EcosystemRefused ex) {
                answered = new AdapterDone(description.name(), ex.reason().wire(), ex.detail());
            } catch (org.fuin.porelo.ecosystem.api.EcosystemException
                    | org.fuin.porelo.wire.adapter.FunctionNotSupported ex) {
                answered =
                        new AdapterDone(
                                description.name(),
                                AdapterDone.REFUSED,
                                "the ecosystem adapter failed: " + EcosystemDetector.whyFailed(ex));
            }
            done.accept(answered);
        }
        return notes;
    }

    /**
     * Asks an adapter that serves {@code offered-credentials} for the credentials its tool's
     * settings hold, and keeps each as a proposal to store a record at its address and path. An
     * adapter that does not serve it, or that cannot answer, leaves the draft as it is; what it
     * could not say is a note.
     */
    private List<String> offers(
            final Machine machine,
            final EcosystemDetector asking,
            final org.fuin.porelo.ecosystem.api.InstalledEcosystems.Description plugin,
            final java.nio.file.Path checkout,
            final java.nio.file.Path home) {
        final org.fuin.porelo.wire.adapter.AdapterDescription described = plugin.description();
        if (described == null || !described.serves("build-tool", "offered-credentials")) {
            return List.of();
        }
        final List<String> notes = new ArrayList<>();
        try {
            final java.util.Set<String> taken =
                    new java.util.HashSet<>(machine.credentialIds().get());
            offered.forEach(each -> taken.add(each.id()));
            final org.fuin.porelo.ecosystem.api.Offers found =
                    asking.offeredCredentials(plugin, checkout, home, machine.limits());
            found.notOffered()
                    .forEach(
                            each ->
                                    notOffered.add(
                                            new OfferedCredentials.Left(plugin.name(), each)));
            final java.util.Set<String> seen = new java.util.HashSet<>();
            for (final org.fuin.porelo.ecosystem.api.Offer each : found.offers()) {
                if (each.addressFrom() == org.fuin.porelo.ecosystem.api.Offer.Named.CHECKOUT) {
                    // A checkout may name any address: the person's secret is never recorded at
                    // one that only it names.
                    notOffered.add(
                            new OfferedCredentials.Left(
                                    plugin.name(),
                                    new org.fuin.porelo.ecosystem.api.NotOffered(
                                            each.id(),
                                            OfferedCredentials.CHECKOUT_ONLY,
                                            each.file(),
                                            each.line(),
                                            each.origin())));
                    continue;
                }
                try {
                    final OfferedCredentials.Proposed proposed =
                            OfferedCredentials.propose(
                                    plugin.name(), each, taken, !seen.add(each.id()));
                    taken.add(proposed.id());
                    offered.add(proposed);
                } catch (org.fuin.porelo.core.credential.CredentialException ex) {
                    notes.add(
                            plugin.name()
                                    + ": the credential '"
                                    + OfferedCredentials.shown(each.id())
                                    + "' it offers is not stored: "
                                    + ex.getMessage());
                }
            }
        } catch (java.io.IOException
                | org.fuin.porelo.ecosystem.api.EcosystemException
                | org.fuin.porelo.wire.adapter.FunctionNotSupported
                | org.fuin.porelo.core.credential.CredentialException ex) {
            notes.add(plugin.name() + ": the credentials its settings hold could not be read");
        } catch (org.fuin.porelo.ecosystem.api.EcosystemRefused ex) {
            notes.add(plugin.name() + ": it refused to offer the credentials its settings hold");
        }
        return notes;
    }

    /**
     * Returns the credentials the last {@link #propose} was offered for storing.
     *
     * @return The proposals, none of them holding a secret.
     */
    public List<OfferedCredentials.Proposed> offeredCredentials() {
        return List.copyOf(offered);
    }

    /**
     * Returns the credentials the adapters' settings hold and the last {@link #propose} could not
     * offer, each with why.
     *
     * @return What was left out; none of it holds a secret.
     */
    public List<OfferedCredentials.Left> notOfferedCredentials() {
        return List.copyOf(notOffered);
    }

    /**
     * Returns one value of the last {@link #answer()} as the wire's {@code ProposedValue}.
     *
     * @param value A value, as the answer holds it.
     * @return It with its part, its adapter named so.
     */
    public Map<String, Object> wireValue(final Object value) {
        final Map<?, ?> held = (Map<?, ?>) value;
        final Finding.Part part = parts.get(held);
        final Map<String, Object> wire = new LinkedHashMap<>();
        wire.put("part", (part == null ? Finding.Part.TOOLS : part).name());
        for (final String key :
                List.of("key", "value", "file", "line", "origin", "unknown", "note")) {
            wire.put(key, java.util.Objects.requireNonNull(held.get(key)));
        }
        wire.put("adapter", String.valueOf(held.get("plugin")));
        return wire;
    }

    /**
     * Returns whether a finding names a credential, whose value is never placed, answered or said.
     *
     * @param finding A finding.
     * @return {@code true} for {@code credential} and {@code credential.<id>}.
     */
    static boolean credential(final Finding finding) {
        return finding.key().startsWith("credential.") || finding.key().equals("credential");
    }

    /** Public for {@code app.task}, which uses it from its own package. */
    public void add(String plugin, Detection detection) {
        for (var finding : detection.findings()) {
            if (credential(finding)) {
                // A credential a tool's settings name is offered by the adapter's own function,
                // with its address and path; a name alone stores nothing and is never placed.
                ignored.add(
                        new NotTaken(
                                plugin,
                                finding.key(),
                                plugin + ": a credential must be offered separately",
                                false));
                continue;
            }
            final Map<String, Object> value = new LinkedHashMap<>();
            value.put("key", finding.key());
            value.put("value", finding.value());
            value.put("file", finding.file());
            value.put("line", finding.line());
            value.put("origin", finding.origin().name());
            value.put("unknown", finding.unknown());
            value.put("note", finding.note());
            value.put("plugin", plugin);
            values.add(value);
            parts.put(value, finding.part());
            if (finding.part() == Finding.Part.RULES && finding.key().startsWith(EXTENSION)) {
                // Each plugin's own: two plugins' blocks never disagree.
                extensionValues.add(value);
                continue;
            }
            if (finding.part() == Finding.Part.VIEW) {
                // One adapter that needs a browser is enough, so two never disagree.
                viewValues.add(value);
                continue;
            }
            // Placed by the prefix alone, so two plugins disagreeing in the part still disagree.
            final boolean image = finding.key().startsWith(RUN) || finding.key().startsWith(ENV);
            groups.computeIfAbsent(
                            new Key(image ? Finding.Part.TOOLS : finding.part(), finding.key()),
                            unused -> new ArrayList<>())
                    .add(value);
        }
        for (var each : detection.unplaced()) {
            final Map<String, Object> value =
                    Map.of(
                            "file",
                            each.file(),
                            "line",
                            each.line(),
                            "note",
                            each.note(),
                            "plugin",
                            plugin);
            unplaced.add(value);
            (each.failure() ? unplacedFailures : unplacedNotes).add(value);
        }
    }

    /**
     * Returns what each plugin says for a person that has no place of its own in a question: what
     * it read and could place nowhere, and why it names a host.
     *
     * @return One line for each, with its plugin, and its file and line when it has them.
     */
    public List<String> notesForAPerson() {
        final List<String> notes = new ArrayList<>();
        notes.addAll(unplacedForAPerson(unplacedNotes));
        for (var each : values) {
            final String key = String.valueOf(each.get("key"));
            final String note = String.valueOf(each.get("note"));
            if (key.startsWith("host.")
                    && !note.isEmpty()
                    && !Boolean.TRUE.equals(each.get("unknown"))) {
                notes.add(each.get("plugin") + ": " + key.substring(5) + ": " + note);
            }
        }
        return notes;
    }

    /** Returns the failures that have no finding's key, with adapter and source. */
    public List<String> failuresForAPerson() {
        return unplacedForAPerson(unplacedFailures);
    }

    private static List<String> unplacedForAPerson(final List<Map<String, Object>> values) {
        final List<String> notes = new ArrayList<>();
        for (var each : values) {
            final String file = String.valueOf(each.get("file"));
            notes.add(
                    each.get("plugin")
                            + ": "
                            + (file.isEmpty() ? "" : file + ":" + each.get("line") + ": ")
                            + each.get("note"));
        }
        return notes;
    }

    /** Each disagreement, with its key, adapters, values and sources. */
    private List<NotTaken> disagreements() {
        final List<NotTaken> notes = new ArrayList<>();
        groups.forEach(
                (key, group) -> {
                    final List<Map<String, Object>> known = known(group);
                    if (disagree(known)) {
                        final String text =
                                key.key()
                                        + ": "
                                        + known.stream()
                                                .map(ProjectProposal::says)
                                                .collect(java.util.stream.Collectors.joining(", "))
                                        + "; "
                                        + (known.size() == 2 ? "neither" : "none")
                                        + " was taken";
                        known.stream()
                                .map(value -> String.valueOf(value.get("plugin")))
                                .distinct()
                                .forEach(
                                        plugin ->
                                                notes.add(
                                                        new NotTaken(
                                                                plugin, key.key(), text, true)));
                    }
                });
        return notes;
    }

    private static String says(final Map<String, Object> value) {
        final String file = String.valueOf(value.get("file"));
        return value.get("plugin")
                + " says "
                + shown(String.valueOf(value.get("value")))
                + (file.isEmpty() ? "" : " (" + file + ":" + value.get("line") + ")");
    }

    /** A value for a line: without the user and password of an address, and cut when long. */
    static String shown(final String value) {
        final String bare =
                USER_BEFORE_AT
                        .matcher(USER_IN_ADDRESS.matcher(value).replaceAll("$1"))
                        .replaceAll("$1...@");
        return bare.length() <= SHOWN ? bare : bare.substring(0, SHOWN) + "...";
    }

    /** The values of a key that could be read. */
    private static List<Map<String, Object>> known(final List<Map<String, Object>> group) {
        return group.stream().filter(value -> !Boolean.TRUE.equals(value.get("unknown"))).toList();
    }

    private static boolean disagree(final List<Map<String, Object>> known) {
        return known.stream().map(value -> value.get("value")).distinct().count() > 1;
    }

    /**
     * Returns the packages and tools the last {@link #answer()} kept.
     *
     * @return They, each with the file it was read from.
     */
    public List<Placed> tools() {
        return tools;
    }

    /**
     * Returns what the last {@link #answer()} saw is set and could not read without running
     * something, which the draft holds only as a comment.
     *
     * @return Each with the plugin's note on why as its value, and the file it is set in.
     */
    public List<Placed> unknowns() {
        return unknowns;
    }

    /**
     * Returns the image's lines and variables a plugin gave, which the last {@link #answer()} put
     * into the draft: they run as root of the build, so a person reads them whole.
     *
     * @return One for each line of {@code image.run} and each variable of {@code image.env} a
     *     plugin gave, with the file it was found for.
     */
    public List<Placed> imageLines() {
        return imageLines;
    }

    /**
     * Returns the container images the last {@link #answer()} found a build of the repository to
     * start.
     *
     * @return Those the draft names and the places where one could not be read.
     */
    public ProposedContainers containers() {
        return containers;
    }

    /**
     * Returns the view the last {@link #answer()} put into the draft.
     *
     * @return It, its value as the file says it and its source each file that made it so, or {@code
     *     null} when no adapter found a program a person looks at.
     */
    public @Nullable Placed view() {
        return view;
    }

    /**
     * Returns the tools the last {@link #answer()} put into the draft's image, as a repository's
     * own file adds them: its lines and variables, the base image left to the project.
     *
     * @return The image, with neither a base image nor a file of lines.
     */
    public Image image() {
        return new Image(null, env, run.isEmpty() ? null : run, null);
    }

    /**
     * Returns what the last {@link #answer()} left out of the draft, and why.
     *
     * @return One line for each, with its plugin.
     */
    public List<String> refusals() {
        return refusals.stream().map(NotTaken::text).distinct().toList();
    }

    /** Returns every discarded setup value, keyed by its supplier and finding. */
    public List<NotTaken> notTaken() {
        return java.util.stream.Stream.of(
                        disagreements().stream(),
                        refusals.stream(),
                        dropped.stream(),
                        ignored.stream())
                .flatMap(java.util.function.Function.identity())
                .distinct()
                .toList();
    }

    /**
     * Returns the hosts among {@link #hosts()} that the checkout alone names.
     *
     * @return They: no file of the person's or the machine's names them.
     */
    public List<String> checkoutHosts() {
        return checkoutHosts;
    }

    /**
     * Returns the hosts the last {@link #answer()} opens.
     *
     * @return They, as the draft names them.
     */
    public List<String> hosts() {
        return hosts;
    }

    /**
     * Says whether the last {@link #answer()}'s draft installs or opens anything.
     *
     * @return {@code false} when all it holds is a repository and comments.
     */
    public boolean applies() {
        return applied;
    }

    /**
     * Returns what the draft puts in the project's own image and egress, which filing into an
     * existing project cannot carry: Porelo changes no project file, so a person adds them there.
     *
     * @return One line per package installation and per host, empty when nothing was found.
     */
    public List<String> byHand() {
        final List<String> lines = new ArrayList<>();
        run.lines().forEach(line -> lines.add("image.run: " + line));
        env.forEach((name, value) -> lines.add("image.env: " + name + ": " + value));
        containers.placed().forEach(each -> lines.add("containers.images: " + each.value()));
        if (view != null) {
            lines.add("view." + view.value());
        }
        hosts.forEach(host -> lines.add("egress.domains: " + host));
        toolRepositories.forEach(
                each ->
                        lines.add(
                                "tool_repositories: "
                                        + each.ecosystem()
                                        + " "
                                        + each.name()
                                        + " "
                                        + each.url()));
        extensions.forEach((adapter, block) -> lines.add("extensions." + adapter + ": " + block));
        return List.copyOf(lines);
    }

    Map<String, Object> row() {
        return Map.copyOf(row);
    }

    /**
     * Returns the repository's entry, which a person adds under {@code repositories} in an existing
     * project's file: Porelo changes no project file that exists.
     *
     * @return The {@code repositories} section with this one entry, as the file holds it.
     */
    public String entry() {
        return ProjectFileWriter.entry(
                new ProjectFile(
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        Map.of(),
                        null,
                        Map.of(),
                        Map.of(
                                repository,
                                new RepositoryEntry(
                                        central(row),
                                        central(row),
                                        text(row.get("review")),
                                        null,
                                        null,
                                        null,
                                        null,
                                        null))));
    }

    /** A row Porelo writes names one address, its central forge: 'upstream' when no other. */
    private static @Nullable String central(final Map<String, ?> row) {
        final String central = text(row.get("central"));
        return central != null ? central : text(row.get("upstream"));
    }

    /**
     * Public for {@code app.organization}, {@code app.task}, which use it from their own packages.
     */
    public Map<String, @Nullable Object> answer() {
        dropped.clear();
        final List<Map<String, Object>> disagreements = new ArrayList<>();
        final List<ToolRepositoryEntry> repositories = new ArrayList<>();
        final List<Map<String, Object>> notPlaced = new ArrayList<>();
        final List<String> domains = new ArrayList<>();
        final List<Placed> found = new ArrayList<>();
        final List<Placed> unread = new ArrayList<>();
        final List<String> ownHosts = new ArrayList<>();
        final StringBuilder packages = new StringBuilder();
        final Map<String, Map<String, Object>> runs = new TreeMap<>();
        final Map<String, Map<String, Object>> variables = new TreeMap<>();
        final ProposedContainers started = new ProposedContainers();
        for (var group : groups.entrySet()) {
            final var known = known(group.getValue());
            if (disagree(known)) {
                disagreements.add(Map.of("key", group.getKey().key(), "values", group.getValue()));
                group.getValue().stream()
                        .filter(each -> Boolean.TRUE.equals(each.get("unknown")))
                        .forEach(each -> drop(each, "the value could not be read", false));
                continue;
            }
            if (ProposedContainers.named(group.getKey().part(), group.getKey().key())) {
                group.getValue().forEach(started::take);
                group.getValue().stream()
                        .filter(value -> Boolean.TRUE.equals(value.get("unknown")))
                        .forEach(
                                value -> {
                                    notPlaced.add(value);
                                    drop(value, "the container image could not be read", false);
                                });
                continue;
            }
            for (var value : group.getValue()) {
                if (Boolean.TRUE.equals(value.get("unknown"))) {
                    notPlaced.add(value);
                    drop(value, "the value could not be read", false);
                    unread.add(
                            new Placed(
                                    group.getKey().key(),
                                    String.valueOf(value.get("note")),
                                    String.valueOf(value.get("file")),
                                    ""));
                }
            }
            if (known.isEmpty()) continue;
            final String key = group.getKey().key();
            final String value = String.valueOf(known.getFirst().get("value"));
            if (key.startsWith(RUN)) {
                runs.put(key.substring(RUN.length()), known.getFirst());
                continue;
            }
            if (key.startsWith(ENV)) {
                variables.put(key.substring(ENV.length()), known.getFirst());
                continue;
            }
            if (group.getKey().part() == Finding.Part.TOOLS) {
                found.add(
                        new Placed(
                                key,
                                value,
                                String.valueOf(known.getFirst().get("file")),
                                known.stream()
                                        .map(each -> String.valueOf(each.get("note")))
                                        .filter(each -> !each.isEmpty())
                                        .distinct()
                                        .collect(java.util.stream.Collectors.joining("; "))));
            }
            if (group.getKey().part() == Finding.Part.RULES && key.startsWith(REPOSITORY)) {
                final String plugin = String.valueOf(known.getFirst().get("plugin"));
                final String name = key.substring(REPOSITORY.length());
                final String host = ToolRepository.host(value);
                if (!name.matches(ToolRepository.NAME_PATTERN)
                        || !plugin.matches(ToolRepository.ECOSYSTEM_PATTERN)
                        || host == null
                        || !(ToolRepository.isLoopback(host)
                                || org.fuin.porelo.core.project.Egress.isDomain(host))) {
                    notPlaced.addAll(known);
                    known.forEach(each -> drop(each, "the repository entry is invalid", true));
                    continue;
                }
                // No credential is named: the one recorded at the repository's manager and path
                // reads it, and the person's offers below are how it comes to be recorded.
                repositories.add(new ToolRepositoryEntry(plugin, name, value, null));
                if (!ToolRepository.isLoopback(host) && !domains.contains(host)) {
                    domains.add(host);
                    if (known.stream().allMatch(each -> "CHECKOUT".equals(each.get("origin")))) {
                        ownHosts.add(host);
                    }
                }
                continue;
            }
            if (group.getKey().part() == Finding.Part.RULES && key.startsWith("host.")) {
                if (!domains.contains(key.substring(5))) {
                    domains.add(key.substring(5));
                    if (known.stream().allMatch(each -> "CHECKOUT".equals(each.get("origin")))) {
                        ownHosts.add(key.substring(5));
                    }
                }
            } else if (group.getKey().part() == Finding.Part.TOOLS
                    && key.startsWith("package.")
                    && key.substring(8).matches("[a-z0-9][a-z0-9+.-]*")
                    && value.matches("[a-z0-9][a-z0-9+.-]*|")) {
                packages.append("RUN apt-get update && apt-get install -y --no-install-recommends ")
                        .append(value.isEmpty() ? key.substring(8) : value)
                        .append(" && rm -rf /var/lib/apt/lists/*\n");
            } else {
                notPlaced.addAll(known);
                final boolean invalidPackage = key.startsWith("package.");
                known.forEach(
                        each ->
                                drop(
                                        each,
                                        invalidPackage
                                                ? "the package entry is invalid"
                                                : "write this value by hand",
                                        invalidPackage));
            }
        }
        final List<NotTaken> refused = new ArrayList<>(started.refusals);
        final List<Placed> lines = new ArrayList<>();
        final StringBuilder fetched = new StringBuilder();
        runs.forEach(
                (name, value) -> {
                    final String text = String.valueOf(value.get("value"));
                    final String why =
                            !RUN_NAME.matcher(name).matches()
                                    ? "'" + name + "' is no name for image lines"
                                    // A person reads them whole: nothing in them may hide.
                                    : HIDDEN_IN_RUN.matcher(text).find()
                                            ? "it holds a control character or a tab"
                                            : imageFault(new Image(BASE, Map.of(), text, null));
                    if (why != null) {
                        refused.add(
                                new NotTaken(
                                        String.valueOf(value.get("plugin")),
                                        RUN + name,
                                        value.get("plugin")
                                                + ": "
                                                + RUN
                                                + name
                                                + " is left out: "
                                                + why,
                                        true));
                        return;
                    }
                    text.lines()
                            .forEach(
                                    line ->
                                            lines.add(
                                                    new Placed(
                                                            "image line",
                                                            line,
                                                            String.valueOf(value.get("file")),
                                                            "")));
                    fetched.append(text.endsWith("\n") ? text : text + "\n");
                });
        final Map<String, String> placedEnv = new java.util.LinkedHashMap<>();
        variables.forEach(
                (name, value) -> {
                    final String text = String.valueOf(value.get("value"));
                    // The model's own rule refuses a name Porelo sets in every task, PATH among
                    // them, and a value no ENV line can hold.
                    final String why = imageFault(new Image(BASE, Map.of(name, text), null, null));
                    if (why != null) {
                        refused.add(
                                new NotTaken(
                                        String.valueOf(value.get("plugin")),
                                        ENV + name,
                                        value.get("plugin")
                                                + ": "
                                                + ENV
                                                + name
                                                + " is left out: "
                                                + why,
                                        true));
                        return;
                    }
                    placedEnv.put(name, text);
                    lines.add(
                            new Placed(
                                    "image env",
                                    name + "=" + text,
                                    String.valueOf(value.get("file")),
                                    ""));
                });
        final List<NotTaken> allRefused = new ArrayList<>();
        for (final NotTaken refusal : refused) {
            if (!(refusal.key().startsWith(RUN) || refusal.key().startsWith(ENV))) {
                allRefused.add(refusal);
                continue;
            }
            values.stream()
                    .filter(value -> !Boolean.TRUE.equals(value.get("unknown")))
                    .filter(value -> refusal.key().equals(value.get("key")))
                    .map(value -> String.valueOf(value.get("plugin")))
                    .distinct()
                    .forEach(
                            plugin ->
                                    allRefused.add(
                                            new NotTaken(
                                                    plugin, refusal.key(), refusal.text(), true)));
        }
        final Map<String, Object> blocks = blocks(notPlaced);
        containers = started;
        view = placedView(notPlaced);
        toolRepositories = List.copyOf(repositories);
        extensions = blocks;
        tools = List.copyOf(found);
        unknowns = List.copyOf(unread);
        hosts = List.copyOf(domains);
        checkoutHosts = List.copyOf(ownHosts);
        imageLines = List.copyOf(lines);
        refusals = List.copyOf(allRefused);
        env = java.util.Collections.unmodifiableMap(placedEnv);
        packages.append(fetched);
        applied =
                !domains.isEmpty()
                        || !packages.isEmpty()
                        || !placedEnv.isEmpty()
                        || !repositories.isEmpty()
                        || started.section() != null
                        || view != null
                        || !blocks.isEmpty();
        run = packages.toString();
        // What was found and where each value was read is the answer's to say, beside the draft:
        // the draft is written from its model, which holds no comment.
        final String text = ProjectFileWriter.write(draft(domains, packages));
        ProjectReader.read(new StringReader(text), "project.yml draft");
        final Map<String, @Nullable Object> answer = new LinkedHashMap<>();
        answer.put("repository", repository);
        answer.put("upstream", upstream);
        answer.put("draft", text);
        answer.put("values", List.copyOf(values));
        answer.put("disagreements", disagreements);
        answer.put("unplaced", List.copyOf(unplaced));
        answer.put("not_placed", notPlaced);
        answer.put(
                "credentials_offered",
                offered.stream().map(OfferedCredentials.Proposed::asMap).toList());
        answer.put(
                "credentials_not_offered",
                notOffered.stream().map(OfferedCredentials.Left::asMap).toList());
        answer.put("refused", refusals());
        return answer;
    }

    /** A dropped value stays keyed to its supplier; hand placement is not a failure by itself. */
    private void drop(final Map<String, Object> value, final String why, final boolean failure) {
        final String plugin = String.valueOf(value.get("plugin"));
        final String key = String.valueOf(value.get("key"));
        dropped.add(
                new NotTaken(plugin, key, plugin + ": " + key + " is not placed: " + why, failure));
    }

    /** What the model refuses of an image, or {@code null}: the one rule a file is held to. */
    private static @Nullable String imageFault(final Image image) {
        final var faults =
                org.fuin.porelo.core.project.file.ProjectFileCheck.check(
                        new RepositoryFile(image), null);
        return faults.isEmpty() ? null : faults.getFirst().message();
    }

    /**
     * The draft's model: the project, its one repository, and what was found for the image and for
     * what a task may reach, which are the project's.
     */
    private ProjectFile draft(List<String> domains, StringBuilder packages) {
        // A host's forge takes a task's work only from an online project's gate, which needs the
        // project's own address on the same forge beside it.
        final java.util.regex.Matcher forge =
                upstream == null ? null : HOST_FORGE.matcher(upstream);
        final String own =
                forge != null && forge.lookingAt()
                        ? forge.group() + project + "/" + project + ".git"
                        : null;
        return new ProjectFile(
                new ProjectInfo(project, null, own == null ? "guarded" : "online", own, null, null),
                new Image(BASE, env, packages.isEmpty() ? null : packages.toString(), null),
                null,
                domains.isEmpty() ? null : new Egress(List.of(), domains, List.of(), List.of()),
                null,
                null,
                null,
                Map.of(),
                null,
                Map.of(),
                Map.of(
                        repository,
                        new RepositoryEntry(
                                central(row),
                                central(row),
                                text(row.get("review")),
                                null,
                                null,
                                null,
                                null,
                                null)),
                null,
                null,
                Map.of(),
                toolRepositories,
                extensions,
                null,
                null,
                null,
                null,
                Map.of(),
                Map.of(),
                containers.section(),
                view == null ? null : new View(view.value().equals(BROWSER + ": true")));
    }

    /**
     * The view the adapters' findings ask for, a browser winning over none; a finding of another
     * shape is left for a person.
     */
    private @Nullable Placed placedView(final List<Map<String, Object>> notPlaced) {
        final List<Map<String, Object>> taken = new ArrayList<>();
        for (var value : viewValues) {
            if (BROWSER.equals(value.get("key"))
                    && Set.of("true", "false").contains(value.get("value"))) {
                taken.add(value);
            } else {
                notPlaced.add(value);
                drop(value, "it says of a view neither that it needs a browser nor that not", true);
            }
        }
        if (taken.isEmpty()) {
            return null;
        }
        final boolean browser = taken.stream().anyMatch(each -> "true".equals(each.get("value")));
        final List<Map<String, Object>> deciding =
                taken.stream()
                        .filter(each -> String.valueOf(browser).equals(each.get("value")))
                        .toList();
        return new Placed(
                "view",
                BROWSER + ": " + browser,
                each(deciding, "file", ", "),
                each(deciding, "note", "; "));
    }

    /** One field of several findings, each text once. */
    private static String each(
            final List<Map<String, Object>> values, final String field, final String between) {
        return values.stream()
                .map(value -> String.valueOf(value.get(field)))
                .filter(text -> !text.isEmpty())
                .distinct()
                .collect(java.util.stream.Collectors.joining(between));
    }

    /**
     * Each plugin's block from its {@code extension.<key>} findings, the key's dots nesting; a
     * finding that is unknown, or whose key runs into another's value, is left for a person.
     */
    private Map<String, Object> blocks(final List<Map<String, Object>> notPlaced) {
        final Map<String, Map<List<String>, String>> flat = new LinkedHashMap<>();
        for (var value : extensionValues) {
            final String plugin = String.valueOf(value.get("plugin"));
            final List<String> path =
                    List.of(
                            String.valueOf(value.get("key"))
                                    .substring(EXTENSION.length())
                                    .split("\\.", -1));
            final String text = String.valueOf(value.get("value"));
            final Map<List<String>, String> block =
                    flat.computeIfAbsent(plugin, unused -> new LinkedHashMap<>());
            if (Boolean.TRUE.equals(value.get("unknown"))
                    || !plugin.matches(ToolRepository.ECOSYSTEM_PATTERN)
                    || path.stream().anyMatch(String::isBlank)
                    || clashes(block, path, text)) {
                notPlaced.add(value);
                final boolean unknown = Boolean.TRUE.equals(value.get("unknown"));
                drop(
                        value,
                        unknown
                                ? "the value could not be read"
                                : "the extension path is invalid or clashes with another value",
                        !unknown);
            } else {
                block.put(path, text);
            }
        }
        final Map<String, Object> written = new LinkedHashMap<>();
        flat.forEach(
                (plugin, block) -> {
                    if (!block.isEmpty()) {
                        written.put(plugin, nested(List.copyOf(block.entrySet()), 0));
                    }
                });
        return java.util.Collections.unmodifiableMap(written);
    }

    /** Whether a path runs into one already placed: as its value, under it, or with another. */
    private static boolean clashes(
            final Map<List<String>, String> block, final List<String> path, final String value) {
        for (var placed : block.entrySet()) {
            final List<String> other = placed.getKey();
            final int shorter = Math.min(other.size(), path.size());
            if (other.subList(0, shorter).equals(path.subList(0, shorter))
                    && (other.size() != path.size() || !placed.getValue().equals(value))) {
                return true;
            }
        }
        return false;
    }

    /** The entries below one level, nested by their next key, in the order written. */
    private static Map<String, Object> nested(
            final List<Map.Entry<List<String>, String>> entries, final int depth) {
        final Map<String, List<Map.Entry<List<String>, String>>> byKey = new LinkedHashMap<>();
        for (var entry : entries) {
            byKey.computeIfAbsent(entry.getKey().get(depth), unused -> new ArrayList<>())
                    .add(entry);
        }
        final Map<String, Object> level = new LinkedHashMap<>();
        byKey.forEach(
                (key, below) ->
                        level.put(
                                key,
                                below.getFirst().getKey().size() == depth + 1
                                        ? below.getFirst().getValue()
                                        : nested(below, depth + 1)));
        return level;
    }

    private static @Nullable String text(@Nullable Object value) {
        return value == null ? null : String.valueOf(value);
    }

    /**
     * The container images a repository's build starts, as the adapters found them: each valid one
     * once, with every place that names it, and each place whose image could not be read.
     */
    public static final class ProposedContainers {

        /** What a finding of a container image is called where a person reads it. */
        public static final String WHAT = "container image";

        /**
         * How an image is written into a project file, for a person who writes one an adapter lost.
         */
        private static final List<String> EXAMPLE =
                List.of("containers:", "  images:", "    - \"postgres:16\"");

        /** An image an adapter could not read. */
        private static final String UNREAD = "container";

        /** An image an adapter read, its value the image. */
        private static final String READ = UNREAD + ".";

        /** What a line for a person may not hold: an adapter's words are a stranger's. */
        private static final java.util.regex.Pattern CONCEALED =
                java.util.regex.Pattern.compile("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}]");

        private final Map<String, Set<String>> images = new LinkedHashMap<>();

        private final List<Placed> unread = new ArrayList<>();

        private final List<NotTaken> refusals = new ArrayList<>();

        ProposedContainers() {}

        /**
         * Returns whether findings of a key name an image a build starts.
         *
         * @param part The findings' part.
         * @param key Their key.
         * @return {@code true} for {@code container} and {@code container.<image>} among the tools.
         */
        static boolean named(final Finding.Part part, final String key) {
            return part == Finding.Part.TOOLS && (key.equals(UNREAD) || key.startsWith(READ));
        }

        /**
         * Takes one finding, as the proposal holds it.
         *
         * @param value The finding's fields.
         */
        void take(final Map<String, Object> value) {
            final String place = place(value);
            if (Boolean.TRUE.equals(value.get("unknown"))) {
                unread.add(new Placed(WHAT, String.valueOf(value.get("note")), place, ""));
                return;
            }
            final String image = ContainerImage.full(String.valueOf(value.get("value")));
            if (!ContainerImage.isReference(image)) {
                refusals.add(
                        new NotTaken(
                                String.valueOf(value.get("plugin")),
                                String.valueOf(value.get("key")),
                                value.get("plugin")
                                        + ": the container image '"
                                        + shown(plain(image))
                                        + "'"
                                        + (place.isEmpty() ? "" : " (" + place + ")")
                                        + " is not proposed: it is no full image reference",
                                true));
                return;
            }
            images.computeIfAbsent(image, unused -> new LinkedHashSet<>()).add(place);
        }

        private static String place(final Map<String, Object> value) {
            final String file = plain(String.valueOf(value.get("file")));
            return file.isEmpty() ? "" : file + ":" + value.get("line");
        }

        private static String plain(final String text) {
            return CONCEALED.matcher(text).replaceAll("?");
        }

        /**
         * Returns the images proposed.
         *
         * @return Each once, by its full reference, with every place that names it.
         */
        public List<Placed> placed() {
            return images.entrySet().stream()
                    .map(
                            each ->
                                    new Placed(
                                            WHAT,
                                            each.getKey(),
                                            String.join(", ", each.getValue()),
                                            ""))
                    .toList();
        }

        /**
         * Returns the places that start an image no adapter could read.
         *
         * @return Each with the adapter's note as its value and its file and line as its source.
         */
        public List<Placed> unread() {
            return List.copyOf(unread);
        }

        /**
         * Says where an image could not be read, and once how a person writes one.
         *
         * @return The places in one line and the example under it; empty when every image was read.
         */
        public List<String> help() {
            return help(unread.stream().map(Placed::source).toList());
        }

        /**
         * Says where an image could not be read, and once how a person writes one.
         *
         * @param places Each file and line.
         * @return The places in one line and the example under it; empty without a place.
         */
        public static List<String> help(final List<String> places) {
            if (places.isEmpty()) {
                return List.of();
            }
            final List<String> lines = new ArrayList<>();
            lines.add(
                    "a build starts a container image that could not be read, at "
                            + String.join(", ", places)
                            + "; write each image it starts into the file:");
            EXAMPLE.forEach(each -> lines.add("  " + each));
            return List.copyOf(lines);
        }

        /**
         * Returns the images proposed as a project file's section.
         *
         * @return The section, or {@code null} when no image is proposed.
         */
        @Nullable Containers section() {
            return images.isEmpty() ? null : new Containers(List.copyOf(images.keySet()));
        }
    }
}
