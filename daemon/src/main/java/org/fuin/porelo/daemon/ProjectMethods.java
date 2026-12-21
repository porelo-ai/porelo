package org.fuin.porelo.daemon;

import static org.fuin.porelo.daemon.FirstStartReadings.checkout;
import static org.fuin.porelo.daemon.FirstStartReadings.firstStart;
import static org.fuin.porelo.daemon.FirstStartReadings.firstStartRefused;
import static org.fuin.porelo.daemon.PoreloDaemon.messageKey;
import static org.fuin.porelo.daemon.PoreloDaemon.projectFile;
import static org.fuin.porelo.daemon.PoreloDaemon.sleep;
import static org.fuin.porelo.daemon.ProjectRefusals.proposing;
import static org.fuin.porelo.daemon.WireRows.projectRow;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.app.model.ProjectInventory;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.app.project.AddToDefaultRequest;
import org.fuin.porelo.app.project.BackupsRequest;
import org.fuin.porelo.app.project.CheckProjectFileRequest;
import org.fuin.porelo.app.project.ClearRequest;
import org.fuin.porelo.app.project.DefaultAddition;
import org.fuin.porelo.app.project.DeleteBackupRequest;
import org.fuin.porelo.app.project.DeployKeyRequest;
import org.fuin.porelo.app.project.HostKeysRequest;
import org.fuin.porelo.app.project.LeaveDefaultRequest;
import org.fuin.porelo.app.project.ProposeProjectRequest;
import org.fuin.porelo.app.project.ProviderModelsRequest;
import org.fuin.porelo.app.project.PruneRequest;
import org.fuin.porelo.app.project.RemoveFromDefaultRequest;
import org.fuin.porelo.app.project.RemoveProjectRequest;
import org.fuin.porelo.app.project.RestoreBackupRequest;
import org.fuin.porelo.app.project.Subtrees;
import org.fuin.porelo.app.project.SyncUpstreamRequest;
import org.fuin.porelo.app.project.TakeProjectRequest;
import org.fuin.porelo.app.project.TakeProposalRequest;
import org.fuin.porelo.app.project.TrustHostKeyRequest;
import org.fuin.porelo.app.task.AllowSettingsRequest;
import org.fuin.porelo.app.task.ConfirmFirstStartRequest;
import org.fuin.porelo.app.task.FirstStartRequest;
import org.fuin.porelo.app.task.TaskControl;
import org.fuin.porelo.wire.varlink.Allowed;
import org.fuin.porelo.wire.varlink.VarlinkServer;

/**
 * The daemon's methods for projects, following, backups and clearing.
 *
 * <p>One class per area, so a change to one area's methods is a change to its own file; {@link
 * PoreloDaemon} only says which areas there are.
 */
final class ProjectMethods {

    private ProjectMethods() {}

    /** Takes a project as a start does; replaced by a test, which has no forge. */
    @FunctionalInterface
    interface Taker {
        void take(PoreloContext context, String project)
                throws org.fuin.porelo.app.task.ProjectTaking.Refused;
    }

    /** Every project's row, the placements read once for them all. */
    static List<Map<String, Object>> projectRows(final PoreloContext context) {
        final org.fuin.porelo.app.organization.ProjectHosts hosts =
                org.fuin.porelo.app.organization.ProjectHosts.read(context);
        return new ProjectInventory(ProjectInventory.Parts.of(context))
                .projects().stream().map(summary -> projectRow(context, summary, hosts)).toList();
    }

    /** Asks the installed ecosystem adapters; a test installs stub ones. */
    private static org.fuin.porelo.app.model.DefaultProposal proposals(
            final PoreloContext context) {
        return new org.fuin.porelo.app.model.DefaultProposal(
                context, org.fuin.porelo.app.model.EcosystemDetector.INSTALLED);
    }

    /**
     * Returns a repository of 'default' as DefaultRepository: with the project that claims it and
     * its proposal, worked out now.
     */
    private static Map<String, Object> defaultRow(
            final PoreloContext context,
            final org.fuin.porelo.app.model.DefaultProject.Entry entry) {
        final Map<String, Object> row =
                new org.fuin.porelo.app.model.DefaultProposal(
                                context, org.fuin.porelo.app.model.EcosystemDetector.INSTALLED)
                        .row(entry);
        final org.fuin.porelo.app.model.WorkOrigin.Choice claimed =
                org.fuin.porelo.app.model.WorkOrigin.placedNaming(context, entry.upstream());
        row.put("claimedBy", claimed == null ? "" : claimed.project());
        return row;
    }

    /**
     * Takes a project a host carries for this person, for their one act and never for a list: it
     * fetches, and on a host replaces the person's forge token.
     *
     * @param context The machine.
     * @param project The project's name.
     * @param projects What the host says.
     * @param taker How it is taken.
     * @return The file, or why not: each field empty when it does not apply.
     */
    static Map<String, Object> taken(
            PoreloContext context,
            String project,
            org.fuin.porelo.app.model.OrganizationProjects projects,
            Taker taker) {
        try {
            if (!project.matches(org.fuin.porelo.core.project.Project.NAME_PATTERN)
                    || projects.host(project) == null) {
                return take(
                        "",
                        "not-carried",
                        "this machine carries no project of that name for this person");
            }
            taker.take(context, project);
            final org.fuin.porelo.app.model.ProjectSource.Found found =
                    org.fuin.porelo.app.model.ProjectSource.resolve(context, project);
            // A file of that name written here is not what was taken.
            return found.outcome() == org.fuin.porelo.app.model.ProjectSource.Outcome.ORGANIZATION
                    ? take(String.valueOf(found.file()), "", "")
                    : take("", "cannot-say", "the project was read, and its file is not here");
        } catch (final org.fuin.porelo.app.task.ProjectTaking.Refused ex) {
            return take("", ex.reason(), String.valueOf(ex.getMessage()));
        } catch (final java.io.IOException ex) {
            return take("", "cannot-say", "what the host says of the project does not read");
        }
    }

    private static Map<String, Object> take(String file, String reason, String words) {
        return Map.of("file", file, "reason", reason, "words", words);
    }

    /** Answers {@code AllowSettings}. */
    static void handleAllowSettings(
            PoreloContext context,
            AllowSettingsRequest request,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        // Allowed only as shown: a file changed since CanStart asks again.
        final String repository = request.repository();
        final String hash = request.hash();
        // Read as CanStart reads it: an empty project is none.
        final String project = request.projectNamed();
        boolean allowed;
        try {
            allowed =
                    project.isEmpty() || org.fuin.porelo.app.model.DefaultProject.is(project)
                            ? org.fuin.porelo.app.model.RepositoryOwnSettings.allowIfUnchanged(
                                    context, repository, hash)
                            : org.fuin.porelo.app.model.ImageChoice.allowIfUnchanged(
                                    context, project, repository, hash);
        } catch (RuntimeException ex) {
            // A file that no longer reads allows nothing; CanStart says why.
            allowed = false;
        }
        replies.last(Map.of("outcome", allowed ? "ALLOWED" : "CHANGED"));
    }

    /** Answers {@code FirstStart}. */
    static void handleFirstStart(
            org.fuin.porelo.app.task.FirstStart firstStart,
            FirstStartRequest request,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        try {
            // The caller's proxy settings, never this daemon's own environment.
            final var answer =
                    firstStart.look(
                            checkout(request.checkout()),
                            org.fuin.porelo.app.model.EcosystemLookup.proxies(request.proxy()));
            // Discarded before the reply, so that a caller who has it finds nothing
            // left.
            final java.util.Map<String, Object> reply;
            try {
                reply = answer.asMap();
            } finally {
                answer.discard();
            }
            replies.last(reply);
        } catch (org.fuin.porelo.app.task.FirstStart.Refused ex) {
            throw firstStartRefused(ex);
        }
    }

    /** Answers {@code ConfirmFirstStart}. */
    static void handleConfirmFirstStart(
            org.fuin.porelo.app.task.FirstStart firstStart,
            ConfirmFirstStartRequest request,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        try {
            replies.last(
                    Map.of(
                            "project",
                            firstStart.confirm(
                                    checkout(request.checkout()),
                                    request.hash(),
                                    org.fuin.porelo.app.model.EcosystemLookup.proxies(
                                            request.proxy()))));
        } catch (org.fuin.porelo.app.task.FirstStart.Refused ex) {
            throw firstStartRefused(ex);
        }
    }

    /**
     * Registers this area's methods.
     *
     * @param server Where.
     * @param context The machine.
     * @param inventory The daemon's one task inventory.
     * @param control The daemon's one task control.
     * @param sweep Releases the kept readings once their keep time has passed.
     */
    @SuppressWarnings("unused")
    static void register(
            VarlinkServer server,
            PoreloContext context,
            TaskInventory inventory,
            TaskControl control,
            ReadingSweep sweep) {
        registerProjectWatchesAndProposals(server, context);
        registerProposalTakingAndProjectFiles(server, context, inventory);
        SourceListMethods.register(server, context, sweep);
        SubtreeMethods.register(server, () -> new org.fuin.porelo.app.project.Subtrees(context));

        TypedMethods.register(
                server,
                TaskRequests.ALLOW_SETTINGS,
                Allowed.OWNER,
                (caller, request, replies) -> handleAllowSettings(context, request, replies));

        // One for every call: the yes meets the lookup its question made.
        final org.fuin.porelo.app.task.FirstStart firstStart = firstStart(context);

        TypedMethods.register(
                server,
                TaskRequests.FIRST_START,
                Allowed.OWNER,
                (caller, request, replies) -> handleFirstStart(firstStart, request, replies));

        TypedMethods.register(
                server,
                TaskRequests.CONFIRM_FIRST_START,
                Allowed.OWNER,
                (caller, request, replies) ->
                        handleConfirmFirstStart(firstStart, request, replies));
    }

    private static void registerProjectWatchesAndProposals(
            VarlinkServer server, PoreloContext context) {

        TypedMethods.register(
                server,
                ProjectRequests.WATCH_PROJECTS,
                Allowed.OWNER_OR_TASK,
                (caller, request, replies) -> handleWatchProjects(context, replies));

        TypedMethods.register(
                server,
                ProjectRequests.PROJECTS,
                Allowed.OWNER_OR_TASK,
                (caller, request, replies) -> {
                    // The path in each answer is the one thing a client cannot work out: over a
                    // forwarded socket there is no filesystem on this side to look in, and every
                    // gate method takes one.
                    replies.last(Map.of("projects", projectRows(context)));
                });

        TypedMethods.register(
                server,
                ProjectRequests.TAKE_PROJECT,
                Allowed.OWNER,
                (caller, request, replies) -> handleTakeProject(context, request, replies));

        TypedMethods.register(
                server,
                ProjectRequests.RESTORE_BACKUP,
                Allowed.OWNER,
                (caller, request, replies) -> handleRestoreBackup(context, request, replies));

        TypedMethods.register(
                server,
                ProjectRequests.DELETE_BACKUP,
                Allowed.OWNER,
                (caller, request, replies) -> handleDeleteBackup(context, request, replies));

        TypedMethods.register(
                server,
                ProjectRequests.SYNC_UPSTREAM,
                Allowed.OWNER,
                (caller, request, replies) -> handleSyncUpstream(context, request, replies));

        TypedMethods.register(
                server,
                ProjectRequests.BACKUPS,
                Allowed.OWNER,
                (caller, request, replies) -> handleBackups(context, request, replies));

        TypedMethods.register(
                server,
                ProjectRequests.HOST_KEYS,
                Allowed.OWNER,
                (caller, request, replies) -> handleHostKeys(context, request, replies));

        TypedMethods.register(
                server,
                ProjectRequests.TRUST_HOST_KEY,
                Allowed.OWNER,
                (caller, request, replies) -> handleTrustHostKey(context, request, replies));

        TypedMethods.register(
                server,
                ProjectRequests.DEFAULT_REPOSITORIES,
                Allowed.OWNER,
                (caller, request, replies) -> handleDefaultRepositories(context, replies));

        TypedMethods.register(
                server,
                ProjectRequests.ADD_TO_DEFAULT,
                Allowed.OWNER,
                (caller, request, replies) -> handleAddToDefault(context, request, replies));

        TypedMethods.register(
                server,
                ProjectRequests.PROPOSE_PROJECT,
                Allowed.OWNER,
                (caller, request, replies) -> handleProposeProject(context, request, replies));
    }

    private static void registerProposalTakingAndProjectFiles(
            VarlinkServer server, PoreloContext context, TaskInventory inventory) {

        TypedMethods.register(
                server,
                ProjectRequests.TAKE_PROPOSAL,
                Allowed.OWNER,
                (caller, request, replies) -> handleTakeProposal(context, request, replies));

        TypedMethods.register(
                server,
                ProjectRequests.REMOVE_FROM_DEFAULT,
                Allowed.OWNER,
                (caller, request, replies) -> handleRemoveFromDefault(context, request, replies));

        TypedMethods.register(
                server,
                ProjectRequests.NAMED_DEFAULT_REPOSITORIES,
                Allowed.OWNER,
                (caller, request, replies) -> handleNamedDefaultRepositories(context, replies));

        TypedMethods.register(
                server,
                ProjectRequests.LEAVE_DEFAULT,
                Allowed.OWNER,
                (caller, request, replies) ->
                        replies.last(leaveDefault(context, inventory, request)));

        TypedMethods.register(
                server,
                ProjectRequests.PRUNE,
                Allowed.OWNER,
                (caller, request, replies) -> handlePrune(context, request, replies));

        // Everything of a project, or of the account, in one step: the same code as 'porelo clear',
        // so the terminal and an interface clear the same things and answer them in the same words.
        TypedMethods.register(
                server,
                ProjectRequests.CLEAR,
                Allowed.OWNER,
                (caller, request, replies) -> handleClear(context, request, replies));

        TypedMethods.register(
                server,
                ProjectRequests.REMOVE_PROJECT,
                Allowed.OWNER,
                (caller, request, replies) -> replies.last(removeProject(context, request)));

        // Tasks1 retains retired methods so existing clients receive a named refusal.
        TypedMethods.register(
                server,
                ProjectRequests.DEPLOY_KEY,
                Allowed.OWNER,
                (caller, request, replies) -> {
                    throw ProjectRefusals.deployKeyRefused(deployKeyHost(context, request));
                });

        TypedMethods.register(
                server,
                ProjectRequests.PROJECT_FILE_SCHEMA,
                Allowed.OWNER_OR_TASK,
                (caller, request, replies) -> handleProjectFileSchema(replies));

        // What a start that names no model would run on, per provider, so a client shows it first.
        TypedMethods.register(
                server,
                ProjectRequests.PROVIDER_MODELS,
                Allowed.OWNER_OR_TASK,
                (caller, request, replies) -> handleProviderModels(context, request, replies));

        TypedMethods.register(
                server,
                ProjectRequests.CHECK_PROJECT_FILE,
                Allowed.OWNER,
                (caller, request, replies) -> handleCheckProjectFile(context, request, replies));
    }

    /** Answers {@code WatchProjects}. */
    private static void handleWatchProjects(
            PoreloContext context, org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        if (!replies.streaming()) {
            // Same shape as Watch: asked without 'more' it answers once, so one method
            // serves a client that streams and one that cannot.
            replies.last(Map.of("projects", projectRows(context)));
            return;
        }
        List<Map<String, Object>> previous = null;
        while (replies.open()) {
            final List<Map<String, Object>> projects = projectRows(context);
            // The whole answer, unlike Watch, which has to strip an age first. Nothing
            // here is derived from a clock: the counts are counts, and 'behindMeasured'
            // moves only when the timer that measures it runs - which is a change worth
            // pushing, because the age an interface draws beside the number resets with
            // it.
            if (!projects.equals(previous)) {
                replies.more(Map.of("projects", projects));
                previous = projects;
            }
            sleep(PoreloDaemon.projectWatchInterval(context.limits()));
        }
    }

    /** Answers {@code TakeProject}. */
    private static void handleTakeProject(
            PoreloContext context,
            TakeProjectRequest request,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {
        replies.last(
                taken(
                        context,
                        request.project(),
                        org.fuin.porelo.app.model.OrganizationProjects.of(context),
                        org.fuin.porelo.app.task.ProjectTaking::take));
    }

    /** Answers {@code RestoreBackup}. */
    private static void handleRestoreBackup(
            PoreloContext context,
            RestoreBackupRequest request,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        final org.fuin.porelo.app.gate.BackupRestore.Result result =
                org.fuin.porelo.app.gate.BackupRestore.restore(
                        context,
                        request.project(),
                        request.repository(),
                        java.nio.file.Path.of(request.bundle()),
                        request.previewed(),
                        request.forced());
        replies.last(
                Map.of(
                        "outcome",
                        result.outcome().name(),
                        "mirror",
                        result.mirror(),
                        "unreviewed",
                        result.unreviewed(),
                        "detail",
                        result.detail()));
    }

    /** Answers {@code DeleteBackup}. */
    private static void handleDeleteBackup(
            PoreloContext context,
            DeleteBackupRequest request,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        final var result =
                new org.fuin.porelo.app.project.BackupDeleting(context)
                        .delete(
                                new org.fuin.porelo.app.project.BackupDeleting.Request(
                                        request.project(),
                                        java.nio.file.Path.of(request.bundle()).toAbsolutePath(),
                                        request.previewed()));
        replies.last(backupDeleted(result));
    }

    /** Answers {@code SyncUpstream}. */
    private static void handleSyncUpstream(
            PoreloContext context,
            SyncUpstreamRequest request,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        final org.fuin.porelo.app.project.UpstreamSync.Result result =
                org.fuin.porelo.app.project.UpstreamSync.sync(
                        context, request.project(), request.repository());
        replies.last(
                Map.of(
                        "outcome",
                        result.outcome().name(),
                        "behind",
                        result.behind(),
                        "measured",
                        result.measured(),
                        "reason",
                        result.reason(),
                        "detail",
                        result.detail()));
    }

    /** Answers {@code Backups}. */
    private static void handleBackups(
            PoreloContext context,
            BackupsRequest request,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        replies.last(
                Map.of(
                        "backups",
                        new org.fuin.porelo.app.base.BackupRecords(
                                        context.paths().gate().backupRecords())
                                        .of(
                                                org.fuin.porelo.app.model.GateSupport.recordKey(
                                                        request.project(),
                                                        request.repositoryOrOwn()))
                                        .stream()
                                        .map(
                                                backup ->
                                                        Map.<String, Object>of(
                                                                "taken", backup.taken().toString(),
                                                                "bundle",
                                                                        backup.bundle().toString(),
                                                                "refs", backup.refs(),
                                                                "present", backup.present(),
                                                                "bytes", backup.bytes()))
                                        .toList()));
    }

    /** Answers {@code HostKeys}. */
    private static void handleHostKeys(
            PoreloContext context,
            HostKeysRequest request,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        // What a host offers, so a person can compare it with what they were told.
        // Shown, never recorded: recording is TrustHostKey, and it takes the
        // fingerprint back.
        final String host = request.host();
        replies.last(
                Map.of(
                        "host",
                        host,
                        "known",
                        org.fuin.porelo.app.model.HostKeys.known(context, host),
                        "keys",
                        org.fuin.porelo.app.model.HostKeys.offeredBy(context, host).stream()
                                .map(org.fuin.porelo.app.model.HostKeys.Offered::asMap)
                                .toList()));
    }

    /** Answers {@code TrustHostKey}. */
    private static void handleTrustHostKey(
            PoreloContext context,
            TrustHostKeyRequest request,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        // The fingerprint comes from the person: they were shown what the host offered
        // and compared it with what they were told out of band. Asking the host again
        // here is not a second opinion - it stops a key that arrived in between from
        // being the one written down.
        final String host = request.host();
        final org.fuin.porelo.app.model.HostKeys.Offered recorded;
        try {
            recorded =
                    org.fuin.porelo.app.model.HostKeys.trust(context, host, request.fingerprint());
        } catch (java.io.IOException ex) {
            throw ProjectRefusals.failed("the host key of " + host + " cannot be recorded", ex);
        }
        if (recorded == null) {
            replies.last(
                    Map.of(
                            "recorded",
                            false,
                            "type",
                            "",
                            "fingerprint",
                            "",
                            "detail",
                            host
                                    + " offers no key with that fingerprint right now."
                                    + " Nothing was recorded."));
            return;
        }
        replies.last(
                Map.of(
                        "recorded",
                        true,
                        "type",
                        recorded.type(),
                        "fingerprint",
                        recorded.fingerprint(),
                        "detail",
                        host + " is known to this machine from now on"));
    }

    /** Answers {@code DefaultRepositories}. */
    private static void handleDefaultRepositories(
            PoreloContext context, org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        final java.util.List<Map<String, Object>> rows = new java.util.ArrayList<>();
        for (final org.fuin.porelo.app.model.DefaultProject.Entry entry :
                new org.fuin.porelo.app.model.DefaultProject(context).usableEntries()) {
            rows.add(defaultRow(context, entry));
        }
        replies.last(Map.of("repositories", rows));
    }

    /** Answers {@code AddToDefault}. */
    private static void handleAddToDefault(
            PoreloContext context,
            AddToDefaultRequest request,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        try {
            final org.fuin.porelo.app.model.DefaultProject.Entry entry =
                    new DefaultAddition(DefaultAddition.Parts.of(context)).add(request);
            replies.last(Map.of("repository", defaultRow(context, entry)));
        } catch (org.fuin.porelo.app.model.DefaultProject.Refused
                | org.fuin.porelo.app.model.SubtreeSources.Unusable ex) {
            throw ProjectRefusals.failed(ex);
        } catch (Subtrees.NoSuchCheckout ex) {
            throw ProjectRefusals.noSuchCheckout(ex.checkout());
        } catch (DefaultAddition.NotThatCheckout ex) {
            throw ProjectRefusals.notThatCheckout(ex);
        }
    }

    /** Answers {@code ProposeProject}. */
    private static void handleProposeProject(
            PoreloContext context,
            ProposeProjectRequest request,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        if (!replies.streaming()) {
            throw ProjectRefusals.streamRequired(ProjectRequests.PROPOSE_PROJECT.method());
        }
        final Map<String, Object> proposal =
                proposing(
                        () -> {
                            try {
                                return proposals(context)
                                        .propose(
                                                request.project(),
                                                request.repository(),
                                                done -> {
                                                    try {
                                                        replies.more(
                                                                Map.of("adapter", done.asMap()));
                                                    } catch (java.io.IOException ex) {
                                                        throw new java.io.UncheckedIOException(ex);
                                                    }
                                                });
                            } catch (java.io.UncheckedIOException ex) {
                                throw ex.getCause();
                            }
                        });
        replies.last(Map.of("proposal", proposal));
    }

    /** Answers {@code TakeProposal}. */
    private static void handleTakeProposal(
            PoreloContext context,
            TakeProposalRequest request,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        final org.fuin.porelo.app.model.DefaultProposal.Choice choice = request.chosen();
        final org.fuin.porelo.app.model.DefaultProposal.Taken taken =
                proposing(
                        () ->
                                proposals(context)
                                        .take(request.project(), request.repository(), choice));
        final Map<String, Object> reply = new LinkedHashMap<>();
        reply.put("repository", defaultRow(context, taken.entry()));
        if (taken.draft() != null) {
            reply.put("draft", taken.draft());
        }
        replies.last(reply);
    }

    /** Answers {@code RemoveFromDefault}. */
    private static void handleRemoveFromDefault(
            PoreloContext context,
            RemoveFromDefaultRequest request,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        final List<org.fuin.porelo.app.model.LeftDeployKeys.Key> forgotten =
                new org.fuin.porelo.app.model.DefaultProject(context).remove(request.name());
        replies.last(
                Map.of(
                        "removed",
                        forgotten != null,
                        "keys",
                        forgotten == null
                                ? List.of()
                                : forgotten.stream()
                                        .map(org.fuin.porelo.app.model.LeftDeployKeys.Key::asMap)
                                        .toList()));
    }

    /** Answers {@code NamedDefaultRepositories}. */
    private static void handleNamedDefaultRepositories(
            PoreloContext context, org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {
        replies.last(
                Map.of(
                        "repositories",
                        org.fuin.porelo.app.model.DefaultNamed.all(context).stream()
                                .map(org.fuin.porelo.app.model.DefaultNamed.Named::asMap)
                                .toList()));
    }

    /** Answers {@code Prune}. */
    private static void handlePrune(
            PoreloContext context,
            PruneRequest request,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {
        replies.last(
                new org.fuin.porelo.app.project.Prune(context)
                        .run(request.applied(), request.work())
                        .asMap());
    }

    /** Answers {@code Clear}. */
    private static void handleClear(
            PoreloContext context,
            ClearRequest request,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        final String project = request.project();
        final org.fuin.porelo.app.project.Clearing clearing =
                new org.fuin.porelo.app.project.Clearing(context, ProjectMethods::notRemoved);
        final org.fuin.porelo.app.project.Clearing.Result result =
                project == null
                        ? clearing.account(request.previewed(), request.forced())
                        : clearing.project(project, request.previewed(), request.forced());
        replies.last(result.asMap());
    }

    /** Says in the daemon's journal what a clearing could not remove, with the exception. */
    private static void notRemoved(String what, Exception ex) {
        final java.io.StringWriter trace = new java.io.StringWriter();
        ex.printStackTrace(new java.io.PrintWriter(trace, true));
        System.err.println("porelod: Clear could not remove " + what + ": " + trace);
        System.err.flush();
    }

    /** Answers {@code ProjectFileSchema}. */
    private static void handleProjectFileSchema(
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies) throws java.io.IOException {
        replies.last(
                Map.of(
                        "sections", org.fuin.porelo.core.project.file.ProjectReader.schema(),
                        "open", org.fuin.porelo.core.project.file.ProjectReader.openSections(),
                        "keys",
                                org.fuin.porelo.core.project.file.ProjectReader.keys().stream()
                                        .map(org.fuin.porelo.core.project.ProjectKey::asMap)
                                        .toList()));
    }

    /** Answers {@code ProviderModels}. */
    private static void handleProviderModels(
            PoreloContext context,
            ProviderModelsRequest request,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        final java.nio.file.Path file = projectFile(request.project(), context);
        final List<org.fuin.porelo.app.model.ModelChoice.ProviderModel> models;
        try {
            models =
                    org.fuin.porelo.app.model.ModelChoice.defaults(
                            context, file, request.repository());
        } catch (final org.fuin.porelo.core.project.ProjectException ex) {
            throw ProjectRefusals.failed(ex);
        }
        replies.last(
                Map.of(
                        "models",
                        models.stream()
                                .map(org.fuin.porelo.app.model.ModelChoice.ProviderModel::asMap)
                                .toList()));
    }

    /** Answers {@code CheckProjectFile}. */
    private static void handleCheckProjectFile(
            PoreloContext context,
            CheckProjectFileRequest request,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {
        // Which methods an MCP endpoint may carry only the daemon knows.
        replies.last(
                TaskRightsPolicy.checked(
                        org.fuin.porelo.app.project.ProjectFileCheck.check(context, request.text())
                                .asMap(),
                        request.text()));
    }

    private static String deployKeyHost(
            final PoreloContext context, final DeployKeyRequest request) {
        final String given = request.upstream();
        String upstream = given == null ? "" : given;
        final String name = request.project();
        try {
            final org.fuin.porelo.core.project.Project project = GateSupport.byName(context, name);
            final org.fuin.porelo.core.project.Repository repository =
                    GateSupport.repository(project, request.repository());
            if (repository.upstream() != null) {
                upstream = repository.upstream();
            } else if (repository.name().equals(project.name())) {
                final org.fuin.porelo.app.model.OrganizationProjects.Placed placed =
                        org.fuin.porelo.app.model.OrganizationProjects.of(context).find(name);
                if (placed != null) {
                    upstream = placed.address();
                }
            }
        } catch (RuntimeException | java.io.IOException ex) {
            // Retirement refuses even an unknown project or an unreadable record.
        }
        final String host = org.fuin.porelo.app.kernel.GitCredentialNames.hostOf(upstream);
        return host == null ? "<host>" : host;
    }

    /**
     * Takes a repository out of 'default' on the person's word, refusing one a task of 'default'
     * still works on and a name 'default' does not have.
     */
    static Map<String, Object> leaveDefault(
            final PoreloContext context,
            final TaskInventory inventory,
            final LeaveDefaultRequest request) {
        final String name = request.name();
        final org.fuin.porelo.app.model.DefaultNamed.Removal removal =
                org.fuin.porelo.app.model.DefaultNamed.remove(context, inventory.tasks(), name);
        return switch (removal) {
            case org.fuin.porelo.app.model.DefaultNamed.Removal.Removed removed -> {
                final Map<String, Object> row = new LinkedHashMap<>(removed.entry().asMap());
                final org.fuin.porelo.app.model.DefaultNamed.@org.jspecify.annotations.Nullable
                        Named
                        named = removed.named();
                row.put("claimedBy", named == null ? "" : named.project());
                row.put(
                        "proposal",
                        new org.fuin.porelo.app.model.DefaultProject(context)
                                .proposal(removed.entry())
                                .name());
                yield Map.of(
                        "removed",
                        row,
                        "keys",
                        removed.keys().stream()
                                .map(org.fuin.porelo.app.model.LeftDeployKeys.Key::asMap)
                                .toList());
            }
            case org.fuin.porelo.app.model.DefaultNamed.Removal.InUse used ->
                    throw ProjectRefusals.defaultRepositoryInUse(used.repository(), used.tasks());
            case org.fuin.porelo.app.model.DefaultNamed.Removal.NotThere missing ->
                    throw ProjectRefusals.noSuchDefaultRepository(missing.repository());
        };
    }

    /** Says what a backup deletion did, a failure as the words a person can act on. */
    static Map<String, Object> backupDeleted(
            org.fuin.porelo.app.project.BackupDeleting.Result result) {
        final Exception failure = result.failure();
        final String detail =
                failure == null
                        ? result.detail()
                        : failure instanceof java.io.IOException io
                                ? FileFailure.said("the backup cannot be removed", io)
                                : failure instanceof java.io.UncheckedIOException
                                                && failure.getCause()
                                                        instanceof java.io.IOException cause
                                        ? FileFailure.said("the backup cannot be removed", cause)
                                        : String.valueOf(failure.getMessage());
        return Map.of(
                "outcome",
                result.outcome().name(),
                "fileRemoved",
                result.fileRemoved(),
                "refs",
                result.refs(),
                "detail",
                detail);
    }

    /** Removes a project of this machine alone, refusing the organization's and the built-in. */
    static Map<String, Object> removeProject(PoreloContext context, RemoveProjectRequest request)
            throws java.io.IOException {
        final String name = request.name();
        final org.fuin.porelo.app.project.ProjectRemoving.Result result;
        try {
            result =
                    new org.fuin.porelo.app.project.ProjectRemoving(context)
                            .remove(
                                    new org.fuin.porelo.app.project.ProjectRemoving.Request(
                                            name, request.previewed(), request.forced()));
        } catch (org.fuin.porelo.app.project.ProjectRemoving.NotAllowed ex) {
            throw ProjectRefusals.notAllowed(ex);
        }
        final org.fuin.porelo.app.project.ProjectDeletion.Result deleted = result.deletion();
        if (deleted.outcome() == org.fuin.porelo.app.project.ProjectDeletion.Outcome.BUILT_IN) {
            throw ProjectRefusals.failed(deleted.detail());
        }
        if (deleted.outcome()
                == org.fuin.porelo.app.project.ProjectDeletion.Outcome.NO_SUCH_PROJECT) {
            throw ProjectRefusals.noSuchProject(name);
        }
        final List<Map<String, Object>> keys =
                result.keys().stream()
                        .map(org.fuin.porelo.app.model.LeftDeployKeys.Key::asMap)
                        .toList();
        return Map.of(
                "outcome",
                deleted.outcome().name(),
                "keys",
                keys,
                "signer",
                messageKey(context),
                "unreviewed",
                deleted.unreviewed(),
                "running",
                deleted.running(),
                // What goes and what is deliberately left alone, filled for a
                // refusal too, so the cost stands beside the reason. The call
                // this replaced answered both, and a removal that cannot say
                // what it takes is weaker than the one it replaced.
                "removes",
                deleted.removes().stream()
                        .map(
                                removal ->
                                        Map.<String, Object>of(
                                                "kind", removal.kind(), "what", removal.what()))
                        .toList(),
                "keeps",
                deleted.keeps(),
                "detail",
                deleted.detail() == null ? "" : deleted.detail());
    }
}
