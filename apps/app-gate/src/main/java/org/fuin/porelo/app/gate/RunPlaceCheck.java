package org.fuin.porelo.app.gate;

import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;
import org.fuin.porelo.app.account.DefaultProject;
import org.fuin.porelo.app.account.ForgeAdapters;
import org.fuin.porelo.app.account.GitCredentialNames;
import org.fuin.porelo.app.account.NeedCredentials;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.app.model.GoesOnIn;
import org.fuin.porelo.app.model.OnlineStart;
import org.fuin.porelo.app.model.RunPlace;
import org.fuin.porelo.app.model.StartParts;
import org.fuin.porelo.app.model.StartRules;
import org.fuin.porelo.app.model.WorkTarget;
import org.fuin.porelo.build.api.ReviewAddress;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.ProjectException;
import org.fuin.porelo.core.project.Repository;
import org.fuin.porelo.core.project.ToolRelease;
import org.fuin.porelo.core.project.ToolReleases;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.fuin.porelo.gate.review.ForgeInstance;
import org.fuin.porelo.gate.review.PlaceUnreadable;
import org.fuin.porelo.gate.review.PullRequestRef;
import org.fuin.porelo.gate.review.ReviewNeed;
import org.fuin.porelo.gate.review.Right;
import org.fuin.porelo.gate.review.TaskParts;
import org.jspecify.annotations.Nullable;

/**
 * Checks the parts and place a start names against the task it starts, before anything is made.
 *
 * <p>One check for the daemon's Start and CanStart and for {@code porelo task start}, so each
 * refuses the same starts by the same names.
 */
public final class RunPlaceCheck {

    /** The name a parameter of the wrong shape is refused by. */
    public static final String INVALID_PARAMETER = "InvalidParameter";

    private final PoreloContext context;

    private final Forges forges;

    private final OwnPullRequests own;

    private final PullRequestStarts starts;

    /**
     * Constructor with this machine's way to an author's own pull request.
     *
     * @param context The machine.
     * @param forges Its forges, adapters and vault, for a pull request's place.
     * @param starts Told of a start at a pull request once its checks passed.
     */
    public RunPlaceCheck(
            final PoreloContext context, final Forges forges, final PullRequestStarts starts) {
        this(context, forges, OwnPullRequests.of(context), starts);
    }

    /**
     * Constructor.
     *
     * @param context The machine.
     * @param forges Its forges, adapters and vault, for a pull request's place.
     * @param own Finds an author's own pull request, open from its branch.
     * @param starts Told of a start at a pull request once its checks passed.
     */
    public RunPlaceCheck(
            final PoreloContext context,
            final Forges forges,
            final OwnPullRequests own,
            final PullRequestStarts starts) {
        this(context, forges, own, starts, PullRequestToGoOnIn.of(context)::changes);
    }

    /** As the constructor above, with who reads where a pull request comes from. */
    RunPlaceCheck(
            final PoreloContext context,
            final Forges forges,
            final OwnPullRequests own,
            final PullRequestStarts starts,
            final ChangesReader changes) {
        this.changes = Objects.requireNonNull(changes, "changes");
        this.context = Objects.requireNonNull(context, "context");
        this.forges = Objects.requireNonNull(forges, "forges");
        this.own = Objects.requireNonNull(own, "own");
        this.starts = Objects.requireNonNull(starts, "starts");
    }

    /**
     * Returns the check every start asks: this machine's forges, and the run's start told of a
     * start at a pull request.
     *
     * @param context The machine.
     * @return The check.
     */
    public static RunPlaceCheck of(final PoreloContext context) {
        return new RunPlaceCheck(
                context, Forges.of(context), OwnPullRequests.of(context), PullRequestStarts.NONE);
    }

    private final ChangesReader changes;

    /** Reads the pull request a new task may change code at. */
    @FunctionalInterface
    interface ChangesReader {

        /**
         * Reads it.
         *
         * @param project The project, in the class the start chose.
         * @param repository The repository.
         * @param ref The pull request.
         * @param instance Its forge.
         * @return Where its branch is, and for an online task what its commits go onto.
         * @throws GoesOnIn.Refused When an online task's commits cannot go to its branch.
         */
        StartParts.Changes read(
                Project project, Repository repository, PullRequestRef ref, ForgeInstance instance)
                throws GoesOnIn.Refused;
    }

    /** Where a start names its task's run. */
    public sealed interface Place {

        /**
         * A gate push.
         *
         * @param repository Its repository by key or full name, or {@code null} for the task's own.
         * @param name The push's name.
         * @param commit The full commit the push's head must still be, or {@code null} for whatever
         *     it is: a start that tries reviewed work names the commit that was reviewed.
         */
        record GatePush(@Nullable String repository, String name, @Nullable String commit)
                implements Place {

            /** Constructor. */
            public GatePush {
                Objects.requireNonNull(name, "name");
            }

            /**
             * Tells whether a commit is named whole, as a pin compares it: 40 or 64 lower-case hex
             * digits, never an abbreviation another commit could share.
             *
             * @param commit The commit as given.
             * @return Whether it is a full object name.
             */
            public static boolean fullCommit(final String commit) {
                return commit.matches("[0-9a-f]{40}|[0-9a-f]{64}");
            }

            /**
             * A push named without a commit.
             *
             * @param repository Its repository, or {@code null} for the task's own.
             * @param name The push's name.
             */
            public GatePush(final @Nullable String repository, final String name) {
                this(repository, name, null);
            }
        }

        /**
         * A pull request.
         *
         * @param url Its address, as given.
         */
        record PullRequest(String url) implements Place {

            /** Constructor. */
            public PullRequest {
                Objects.requireNonNull(url, "url");
            }
        }

        /** The pull request that comes from the task's own branch. */
        record OwnPullRequest() implements Place {}
    }

    /**
     * A start refused, by the name its contract gives the refusal.
     *
     * @param error The refusal's name, such as {@code UnknownForge}.
     * @param fields Its fields, as the contract names them.
     * @param typed Whether what was asked has the wrong shape, rather than being unavailable here.
     * @param said What a person is told.
     */
    public record Refusal(String error, Map<String, Object> fields, boolean typed, String said) {

        /** Constructor. */
        public Refusal {
            Objects.requireNonNull(error, "error");
            fields = Map.copyOf(fields);
            Objects.requireNonNull(said, "said");
        }

        /**
         * A parameter of the wrong shape.
         *
         * @param parameter The parameter's name.
         * @param said What a person is told.
         * @return The refusal.
         */
        public static Refusal invalid(final String parameter, final String said) {
            return new Refusal(INVALID_PARAMETER, Map.of("parameter", parameter), true, said);
        }

        /**
         * A refusal of the task's contract for what is not available here.
         *
         * @param name The refusal's own name, such as {@code NoSuchPullRequest}.
         * @param fields Its fields.
         * @param said What a person is told.
         * @return The refusal.
         */
        public static Refusal unavailable(
                final String name, final Map<String, Object> fields, final String said) {
            return new Refusal(name, fields, false, said);
        }
    }

    /** Thrown with the refusal of a start. */
    public static final class Refused extends RuntimeException {

        private static final long serialVersionUID = 1L;

        /** Not serialized: a refusal is answered where it is thrown. */
        private final transient Refusal refusal;

        /**
         * Constructor.
         *
         * @param refusal The refusal.
         */
        public Refused(final Refusal refusal) {
            super(refusal.said(), null, false, false);
            this.refusal = refusal;
        }

        /**
         * Returns the refusal.
         *
         * @return It.
         */
        public Refusal refusal() {
            return refusal;
        }
    }

    /**
     * What a start at a pull request asks of this machine before anything is made: the forge its
     * host names, whether that forge's adapter is installed, and whether the vault holds its token.
     *
     * <p>A stand-in answers fixed forges, adapters and entries.
     */
    public interface Forges {

        /**
         * Finds the forge instance a pull request's host names.
         *
         * @param url The pull request's address.
         * @return The instance, or empty when this machine knows no forge of that host.
         * @throws PlaceUnreadable When the review instance cannot be resolved.
         */
        Optional<ForgeInstance> of(
                URI url, org.fuin.porelo.core.project.@Nullable ServiceInstance named)
                throws PlaceUnreadable;

        /**
         * Whether a forge adapter of that name is installed.
         *
         * @param adapter Its name.
         * @return True when it is.
         */
        boolean installed(String adapter);

        /**
         * Whether the vault holds an entry, asked of its names alone.
         *
         * @param need The complete review need and project credential choice.
         * @return Whether it holds it, or empty when the vault cannot tell, being shut.
         */
        Optional<Boolean> holds(ReviewNeed need) throws PlaceUnreadable;

        /**
         * Returns this machine's forges, adapters and vault.
         *
         * @param context The machine.
         * @return Them.
         */
        static Forges of(final PoreloContext context) {
            final ForgeAdapters adapters = ForgeAdapters.of(context);
            return new Forges() {
                @Override
                public Optional<ForgeInstance> of(
                        final URI url,
                        final org.fuin.porelo.core.project.@Nullable ServiceInstance named)
                        throws PlaceUnreadable {
                    return Optional.of(PullRequestPlaces.instance(context, url, named));
                }

                @Override
                public boolean installed(final String adapter) {
                    return adapters.installed(adapter);
                }

                @Override
                public Optional<Boolean> holds(final ReviewNeed need) throws PlaceUnreadable {
                    // Whether a credential answers the need is in the records, read with the
                    // vault shut: none or two are refused by name before the vault is blamed.
                    MachineTaskRights.answered(context, need);
                    return context.opener().isEmpty() && context.vault().exists()
                            ? Optional.empty()
                            : Optional.of(MachineTaskRights.lend(context, need) != null);
                }
            };
        }
    }

    /**
     * Told of a start at a pull request once every check here passed, before the task is made: the
     * run's start, which pins and reads the pull request, is plugged in here.
     */
    @FunctionalInterface
    public interface PullRequestStarts {

        /** Told nothing: no run's start is plugged in yet. */
        PullRequestStarts NONE = (project, task, place, ref, instance) -> {};

        /**
         * Hears of a start at a pull request.
         *
         * @param task The task's name within the project.
         * @param place Its recorded parts and place.
         * @param ref The pull request.
         * @throws Refused When the start refuses it, such as {@code NoSuchPullRequest}.
         */
        void checked(
                Project project,
                String task,
                RunPlace place,
                PullRequestRef ref,
                ForgeInstance instance);
    }

    /**
     * Returns the parts and place a start names, checked against the task it starts.
     *
     * <p>The place alone decides between the task's own work and another task's: a pull request is
     * the task's own exactly when it is the one open from the task's own branch at its forge, and
     * every other pull request is another task's work, whatever the caller says; for a task with a
     * gate, a gate push other than its own is another task's work too, taken only where it waits at
     * the gate of the task's own project. Porelo's own start rules are held against the parts that
     * follow, before the forge of the place is asked and before anything is made.
     *
     * <p>Every refusal stands whether the task runs or not: a task that stops before its launch
     * looks would otherwise start with parts or at a place it was refused.
     *
     * @param projectFile The start's project file.
     * @param task The task's name within the project.
     * @param repository The task's repository, or {@code null} when the start names none.
     * @param asked What the start names of the parts, and its choice of workspace.
     * @param addedCredentials Whether the start names credentials beyond the project's.
     * @param clearance What the start asks to happen with a blocked connection, or {@code null}.
     * @param place The place, or {@code null}.
     * @param branch The task's branch at the forge as its start settles it, or {@code null} when
     *     the start refuses it; asked only at a pull request.
     * @param recorded The parts an existing task of that name recorded, or {@code null} for a new
     *     task; asked only at another task's work for a start that names no rights.
     * @return The parts and place.
     * @throws Refused As {@code InvalidParameter}, {@code StartRuleBroken}, {@code
     *     PlaceUnreadable}, {@code UnknownForge}, {@code NoPullRequest} or {@code NotTheTasksPush};
     *     another task's push read in another project as {@code PlaceUnreadable} ({@code
     *     NotInProject}), and a name nothing waits under as {@code PlaceUnreadable} ({@code
     *     NoSuchPush}).
     */
    public StartParts taken(
            final Path projectFile,
            final String task,
            final @Nullable String repository,
            final TaskParts.Asked asked,
            final boolean addedCredentials,
            final @Nullable String clearance,
            final @Nullable Place place,
            final Supplier<@Nullable String> branch,
            final Supplier<@Nullable TaskParts> recorded) {
        // Before the parts, the place and what the launch looks for, so none of them hides it.
        final Map<String, ToolRelease> released = released(projectFile, asked.grants());
        final boolean gated = asked.gated();
        if (place instanceof Place.PullRequest(String url)) {
            final PullRequestRef ref = pullRequest(url, gated);
            // Of the task's own project, before any token is lent for it or anything is fetched.
            final Project project = readProject(projectFile);
            ofTheProject(project, repository, ref);
            final boolean anothers =
                    neverItsOwn(project, recorded)
                            || !ownPullRequestIs(project, repository, ref, branch, recorded);
            final TaskParts parts =
                    anothers
                            ? anothersWork(asked, recorded)
                            : granted(asked, asked.atOwnWork(), released);
            final RunPlace at = RunPlace.atPullRequest(parts, task, url);
            final boolean takesChanges =
                    StartRules.takesChanges(project.name(), at)
                            && (recorded.get() != null || fromCheckout(project, repository));
            keeps(parts, addedCredentials, clearance, takesChanges);
            final ForgeInstance instance = forge(ref.url(), ref.forge(), project.reviews());
            // A task that is there keeps what its own start settled.
            final StartParts.@Nullable Changes changed =
                    takesChanges && anothers && parts.holds(Right.PUSH) && recorded.get() == null
                            ? changesAt(project, repository, ref, instance)
                            : null;
            starts.checked(project, task, at, ref, instance);
            return new StartParts(asked, parts, at, null, changed);
        }
        if (gated
                && place instanceof Place.GatePush(String given, String name, String pin)
                && pushName(name)) {
            final @Nullable StartParts anothers =
                    atAnothersPush(
                            projectFile,
                            task,
                            repository,
                            asked,
                            given,
                            name,
                            pin,
                            recorded,
                            parts -> keeps(parts, addedCredentials, clearance, false));
            if (anothers != null) {
                return anothers;
            }
            if (pin != null) {
                throw new Refused(
                        Refusal.invalid(
                                "place",
                                "a commit is named only for another task's waiting push, not for"
                                        + " the task's own"));
            }
        }
        final TaskParts parts =
                granted(asked, gated ? asked.atOwnWork() : asked.withoutGate(), released);
        keeps(parts, addedCredentials, clearance, false);
        if (place == null) {
            return new StartParts(asked, parts, null);
        }
        if (place instanceof Place.OwnPullRequest) {
            return new StartParts(
                    asked,
                    parts,
                    ownPullRequest(projectFile, task, repository, gated, parts, branch));
        }
        if (place instanceof Place.GatePush(String ignored, String name, String unused)
                && !pushName(name)) {
            throw new Refused(Refusal.invalid("place", "'" + name + "' is no gate push's name"));
        }
        final Project project;
        final RunPlace own;
        try {
            project = context.projectReader().read(projectFile);
            own = new RunPlace(parts, RunPlace.otherThanOwn(project.name(), repository), task);
        } catch (RuntimeException ex) {
            // A project, a name or a repository that does not read is refused by the launch, in its
            // own words, before anything is made.
            return new StartParts(asked, parts, null);
        }
        final Refusal refused = refusal(project, own, place, gated);
        if (refused != null) {
            throw new Refused(refused);
        }
        return new StartParts(asked, parts, gated ? own : null);
    }

    /** A start that names no grant takes everything the file releases now, recorded as taken. */
    private static TaskParts granted(
            final TaskParts.Asked asked,
            final TaskParts parts,
            final Map<String, ToolRelease> released) {
        return asked.grants() == null ? parts.granted(released) : parts;
    }

    /**
     * Returns what the project's file releases of each service and outside MCP server, once every
     * grant the start names is found within it.
     */
    private static Map<String, ToolRelease> released(
            final Path projectFile, final @Nullable Map<String, ToolRelease> named) {
        final ToolReleases released;
        try {
            released = ProjectReader.releases(projectFile);
        } catch (RuntimeException ex) {
            // A file that does not read is refused by the launch, in its own words. A named grant
            // is refused here, since nothing says whether the file lists its service.
            if (named == null || named.isEmpty()) {
                return Map.of();
            }
            throw new Refused(
                    Refusal.invalid(
                            "toolGrants",
                            "the project file cannot be read, so nothing says what it releases"));
        }
        return within(released, named == null ? Map.of() : named);
    }

    private static Map<String, ToolRelease> within(
            final ToolReleases released, final Map<String, ToolRelease> named) {
        named.forEach(
                (service, grant) -> {
                    if (!released.names().contains(service)) {
                        throw new Refused(broken(new TaskParts.Broken("serverNotListed", service)));
                    }
                    released.releases()
                            .getOrDefault(service, ToolRelease.NOTHING)
                            .beyond(grant)
                            .ifPresent(
                                    entry -> {
                                        throw new Refused(
                                                broken(
                                                        new TaskParts.Broken(
                                                                "toolNotReleased",
                                                                service + " " + entry)));
                                    });
                });
        return released.releases();
    }

    /**
     * The parts of a start at another task's work: a start that names no rights there has no
     * default, but a task brought back that recorded another task's work keeps its parts.
     */
    private static TaskParts anothersWork(
            final TaskParts.Asked asked, final Supplier<@Nullable TaskParts> recorded) {
        final Optional<TaskParts.Broken> unnamed = asked.namesNoRights();
        if (unnamed.isEmpty()) {
            return asked.atAnothersWork();
        }
        final @Nullable TaskParts kept = recorded.get();
        if (kept != null && kept.readsAnothersWork() && !asked.changes(kept)) {
            return kept;
        }
        throw new Refused(broken(unnamed.get()));
    }

    /** Whether the task works for a checkout here, which is what may take changes to another's. */
    private boolean fromCheckout(final Project project, final @Nullable String repository) {
        final Repository chosen = GateSupport.repository(project, repository);
        return OnlineStart.checkout(context, project, chosen) != null
                || WorkTarget.intoCheckout(context, project, chosen);
    }

    private StartParts.Changes changesAt(
            final Project project,
            final @Nullable String repository,
            final PullRequestRef ref,
            final ForgeInstance instance) {
        try {
            return changes.read(
                    project, GateSupport.repository(project, repository), ref, instance);
        } catch (GoesOnIn.Refused ex) {
            final String said = String.valueOf(ex.getMessage());
            throw new Refused(
                    ex.moved()
                            ? unreadable(PlaceUnreadable.Reason.UNREACHABLE, said)
                            : broken(
                                    new TaskParts.Broken(
                                            "foreignWorkLeadsOut",
                                            Right.PUSH.word() + ": " + said)));
        }
    }

    /** Refuses parts that break one of Porelo's own start rules. */
    private static void keeps(
            final TaskParts parts,
            final boolean addedCredentials,
            final @Nullable String clearance,
            final boolean changesTaken) {
        StartRules.broken(parts, addedCredentials, clearance, changesTaken)
                .ifPresent(
                        rule -> {
                            throw new Refused(broken(rule));
                        });
    }

    /**
     * Returns the refusal of a start that breaks one of Porelo's own rules, said as {@code <rule>
     * (<detail>)}.
     *
     * @param broken The rule and the part that breaks it.
     * @return The refusal, of what was asked rather than of what is unavailable here.
     */
    public static Refusal broken(final TaskParts.Broken broken) {
        final Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("rule", broken.rule());
        fields.put("detail", broken.detail());
        return new Refusal(
                "StartRuleBroken", fields, true, broken.rule() + " (" + broken.detail() + ")");
    }

    /**
     * Whether a pull request is the task's own work, decided from what can be shown and never from
     * a lookup that failed: it is when it is the one open from the task's own branch at its forge.
     * It is another task's when that lookup names another pull request, when the task is new and so
     * has no work of its own, when the task recorded another task's work, or when the pull request
     * is at another repository than the task's. A task that recorded its own work, whose branch has
     * no pull request open, is refused: which it is cannot be told. So is a start whose project
     * file does not read or whose branch cannot be settled, as {@code PlaceUnreadable}.
     */
    private boolean ownPullRequestIs(
            final Project project,
            final @Nullable String repository,
            final PullRequestRef ref,
            final Supplier<@Nullable String> branch,
            final Supplier<@Nullable TaskParts> recorded) {
        final @Nullable String upstream;
        try {
            upstream = upstream(project, repository);
        } catch (RuntimeException ex) {
            // Never taken as its own work, whose defaults hold the project's services and push.
            throw new Refused(
                    unreadable(
                            PlaceUnreadable.Reason.NOT_IN_PROJECT,
                            "the project file or the task's repository does not read, so whether "
                                    + ref.url()
                                    + " is this task's own work cannot be told"));
        }
        if (upstream == null || !within(project, upstream, ref)) {
            return false;
        }
        final @Nullable String name = branch.get();
        if (name == null) {
            // Never taken as its own work without the branch it would be told by.
            throw new Refused(
                    unreadable(
                            PlaceUnreadable.Reason.NOT_IN_PROJECT,
                            "the task's branch cannot be settled, so whether "
                                    + ref.url()
                                    + " is this task's own work cannot be told"));
        }
        try {
            return openFrom(upstream, name, project.reviews())
                    .url()
                    .normalize()
                    .equals(ref.url().normalize());
        } catch (Refused refused) {
            if (!"NoPullRequest".equals(refused.refusal().error())) {
                throw refused;
            }
            final @Nullable TaskParts kept = recorded.get();
            if (kept == null || kept.readsAnothersWork()) {
                return false;
            }
            throw new Refused(
                    noPullRequest(
                            name,
                            "no pull request is open from "
                                    + name
                                    + ", so whether "
                                    + ref.url()
                                    + " is this task's own work cannot be told"));
        }
    }

    /**
     * Refuses a pull request at no repository of the task's project, before any token is lent for
     * it.
     */
    private Project readProject(final Path file) {
        try {
            return context.projectReader().read(file);
        } catch (RuntimeException ex) {
            throw new Refused(
                    unreadable(
                            PlaceUnreadable.Reason.NOT_IN_PROJECT,
                            "the project file cannot be read"));
        }
    }

    /**
     * Whether a pull request is another's work to a start whatever its branch says: to a new task
     * in {@code default}, whose code nobody checked, the person's own pull request included.
     */
    private static boolean neverItsOwn(
            final Project project, final Supplier<@Nullable TaskParts> recorded) {
        if (!DefaultProject.is(project.name())) {
            return false;
        }
        final @Nullable TaskParts kept = recorded.get();
        return kept == null || kept.readsAnothersWork();
    }

    private void ofTheProject(
            final Project project, final @Nullable String repository, final PullRequestRef ref) {
        if (DefaultProject.is(project.name())) {
            // The repository the start is for alone: the others there are nothing to do with it.
            final String central = central(project, repository);
            if (GitCredentialNames.hostOf(central) == null
                    || !within(web(central, project.reviews()).toString(), ref)) {
                throw new Refused(
                        unreadable(
                                PlaceUnreadable.Reason.NOT_IN_PROJECT,
                                "the pull request is not at " + central));
            }
            return;
        }
        final boolean named =
                within(project, project.upstream(), ref)
                        || project.allRepositories().stream()
                                .anyMatch(each -> within(project, each.upstream(), ref));
        if (!named) {
            throw new Refused(
                    unreadable(
                            PlaceUnreadable.Reason.NOT_IN_PROJECT,
                            "the pull request is at no repository of project " + project.name()));
        }
    }

    /**
     * Returns the forge's address of a repository of {@code default}: for one worked on in a
     * checkout, the central address its online tasks would pass work on to.
     */
    private String central(final Project project, final @Nullable String repository) {
        final DefaultProject.@Nullable Entry entry;
        final String central;
        try {
            final String name = GateSupport.repository(project, repository).name();
            entry =
                    new DefaultProject(context)
                            .usableEntries().stream()
                                    .filter(each -> each.name().equals(name))
                                    .findFirst()
                                    .orElse(null);
            central =
                    entry == null
                            ? ""
                            : entry.source() == DefaultProject.Source.CHECKOUT
                                    ? OnlineStart.central(
                                            context.runner(), Path.of(entry.checkout()))
                                    : entry.upstream();
        } catch (ProjectException ex) {
            throw new Refused(
                    unreadable(
                            PlaceUnreadable.Reason.NOT_IN_PROJECT,
                            String.valueOf(ex.getMessage())));
        }
        if (central.isEmpty()) {
            throw new Refused(
                    unreadable(
                            PlaceUnreadable.Reason.NOT_IN_PROJECT,
                            entry == null
                                    ? "the start names no repository the pull request could be at"
                                    : entry.checkout()
                                            + " has no origin and its porelo.yml names no central,"
                                            + " so no pull request is its"));
        }
        return central;
    }

    static boolean within(
            final Project project, final @Nullable String upstream, final PullRequestRef ref) {
        return upstream != null
                && within(
                        project.reviews() == null
                                ? upstream
                                : NeedCredentials.reviewAddress(upstream, project.reviews())
                                        .toString(),
                        ref);
    }

    /**
     * Whether a pull request is one of a repository's, as its upstream names it: at the same host,
     * its address under the repository's path.
     */
    static boolean within(final @Nullable String upstream, final PullRequestRef ref) {
        final @Nullable String host = GitCredentialNames.hostOf(upstream);
        if (upstream == null || host == null || !host.equalsIgnoreCase(ref.forge())) {
            return false;
        }
        final String trimmed = upstream.strip();
        // An https upstream names its port, which the pull request shares, and a pull request on
        // this machine's forge lies under a web upstream of its very scheme and port alone, since
        // ssh names no web port; any other pair keeps the host and path comparison below.
        final boolean secure = ReviewAddress.isSecure(trimmed);
        final boolean loopback = ReviewAddress.isLoopback(ref.url().toString());
        if (secure || loopback) {
            final URI web;
            try {
                web = new URI(trimmed).parseServerAuthority();
            } catch (URISyntaxException ex) {
                return false;
            }
            if (!ReviewAddress.isWeb(trimmed)
                    || !String.valueOf(web.getScheme()).equalsIgnoreCase(ref.url().getScheme())
                    || port(web) != port(ref.url())) {
                return false;
            }
        }
        final String path = path(trimmed);
        final String at = ref.url().normalize().getPath();
        return !path.isEmpty()
                && at != null
                && at.toLowerCase(java.util.Locale.ROOT)
                        .startsWith("/" + path.toLowerCase(java.util.Locale.ROOT) + "/");
    }

    /** The repository's path in its address, without slashes around it and without {@code .git}. */
    static String path(final String address) {
        final int scheme = address.indexOf("://");
        final String rest;
        if (scheme >= 0) {
            final String after = address.substring(scheme + "://".length());
            final int slash = after.indexOf('/');
            rest = slash < 0 ? "" : after.substring(slash);
        } else {
            rest = address.substring(address.indexOf(':') + 1);
        }
        String path = rest;
        while (path.startsWith("/")) {
            path = path.substring(1);
        }
        while (path.endsWith("/")) {
            path = path.substring(0, path.length() - 1);
        }
        if (path.endsWith(".git")) {
            path = path.substring(0, path.length() - ".git".length());
        }
        return path;
    }

    /** The port an address reaches: the one it names, else its scheme's default. */
    static int port(final URI address) {
        if (address.getPort() >= 0) {
            return address.getPort();
        }
        return switch (String.valueOf(address.getScheme()).toLowerCase(java.util.Locale.ROOT)) {
            case "https" -> 443;
            case "http" -> 80;
            case "ssh" -> 22;
            default -> -1;
        };
    }

    private @Nullable Refusal refusal(
            final Project project, final RunPlace own, final Place place, final boolean gated) {
        if (place instanceof Place.GatePush(String given, String name, String pin)) {
            final String named = named(project, own.repository(), given);
            // A task without a gate has no push of its own: every push it names is another's.
            if (!gated || !ownPush(own, named, name)) {
                return Refusal.unavailable(
                        "NotTheTasksPush",
                        Map.of("head", head(project, named, name)),
                        "the gate push '" + name + "' is not this task's own");
            }
        }
        return null;
    }

    /**
     * The parts and place of a start at another task's push, or {@code null} when the push named is
     * the task's own: another task's work, with no default rights, taken only where the push waits
     * at the gate of the task's own project, its parts held to Porelo's own rules first.
     */
    private @Nullable StartParts atAnothersPush(
            final Path projectFile,
            final String task,
            final @Nullable String repository,
            final TaskParts.Asked asked,
            final @Nullable String given,
            final String name,
            final @Nullable String pin,
            final Supplier<@Nullable TaskParts> recorded,
            final java.util.function.Consumer<TaskParts> rules) {
        final Project project;
        final @Nullable String ownRepository;
        try {
            project = context.projectReader().read(projectFile);
            ownRepository = RunPlace.otherThanOwn(project.name(), repository);
        } catch (RuntimeException ex) {
            if (name.equals(task)) {
                // Its own push, by its name: the launch refuses what does not read, in its words.
                return null;
            }
            // Another task's push is read only where its project is known to wait for it.
            throw new Refused(
                    unreadable(
                            PlaceUnreadable.Reason.NOT_IN_PROJECT,
                            "the project file or the task's repository does not read, so no"
                                    + " waiting push of it is known"));
        }
        final @Nullable String pushed = named(project, ownRepository, given);
        if (name.equals(task) && Objects.equals(pushed, ownRepository)) {
            return null;
        }
        final TaskParts parts = anothersWork(asked, recorded);
        // Porelo's own rules before the gate is asked what waits there.
        rules.accept(parts);
        return new StartParts(asked, parts, anothersPush(project, parts, pushed, name, pin), pin);
    }

    /** The repository a gate push names, by its key or its full name: null for the project's. */
    private static @Nullable String named(
            final Project project,
            final @Nullable String ownRepository,
            final @Nullable String given) {
        return given != null
                // By its key or its full name, as the task's own is read.
                ? RunPlace.otherThanOwn(project.name(), key(project, given))
                : ownRepository;
    }

    /** Whether a gate push is the task's own: its name and its repository. */
    private static boolean ownPush(
            final RunPlace own, final @Nullable String repository, final String name) {
        return name.equals(own.name()) && Objects.equals(repository, own.repository());
    }

    /**
     * Another task's push as a task's place, taken only where the push waits at the gate of the
     * task's own project: a repository of another project, or a name nothing waits under, is
     * refused before anything is made.
     */
    private RunPlace anothersPush(
            final Project project,
            final TaskParts parts,
            final @Nullable String repository,
            final String name,
            final @Nullable String pin) {
        if (!ofTheProject(project, repository)) {
            // The name given is not repeated: it is none of the project's.
            throw new Refused(
                    unreadable(
                            PlaceUnreadable.Reason.NOT_IN_PROJECT,
                            "the repository named is none of project "
                                    + project.name()
                                    + "'s; a task reads a waiting push of its own project only"));
        }
        final String head = RunPlace.waitingHead(context, project.name(), repository, name);
        if (head.isEmpty() || !recordedPusher(project, name)) {
            throw new Refused(
                    unreadable(
                            PlaceUnreadable.Reason.NO_SUCH_PUSH,
                            "nothing waits at the gate of project "
                                    + project.name()
                                    + " under '"
                                    + name
                                    + "'"));
        }
        // The reviewed commit, compared whole: what is tried is what was read, or nothing starts.
        if (pin != null && !pin.equals(head)) {
            throw new Refused(
                    unreadable(
                            PlaceUnreadable.Reason.MOVED_SINCE_REVIEW,
                            "the push '"
                                    + name
                                    + "' has moved since the commit named; its head is now "
                                    + head));
        }
        return new RunPlace(parts, repository, name);
    }

    /**
     * Whether a task is recorded for the push, as the run's place asks before it pins: a push no
     * task is known for is refused here, before anything is made, rather than at the run's begin.
     */
    private boolean recordedPusher(final Project project, final String name) {
        try {
            CommentIntake.recorded(context, project.name(), name);
            return true;
        } catch (org.fuin.porelo.gate.review.ReviewRefused ex) {
            return false;
        }
    }

    /** Whether a repository, as a gate push names it, is one of the project's. */
    private static boolean ofTheProject(final Project project, final @Nullable String repository) {
        return repository == null
                || project.allRepositories().stream()
                        .map(Repository::name)
                        .anyMatch(repository::equals);
    }

    /**
     * A task at the pull request open from its branch, asked of the forge each start, never kept.
     */
    private @Nullable RunPlace ownPullRequest(
            final Path projectFile,
            final String task,
            final @Nullable String repository,
            final boolean gated,
            final TaskParts parts,
            final Supplier<@Nullable String> branch) {
        if (!gated) {
            throw new Refused(
                    Refusal.invalid(
                            "place", "a task without a gate has no pull request of its own"));
        }
        final Project project = readProject(projectFile);
        final @Nullable String upstream = upstream(project, repository);
        final @Nullable String name = branch.get();
        if (name == null) {
            // A branch the start refuses is refused by the launch, in its own words.
            return null;
        }
        final PullRequestRef ref = openFrom(upstream, name, project.reviews());
        final RunPlace at = RunPlace.atPullRequest(parts, task, ref.url().toString());
        starts.checked(project, task, at, ref, forge(ref.url(), ref.forge(), project.reviews()));
        return at;
    }

    /**
     * Returns the pull request open from a task's branch at its forge, asked of the forge's adapter
     * with the forge's read credential lent for the call alone: the one lookup a start at the own
     * pull request and a review open of it share.
     *
     * @param upstream The repository the branch is pushed to, as the project file names it, or null
     *     when the task's repository names none.
     * @param branch The task's branch at the forge.
     * @return The pull request.
     * @throws Refused As {@code NoPullRequest} when none is open, {@code UnknownForge} or {@code
     *     PlaceUnreadable} as the forge and its adapter answer.
     */
    public PullRequestRef openFrom(
            final @Nullable String upstream,
            final String branch,
            final org.fuin.porelo.core.project.@Nullable ServiceInstance reviews) {
        final At at = at(upstream, branch, reviews);
        try {
            return own.of(at.instance(), at.upstream(), branch);
        } catch (PlaceUnreadable ex) {
            throw new Refused(unreadable(ex.reason(), String.valueOf(ex.getMessage())));
        } catch (OwnPullRequests.NoneOpen ex) {
            throw new Refused(noPullRequest(branch, "no pull request is open from " + branch));
        }
    }

    /**
     * Returns every pull request open from a branch of a repository itself.
     *
     * @param lookup Reads the forge's list.
     * @param upstream The repository, or {@code null} when none is known.
     * @param branch The branch.
     * @return Them, newest first, never empty.
     * @throws Refused As {@link #openFrom}, and when the list cannot be read to its end.
     */
    List<OpenPullRequests.Open> everyOpenFrom(
            final OpenPullRequests lookup, final @Nullable String upstream, final String branch) {
        final At at = at(upstream, branch, null);
        final List<OpenPullRequests.Open> found;
        try {
            found = lookup.all(at.instance(), at.upstream(), branch);
        } catch (PlaceUnreadable ex) {
            throw new Refused(unreadable(ex.reason(), String.valueOf(ex.getMessage())));
        }
        if (found.isEmpty()) {
            throw new Refused(noPullRequest(branch, "no pull request is open from " + branch));
        }
        return found;
    }

    /**
     * Returns one page of the pull requests open from a branch of a repository itself.
     *
     * @param lookup Reads the forge's list.
     * @param upstream The repository, at a host.
     * @param branch The branch.
     * @param cursor Where the page starts, or {@code null} for the first.
     * @return The page.
     * @throws Refused When the forge is not known or nothing reads it.
     * @throws PlaceUnreadable As {@link OpenPullRequests#page}.
     * @throws OpenPullRequests.CursorRefused As {@link OpenPullRequests#page}.
     */
    OpenPullRequests.Page pageOpenFrom(
            final OpenPullRequests lookup,
            final String upstream,
            final String branch,
            final @Nullable String cursor)
            throws PlaceUnreadable, OpenPullRequests.CursorRefused {
        final At at = at(upstream, branch, null);
        return lookup.page(at.instance(), at.upstream(), branch, cursor);
    }

    /** A repository and the forge its pull requests are at. */
    private record At(ForgeInstance instance, String upstream) {}

    private At at(
            final @Nullable String upstream,
            final String branch,
            final org.fuin.porelo.core.project.@Nullable ServiceInstance reviews) {
        final @Nullable String host = upstream == null ? null : GitCredentialNames.hostOf(upstream);
        if (upstream == null || host == null) {
            throw new Refused(
                    noPullRequest(
                            branch,
                            "no pull request is open from "
                                    + branch
                                    + ": the task's repository names no upstream at a forge"));
        }
        final URI address = web(upstream, reviews);
        return new At(forge(address, address.getHost(), reviews), upstream);
    }

    /**
     * Returns a repository's address at its forge's web origin: the project's review setting names
     * it, else, for an ssh address, the person's credential records do.
     */
    URI web(
            final String upstream,
            final org.fuin.porelo.core.project.@Nullable ServiceInstance reviews) {
        if (reviews != null) {
            return NeedCredentials.reviewAddress(upstream, reviews);
        }
        final URI remote =
                URI.create(
                        upstream.contains("://")
                                ? upstream
                                : "ssh://" + upstream.replaceFirst(":", "/"));
        if (!"ssh".equalsIgnoreCase(remote.getScheme())) {
            return remote;
        }
        try {
            return NeedCredentials.reviewAddress(
                    upstream,
                    new NeedCredentials(context).reviewRepositoryInstance(upstream, null));
        } catch (org.fuin.porelo.core.credential.CredentialRefusal ex) {
            throw new Refused(
                    unreadable(
                            PlaceUnreadable.Reason.UNKNOWN_FORGE, String.valueOf(ex.getMessage())));
        }
    }

    /** The repository the task's branch is pushed to, as the builds of its push are read. */
    static @Nullable String upstream(final Project project, final @Nullable String repository) {
        final String own = project.upstream();
        if (repository == null) {
            return own;
        }
        final String named = GateSupport.repository(project, repository).upstream();
        return named != null ? named : own;
    }

    private static Refusal noPullRequest(final String branch, final String said) {
        return Refusal.unavailable("NoPullRequest", Map.of("branch", branch), said);
    }

    /** Whether a gate push may carry the name, as its record takes one. */
    private static boolean pushName(final String name) {
        try {
            return new RunPlace(TaskParts.ownWork(), null, name).name().equals(name);
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    /** A repository named by its key or its full name, as the project names it. */
    private static String key(final Project project, final String repository) {
        if (repository.isEmpty()) {
            return repository;
        }
        try {
            return GateSupport.repository(project, repository).name();
        } catch (RuntimeException ex) {
            return repository;
        }
    }

    /** A pull request's address of the one shape the contract takes, for a task with a gate. */
    private static PullRequestRef pullRequest(final String url, final boolean gated) {
        if (!gated) {
            // Its run is pinned and served through the task's gate, which this task has none of.
            throw new Refused(
                    Refusal.invalid(
                            "place", "a task without a gate is started at no pull request"));
        }
        try {
            return PullRequestRef.of(new URI(url));
        } catch (URISyntaxException | IllegalArgumentException ex) {
            throw new Refused(
                    Refusal.invalid(
                            "place",
                            "a pull request is named by its https address, without user, query"
                                    + " or fragment"));
        }
    }

    /**
     * Returns the forge at a host, refusing one this machine does not know, cannot read, read with
     * or hold a token for.
     */
    private ForgeInstance forge(
            final URI url,
            final String host,
            final org.fuin.porelo.core.project.@Nullable ServiceInstance named) {
        return forge(forges, url, host, named);
    }

    /** As {@link #forge(URI, String, org.fuin.porelo.core.project.ServiceInstance)}, at forges. */
    static ForgeInstance forge(
            final Forges forges,
            final URI url,
            final String host,
            final org.fuin.porelo.core.project.@Nullable ServiceInstance named) {
        final Optional<ForgeInstance> instance;
        try {
            instance = forges.of(url, named);
        } catch (PlaceUnreadable ex) {
            if (ex.reason() == PlaceUnreadable.Reason.UNKNOWN_FORGE) {
                throw new Refused(
                        Refusal.unavailable(
                                "UnknownForge",
                                Map.of("host", host),
                                String.valueOf(ex.getMessage())));
            }
            throw new Refused(unreadable(ex.reason(), String.valueOf(ex.getMessage())));
        }
        if (instance.isEmpty()) {
            throw new Refused(
                    Refusal.unavailable(
                            "UnknownForge",
                            Map.of("host", host),
                            "no installed adapter describes a review service at " + host));
        }
        final String adapter = instance.get().adapter();
        if (!forges.installed(adapter)) {
            throw new Refused(
                    unreadable(
                            PlaceUnreadable.Reason.FORGE_ADAPTER_MISSING,
                            "the forge adapter " + adapter + " is not installed"));
        }
        final ReviewNeed need = instance.get().need(url, "read", null);
        final Optional<Boolean> held;
        try {
            held = forges.holds(need);
        } catch (PlaceUnreadable ex) {
            throw new Refused(unreadable(ex.reason(), String.valueOf(ex.getMessage())));
        }
        if (held.isEmpty() || !held.get()) {
            throw new Refused(
                    unreadable(
                            PlaceUnreadable.Reason.MISSING_FORGE_TOKEN,
                            held.isEmpty()
                                    ? "the vault is shut for " + need.need().words()
                                    : "no secret answers " + need.need().words()));
        }
        return instance.get();
    }

    /**
     * A place that could not be read.
     *
     * @param reason Why.
     * @param detail A short cause for a person; never a secret.
     * @return The refusal.
     */
    public static Refusal unreadable(final PlaceUnreadable.Reason reason, final String detail) {
        return Refusal.unavailable(
                "PlaceUnreadable",
                Map.of("reason", reason.wireName(), "detail", detail),
                reason.wireName() + ", " + detail);
    }

    /** The head waiting at a push of this project, or {@code ""}; never looked for elsewhere. */
    private String head(
            final Project project, final @Nullable String repository, final String name) {
        return ofTheProject(project, repository)
                ? RunPlace.waitingHead(context, project.name(), repository, name)
                : "";
    }
}
