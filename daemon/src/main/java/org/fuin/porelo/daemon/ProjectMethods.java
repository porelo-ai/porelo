package org.fuin.porelo.daemon;

import static org.fuin.porelo.daemon.PoreloDaemon.INTERFACE;
import static org.fuin.porelo.daemon.PoreloDaemon.messageKey;
import static org.fuin.porelo.daemon.PoreloDaemon.projectFile;
import static org.fuin.porelo.daemon.PoreloDaemon.sleep;
import static org.fuin.porelo.daemon.VarlinkParameters.address;
import static org.fuin.porelo.daemon.VarlinkParameters.empty;
import static org.fuin.porelo.daemon.VarlinkParameters.flag;
import static org.fuin.porelo.daemon.VarlinkParameters.text;
import static org.fuin.porelo.daemon.WireRows.hosts;
import static org.fuin.porelo.daemon.WireRows.projectRow;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.app.model.ProjectInventory;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.app.task.TaskControl;
import org.fuin.porelo.wire.varlink.Allowed;
import org.fuin.porelo.wire.varlink.VarlinkException;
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
        return new ProjectInventory(context)
                .projects().stream().map(summary -> projectRow(context, summary, hosts)).toList();
    }

    /** Asks the installed ecosystem adapters; a test installs stub ones. */
    private static org.fuin.porelo.app.model.DefaultProposal proposals(
            final PoreloContext context) {
        return new org.fuin.porelo.app.model.DefaultProposal(
                context, org.fuin.porelo.app.model.EcosystemDetector.INSTALLED);
    }

    /** One step of a proposal, which may be refused. */
    @FunctionalInterface
    private interface Proposing<T> {
        T run()
                throws org.fuin.porelo.app.model.DefaultProposal.NotProposable,
                        org.fuin.porelo.app.model.DefaultProposal.NoSuchRepository,
                        java.io.IOException;
    }

    /** Runs a step of a proposal, each refusal its named error. */
    private static <T> T proposing(final Proposing<T> step) {
        try {
            return step.run();
        } catch (org.fuin.porelo.app.model.DefaultProposal.NotProposable ex) {
            throw new VarlinkException(INTERFACE + ".NotProposable", Map.of("reason", ex.reason()));
        } catch (org.fuin.porelo.app.model.DefaultProposal.NoSuchRepository ex) {
            throw new VarlinkException(
                    INTERFACE + ".NoSuchDefaultRepository",
                    Map.of("name", String.valueOf(ex.getMessage())));
        } catch (org.fuin.porelo.ecosystem.api.EcosystemException ex) {
            throw new VarlinkException(
                    INTERFACE + ".EcosystemsNotListed",
                    Map.of(
                            "detail",
                            org.fuin.porelo.vault.RegistryText.printable(
                                    String.valueOf(ex.getMessage()))));
        } catch (java.io.IOException ex) {
            throw new VarlinkException(
                    INTERFACE + ".Failed",
                    Map.of(
                            "message",
                            org.fuin.porelo.vault.RegistryText.printable(
                                    FileFailure.said("no proposal could be made", ex))));
        }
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

    /**
     * Registers this area's methods.
     *
     * @param server Where.
     * @param context The machine.
     * @param inventory The daemon's one task inventory.
     * @param control The daemon's one task control.
     */
    @SuppressWarnings("unused")
    static void register(
            VarlinkServer server,
            PoreloContext context,
            TaskInventory inventory,
            TaskControl control) {
        registerProjectWatchesAndProposals(server, context);
        registerProposalTakingAndProjectFiles(server, context, inventory);
    }

    private static void registerProjectWatchesAndProposals(
            VarlinkServer server, PoreloContext context) {

        server.method(
                "WatchProjects",
                Allowed.OWNER_OR_TASK,
                (caller, parameters, replies) -> handleWatchProjects(context, parameters, replies));

        server.method(
                "Projects",
                Allowed.OWNER_OR_TASK,
                (caller, parameters, replies) -> {
                    // The path in each answer is the one thing a client cannot work out: over a
                    // forwarded socket there is no filesystem on this side to look in, and every
                    // gate method takes one.
                    replies.last(Map.of("projects", projectRows(context)));
                });

        server.method(
                "TakeProject",
                Allowed.OWNER,
                (caller, parameters, replies) -> handleTakeProject(context, parameters, replies));

        server.method(
                "RestoreBackup",
                Allowed.OWNER,
                (caller, parameters, replies) -> handleRestoreBackup(context, parameters, replies));

        server.method(
                "DeleteBackup",
                Allowed.OWNER,
                (caller, parameters, replies) -> handleDeleteBackup(context, parameters, replies));

        server.method(
                "SyncUpstream",
                Allowed.OWNER,
                (caller, parameters, replies) -> handleSyncUpstream(context, parameters, replies));

        server.method(
                "Backups",
                Allowed.OWNER,
                (caller, parameters, replies) -> handleBackups(context, parameters, replies));

        server.method(
                "HostKeys",
                Allowed.OWNER,
                (caller, parameters, replies) -> handleHostKeys(context, parameters, replies));

        server.method(
                "TrustHostKey",
                Allowed.OWNER,
                (caller, parameters, replies) -> handleTrustHostKey(context, parameters, replies));

        server.method(
                "DefaultRepositories",
                Allowed.OWNER,
                (caller, parameters, replies) ->
                        handleDefaultRepositories(context, parameters, replies));

        server.method(
                "AddToDefault",
                Allowed.OWNER,
                (caller, parameters, replies) -> handleAddToDefault(context, parameters, replies));

        server.method(
                "ProposeProject",
                Allowed.OWNER,
                (caller, parameters, replies) ->
                        handleProposeProject(context, parameters, replies));
    }

    private static void registerProposalTakingAndProjectFiles(
            VarlinkServer server, PoreloContext context, TaskInventory inventory) {

        server.method(
                "TakeProposal",
                Allowed.OWNER,
                (caller, parameters, replies) -> handleTakeProposal(context, parameters, replies));

        server.method(
                "RemoveFromDefault",
                Allowed.OWNER,
                (caller, parameters, replies) ->
                        handleRemoveFromDefault(context, parameters, replies));

        server.method(
                "NamedDefaultRepositories",
                Allowed.OWNER,
                (caller, parameters, replies) ->
                        handleNamedDefaultRepositories(context, parameters, replies));

        server.method(
                "LeaveDefault",
                Allowed.OWNER,
                (caller, parameters, replies) ->
                        replies.last(leaveDefault(context, inventory, parameters)));

        server.method(
                "Prune",
                Allowed.OWNER,
                (caller, parameters, replies) -> handlePrune(context, parameters, replies));

        // Everything of a project, or of the account, in one step: the same code as 'porelo clear',
        // so the terminal and an interface clear the same things and answer them in the same words.
        server.method(
                "Clear",
                Allowed.OWNER,
                (caller, parameters, replies) -> handleClear(context, parameters, replies));

        server.method(
                "RemoveProject",
                Allowed.OWNER,
                (caller, parameters, replies) -> replies.last(removeProject(context, parameters)));

        // Tasks1 retains retired methods so existing clients receive a named refusal.
        server.method(
                "DeployKey",
                Allowed.OWNER,
                (caller, parameters, replies) -> handleDeployKey(context, parameters, replies));

        server.method(
                "ProjectFileSchema",
                Allowed.OWNER_OR_TASK,
                (caller, parameters, replies) -> handleProjectFileSchema(parameters, replies));

        // What a start that names no model would run on, per provider, so a client shows it first.
        server.method(
                "ProviderModels",
                Allowed.OWNER_OR_TASK,
                (caller, parameters, replies) ->
                        handleProviderModels(context, parameters, replies));

        server.method(
                "CheckProjectFile",
                Allowed.OWNER,
                (caller, parameters, replies) ->
                        handleCheckProjectFile(context, parameters, replies));
    }

    /** Answers {@code WatchProjects}. */
    private static void handleWatchProjects(
            PoreloContext context,
            java.util.Map<String, Object> parameters,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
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
            java.util.Map<String, Object> parameters,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {
        replies.last(
                taken(
                        context,
                        text(parameters, "project"),
                        org.fuin.porelo.app.model.OrganizationProjects.of(context),
                        org.fuin.porelo.app.task.ProjectTaking::take));
    }

    /** Answers {@code RestoreBackup}. */
    private static void handleRestoreBackup(
            PoreloContext context,
            java.util.Map<String, Object> parameters,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        final org.fuin.porelo.app.gate.BackupRestore.Result result =
                org.fuin.porelo.app.gate.BackupRestore.restore(
                        context,
                        text(parameters, "project"),
                        empty(parameters, "repository"),
                        java.nio.file.Path.of(text(parameters, "bundle")),
                        flag(parameters, "dryRun"),
                        flag(parameters, "force"));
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
            java.util.Map<String, Object> parameters,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        final var result =
                new org.fuin.porelo.app.project.BackupDeleting(context)
                        .delete(
                                new org.fuin.porelo.app.project.BackupDeleting.Request(
                                        text(parameters, "project"),
                                        java.nio.file.Path.of(text(parameters, "bundle"))
                                                .toAbsolutePath(),
                                        flag(parameters, "dryRun")));
        replies.last(backupDeleted(result));
    }

    /** Answers {@code SyncUpstream}. */
    private static void handleSyncUpstream(
            PoreloContext context,
            java.util.Map<String, Object> parameters,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        final org.fuin.porelo.app.project.UpstreamSync.Result result =
                org.fuin.porelo.app.project.UpstreamSync.sync(
                        context, text(parameters, "project"), empty(parameters, "repository"));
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
            java.util.Map<String, Object> parameters,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        replies.last(
                Map.of(
                        "backups",
                        new org.fuin.porelo.app.base.BackupRecords(
                                        context.paths().gate().backupRecords())
                                        .of(
                                                org.fuin.porelo.app.model.GateSupport.recordKey(
                                                        text(parameters, "project"),
                                                        text(parameters, "repository").isEmpty()
                                                                ? text(parameters, "project")
                                                                : text(parameters, "repository")))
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
            java.util.Map<String, Object> parameters,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        // What a host offers, so a person can compare it with what they were told.
        // Shown, never recorded: recording is TrustHostKey, and it takes the
        // fingerprint back.
        final String host = hostName(parameters);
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
            java.util.Map<String, Object> parameters,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        // The fingerprint comes from the person: they were shown what the host offered
        // and compared it with what they were told out of band. Asking the host again
        // here is not a second opinion - it stops a key that arrived in between from
        // being the one written down.
        final String host = hostName(parameters);
        final org.fuin.porelo.app.model.HostKeys.Offered recorded;
        try {
            recorded =
                    org.fuin.porelo.app.model.HostKeys.trust(
                            context, host, text(parameters, "fingerprint"));
        } catch (java.io.IOException ex) {
            throw new VarlinkException(
                    INTERFACE + ".Failed",
                    Map.of(
                            "message",
                            FileFailure.said(
                                    "the host key of " + host + " cannot be recorded", ex)));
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
            PoreloContext context,
            java.util.Map<String, Object> parameters,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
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
            java.util.Map<String, Object> parameters,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        try {
            final org.fuin.porelo.app.model.DefaultProject.Entry entry =
                    new org.fuin.porelo.app.model.DefaultProject(context)
                            .add(address(parameters, "upstream"), empty(parameters, "name"), "");
            replies.last(Map.of("repository", defaultRow(context, entry)));
        } catch (org.fuin.porelo.app.model.DefaultProject.Refused ex) {
            throw new VarlinkException(
                    INTERFACE + ".Failed", Map.of("message", String.valueOf(ex.getMessage())));
        }
    }

    /** Answers {@code ProposeProject}. */
    private static void handleProposeProject(
            PoreloContext context,
            java.util.Map<String, Object> parameters,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        if (!replies.streaming()) {
            throw new VarlinkException(
                    INTERFACE + ".StreamRequired", Map.of("method", "ProposeProject"));
        }
        final Map<String, Object> proposal =
                proposing(
                        () -> {
                            try {
                                return proposals(context)
                                        .propose(
                                                text(parameters, "project"),
                                                text(parameters, "repository"),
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
            java.util.Map<String, Object> parameters,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        final org.fuin.porelo.app.model.DefaultProposal.Choice choice;
        try {
            choice =
                    org.fuin.porelo.app.model.DefaultProposal.Choice.valueOf(
                            text(parameters, "choice"));
        } catch (IllegalArgumentException ex) {
            throw new VarlinkException(
                    "org.varlink.service.InvalidParameter", Map.of("parameter", "choice"));
        }
        final org.fuin.porelo.app.model.DefaultProposal.Taken taken =
                proposing(
                        () ->
                                proposals(context)
                                        .take(
                                                text(parameters, "project"),
                                                text(parameters, "repository"),
                                                choice));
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
            java.util.Map<String, Object> parameters,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        final List<org.fuin.porelo.app.model.LeftDeployKeys.Key> forgotten =
                new org.fuin.porelo.app.model.DefaultProject(context)
                        .remove(text(parameters, "name"));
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
            PoreloContext context,
            java.util.Map<String, Object> parameters,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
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
            java.util.Map<String, Object> parameters,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {
        replies.last(
                new org.fuin.porelo.app.project.Prune(context)
                        .run(flag(parameters, "apply"), flag(parameters, "includingWork"))
                        .asMap());
    }

    /** Answers {@code Clear}. */
    private static void handleClear(
            PoreloContext context,
            java.util.Map<String, Object> parameters,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        final String project = empty(parameters, "project");
        final org.fuin.porelo.app.project.Clearing clearing =
                new org.fuin.porelo.app.project.Clearing(context);
        final org.fuin.porelo.app.project.Clearing.Result result =
                project == null
                        ? clearing.account(flag(parameters, "dryRun"), flag(parameters, "force"))
                        : clearing.project(
                                project, flag(parameters, "dryRun"), flag(parameters, "force"));
        replies.last(result.asMap());
    }

    /** Answers {@code DeployKey}. */
    private static void handleDeployKey(
            PoreloContext context,
            java.util.Map<String, Object> parameters,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        final String host = deployKeyHost(context, parameters);
        throw new VarlinkException(
                INTERFACE + ".DeployKeyRefused",
                Map.of(
                        "message",
                        "Porelo makes no deploy keys; git reaches the repository with your own ssh key (an ssh address) or your token declared as a credential for "
                                + host
                                + " (an https address)"));
    }

    /** Answers {@code ProjectFileSchema}. */
    private static void handleProjectFileSchema(
            java.util.Map<String, Object> parameters,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {
        replies.last(
                Map.of(
                        "sections", org.fuin.porelo.core.project.ProjectReader.schema(),
                        "open", org.fuin.porelo.core.project.ProjectReader.openSections(),
                        "keys",
                                org.fuin.porelo.core.project.ProjectReader.keys().stream()
                                        .map(org.fuin.porelo.core.project.ProjectKey::asMap)
                                        .toList()));
    }

    /** Answers {@code ProviderModels}. */
    private static void handleProviderModels(
            PoreloContext context,
            java.util.Map<String, Object> parameters,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        final java.nio.file.Path file = projectFile(parameters, context);
        final List<org.fuin.porelo.app.model.ModelChoice.ProviderModel> models;
        try {
            models =
                    org.fuin.porelo.app.model.ModelChoice.defaults(
                            context, file, empty(parameters, "repository"));
        } catch (final org.fuin.porelo.core.project.ProjectException ex) {
            throw new VarlinkException(
                    INTERFACE + ".Failed", Map.of("message", String.valueOf(ex.getMessage())));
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
            java.util.Map<String, Object> parameters,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {
        // Which methods an MCP endpoint may carry only the daemon knows.
        replies.last(
                McpTaskSockets.checked(
                        org.fuin.porelo.app.project.ProjectFileCheck.check(
                                        context, text(parameters, "text"))
                                .asMap(),
                        text(parameters, "text")));
    }

    private static String deployKeyHost(
            final PoreloContext context, final Map<String, Object> parameters) {
        String upstream = text(parameters, "upstream");
        final String name = text(parameters, "project");
        try {
            final org.fuin.porelo.core.project.Project project = GateSupport.byName(context, name);
            final org.fuin.porelo.core.project.Repository repository =
                    GateSupport.repository(project, empty(parameters, "repository"));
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
        final String host = org.fuin.porelo.app.base.GitCredentialNames.hostOf(upstream);
        return host == null ? "<host>" : host;
    }

    /**
     * Reads the host a call names, on its port, as every answer names it.
     *
     * @param parameters What the call carried.
     * @return {@code host}, or {@code host:port} off port 22.
     * @throws VarlinkException {@code InvalidParameter} for a value that is no host.
     */
    private static String hostName(final Map<String, Object> parameters) {
        try {
            return org.fuin.porelo.app.model.HostKeys.Address.of(address(parameters, "host"))
                    .name();
        } catch (IllegalArgumentException ex) {
            throw new VarlinkException(
                    "org.varlink.service.InvalidParameter", Map.of("parameter", "host"));
        }
    }

    /**
     * Takes a repository out of 'default' on the person's word, refusing one a task of 'default'
     * still works on and a name 'default' does not have.
     */
    static Map<String, Object> leaveDefault(
            final PoreloContext context,
            final TaskInventory inventory,
            final Map<String, Object> parameters) {
        final String name = text(parameters, "name");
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
                    throw new VarlinkException(
                            INTERFACE + ".DefaultRepositoryInUse",
                            Map.of("name", used.repository(), "tasks", used.tasks()));
            case org.fuin.porelo.app.model.DefaultNamed.Removal.NotThere missing ->
                    throw new VarlinkException(
                            INTERFACE + ".NoSuchDefaultRepository",
                            Map.of("name", missing.repository()));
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
    static Map<String, Object> removeProject(PoreloContext context, Map<String, Object> parameters)
            throws java.io.IOException {
        final String name = text(parameters, "name");
        final org.fuin.porelo.app.project.ProjectRemoving.Result result;
        try {
            result =
                    new org.fuin.porelo.app.project.ProjectRemoving(context)
                            .remove(
                                    new org.fuin.porelo.app.project.ProjectRemoving.Request(
                                            name,
                                            flag(parameters, "dryRun"),
                                            flag(parameters, "force")));
        } catch (org.fuin.porelo.app.project.ProjectRemoving.NotAllowed ex) {
            throw new VarlinkException(
                    INTERFACE + ".NotAllowed", Map.of("message", String.valueOf(ex.getMessage())));
        }
        final org.fuin.porelo.app.project.ProjectDeletion.Result deleted = result.deletion();
        if (deleted.outcome() == org.fuin.porelo.app.project.ProjectDeletion.Outcome.BUILT_IN) {
            throw new VarlinkException(
                    INTERFACE + ".Failed", Map.of("message", String.valueOf(deleted.detail())));
        }
        if (deleted.outcome()
                == org.fuin.porelo.app.project.ProjectDeletion.Outcome.NO_SUCH_PROJECT) {
            throw new VarlinkException(INTERFACE + ".NoSuchProject", Map.of("project", name));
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
