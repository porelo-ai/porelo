package org.fuin.porelo.app.project;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import org.fuin.porelo.app.base.ForgeAdapters;
import org.fuin.porelo.app.base.ForgeFactsView;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.BuildsNeed;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.app.model.NeedCredentials;
import org.fuin.porelo.app.model.RepositoryAddress;
import org.fuin.porelo.app.model.SubtreeSources;
import org.fuin.porelo.app.model.SubtreeSources.SubtreeRow;
import org.fuin.porelo.app.model.UpstreamProbe;
import org.fuin.porelo.core.credential.CredentialException;
import org.fuin.porelo.core.credential.CredentialRefusal;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.project.Builds;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.ProjectException;
import org.fuin.porelo.core.project.Repository;
import org.fuin.porelo.gate.GateException;
import org.fuin.porelo.gate.LocalRepository;
import org.fuin.porelo.gate.SourceInputs;
import org.fuin.porelo.gate.SourceRemote;
import org.fuin.porelo.gate.SubtreeHistory;
import org.fuin.porelo.gate.SubtreePull;
import org.jspecify.annotations.Nullable;

/**
 * The subtrees of a checkout: where each comes from, whether its source moved, and bringing it up
 * to date.
 *
 * <p><strong>An address found is a suggestion, an address kept is the person's word.</strong> A
 * remote or a project file can name one; {@link SubtreeSources} alone says it is confirmed, and
 * only such an address is ever pulled from.
 */
public final class Subtrees {

    /** How many addresses are asked at once: the checkout's history says how many there are. */
    private static final int AT_ONCE = 8;

    /** How long asking one address may take: the answer is for a person who waits for a list. */
    private static final Duration ASKING = Duration.ofSeconds(10);

    /** How long fetching a source's files may take. */
    private static final Duration FETCHING = Duration.ofMinutes(10);

    /** How long a merge with the checkout's own hooks may take. */
    private static final Duration MERGING = Duration.ofMinutes(5);

    /**
     * What it takes from the machine.
     *
     * @param sources Where addresses are kept.
     * @param asking Asks an address, with a short limit.
     * @param holding Asks whether an address holds a commit, which can fetch a history.
     * @param pulling Pulls into a checkout.
     * @param topLevel The top level of the checkout a path lies in, or {@code null}.
     * @param history Reads a repository's history.
     * @param project Reads a project by its name.
     * @param place Where a project's repository lies.
     * @param said Sorts why an address could not be read, in Porelo's words.
     * @param build Says why a build source is refused for a repository's address, or {@code null}.
     */
    public record Parts(
            SubtreeSources sources,
            SourceRemote asking,
            SourceRemote holding,
            Function<Path, SubtreePull> pulling,
            UnaryOperator<@Nullable Path> topLevel,
            Function<Path, SubtreeHistory> history,
            Function<String, Project> project,
            BiFunction<Project, Repository, Path> place,
            BiFunction<String, String, String> said,
            BiFunction<String, SubtreeSources.Build, @Nullable String> build) {

        /**
         * Returns the real ones.
         *
         * @param context The machine.
         * @return The parts.
         */
        public static Parts of(final PoreloContext context) {
            final String label = "subtrees";
            final SourceRemote fetching = GateSupport.sources(context, label, FETCHING);
            return new Parts(
                    new SubtreeSources(context),
                    GateSupport.sources(context, label, ASKING),
                    fetching,
                    checkout -> GateSupport.pulling(context, fetching, checkout, MERGING),
                    path ->
                            path == null || !Files.isDirectory(path)
                                    ? null
                                    : LocalRepository.topLevel(context.runner(), path),
                    repository -> new SubtreeHistory(context.runner(), repository),
                    name -> GateSupport.byName(context, name),
                    (project, repository) -> SubtreeSources.place(context, project, repository),
                    (address, said) -> {
                        final UpstreamProbe.Answer answer =
                                UpstreamProbe.answer(context, address, said);
                        return answer.fix().isEmpty()
                                ? answer.detail()
                                : answer.detail() + ". Then: '" + answer.fix() + "'";
                    },
                    (address, build) -> refused(context, address, build));
        }
    }

    /** A call that cannot be answered; each kind is one of the contract's errors. */
    public abstract static sealed class Refused extends Exception {

        private static final long serialVersionUID = 1L;

        Refused(final String message) {
            super(message);
        }
    }

    /** No project of that name, or no repository of that name in it. */
    public static final class NoSuchProject extends Refused {

        private static final long serialVersionUID = 1L;

        private final String project;

        NoSuchProject(final String project, final String message) {
            super(message);
            this.project = project;
        }

        /**
         * Returns the project.
         *
         * @return Its name, as the call gave it.
         */
        public String project() {
            return project;
        }
    }

    /** The path is in no checkout, or a pull names a repository that is none. */
    public static final class NoSuchCheckout extends Refused {

        private static final long serialVersionUID = 1L;

        private final String checkout;

        NoSuchCheckout(final Path checkout, final String message) {
            super(message);
            this.checkout = checkout.toString();
        }

        /**
         * Returns the path.
         *
         * @return It.
         */
        public String checkout() {
            return checkout;
        }
    }

    /** The checkout holds no subtree at the directory. */
    public static final class NoSuchSubtree extends Refused {

        private static final long serialVersionUID = 1L;

        private final String checkout;

        private final String directory;

        NoSuchSubtree(final Path checkout, final String directory) {
            super(
                    "no commit of "
                            + checkout
                            + " adds '"
                            + SourceInputs.shown(directory)
                            + "' with git subtree");
            this.checkout = checkout.toString();
            this.directory = directory;
        }

        /**
         * Returns the checkout.
         *
         * @return Its path.
         */
        public String checkout() {
            return checkout;
        }

        /**
         * Returns the directory.
         *
         * @return It, as the call gave it.
         */
        public String directory() {
            return directory;
        }
    }

    /** The address does not hold the subtree's commit, or could not be asked. */
    public static final class NotThatSource extends Refused {

        private static final long serialVersionUID = 1L;

        private final String address;

        NotThatSource(final String address, final String detail) {
            super(detail);
            this.address = address;
        }

        /**
         * Returns the address.
         *
         * @return It, as the call gave it.
         */
        public String address() {
            return address;
        }
    }

    /** What is given is none Porelo takes; the message says which and why. */
    public static final class NotTaken extends Refused {

        private static final long serialVersionUID = 1L;

        NotTaken(final String message) {
            super(message);
        }
    }

    /** The checkout holds work that is not committed. */
    public static final class NotClean extends Refused {

        private static final long serialVersionUID = 1L;

        private final String checkout;

        private final transient List<String> files;

        NotClean(final Path checkout, final List<String> files) {
            super(checkout + " holds changes that are not committed");
            this.checkout = checkout.toString();
            this.files = List.copyOf(files);
        }

        /**
         * Returns the checkout.
         *
         * @return Its path.
         */
        public String checkout() {
            return checkout;
        }

        /**
         * Returns the files.
         *
         * @return Their paths in the checkout.
         */
        public List<String> files() {
            return files;
        }
    }

    /**
     * The subtrees of a repository.
     *
     * @param subtrees Them, by directory.
     * @param submodules Its submodules' paths.
     * @param origin Its own address without a credential, or "".
     * @param branch The branch checked out, or "".
     */
    public record Listed(
            List<SubtreeRow> subtrees, List<String> submodules, String origin, String branch) {

        /** Constructor. */
        public Listed {
            subtrees = List.copyOf(subtrees);
            submodules = List.copyOf(submodules);
        }

        /**
         * Returns the contract's fields.
         *
         * @return Them.
         */
        public Map<String, Object> asMap() {
            return Map.of(
                    "subtrees",
                    subtrees.stream().map(SubtreeRow::asMap).toList(),
                    "submodules",
                    submodules,
                    "origin",
                    origin,
                    "branch",
                    branch);
        }
    }

    /** How far one directory's pull is. */
    public enum State {
        /** It began. */
        PULLING,
        /** The directory is at its source's commit now. */
        PULLED,
        /** It already was. */
        UNCHANGED,
        /** It was not pulled. */
        FAILED
    }

    /**
     * A change of one directory's pull.
     *
     * @param directory The directory.
     * @param state How far it is.
     * @param detail Why it failed, or {@code null}.
     * @param commit The checkout's new commit, when pulled.
     */
    public record Progress(
            String directory, State state, @Nullable String detail, @Nullable String commit) {

        /**
         * Returns the contract's fields.
         *
         * @return Them, without what is not known.
         */
        public Map<String, Object> asMap() {
            final Map<String, Object> map = new LinkedHashMap<>();
            map.put("directory", directory);
            map.put("state", state.name().toLowerCase(java.util.Locale.ROOT));
            SubtreeRow.put(map, "detail", detail);
            SubtreeRow.put(map, "commit", commit);
            return map;
        }
    }

    /** The repository a call means, with the project that named it. */
    private record Place(
            Path repository, boolean checkout, @Nullable Project project, String upstream) {}

    private final Parts parts;

    /**
     * Creates it for a machine.
     *
     * @param context The machine.
     */
    public Subtrees(final PoreloContext context) {
        this(Parts.of(context));
    }

    /** Creates it from what it takes from the machine. */
    public Subtrees(final Parts parts) {
        this.parts = parts;
    }

    /**
     * Lists the subtrees of a repository, and asks each known address whether its branch moved.
     * Nothing is written.
     *
     * @param place The repository.
     * @return Them.
     * @throws Refused When there is no such project or checkout.
     */
    public Listed list(final SubtreePlace place) throws Refused {
        final Place here = resolved(place);
        final SubtreeHistory history = parts.history().apply(here.repository());
        final SubtreeHistory.Reading reading = history.read("HEAD");
        return new Listed(
                moved(reading.subtrees().stream().map(found -> subtree(here, found)).toList()),
                reading.submodules(),
                here.checkout() ? history.origin() : here.upstream(),
                history.branch());
    }

    /**
     * Keeps where a subtree comes from, once the address holds the commit it was taken at.
     *
     * @param place The repository.
     * @param directory The subtree's directory.
     * @param address The address.
     * @param branch The branch it is pulled from, or {@code null} for the address's default one.
     * @param build Where its builds are read, or {@code null}.
     * @return The subtree as it now reads.
     * @throws Refused When something given is not taken; nothing is kept then.
     */
    public SubtreeRow keep(
            final SubtreePlace place,
            final String directory,
            final String address,
            final @Nullable String branch,
            final SubtreeSources.@Nullable Build build)
            throws Refused {
        try {
            SourceInputs.prefix(directory);
            SourceInputs.address(address, true);
            if (branch != null) {
                SourceInputs.branch(branch);
            }
        } catch (final SourceInputs.NotAllowed ex) {
            throw new NotTaken(String.valueOf(ex.getMessage()));
        }
        final Place here = resolved(place);
        final SubtreeHistory.Found found = found(here, directory);
        if (build != null) {
            final String refused = parts.build().apply(address, build);
            if (refused != null) {
                throw new NotTaken(refused);
            }
        }
        final String from;
        final SourceRemote.Holding holding;
        try {
            from = branch == null ? defaultBranch(address) : branch;
            holding = parts.holding().holds(address, from, found.split());
        } catch (final CredentialException | GateException | CommandException ex) {
            throw new NotThatSource(address, notAsked(ex));
        }
        switch (holding) {
            case UNASKED ->
                    throw new NotThatSource(
                            address, "it could not be asked: " + whyUnread(address, from));
            case LACKS ->
                    throw new NotThatSource(
                            address,
                            "its branch '"
                                    + SourceInputs.shown(from)
                                    + "' does not hold the commit "
                                    + found.split()
                                    + " that '"
                                    + SourceInputs.shown(directory)
                                    + "' was taken at");
            case HOLDS ->
                    parts.sources()
                            .keep(
                                    here.repository(),
                                    new SubtreeSources.Kept(
                                            directory, address, from, false, build));
        }
        return moved(List.of(subtree(here, found))).getFirst();
    }

    /**
     * Forgets where a subtree comes from.
     *
     * @param place The repository.
     * @param directory The subtree's directory, which the checkout need not hold any more.
     * @return Whether something was kept.
     * @throws Refused When there is no such project or checkout.
     */
    public boolean forget(final SubtreePlace place, final String directory) throws Refused {
        return parts.sources().forget(resolved(place).repository(), directory);
    }

    /**
     * Brings directories up to their sources' branches, one after the other.
     *
     * @param place The checkout.
     * @param directories The subtrees' directories.
     * @param told Told of each change of a directory's state.
     * @return How each directory ended, in the order asked.
     * @throws Refused When there is no such checkout or subtree, or the checkout holds work that is
     *     not committed; nothing is pulled then.
     * @throws IOException When another pull cannot be held off.
     */
    public List<Progress> pull(
            final SubtreePlace place, final List<String> directories, final Consumer<Progress> told)
            throws Refused, IOException {
        final Place here = resolved(place);
        if (!here.checkout()) {
            throw new NoSuchCheckout(
                    here.repository(),
                    "Porelo has only its mirror of this repository, and a pull changes a checkout,"
                            + " never a mirror: run it in your checkout");
        }
        final LinkedHashSet<String> asked = new LinkedHashSet<>(directories);
        final SubtreeHistory.Reading reading =
                parts.history().apply(here.repository()).read("HEAD");
        for (final String directory : asked) {
            found(here, reading, directory);
        }
        final SubtreePull pull = parts.pulling().apply(here.repository());
        final List<Progress> ended = new ArrayList<>();
        final List<String> changes =
                parts.sources()
                        .alone(
                                () -> {
                                    final List<String> changed = pull.changes();
                                    if (changed.isEmpty()) {
                                        for (final String directory : asked) {
                                            told.accept(
                                                    new Progress(
                                                            directory, State.PULLING, null, null));
                                            final Progress end = pulled(here, pull, directory);
                                            ended.add(end);
                                            told.accept(end);
                                        }
                                    }
                                    return changed;
                                });
        if (!changes.isEmpty()) {
            throw new NotClean(here.repository(), changes);
        }
        return List.copyOf(ended);
    }

    private Progress pulled(final Place here, final SubtreePull pull, final String directory) {
        final SubtreeSources.Kept kept = parts.sources().kept(here.repository(), directory);
        if (kept == null) {
            return failed(
                    directory,
                    "no address is confirmed for it: porelo task subtree-source keep '"
                            + SourceInputs.shown(directory)
                            + "' --address <address>");
        }
        final SubtreePull.Result result;
        try {
            result = pull.pull(directory, kept.address(), kept.branch());
        } catch (final CredentialException | GateException | CommandException ex) {
            return failed(directory, notAsked(ex));
        }
        final SourceRemote.Reply unread = result.unread();
        return switch (result.state()) {
            case PULLED -> new Progress(directory, State.PULLED, null, result.commit());
            case UNCHANGED -> new Progress(directory, State.UNCHANGED, null, null);
            case FAILED ->
                    failed(
                            directory,
                            unread == null ? result.detail() : why(kept.address(), unread));
        };
    }

    private static Progress failed(final String directory, final String detail) {
        return new Progress(directory, State.FAILED, detail, null);
    }

    private Place resolved(final SubtreePlace place) throws Refused {
        final Path checkout = place.checkout();
        if (checkout != null) {
            final Path top = parts.topLevel().apply(checkout);
            if (top == null) {
                throw new NoSuchCheckout(checkout, checkout + " is in no git checkout");
            }
            return new Place(top, true, null, "");
        }
        final String name = String.valueOf(place.project());
        final Project project;
        try {
            project = parts.project().apply(name);
        } catch (final ProjectException ex) {
            throw new NoSuchProject(name, "there is no project '" + SourceInputs.shown(name) + "'");
        }
        final Repository repository =
                project.allRepositories().stream()
                        .filter(each -> each.name().equals(place.repository()))
                        .findFirst()
                        .orElse(null);
        if (repository == null) {
            throw new NoSuchProject(
                    name,
                    "project '"
                            + SourceInputs.shown(name)
                            + "' has no repository '"
                            + SourceInputs.shown(String.valueOf(place.repository()))
                            + "'");
        }
        final Path lies = parts.place().apply(project, repository);
        final Path top = parts.topLevel().apply(lies);
        if (top == null && !Files.isDirectory(lies.resolve("objects"))) {
            throw new NoSuchCheckout(lies, "there is no repository at " + lies + " yet");
        }
        return new Place(
                top == null ? lies : top,
                top != null,
                project,
                repository.upstream() == null
                        ? ""
                        : RepositoryAddress.withoutCredential(repository.upstream()));
    }

    private SubtreeHistory.Found found(final Place here, final String directory)
            throws NoSuchSubtree {
        return found(here, parts.history().apply(here.repository()).read("HEAD"), directory);
    }

    private static SubtreeHistory.Found found(
            final Place here, final SubtreeHistory.Reading reading, final String directory)
            throws NoSuchSubtree {
        for (final SubtreeHistory.Found each : reading.subtrees()) {
            if (each.directory().equals(directory)) {
                return each;
            }
        }
        throw new NoSuchSubtree(here.repository(), directory);
    }

    /** One subtree with its address: the one kept, else the one a remote or the project names. */
    private SubtreeRow subtree(final Place here, final SubtreeHistory.Found found) {
        final SubtreeSources.Kept kept = parts.sources().kept(here.repository(), found.directory());
        if (kept != null) {
            return subtree(
                    found,
                    kept.address(),
                    kept.made() ? "made" : "kept",
                    null,
                    kept.branch(),
                    kept.build());
        }
        final List<SubtreeHistory.Remote> remotes = found.remotes();
        if (!remotes.isEmpty()) {
            final SubtreeHistory.Remote first = remotes.getFirst();
            // Remotes that disagree suggest none: which one is right is the person's to say.
            return remotes.stream()
                            .allMatch(
                                    each ->
                                            RepositoryAddress.sameUpstream(
                                                    each.address(), first.address()))
                    ? subtree(found, first.address(), "remote", first.name(), first.branch(), null)
                    : subtree(found, null, null, null, null, null);
        }
        final String named = named(here.project(), found.directory());
        return subtree(found, named, named == null ? null : "project", null, null, null);
    }

    private static SubtreeRow subtree(
            final SubtreeHistory.Found found,
            final @Nullable String address,
            final @Nullable String from,
            final @Nullable String remote,
            final @Nullable String branch,
            final SubtreeSources.@Nullable Build build) {
        return new SubtreeRow(
                found.directory(),
                address,
                from,
                remote,
                branch,
                found.split(),
                found.squashed(),
                null,
                null,
                build);
    }

    /** The address of the project's repository that has the directory's name. */
    private static @Nullable String named(final @Nullable Project project, final String directory) {
        if (project == null) {
            return null;
        }
        final String name = directory.substring(directory.lastIndexOf('/') + 1);
        return project.repositories().stream()
                .filter(each -> each.name().equals(name))
                .map(Repository::upstream)
                .filter(java.util.Objects::nonNull)
                .map(RepositoryAddress::withoutCredential)
                .findFirst()
                .orElse(null);
    }

    /** Asks every known address at once, so that the slowest alone is waited for. */
    private List<SubtreeRow> moved(final List<SubtreeRow> subtrees) {
        final List<Future<SubtreeRow>> asked = new ArrayList<>();
        try (ExecutorService threads = Executors.newFixedThreadPool(AT_ONCE)) {
            subtrees.forEach(each -> asked.add(threads.submit(() -> moved(each))));
        }
        final List<SubtreeRow> answered = new ArrayList<>();
        for (int i = 0; i < subtrees.size(); i++) {
            try {
                answered.add(asked.get(i).get());
            } catch (final InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new GateException("asking the subtrees' addresses was interrupted", ex);
            } catch (final ExecutionException ex) {
                answered.add(subtrees.get(i).asked(null, notAsked(ex.getCause())));
            }
        }
        return answered;
    }

    private SubtreeRow moved(final SubtreeRow subtree) {
        final String address = subtree.address();
        if (address == null) {
            return subtree.asked(null, "no address is known for it");
        }
        if (!"kept".equals(subtree.addressFrom()) && !"made".equals(subtree.addressFrom())) {
            // Asking would lend the person's credential to an address only the history names.
            return subtree.asked(null, "its address is suggested and not confirmed, so not asked");
        }
        try {
            SourceInputs.address(address, true);
        } catch (final SourceInputs.NotAllowed ex) {
            return subtree.asked(null, String.valueOf(ex.getMessage()));
        }
        final SourceRemote.Branches branches =
                parts.asking()
                        .branches(
                                address,
                                subtree.branch() == null ? List.of() : List.of(subtree.branch()));
        if (!branches.reply().answered()) {
            return subtree.asked(null, why(address, branches.reply()));
        }
        final String branch =
                subtree.branch() == null ? branches.defaultBranch() : subtree.branch();
        final String tip = branch == null ? null : branches.commits().get(branch);
        if (tip == null) {
            return subtree.asked(
                    null,
                    branch == null
                            ? "its address names no default branch"
                            : "its address has no branch '" + SourceInputs.shown(branch) + "'");
        }
        return subtree.asked(!tip.equals(subtree.split()), null);
    }

    private String defaultBranch(final String address) throws NotThatSource {
        final SourceRemote.Branches branches = parts.asking().branches(address, List.of());
        if (!branches.reply().answered()) {
            throw new NotThatSource(
                    address, "it could not be asked: " + why(address, branches.reply()));
        }
        if (branches.defaultBranch() == null) {
            throw new NotThatSource(address, "it names no default branch: name one with it");
        }
        return branches.defaultBranch();
    }

    /** Asks again for the cause alone, which the question about a commit does not answer. */
    private String whyUnread(final String address, final String branch) {
        final SourceRemote.Reply reply = parts.asking().branches(address, List.of(branch)).reply();
        return reply.answered() ? "its history could not be read" : why(address, reply);
    }

    /** Why an address could not be read, never in the other side's words. */
    private String why(final String address, final SourceRemote.Reply reply) {
        if (reply.late()) {
            return "its address did not answer in time";
        }
        return SourceInputs.isLocal(address)
                ? "there is no repository this account can read at its path"
                : parts.said().apply(address, reply.said());
    }

    /** What stopped a question, by its kind alone: a lease's or git's words can hold anything. */
    private static String notAsked(final @Nullable Throwable ex) {
        return "it could not be asked ("
                + (ex instanceof CredentialRefusal refusal
                        ? refusal.outcome()
                        : ex == null ? "no reason" : ex.getClass().getSimpleName())
                + ")";
    }

    /** Says why a build source is not taken; no secret is read for it. */
    private static @Nullable String refused(
            final PoreloContext context,
            final String repository,
            final SubtreeSources.Build build) {
        final String api = build.api() == null ? "" : build.api();
        // First: what is refused later is quoted, and a credential must not be.
        if (!secure(build.address()) || !(api.isEmpty() || secure(api))) {
            return "a build source is read at https addresses without a credential in them";
        }
        try {
            final Builds builds =
                    new Builds(
                            build.adapter(),
                            build.address(),
                            api,
                            build.logs() == null ? Builds.FAILURE : build.logs(),
                            build.credential());
            if (!ForgeAdapters.of(context).installed(build.adapter())) {
                return "no adapter '"
                        + build.adapter()
                        + "' is installed here; 'porelo forge list' shows those that are";
            }
            final String elsewhere =
                    ForgeFactsView.reused(context)
                            .apiElsewhere(build.address(), api, build.adapter());
            if (elsewhere != null) {
                return elsewhere;
            }
            if (build.credential() != null) {
                BuildsNeed.credential(new NeedCredentials(context), builds, repository);
            }
            return null;
        } catch (final ProjectException | CredentialException ex) {
            return String.valueOf(ex.getMessage());
        }
    }

    private static boolean secure(final String address) {
        try {
            final java.net.URI uri = java.net.URI.create(address);
            return "https".equals(uri.getScheme())
                    && uri.getHost() != null
                    && uri.getRawUserInfo() == null;
        } catch (final IllegalArgumentException ex) {
            return false;
        }
    }
}
