package org.fuin.porelo.daemon;

import static org.fuin.porelo.daemon.FirstStartReadings.checkout;
import static org.fuin.porelo.daemon.FirstStartReadings.firstStartRefused;
import static org.fuin.porelo.daemon.PoreloDaemon.messageKey;
import static org.fuin.porelo.daemon.ProjectAsked.given;
import static org.fuin.porelo.daemon.ProjectRefusals.proposing;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.BackupRecords;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.gate.BackupRestore;
import org.fuin.porelo.app.kernel.GitCredentialNames;
import org.fuin.porelo.app.model.AdapterDone;
import org.fuin.porelo.app.model.DefaultNamed;
import org.fuin.porelo.app.model.DefaultProject;
import org.fuin.porelo.app.model.DefaultProposal;
import org.fuin.porelo.app.model.EcosystemDetector;
import org.fuin.porelo.app.model.EcosystemLookup;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.app.model.HostKeys;
import org.fuin.porelo.app.model.ImageChoice;
import org.fuin.porelo.app.model.LeftDeployKeys;
import org.fuin.porelo.app.model.ModelChoice;
import org.fuin.porelo.app.model.OrganizationProjects;
import org.fuin.porelo.app.model.ProjectInventory;
import org.fuin.porelo.app.model.ProjectSource;
import org.fuin.porelo.app.model.ProjectSummary;
import org.fuin.porelo.app.model.RepositoryOwnSettings;
import org.fuin.porelo.app.model.SubtreeSources;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.app.model.WorkOrigin;
import org.fuin.porelo.app.organization.ProjectHosts;
import org.fuin.porelo.app.project.BackupDeleting;
import org.fuin.porelo.app.project.Clearing;
import org.fuin.porelo.app.project.DefaultAddition;
import org.fuin.porelo.app.project.ProjectDeletion;
import org.fuin.porelo.app.project.ProjectFileCheck;
import org.fuin.porelo.app.project.ProjectRemoving;
import org.fuin.porelo.app.project.ProposalChoice;
import org.fuin.porelo.app.project.Prune;
import org.fuin.porelo.app.project.Subtrees;
import org.fuin.porelo.app.project.UpstreamSync;
import org.fuin.porelo.app.task.FirstStart;
import org.fuin.porelo.app.task.ProjectTaking;
import org.fuin.porelo.contracts.daemon.common.ClearedItem;
import org.fuin.porelo.contracts.daemon.common.Failed;
import org.fuin.porelo.contracts.daemon.common.MachineDeployKey;
import org.fuin.porelo.contracts.daemon.common.NoSuchProject;
import org.fuin.porelo.contracts.daemon.common.NotAllowed;
import org.fuin.porelo.contracts.daemon.common.Project;
import org.fuin.porelo.contracts.daemon.common.ProjectRequired;
import org.fuin.porelo.contracts.daemon.projects.AddToDefaultAnswer;
import org.fuin.porelo.contracts.daemon.projects.AddToDefaultRequest;
import org.fuin.porelo.contracts.daemon.projects.AllowSettingsAnswer;
import org.fuin.porelo.contracts.daemon.projects.AllowSettingsRequest;
import org.fuin.porelo.contracts.daemon.projects.Backup;
import org.fuin.porelo.contracts.daemon.projects.BackupsAnswer;
import org.fuin.porelo.contracts.daemon.projects.BackupsRequest;
import org.fuin.porelo.contracts.daemon.projects.CheckProjectFileAnswer;
import org.fuin.porelo.contracts.daemon.projects.CheckProjectFileRequest;
import org.fuin.porelo.contracts.daemon.projects.ClearAnswer;
import org.fuin.porelo.contracts.daemon.projects.ClearRequest;
import org.fuin.porelo.contracts.daemon.projects.ConfirmFirstStartAnswer;
import org.fuin.porelo.contracts.daemon.projects.ConfirmFirstStartRequest;
import org.fuin.porelo.contracts.daemon.projects.DefaultRepositoriesAnswer;
import org.fuin.porelo.contracts.daemon.projects.DefaultRepositoriesRequest;
import org.fuin.porelo.contracts.daemon.projects.DefaultRepository;
import org.fuin.porelo.contracts.daemon.projects.DefaultRepositoryInUse;
import org.fuin.porelo.contracts.daemon.projects.DeleteBackupAnswer;
import org.fuin.porelo.contracts.daemon.projects.DeleteBackupRequest;
import org.fuin.porelo.contracts.daemon.projects.DeployKeyAnswer;
import org.fuin.porelo.contracts.daemon.projects.DeployKeyRequest;
import org.fuin.porelo.contracts.daemon.projects.FirstStartAnswer;
import org.fuin.porelo.contracts.daemon.projects.FirstStartRequest;
import org.fuin.porelo.contracts.daemon.projects.ForgeRepositoriesAnswer;
import org.fuin.porelo.contracts.daemon.projects.ForgeRepositoriesPageAnswer;
import org.fuin.porelo.contracts.daemon.projects.ForgeRepositoriesPageRequest;
import org.fuin.porelo.contracts.daemon.projects.ForgeRepositoriesRequest;
import org.fuin.porelo.contracts.daemon.projects.ForgetSubtreeSourceAnswer;
import org.fuin.porelo.contracts.daemon.projects.ForgetSubtreeSourceRequest;
import org.fuin.porelo.contracts.daemon.projects.HostKeysAnswer;
import org.fuin.porelo.contracts.daemon.projects.HostKeysRequest;
import org.fuin.porelo.contracts.daemon.projects.KeepSubtreeSourceAnswer;
import org.fuin.porelo.contracts.daemon.projects.KeepSubtreeSourceRequest;
import org.fuin.porelo.contracts.daemon.projects.LeaveDefaultAnswer;
import org.fuin.porelo.contracts.daemon.projects.LeaveDefaultRequest;
import org.fuin.porelo.contracts.daemon.projects.MachineKey;
import org.fuin.porelo.contracts.daemon.projects.NamedDefaultRepositoriesAnswer;
import org.fuin.porelo.contracts.daemon.projects.NamedDefaultRepositoriesRequest;
import org.fuin.porelo.contracts.daemon.projects.NamedDefaultRepository;
import org.fuin.porelo.contracts.daemon.projects.NoSuchCheckout;
import org.fuin.porelo.contracts.daemon.projects.NoSuchDefaultRepository;
import org.fuin.porelo.contracts.daemon.projects.NotThatCheckout;
import org.fuin.porelo.contracts.daemon.projects.Operation;
import org.fuin.porelo.contracts.daemon.projects.ProjectFileKey;
import org.fuin.porelo.contracts.daemon.projects.ProjectFileSchemaAnswer;
import org.fuin.porelo.contracts.daemon.projects.ProjectFileSchemaRequest;
import org.fuin.porelo.contracts.daemon.projects.ProjectsRoutes;
import org.fuin.porelo.contracts.daemon.projects.ProjectsServer;
import org.fuin.porelo.contracts.daemon.projects.Proposal;
import org.fuin.porelo.contracts.daemon.projects.ProposalAdapter;
import org.fuin.porelo.contracts.daemon.projects.ProposeProjectAnswer;
import org.fuin.porelo.contracts.daemon.projects.ProposeProjectRequest;
import org.fuin.porelo.contracts.daemon.projects.ProviderModel;
import org.fuin.porelo.contracts.daemon.projects.ProviderModelsAnswer;
import org.fuin.porelo.contracts.daemon.projects.ProviderModelsRequest;
import org.fuin.porelo.contracts.daemon.projects.PruneAnswer;
import org.fuin.porelo.contracts.daemon.projects.PruneRequest;
import org.fuin.porelo.contracts.daemon.projects.PrunedThing;
import org.fuin.porelo.contracts.daemon.projects.PullSubtreesAnswer;
import org.fuin.porelo.contracts.daemon.projects.PullSubtreesRequest;
import org.fuin.porelo.contracts.daemon.projects.Removal;
import org.fuin.porelo.contracts.daemon.projects.RemoveFromDefaultAnswer;
import org.fuin.porelo.contracts.daemon.projects.RemoveFromDefaultRequest;
import org.fuin.porelo.contracts.daemon.projects.RemoveProjectAnswer;
import org.fuin.porelo.contracts.daemon.projects.RemoveProjectRequest;
import org.fuin.porelo.contracts.daemon.projects.RepositoryBranchesAnswer;
import org.fuin.porelo.contracts.daemon.projects.RepositoryBranchesPageAnswer;
import org.fuin.porelo.contracts.daemon.projects.RepositoryBranchesPageRequest;
import org.fuin.porelo.contracts.daemon.projects.RepositoryBranchesRequest;
import org.fuin.porelo.contracts.daemon.projects.RestoreBackupAnswer;
import org.fuin.porelo.contracts.daemon.projects.RestoreBackupRequest;
import org.fuin.porelo.contracts.daemon.projects.SubtreesAnswer;
import org.fuin.porelo.contracts.daemon.projects.SubtreesRequest;
import org.fuin.porelo.contracts.daemon.projects.SyncUpstreamAnswer;
import org.fuin.porelo.contracts.daemon.projects.SyncUpstreamRequest;
import org.fuin.porelo.contracts.daemon.projects.TakeProjectAnswer;
import org.fuin.porelo.contracts.daemon.projects.TakeProjectRequest;
import org.fuin.porelo.contracts.daemon.projects.TakeProposalAnswer;
import org.fuin.porelo.contracts.daemon.projects.TakeProposalRequest;
import org.fuin.porelo.contracts.daemon.projects.TrustHostKeyAnswer;
import org.fuin.porelo.contracts.daemon.projects.TrustHostKeyRequest;
import org.fuin.porelo.contracts.daemon.projects.WatchProjectsAnswer;
import org.fuin.porelo.contracts.daemon.projects.WatchProjectsRequest;
import org.fuin.porelo.contracts.daemon.taskcontrol.ProjectsAnswer;
import org.fuin.porelo.contracts.http.Allowed;
import org.fuin.porelo.contracts.http.Answers;
import org.fuin.porelo.contracts.http.Call;
import org.fuin.porelo.core.project.ProjectException;
import org.fuin.porelo.core.project.ProjectKey;
import org.fuin.porelo.core.project.Repository;
import org.fuin.porelo.core.project.file.ProjectReader;

/**
 * Serves projects, following, backups and clearing.
 *
 * <p>The calls about the subtrees of a checkout are {@link SubtreeMethods}'s, those about what a
 * new checkout can be made of {@link SourceListMethods}'s.
 */
final class ProjectMethods implements ProjectsServer {

    private final PoreloContext context;

    private final TaskInventory inventory;

    private final SourceListMethods sources;

    private final SubtreeMethods subtrees;

    /** One for every call: the yes meets the lookup its question made. */
    private final FirstStart firstStart;

    private ProjectMethods(
            final PoreloContext context, final TaskInventory inventory, final ReadingSweep sweep) {
        this.context = context;
        this.inventory = inventory;
        this.sources = new SourceListMethods(context, Instant::now, sweep);
        this.subtrees = new SubtreeMethods(() -> new Subtrees(context));
        this.firstStart = FirstStartReadings.firstStart(context);
    }

    /** Takes a project as a start does; replaced by a test, which has no forge. */
    @FunctionalInterface
    interface Taker {
        void take(PoreloContext context, String project) throws ProjectTaking.Refused;
    }

    /**
     * Adds the contract.
     *
     * @param contracts What the socket serves.
     * @param context The machine.
     * @param inventory The daemon's one task inventory.
     * @param sweep Releases the kept readings once their keep time has passed.
     */
    static void add(
            final DaemonContracts contracts,
            final PoreloContext context,
            final TaskInventory inventory,
            final ReadingSweep sweep) {
        final ProjectMethods methods = new ProjectMethods(context, inventory, sweep);
        contracts.<Operation>add(
                guard ->
                        ProjectsRoutes.of(
                                methods,
                                operation ->
                                        switch (operation) {
                                            case PROJECT_FILE_SCHEMA,
                                                    PROVIDER_MODELS,
                                                    WATCH_PROJECTS ->
                                                    Allowed.OWNER_OR_TASK;
                                            case ADD_TO_DEFAULT,
                                                    ALLOW_SETTINGS,
                                                    BACKUPS,
                                                    CHECK_PROJECT_FILE,
                                                    CLEAR,
                                                    CONFIRM_FIRST_START,
                                                    DEFAULT_REPOSITORIES,
                                                    DELETE_BACKUP,
                                                    DEPLOY_KEY,
                                                    FIRST_START,
                                                    FORGE_REPOSITORIES,
                                                    FORGE_REPOSITORIES_PAGE,
                                                    FORGET_SUBTREE_SOURCE,
                                                    HOST_KEYS,
                                                    KEEP_SUBTREE_SOURCE,
                                                    LEAVE_DEFAULT,
                                                    NAMED_DEFAULT_REPOSITORIES,
                                                    PROPOSE_PROJECT,
                                                    PRUNE,
                                                    PULL_SUBTREES,
                                                    REMOVE_FROM_DEFAULT,
                                                    REMOVE_PROJECT,
                                                    REPOSITORY_BRANCHES,
                                                    REPOSITORY_BRANCHES_PAGE,
                                                    RESTORE_BACKUP,
                                                    SUBTREES,
                                                    SYNC_UPSTREAM,
                                                    TAKE_PROJECT,
                                                    TAKE_PROPOSAL,
                                                    TRUST_HOST_KEY ->
                                                    Allowed.OWNER;
                                        },
                                guard));
    }

    /**
     * Answers the call {@code Projects} of the TaskControl contract.
     *
     * @param context The machine.
     * @return Every project's row.
     */
    static ProjectsAnswer projects(final PoreloContext context) {
        return new ProjectsAnswer(rows(context));
    }

    /** Every project's row, the placements read once for them all. */
    private static List<Project> rows(final PoreloContext context) {
        final ProjectHosts hosts = ProjectHosts.read(context);
        return new ProjectInventory(ProjectInventory.Parts.of(context))
                .projects().stream().map(summary -> row(context, summary, hosts)).toList();
    }

    /**
     * Returns a project's row. Its file's path is the one thing a client cannot work out: over a
     * forwarded socket there is no filesystem on this side to look in.
     *
     * @param context The machine.
     * @param summary The project.
     * @param hosts Which host carries which project.
     * @return The row; the host is left out where this machine cannot say, never "" for unknown.
     */
    static Project row(
            final PoreloContext context, final ProjectSummary summary, final ProjectHosts hosts) {
        return Project.read(summary.asMap(context.projectReader())).orThrow().toBuilder()
                .host(hosts.of(summary.name()))
                .build();
    }

    /**
     * Returns the file of the project a call names.
     *
     * @param name The name; "" names none.
     * @param context The machine.
     * @return The project file.
     * @throws ProjectRequired When no project is named.
     * @throws Failed When its file cannot be told.
     */
    static Path file(final String name, final PoreloContext context) {
        if (name.isEmpty()) {
            throw new ProjectRequired();
        }
        try {
            return ProjectSource.require(context, name);
        } catch (final ProjectException ex) {
            throw ProjectRefusals.failed(ex);
        }
    }

    @Override
    public void watchProjects(
            final Call<WatchProjectsRequest> call,
            final Answers<? super WatchProjectsAnswer> answers)
            throws IOException {
        if (!answers.streaming()) {
            // Same shape as Watch: asked once it answers once, so one call serves a client that
            // streams and one that cannot.
            answers.last(new WatchProjectsAnswer(rows(context)));
            return;
        }
        WatchProjectsAnswer previous = null;
        while (answers.open()) {
            final WatchProjectsAnswer projects = new WatchProjectsAnswer(rows(context));
            // The whole answer, unlike Watch, which has to strip an age first. Nothing here is
            // derived from a clock: the counts are counts, and 'behindMeasured' moves only when
            // the timer that measures it runs - which is a change worth pushing, because the age
            // an interface draws beside the number resets with it.
            if (!projects.equals(previous)) {
                answers.more(projects);
                previous = projects;
            }
            try {
                Thread.sleep(PoreloDaemon.projectWatchInterval(context.limits()));
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    @Override
    public TakeProjectAnswer takeProject(final Call<TakeProjectRequest> call) {
        return taken(
                context,
                call.request().project(),
                OrganizationProjects.of(context),
                ProjectTaking::take);
    }

    /**
     * Takes a project a host carries for this person, for their one act and never for a list: it
     * fetches, and on a host replaces the person's forge token.
     *
     * @param context The machine.
     * @param project The project's name.
     * @param projects What the host says.
     * @param taker How it is taken.
     * @return The file, or why not: each member empty when it does not apply.
     */
    static TakeProjectAnswer taken(
            final PoreloContext context,
            final String project,
            final OrganizationProjects projects,
            final Taker taker) {
        try {
            if (!project.matches(org.fuin.porelo.core.project.Project.NAME_PATTERN)
                    || projects.host(project) == null) {
                return take(
                        "",
                        "not-carried",
                        "this machine carries no project of that name for this person");
            }
            taker.take(context, project);
            final ProjectSource.Found found = ProjectSource.resolve(context, project);
            // A file of that name written here is not what was taken.
            return found.outcome() == ProjectSource.Outcome.ORGANIZATION
                    ? take(String.valueOf(found.file()), "", "")
                    : take("", "cannot-say", "the project was read, and its file is not here");
        } catch (final ProjectTaking.Refused ex) {
            return take("", ex.reason(), String.valueOf(ex.getMessage()));
        } catch (final IOException ex) {
            return take("", "cannot-say", "what the host says of the project does not read");
        }
    }

    private static TakeProjectAnswer take(
            final String file, final String reason, final String words) {
        return TakeProjectAnswer.builder().file(file).reason(reason).words(words).build();
    }

    @Override
    public RestoreBackupAnswer restoreBackup(final Call<RestoreBackupRequest> call)
            throws IOException {
        final RestoreBackupRequest request = call.request();
        final BackupRestore.Result result =
                BackupRestore.restore(
                        context,
                        request.project(),
                        given(request.repository()),
                        Path.of(request.bundle()),
                        Boolean.TRUE.equals(request.dryRun()),
                        Boolean.TRUE.equals(request.force()));
        return RestoreBackupAnswer.builder()
                .outcome(result.outcome().name())
                .mirror(result.mirror())
                .unreviewed(result.unreviewed())
                .detail(result.detail())
                .build();
    }

    @Override
    public DeleteBackupAnswer deleteBackup(final Call<DeleteBackupRequest> call)
            throws IOException {
        final DeleteBackupRequest request = call.request();
        return backupDeleted(
                new BackupDeleting(context)
                        .delete(
                                new BackupDeleting.Request(
                                        request.project(),
                                        Path.of(request.bundle()).toAbsolutePath(),
                                        Boolean.TRUE.equals(request.dryRun()))));
    }

    /** Says what a backup deletion did, a failure as the words a person can act on. */
    static DeleteBackupAnswer backupDeleted(final BackupDeleting.Result result) {
        final Exception failure = result.failure();
        final String detail =
                failure == null
                        ? result.detail()
                        : failure instanceof IOException io
                                ? FileFailure.said("the backup cannot be removed", io)
                                : failure instanceof UncheckedIOException
                                                && failure.getCause() instanceof IOException cause
                                        ? FileFailure.said("the backup cannot be removed", cause)
                                        : String.valueOf(failure.getMessage());
        return DeleteBackupAnswer.builder()
                .outcome(result.outcome().name())
                .fileRemoved(result.fileRemoved())
                .refs(result.refs())
                .detail(detail)
                .build();
    }

    @Override
    public SyncUpstreamAnswer syncUpstream(final Call<SyncUpstreamRequest> call)
            throws IOException {
        final SyncUpstreamRequest request = call.request();
        final UpstreamSync.Result result =
                UpstreamSync.sync(context, request.project(), given(request.repository()));
        return SyncUpstreamAnswer.builder()
                .outcome(result.outcome().name())
                .behind(result.behind())
                .measured(result.measured())
                .reason(result.reason())
                .detail(result.detail())
                .build();
    }

    @Override
    public BackupsAnswer backups(final Call<BackupsRequest> call) throws IOException {
        final String project = call.request().project();
        final String repository = given(call.request().repository());
        // The project's own repository bears its name.
        final String key =
                GateSupport.recordKey(project, repository == null ? project : repository);
        return new BackupsAnswer(
                new BackupRecords(context.paths().gate().backupRecords())
                        .of(key).stream()
                                .map(
                                        backup ->
                                                Backup.builder()
                                                        .taken(backup.taken().toString())
                                                        .bundle(backup.bundle().toString())
                                                        .refs(backup.refs())
                                                        .present(backup.present())
                                                        .bytes(backup.bytes())
                                                        .build())
                                .toList());
    }

    @Override
    public HostKeysAnswer hostKeys(final Call<HostKeysRequest> call) {
        // What a host offers, so a person can compare it with what they were told. Shown, never
        // recorded: recording is TrustHostKey, and it takes the fingerprint back.
        final String host = ProjectAsked.host(call.request().host());
        return HostKeysAnswer.builder()
                .host(host)
                .known(HostKeys.known(context, host))
                .keys(SourceListMethods.offered(context, host))
                .build();
    }

    @Override
    public TrustHostKeyAnswer trustHostKey(final Call<TrustHostKeyRequest> call) {
        // The fingerprint comes from the person: they were shown what the host offered and
        // compared it with what they were told out of band. Asking the host again here is not a
        // second opinion - it stops a key that arrived in between from being the one written down.
        final String host = ProjectAsked.host(call.request().host());
        final HostKeys.Offered recorded;
        try {
            recorded = HostKeys.trust(context, host, call.request().fingerprint());
        } catch (IOException ex) {
            throw ProjectRefusals.failed("the host key of " + host + " cannot be recorded", ex);
        }
        if (recorded == null) {
            return TrustHostKeyAnswer.builder()
                    .recorded(false)
                    .type("")
                    .fingerprint("")
                    .detail(
                            host
                                    + " offers no key with that fingerprint right now."
                                    + " Nothing was recorded.")
                    .build();
        }
        return TrustHostKeyAnswer.builder()
                .recorded(true)
                .type(recorded.type())
                .fingerprint(recorded.fingerprint())
                .detail(host + " is known to this machine from now on")
                .build();
    }

    @Override
    public DefaultRepositoriesAnswer defaultRepositories(
            final Call<DefaultRepositoriesRequest> call) throws IOException {
        final List<DefaultRepository> rows = new ArrayList<>();
        for (final DefaultProject.Entry entry : new DefaultProject(context).usableEntries()) {
            rows.add(repository(entry));
        }
        return new DefaultRepositoriesAnswer(rows);
    }

    /** A repository of 'default' with the project that claims it. */
    private DefaultRepository repository(final DefaultProject.Entry entry) {
        final WorkOrigin.Choice claimed = WorkOrigin.placedNaming(context, entry.upstream());
        return repository(entry, claimed == null ? "" : claimed.project());
    }

    /** A repository of 'default', its proposal worked out now. */
    private DefaultRepository repository(final DefaultProject.Entry entry, final String claimedBy) {
        return DefaultRepository.builder()
                .name(entry.name())
                .upstream(entry.upstream())
                .checkout(entry.checkout())
                .source(entry.source().name())
                .remote(entry.remote())
                .claimedBy(claimedBy)
                .proposal(new DefaultProject(context).proposal(entry).name())
                .build();
    }

    @Override
    public AddToDefaultAnswer addToDefault(final Call<AddToDefaultRequest> call)
            throws IOException {
        final AddToDefaultRequest request = call.request();
        final String upstream = ProjectAsked.argument(request.upstream(), "upstream");
        final Path checkout = ProjectAsked.checkout(request.checkout());
        try {
            return new AddToDefaultAnswer(
                    repository(
                            new DefaultAddition(DefaultAddition.Parts.of(context))
                                    .add(upstream, given(request.name()), checkout)));
        } catch (DefaultProject.Refused | SubtreeSources.Unusable ex) {
            throw ProjectRefusals.failed(ex);
        } catch (Subtrees.NoSuchCheckout ex) {
            throw new NoSuchCheckout(ex.checkout());
        } catch (DefaultAddition.NotThatCheckout ex) {
            throw new NotThatCheckout(ex.checkout(), ex.origin());
        }
    }

    /** Asks the installed ecosystem adapters; a test installs stub ones. */
    private DefaultProposal proposals() {
        return new DefaultProposal(context, EcosystemDetector.INSTALLED);
    }

    @Override
    public void proposeProject(
            final Call<ProposeProjectRequest> call,
            final Answers<? super ProposeProjectAnswer> answers)
            throws IOException {
        final ProposeProjectRequest request = call.request();
        final Map<String, Object> proposal =
                proposing(
                        () -> {
                            try {
                                return proposals()
                                        .propose(
                                                request.project(),
                                                request.repository(),
                                                done -> send(answers, done));
                            } catch (UncheckedIOException ex) {
                                throw ex.getCause();
                            }
                        });
        answers.last(
                ProposeProjectAnswer.builder().proposal(Proposal.read(proposal).orThrow()).build());
    }

    private static void send(
            final Answers<? super ProposeProjectAnswer> answers, final AdapterDone done) {
        try {
            answers.more(
                    ProposeProjectAnswer.builder()
                            .adapter(
                                    ProposalAdapter.builder()
                                            .name(done.name())
                                            .state(done.state())
                                            .why(done.why())
                                            .build())
                            .build());
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    @Override
    public TakeProposalAnswer takeProposal(final Call<TakeProposalRequest> call)
            throws IOException {
        final TakeProposalRequest request = call.request();
        final DefaultProposal.Choice choice = ProposalChoice.of(request.choice());
        final DefaultProposal.Taken taken =
                proposing(() -> proposals().take(request.project(), request.repository(), choice));
        return TakeProposalAnswer.builder()
                .repository(repository(taken.entry()))
                .draft(taken.draft())
                .build();
    }

    @Override
    public RemoveFromDefaultAnswer removeFromDefault(final Call<RemoveFromDefaultRequest> call)
            throws IOException {
        final List<LeftDeployKeys.Key> forgotten =
                new DefaultProject(context).remove(call.request().name());
        return RemoveFromDefaultAnswer.builder()
                .removed(forgotten != null)
                .keys(forgotten == null ? List.of() : keys(forgotten))
                .build();
    }

    private static List<MachineDeployKey> keys(final List<LeftDeployKeys.Key> keys) {
        return keys.stream()
                .map(
                        key ->
                                MachineDeployKey.builder()
                                        .credential(key.credential())
                                        .repository(key.repository())
                                        .upstream(key.upstream())
                                        .publicKey(key.publicKey())
                                        .fingerprint(key.fingerprint())
                                        .title(key.title())
                                        .writeAccess(key.writeAccess())
                                        .made(key.made())
                                        .build())
                .toList();
    }

    @Override
    public NamedDefaultRepositoriesAnswer namedDefaultRepositories(
            final Call<NamedDefaultRepositoriesRequest> call) throws IOException {
        return new NamedDefaultRepositoriesAnswer(
                DefaultNamed.all(context).stream()
                        .map(
                                named ->
                                        NamedDefaultRepository.builder()
                                                .name(named.repository())
                                                .upstream(named.upstream())
                                                .project(named.project())
                                                .projectRepository(named.projectRepository())
                                                .removal(named.removal())
                                                .build())
                        .toList());
    }

    /**
     * Takes a repository out of 'default' on the person's word, refusing one a task of 'default'
     * still works on and a name 'default' does not have.
     */
    @Override
    public LeaveDefaultAnswer leaveDefault(final Call<LeaveDefaultRequest> call) {
        final DefaultNamed.Removal removal =
                DefaultNamed.remove(context, inventory.tasks(), call.request().name());
        return switch (removal) {
            case DefaultNamed.Removal.Removed removed -> {
                final DefaultNamed.Named named = removed.named();
                yield LeaveDefaultAnswer.builder()
                        .removed(repository(removed.entry(), named == null ? "" : named.project()))
                        .keys(keys(removed.keys()))
                        .build();
            }
            case DefaultNamed.Removal.InUse used ->
                    throw new DefaultRepositoryInUse(used.repository(), used.tasks());
            case DefaultNamed.Removal.NotThere missing ->
                    throw new NoSuchDefaultRepository(missing.repository());
        };
    }

    @Override
    public PruneAnswer prune(final Call<PruneRequest> call) {
        final Prune.Result result =
                new Prune(context)
                        .run(
                                Boolean.TRUE.equals(call.request().apply()),
                                Boolean.TRUE.equals(call.request().includingWork()));
        return PruneAnswer.builder()
                .applied(result.applied())
                .removes(result.removes().stream().map(ProjectMethods::pruned).toList())
                .keeps(result.keeps().stream().map(ProjectMethods::pruned).toList())
                .unchecked(result.unchecked())
                .build();
    }

    private static PrunedThing pruned(final Prune.Item item) {
        return PrunedThing.builder()
                .kind(item.kind())
                .name(item.name())
                .what(item.what())
                .holds(item.holds())
                .build();
    }

    /**
     * Clears everything of a project, or with no project or "" of the account, in one step: the
     * same code as 'porelo clear', so the terminal and an interface clear the same things and
     * answer them in the same words.
     */
    @Override
    public ClearAnswer clear(final Call<ClearRequest> call) throws IOException {
        final String project = given(call.request().project());
        final boolean dryRun = Boolean.TRUE.equals(call.request().dryRun());
        final boolean force = Boolean.TRUE.equals(call.request().force());
        final Clearing clearing = new Clearing(context, ProjectMethods::notRemoved);
        final Clearing.Result result =
                project == null
                        ? clearing.account(dryRun, force)
                        : clearing.project(project, dryRun, force);
        return ClearAnswer.builder()
                .items(result.items().stream().map(ProjectMethods::cleared).toList())
                .keys(keys(result.keys()))
                .signer(result.signer())
                .refused(result.refused())
                .build();
    }

    private static ClearedItem cleared(final Clearing.Item item) {
        return ClearedItem.builder()
                .kind(item.kind())
                .what(item.what())
                .status(item.status().name())
                .why(item.why())
                .transport(item.transport())
                .project(item.project())
                .build();
    }

    /** Says in the daemon's journal what a clearing could not remove, with the exception. */
    private static void notRemoved(final String what, final Exception ex) {
        final StringWriter trace = new StringWriter();
        ex.printStackTrace(new PrintWriter(trace, true));
        System.err.println("porelod: Clear could not remove " + what + ": " + trace);
        System.err.flush();
    }

    @Override
    public ProjectFileSchemaAnswer projectFileSchema(final Call<ProjectFileSchemaRequest> call) {
        return ProjectFileSchemaAnswer.builder()
                .sections(ProjectReader.schema())
                .open(ProjectReader.openSections())
                .keys(ProjectReader.keys().stream().map(ProjectMethods::key).toList())
                .build();
    }

    private static ProjectFileKey key(final ProjectKey key) {
        return ProjectFileKey.builder()
                .section(key.section())
                .name(key.name())
                .describe(key.describe())
                .type(key.type())
                .values(key.values())
                .default_(key.defaultValue())
                .required(key.required())
                .build();
    }

    /** Says what a start that names no model would run on, per provider. */
    @Override
    public ProviderModelsAnswer providerModels(final Call<ProviderModelsRequest> call) {
        final Path file = file(call.request().project(), context);
        final List<ModelChoice.ProviderModel> models;
        try {
            models = ModelChoice.defaults(context, file, given(call.request().repository()));
        } catch (final ProjectException ex) {
            throw ProjectRefusals.failed(ex);
        }
        return new ProviderModelsAnswer(
                models.stream()
                        .map(
                                model ->
                                        ProviderModel.builder()
                                                .provider(model.provider())
                                                .model(model.model())
                                                .label(model.label())
                                                .from(model.from())
                                                .build())
                        .toList());
    }

    @Override
    public CheckProjectFileAnswer checkProjectFile(final Call<CheckProjectFileRequest> call) {
        final String text = call.request().text();
        final ProjectFileCheck.Result result = ProjectFileCheck.check(context, text);
        final CheckProjectFileAnswer checked =
                CheckProjectFileAnswer.builder()
                        .refused(result.refused())
                        .refusedHere(result.refusedHere())
                        .warnings(result.warnings())
                        .build();
        // Which methods an MCP endpoint may carry only the daemon knows.
        return CheckProjectFileAnswer.read(TaskRightsPolicy.checked(checked.toDocument(), text))
                .orThrow();
    }

    /** Refuses always: the retired call stays, so that a client asking it is told what holds. */
    @Override
    public DeployKeyAnswer deployKey(final Call<DeployKeyRequest> call) {
        throw ProjectRefusals.deployKeyRefused(deployKeyHost(call.request()));
    }

    private String deployKeyHost(final DeployKeyRequest request) {
        final String sent = request.upstream();
        String upstream = sent == null ? "" : sent;
        final String name = request.project();
        try {
            final org.fuin.porelo.core.project.Project project = GateSupport.byName(context, name);
            final Repository repository =
                    GateSupport.repository(project, given(request.repository()));
            if (repository.upstream() != null) {
                upstream = repository.upstream();
            } else if (repository.name().equals(project.name())) {
                final OrganizationProjects.Placed placed =
                        OrganizationProjects.of(context).find(name);
                if (placed != null) {
                    upstream = placed.address();
                }
            }
        } catch (RuntimeException | IOException ex) {
            // Retirement refuses even an unknown project or an unreadable record.
        }
        final String host = GitCredentialNames.hostOf(upstream);
        return host == null ? "<host>" : host;
    }

    @Override
    public RemoveProjectAnswer removeProject(final Call<RemoveProjectRequest> call)
            throws IOException {
        return removeProject(context, call.request());
    }

    /** Removes a project of this machine alone, refusing the organization's and the built-in. */
    static RemoveProjectAnswer removeProject(
            final PoreloContext context, final RemoveProjectRequest request) throws IOException {
        final ProjectRemoving.Result result;
        try {
            result =
                    new ProjectRemoving(context)
                            .remove(
                                    new ProjectRemoving.Request(
                                            request.name(),
                                            Boolean.TRUE.equals(request.dryRun()),
                                            Boolean.TRUE.equals(request.force())));
        } catch (ProjectRemoving.NotAllowed ex) {
            throw new NotAllowed(String.valueOf(ex.getMessage()));
        }
        final ProjectDeletion.Result deleted = result.deletion();
        final String detail = deleted.detail();
        if (deleted.outcome() == ProjectDeletion.Outcome.BUILT_IN) {
            throw new Failed(String.valueOf(detail));
        }
        if (deleted.outcome() == ProjectDeletion.Outcome.NO_SUCH_PROJECT) {
            throw new NoSuchProject(request.name());
        }
        return RemoveProjectAnswer.builder()
                .outcome(deleted.outcome().name())
                .unreviewed(deleted.unreviewed())
                .running(deleted.running())
                // What goes and what is deliberately left alone, filled for a refusal too, so the
                // cost stands beside the reason.
                .removes(
                        deleted.removes().stream()
                                .map(
                                        removal ->
                                                Removal.builder()
                                                        .kind(removal.kind())
                                                        .what(removal.what())
                                                        .build())
                                .toList())
                .keeps(deleted.keeps())
                .detail(detail == null ? "" : detail)
                .keys(keys(result.keys()))
                .signer(MachineKey.read(messageKey(context)).orThrow())
                .build();
    }

    @Override
    public AllowSettingsAnswer allowSettings(final Call<AllowSettingsRequest> call)
            throws IOException {
        // Allowed only as shown: a file changed since CanStart asks again.
        final String repository = call.request().repository();
        final String hash = call.request().hash();
        // Read as CanStart reads it: an empty project is none.
        final String project = given(call.request().project());
        boolean allowed;
        try {
            allowed =
                    project == null || DefaultProject.is(project)
                            ? RepositoryOwnSettings.allowIfUnchanged(context, repository, hash)
                            : ImageChoice.allowIfUnchanged(context, project, repository, hash);
        } catch (RuntimeException ex) {
            // A file that no longer reads allows nothing; CanStart says why.
            allowed = false;
        }
        return new AllowSettingsAnswer(allowed ? "ALLOWED" : "CHANGED");
    }

    @Override
    public FirstStartAnswer firstStart(final Call<FirstStartRequest> call) throws IOException {
        try {
            // The caller's proxy settings, never this daemon's own environment.
            final FirstStart.Answer answer =
                    firstStart.look(
                            checkout(call.request().checkout()),
                            EcosystemLookup.proxies(call.request().proxy()));
            // Discarded before the answer, so that a caller who has it finds nothing left.
            try {
                return FirstStartAnswer.read(answer.asMap()).orThrow();
            } finally {
                answer.discard();
            }
        } catch (FirstStart.Refused ex) {
            throw firstStartRefused(ex);
        }
    }

    @Override
    public ConfirmFirstStartAnswer confirmFirstStart(final Call<ConfirmFirstStartRequest> call)
            throws IOException {
        try {
            return new ConfirmFirstStartAnswer(
                    firstStart.confirm(
                            checkout(call.request().checkout()),
                            call.request().hash(),
                            EcosystemLookup.proxies(call.request().proxy())));
        } catch (FirstStart.Refused ex) {
            throw firstStartRefused(ex);
        }
    }

    @Override
    public ForgeRepositoriesAnswer forgeRepositories(final Call<ForgeRepositoriesRequest> call) {
        return sources.forgeRepositories(call.request());
    }

    @Override
    public ForgeRepositoriesPageAnswer forgeRepositoriesPage(
            final Call<ForgeRepositoriesPageRequest> call) {
        return sources.forgeRepositoriesPage(call.request());
    }

    @Override
    public RepositoryBranchesAnswer repositoryBranches(final Call<RepositoryBranchesRequest> call) {
        return sources.repositoryBranches(call.request());
    }

    @Override
    public RepositoryBranchesPageAnswer repositoryBranchesPage(
            final Call<RepositoryBranchesPageRequest> call) {
        return sources.repositoryBranchesPage(call.request());
    }

    @Override
    public SubtreesAnswer subtrees(final Call<SubtreesRequest> call) {
        return subtrees.list(call.request());
    }

    @Override
    public KeepSubtreeSourceAnswer keepSubtreeSource(final Call<KeepSubtreeSourceRequest> call) {
        return subtrees.keep(call.request());
    }

    @Override
    public ForgetSubtreeSourceAnswer forgetSubtreeSource(
            final Call<ForgetSubtreeSourceRequest> call) {
        return subtrees.forget(call.request());
    }

    @Override
    public void pullSubtrees(
            final Call<PullSubtreesRequest> call, final Answers<? super PullSubtreesAnswer> answers)
            throws IOException {
        subtrees.pull(call.request(), answers);
    }
}
