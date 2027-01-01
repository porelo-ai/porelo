package org.fuin.porelo.app.task;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.fuin.porelo.agent.api.InstalledAgent;
import org.fuin.porelo.agent.api.InstalledAgents;
import org.fuin.porelo.app.account.DefaultProject;
import org.fuin.porelo.app.account.HostKeys;
import org.fuin.porelo.app.account.OrganizationProjects;
import org.fuin.porelo.app.agents.AgentChoice;
import org.fuin.porelo.app.base.Destination;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.cli.CliErrors;
import org.fuin.porelo.app.kernel.OwnRepository;
import org.fuin.porelo.app.kernel.SelectedProvider;
import org.fuin.porelo.app.messaging.HostPerson;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.app.model.GoesOnIn;
import org.fuin.porelo.app.model.HostCentral;
import org.fuin.porelo.app.model.HostForgeAddress;
import org.fuin.porelo.app.model.ImageChoice;
import org.fuin.porelo.app.model.MirrorFile;
import org.fuin.porelo.app.model.MissingCredential;
import org.fuin.porelo.app.model.ModelChoice;
import org.fuin.porelo.app.model.OnlineStart;
import org.fuin.porelo.app.model.ProviderCredentials;
import org.fuin.porelo.app.model.RepositoryOwnSettings;
import org.fuin.porelo.app.model.RepositorySettingsSignature;
import org.fuin.porelo.app.model.RepositorySettingsText;
import org.fuin.porelo.app.model.TaskBase;
import org.fuin.porelo.app.model.UpstreamProbe;
import org.fuin.porelo.app.model.WorkTarget;
import org.fuin.porelo.app.taskstate.TaskGiven;
import org.fuin.porelo.app.taskstate.TaskIdentities;
import org.fuin.porelo.app.vault.CredentialChoice;
import org.fuin.porelo.app.vault.ProviderSignIn;
import org.fuin.porelo.core.process.CalledOff;
import org.fuin.porelo.core.process.StepLog;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.jspecify.annotations.Nullable;

/**
 * Whether work could start here, and if not, what somebody has to do about it.
 *
 * <p><strong>Asked before anything is created, and answered from one place.</strong> Until this
 * existed, the only way to find out was to start a task and read what came back: an exit code and a
 * stream of prose. Parsing that to learn which credential was missing is parsing prose for a
 * decision, which is the thing this contract refuses everywhere else.
 *
 * <p>The rule needs four inputs and a client has one of them - the agent's own declaration, the
 * providers installed here, the run's overrides, and what the vault currently holds. The last is
 * why a field on {@code Agent} could not have answered it: a vault written before credentials were
 * keyed by provider still answers under the agent's own name, so <em>which name to look for depends
 * on what the vault already holds</em>, and a client intersecting two lists would report a missing
 * credential for precisely the vault that has one.
 *
 * <p>Every decision here is delegated rather than restated - {@link AgentChoice#considerAgent},
 * {@link SelectedProvider#consider}, {@link CredentialWiring#credentialUnavailable} - so this and
 * an actual launch cannot come to different conclusions.
 */
public final class StartCheck {

    /**
     * The reasoning effort the check in progress would hand Start, bound for its duration only: the
     * one answer that needs it is given where the agent is settled, several calls down.
     */
    private static final ScopedValue<String> EFFORT = ScopedValue.newInstance();

    /**
     * Settles everything a start would, from the choices it would be made with, and answers whether
     * it could start. The options are only checked; no workspace or task is started.
     *
     * <p><strong>The repository has to be checked here or the promise breaks.</strong> This check
     * exists so that an answer of READY and a Start that refuses cannot disagree, and starting a
     * task now always names a repository. A check that skipped it would tell an interface to enable
     * its button and let the start fail a second later, which is the exact failure this method was
     * written to remove.
     *
     * <p>Each option has its rule, asked in the order Start refuses them: the reasoning effort is
     * bound for the whole check, then the files given, a start that reads one repository, a start
     * that reads every repository, the short spelling, and then the rest as Start settles it. The
     * first refusal is the answer.
     *
     * @param context Where the agents, providers and vault come from.
     * @param request The choices; see {@link StartCheckRequest} for each.
     * @return What was found.
     */
    public static Result check(final PoreloContext context, final StartCheckRequest request) {
        final String unclear = LaunchRequest.upstreamRefusal(request.upstream());
        if (unclear != null) {
            return refused(Outcome.UPSTREAM_UNREADABLE, unclear);
        }
        final String effort = request.effort();
        final java.util.function.Supplier<Result> checked =
                () -> classed(context, request, StartCheck::givenRule);
        final Result found =
                effort == null
                        ? checked.get()
                        : ScopedValue.where(EFFORT, effort).call(checked::get);
        // Whatever took the interrupt for an answer further down, none is given.
        CalledOff.check();
        return found;
    }

    /**
     * Asks in the class the start chose: for an online one on the entry and at the address it would
     * settle, as if they were there. A class a file names, and an online start that cannot be, are
     * answered before a repository is probed.
     */
    private static Result classed(
            final PoreloContext context,
            final StartCheckRequest request,
            final java.util.function.BiFunction<PoreloContext, StartCheckRequest, Result> rest) {
        final Path file = request.projectFile();
        final String repository = request.repository();
        final String project;
        try {
            project = file == null ? "" : context.projectReader().read(file).name();
        } catch (final RuntimeException ex) {
            CalledOff.passOn(ex);
            // The rest answers a file that does not read.
            return rest.apply(context, request);
        }
        try {
            if (request.online()) {
                if (request.goesOnIn() != null) {
                    return pullRequestRefused(LaunchRequest.goesOnInBeside("--online"));
                }
                OnlineChoice.refuseBeside(
                        !request.needsRepository(),
                        request.readOnly(),
                        request.allRepositories(),
                        request.upstream(),
                        request.checkout() != null || !request.sources().isEmpty());
                final OnlineStart start = OnlineStart.of(context, project, repository);
                OnlineChoice.refuseExisting(context, project, request.taskName());
                StartNeeds.of(context).refuseOnline(start.address());
                return start.asked(
                        (viewed, name) ->
                                rest.apply(
                                        viewed,
                                        request.toBuilder()
                                                .repository(name)
                                                .online(false)
                                                .build()));
            }
            if (DefaultProject.is(project) && repository != null) {
                RepositoryOwnSettings.refuseClass(context, repository);
            }
        } catch (final StartNeeds.Missing ex) {
            return lacking(ex);
        } catch (final OnlineStart.Refused ex) {
            return onlineRefused(String.valueOf(ex.getMessage()));
        } catch (final org.fuin.porelo.core.project.ProjectException ex) {
            if (request.online()) {
                // Never asked as a guarded start instead.
                return onlineRefused(String.valueOf(ex.getMessage()));
            }
        }
        return rest.apply(context, request);
    }

    /**
     * Answers a start that lacks the key that certifies it or a credential at its forge.
     *
     * @param missing What it lacks, in the words the start refuses with.
     * @return The answer.
     */
    public static Result lacking(final StartNeeds.Missing missing) {
        return refused(
                        missing.need() == null
                                ? Outcome.SIGNING_KEY_MISSING
                                : Outcome.FORGE_CREDENTIAL_MISSING,
                        String.valueOf(missing.getMessage()))
                .needing(missing);
    }

    /**
     * Answers a start that cannot be online, or whose repository's files choose a class.
     *
     * @param detail Why, in the words the start refuses with.
     * @return The answer.
     */
    public static Result onlineRefused(final String detail) {
        return refused(Outcome.ONLINE_REFUSED, detail);
    }

    /**
     * As {@link #check(PoreloContext, StartCheckRequest)}, and once everything else is ready reads
     * the pull request the task would go on in, as Start does.
     *
     * @param context Where the agents, providers and vault come from.
     * @param request The choices.
     * @param pullRequests Reads the pull request.
     * @return What was found.
     */
    public static Result check(
            final PoreloContext context,
            final StartCheckRequest request,
            final GoesOnIn.Reader pullRequests) {
        final Result found =
                classed(
                        context,
                        request,
                        (viewed, asked) ->
                                goingOn(viewed, check(viewed, asked), asked, pullRequests));
        CalledOff.check();
        return found;
    }

    /**
     * Refuses a pull request the task cannot go on in, asked last, since it is read at its forge.
     */
    static Result goingOn(
            final PoreloContext context,
            final Result rest,
            final StartCheckRequest request,
            final GoesOnIn.Reader pullRequests) {
        final String address = request.goesOnIn();
        final @Nullable Path projectFile = request.projectFile();
        final @Nullable String repository = request.repository();
        if (rest.outcome() != Outcome.READY
                || address == null
                || projectFile == null
                || repository == null) {
            return rest;
        }
        final org.fuin.porelo.core.project.Project project =
                context.projectReader().read(projectFile);
        final org.fuin.porelo.core.project.Repository chosen =
                GateSupport.repository(project, repository);
        final @Nullable String taskName = request.taskName();
        if (taskName != null
                && new TaskIdentities(context).lookup(taskName, project.name())
                        instanceof TaskIdentities.Found) {
            return pullRequestRefused(
                    "the task '" + taskName + "' is there and keeps the branch it started on");
        }
        final GoesOnIn found;
        try {
            found = pullRequests.read(project, chosen, address);
        } catch (final GoesOnIn.Refused ex) {
            return pullRequestRefused(String.valueOf(ex.getMessage()));
        }
        final String refused = TaskBranch.goingOnRefusal(project, chosen.name(), found.branch());
        if (refused != null) {
            return pullRequestRefused(refused);
        }
        final WorkTarget target =
                WorkTarget.ofStart(context, project, chosen, found.branch(), false);
        // No container of its own to leave out: the task is not there.
        final String holder =
                TaskBranch.heldBy(
                        context,
                        project.name(),
                        chosen.name(),
                        target == null ? "" : target.address(),
                        found.branch(),
                        "");
        return holder == null
                ? rest
                : pullRequestRefused(TaskBranch.goingOnHeld(found.branch(), holder));
    }

    /**
     * Answers a start that cannot go on in the pull request it names.
     *
     * @param detail Why, in the words the start refuses with.
     * @return The answer.
     */
    public static Result pullRequestRefused(final String detail) {
        return refused(Outcome.PULL_REQUEST_REFUSED, detail);
    }

    /** The files given are refused first, then a start that reads one repository is settled. */
    private static Result givenRule(final PoreloContext context, final StartCheckRequest request) {
        final LandedBase landed = request.fromLanded();
        final String landedRefused =
                LaunchRequest.landedRefusal(
                        landed,
                        request.from() != null,
                        request.upstream(),
                        !request.needsRepository(),
                        request.allRepositories(),
                        request.readOnly(),
                        !request.sources().isEmpty() || request.checkout() != null);
        if (landedRefused != null) {
            return landedRefused(landedRefused);
        }
        final String goingOnRefused =
                LaunchRequest.goesOnInRefusal(
                        request.goesOnIn(),
                        request.from() != null,
                        landed,
                        request.branch(),
                        request.upstream(),
                        !request.needsRepository(),
                        request.allRepositories(),
                        request.readOnly(),
                        !request.sources().isEmpty() || request.checkout() != null,
                        request.online());
        if (goingOnRefused != null) {
            return pullRequestRefused(goingOnRefused);
        }
        final String givenRefused = TaskGiven.refusal(request.given());
        if (givenRefused != null) {
            return refused(Outcome.GIVEN_REFUSED, "--given: " + givenRefused);
        }
        if (!request.sources().isEmpty() || request.checkout() != null) {
            return checkoutRule(context, request);
        }
        if (request.readOnly()) {
            return readOnlyRule(context, request);
        }
        return allRepositoriesRule(context, request);
    }

    /**
     * What is still open about the agent, its provider or its credential. None of it says anything
     * of the repositories, which are checked beside it, so that a person hears of them before
     * choosing an agent.
     */
    private static final java.util.Set<Outcome> AGENT_OPEN =
            java.util.EnumSet.of(
                    Outcome.NO_AGENT,
                    Outcome.UNKNOWN_AGENT,
                    Outcome.SEVERAL_AGENTS,
                    Outcome.NO_PROVIDER_CHOSEN,
                    Outcome.UNKNOWN_PROVIDER,
                    Outcome.WRONG_DIALECT,
                    Outcome.UNKNOWN_TO_AGENT,
                    Outcome.CREDENTIAL_MISSING,
                    Outcome.CREDENTIAL_UNUSABLE);

    /**
     * Settles a start in a checkout it has to make first: its place, then all that holds for the
     * project's own agent, image and egress, then its repositories, which reaches the network.
     */
    private static Result checkoutRule(
            final PoreloContext context, final StartCheckRequest request) {
        final String refused =
                LaunchRequest.checkoutRefusal(
                        request.sources(),
                        request.checkout(),
                        request.repository(),
                        request.upstream(),
                        request.allRepositories(),
                        request.readOnly(),
                        !request.needsRepository(),
                        request.from() != null);
        if (refused != null) {
            throw new org.fuin.porelo.app.base.BadRequest(
                    request.sources().isEmpty() ? "sources" : "checkout");
        }
        final NewCheckout checkout =
                java.util.Objects.requireNonNull(request.checkout(), "sources come with one");
        final Result first = machine(context, request);
        if (first != null) {
            return first;
        }
        final org.fuin.porelo.core.project.Project project;
        try {
            project =
                    context.projectReader()
                            .read(
                                    java.util.Objects.requireNonNull(
                                            request.projectFile(), "a start names its project"));
        } catch (final org.fuin.porelo.core.project.ProjectException ex) {
            // Refused as itself by the checks every start goes through.
            return shortNameRule(context, plain(request));
        }
        final NewCheckouts checkouts = new NewCheckouts(context);
        try {
            checkouts.place(project, checkout);
        } catch (final NewCheckouts.Refused ex) {
            return Result.checkout(ex);
        }
        final Result rest = shortNameRule(context, plain(request));
        // A shut vault may hold what reads the repositories: they are asked once it is open.
        if (rest.outcome() != Outcome.READY
                && (!AGENT_OPEN.contains(rest.outcome())
                        || context.readableCredentials().isEmpty())) {
            return rest;
        }
        final String taskName = request.taskName();
        final String branch;
        try {
            branch =
                    TaskBranch.settle(
                                    project,
                                    checkout.name(),
                                    taskName == null || taskName.isBlank()
                                            ? TaskNames.fromRepository(
                                                    context, project.name(), checkout.name())
                                            : taskName,
                                    project.parameters().resolve(request.parameters()),
                                    request.branch())
                            .name();
        } catch (final org.fuin.porelo.core.project.ProjectException ex) {
            return refused(Outcome.BRANCH_REFUSED, String.valueOf(ex.getMessage()));
        }
        return rest.sources(
                checkouts.checks(
                        project,
                        checkout.name(),
                        request.sources(),
                        branch,
                        CheckParts.WRITTEN,
                        request.keptFor(
                                context,
                                project.name(),
                                java.util.Objects.requireNonNull(
                                        request.projectFile(), "a start names its project"))));
    }

    /**
     * Answers a start on landed work that cannot be made.
     *
     * @param detail Why, in the words the start refuses with.
     * @return The answer.
     */
    public static Result landedRefused(final String detail) {
        return refused(Outcome.LANDED_REFUSED, detail);
    }

    /** The question as one for a start on the project's own agent, with no repository to name. */
    private static StartCheckRequest plain(final StartCheckRequest request) {
        return request.toBuilder()
                .sources(java.util.List.of())
                .checkout(null)
                .needsRepository(false)
                .branch(null)
                .build();
    }

    /**
     * Settles a start that reads every repository, or passes any other on to the short spelling.
     */
    private static Result allRepositoriesRule(
            final PoreloContext context, final StartCheckRequest request) {
        if (!request.allRepositories()) {
            return shortNameRule(context, request);
        }
        // From the options alone, as Start refuses them. Whether each repository can be read is
        // not asked: that reaches every upstream, and Start names each one it cannot read.
        final java.util.List<String> named = new java.util.ArrayList<>();
        final String repository = request.repository();
        if (repository != null && !repository.isBlank()) {
            named.add("--repository");
        }
        if (request.branch() != null) {
            named.add("--branch");
        }
        if (!request.needsRepository()) {
            named.add("--no-gate");
        }
        if (!named.isEmpty()) {
            return refused(
                    Outcome.ALL_REPOSITORIES_REFUSED, LaunchRequest.allRepositoriesBeside(named));
        }
        // Otherwise as a start without a gate: on the project's own repository's agent, image
        // and egress, with no repository to name and none behind a gate.
        final Result ungated =
                shortNameRule(
                        context,
                        request.toBuilder()
                                .repository(null)
                                .needsRepository(false)
                                .branch(null)
                                .build());
        // Its settings are its own repository's, as Start takes them: asked with none named, the
        // signature and the image this machine has not allowed were never asked about.
        return withSettings(
                context,
                ungated,
                request.projectFile(),
                ownRepositoryName(context.projectReader(), request.projectFile()));
    }

    /** Settles a start on its one repository read only, as Start settles it. */
    private static Result readOnlyRule(
            final PoreloContext context, final StartCheckRequest request) {
        final String refused =
                LaunchRequest.readOnlyRefusal(
                        request.allRepositories(),
                        request.branch(),
                        request.from(),
                        !request.needsRepository(),
                        request.upstream());
        if (refused != null) {
            return refused(Outcome.READ_ONLY_REFUSED, refused);
        }
        // Its repository is named as for any start: asked as one with a gate, an unnamed one is
        // NO_REPOSITORY_CHOSEN naming the choices. Named, the rest is answered as for a start on
        // it without a gate, with that repository's agent, image and egress.
        final String repository = request.repository();
        final boolean chosen = repository != null && !repository.isBlank();
        return shortNameRule(
                context, request.toBuilder().needsRepository(!chosen).branch(null).build());
    }

    /**
     * Preflights the same optional container spelling that the shared start records, then settles
     * the rest as Start does. Never asks the rules above again: a request that reaches here is
     * answered as one that reads no repository and every repository alike.
     */
    private static Result shortNameRule(
            final PoreloContext context, final StartCheckRequest request) {
        final @Nullable Path projectFile = request.projectFile();
        final @Nullable String repository = request.repository();
        final boolean needsRepository = request.needsRepository();

        final Result first = machine(context, request);
        if (first != null) {
            return first;
        }

        // One repository for its agent, as Start settles it.
        final org.fuin.porelo.core.project.Repository settled =
                settledRepository(
                        context.projectReader(), projectFile, repository, needsRepository);
        final Result chosen =
                CheckParts.WRITTEN.part(
                        StepLog.Name.CHECK_CREDENTIALS,
                        () -> agentAndCredentials(context, request, settled),
                        each -> each.outcome() == Outcome.READY);
        final Result answer =
                needsRepository
                        ? CheckParts.WRITTEN.part(
                                StepLog.Name.CHECK_UPSTREAM,
                                () ->
                                        withUpstream(
                                                context,
                                                withHost(context, chosen, projectFile, repository),
                                                projectFile,
                                                repository,
                                                request),
                                each -> each.outcome() == chosen.outcome())
                        : withoutAGate(context.projectReader(), chosen, projectFile, repository);
        final boolean onHost;
        try {
            onHost = new HostPerson(context).present();
        } catch (HostPerson.Refused ex) {
            // Readable at the first rules and no longer: refused as they refuse it.
            return refused(Outcome.HOST_UNREAD, String.valueOf(ex.getMessage()));
        }
        final Result built =
                withBuilds(
                        context,
                        answer,
                        projectFile,
                        needsRepository,
                        onHost,
                        OrganizationProjects.of(context),
                        settled);
        return needsRepository ? withSources(context, built, request) : built;
    }

    private static @Nullable Result machine(
            final PoreloContext context, final StartCheckRequest request) {
        return CheckParts.WRITTEN.<@Nullable Result>part(
                StepLog.Name.CHECK_MACHINE,
                () -> firstRules(context, request),
                refusal -> refusal == null);
    }

    /**
     * Settles the agent, its provider and its credential, the branch, the repository and its
     * settings.
     */
    private static Result agentAndCredentials(
            final PoreloContext context,
            final StartCheckRequest request,
            final org.fuin.porelo.core.project.@Nullable Repository settled) {
        final @Nullable Path projectFile = request.projectFile();
        final @Nullable String repository = request.repository();
        final boolean needsRepository = request.needsRepository();
        final Result checked =
                request.noAgent()
                        ? withoutAnAgent(context, request, settled)
                        : checkEverythingElse(
                                context,
                                projectFile,
                                request.agentName(),
                                request.providerName(),
                                request.credentialType(),
                                settled);
        final Result rest =
                needsRepository
                        ? onlineOffATasksBranch(
                                context,
                                request,
                                withBranch(
                                        context,
                                        checked,
                                        projectFile,
                                        repository,
                                        request.taskName(),
                                        request.parameters(),
                                        request.branch(),
                                        request.goesOnIn() != null))
                        : checked;
        return withSettings(
                context,
                withRepository(
                        context,
                        request.noAgent()
                                // Always a shell, which an ungranted credential only warns.
                                ? withDestinations(
                                        context,
                                        rest,
                                        projectFile,
                                        request.credentials(),
                                        org.fuin.porelo.app.account.RecordLending.of(context))
                                : withCredentials(
                                        context, rest, projectFile, request.credentials()),
                        projectFile,
                        repository,
                        needsRepository),
                projectFile,
                repository);
    }

    /**
     * What is asked before anything else, in Start's order: first what refuses the start whatever
     * the memory, then whether the task fits the person's memory on this host. Everything after it
     * may be reached only by a start that fits, so no other obstacle hides a short memory.
     *
     * @param context The machine.
     * @param request The choices.
     * @return The refusal, or {@code null} to go on.
     */
    private static @Nullable Result firstRules(
            final PoreloContext context, final StartCheckRequest request) {
        final @Nullable Path projectFile = request.projectFile();
        final @Nullable String taskName = request.taskName();
        final @Nullable String shortName = request.shortName();
        final java.util.Optional<String> badShort =
                org.fuin.porelo.core.project.ShortName.refusal(shortName);
        if (badShort.isPresent()) {
            return refused(Outcome.BAD_TASK_NAME, "short: " + badShort.orElseThrow());
        }
        final org.fuin.porelo.core.project.Project project = readable(context, projectFile);
        final TaskIdentities identities = new TaskIdentities(context);
        if (shortName != null && project != null && taskName != null) {
            final java.util.Optional<String> immutable =
                    TaskIdentities.shortNameRefusal(
                            identities.lookup(taskName, project.name()), shortName);
            if (immutable.isPresent()) {
                return refused(Outcome.BAD_TASK_NAME, immutable.orElseThrow());
            }
        }
        try {
            new HostPerson(context).present();
        } catch (HostPerson.Refused ex) {
            // As Start refuses every start on such a machine, whatever else it would answer.
            return refused(Outcome.HOST_UNREAD, String.valueOf(ex.getMessage()));
        }
        if (projectFile != null && !Files.isRegularFile(projectFile)) {
            return refused(Outcome.NO_PROJECT_FILE, "no project file at " + projectFile);
        }
        if (taskName != null) {
            // The rule Start refuses by, from the same method. The project's name is only needed
            // for the length; a file that cannot be read is Start's to report, not this check's.
            // A container name is taken as the task its identity names, as Start takes it.
            final String projectName = project == null ? "" : project.name();
            final java.util.Optional<String> badName =
                    identities.newTaskRefusal(
                            projectName,
                            project == null ? taskName : identities.taskOf(taskName, projectName));
            if (badName.isPresent()) {
                return refused(Outcome.BAD_TASK_NAME, badName.get());
            }
        }
        if (project == null) {
            // Start refuses it for its file, which no free memory changes.
            return null;
        }
        try {
            project.parameters().resolve(request.parameters());
        } catch (org.fuin.porelo.core.project.ProjectException ex) {
            return refused(Outcome.PARAMETER_REFUSED, String.valueOf(ex.getMessage()));
        }
        final java.util.Optional<org.fuin.porelo.runtime.ContainerSummary> kept =
                taskName == null
                        ? java.util.Optional.empty()
                        : keptContainer(context, taskName, project.name());
        final boolean up =
                kept.map(org.fuin.porelo.runtime.ContainerSummary::running).orElse(false);
        // A task that is there keeps the runtime it was made for, whatever the project says now.
        final java.util.Optional<StartResult.Refused> runtime =
                up
                        ? java.util.Optional.empty()
                        : kept.isPresent()
                                ? RuntimeCheck.here().refusalOf(kept.get().runtime())
                                : RuntimeCheck.here().refusal(project.runtime());
        if (runtime.isPresent()) {
            return refused(Outcome.RUNTIME_UNAVAILABLE, String.join("; ", runtime.get().detail()));
        }
        final String memoryShort = StartMemory.refusal(context, project.limits());
        return memoryShort == null || up ? null : refused(Outcome.MEMORY_SHORT, memoryShort);
    }

    /** Reads the project, or answers {@code null} where there is none or it does not read. */
    private static org.fuin.porelo.core.project.@Nullable Project readable(
            final PoreloContext context, final @Nullable Path projectFile) {
        if (projectFile == null || !Files.isRegularFile(projectFile)) {
            return null;
        }
        try {
            return context.projectReader().read(projectFile);
        } catch (RuntimeException ex) {
            CalledOff.passOn(ex);
            return null;
        }
    }

    /**
     * Finds the container of a task that is there: one that is up holds its memory, and Start
     * weighs none for it.
     */
    private static java.util.Optional<org.fuin.porelo.runtime.ContainerSummary> keptContainer(
            final PoreloContext context, final String taskName, final String project) {
        try {
            return new TaskIdentities(context).lookup(taskName, project)
                            instanceof TaskIdentities.Found found
                    ? context.containers().poreloTasks().stream()
                            .filter(task -> task.name().equals(found.identity().container()))
                            .findFirst()
                    : java.util.Optional.empty();
        } catch (org.fuin.porelo.core.process.CommandException ex) {
            CalledOff.passOn(ex);
            // Not known to be there, so it is weighed as a task that starts.
            return java.util.Optional.empty();
        }
    }

    /**
     * Refuses a start one of whose sources cannot take part, with what this machine has already.
     *
     * <p>Asked last and only when everything else is ready, as the upstream is: it reaches the
     * network. The start asks again on the commit it really starts from.
     */
    static Result withSources(
            final PoreloContext context, final Result rest, final StartCheckRequest request) {
        final @Nullable Path projectFile = request.projectFile();
        final @Nullable String repository = request.repository();
        if (rest.outcome() != Outcome.READY
                || projectFile == null
                || repository == null
                || repository.isBlank()) {
            return rest;
        }
        final org.fuin.porelo.core.project.Project project;
        final org.fuin.porelo.core.project.Repository chosen;
        final TaskBranch.Settled settled;
        final LandedBase from = request.fromLanded();
        String landed = null;
        final @Nullable String taskName = request.taskName();
        try {
            project = context.projectReader().read(projectFile);
            chosen = GateSupport.repository(project, repository);
            final String task =
                    taskName == null || taskName.isBlank()
                            ? TaskNames.fromRepository(context, project.name(), chosen.name())
                            : new TaskIdentities(context).taskOf(taskName, project.name());
            if (new TaskIdentities(context).lookup(task, project.name())
                    instanceof TaskIdentities.Found) {
                // A task that is there keeps the sources its own start settled, and its base.
                return from == null
                        ? rest
                        : landedRefused(
                                "the task '"
                                        + task
                                        + "' is there and keeps the base it started on");
            }
            if (request.goesOnIn() != null) {
                return withoutSubtrees(context, rest, project, chosen);
            }
            settled =
                    TaskBranch.settle(
                            context,
                            project,
                            chosen,
                            task,
                            project.parameters().resolve(request.parameters()),
                            request.branch(),
                            request.from(),
                            from != null);
            if (from != null) {
                landed =
                        org.fuin.porelo.gate.GitGate.landedBase(
                                        GateSupport.mirror(context, project, chosen),
                                        task,
                                        from.task(),
                                        from.branch(),
                                        from.commit())
                                .commit();
            }
        } catch (final org.fuin.porelo.gate.LandedBaseRefused ex) {
            return landedRefused(String.valueOf(ex.getMessage()));
        } catch (final org.fuin.porelo.core.project.ProjectException ex) {
            // Refused as itself by the checks before this one.
            return rest;
        }
        try {
            return rest.sources(
                    org.fuin.porelo.app.task.SourceStart.before(
                                    context,
                                    project,
                                    chosen,
                                    request.from(),
                                    landed,
                                    settled.name(),
                                    request.keptFor(context, project.name(), projectFile))
                            .checks());
        } catch (final org.fuin.porelo.gate.GateException
                | org.fuin.porelo.core.process.CommandException
                | org.fuin.porelo.app.model.SubtreeSources.Unusable ex) {
            CalledOff.passOn(ex);
            return sourcesUnread(ex);
        }
    }

    /** Refuses a repository made of subtrees, which no start goes on in a pull request of. */
    private static Result withoutSubtrees(
            final PoreloContext context,
            final Result rest,
            final org.fuin.porelo.core.project.Project project,
            final org.fuin.porelo.core.project.Repository repository) {
        try {
            return SourceStart.ofSubtrees(context, project, repository)
                    ? pullRequestRefused(TaskBranch.OF_SUBTREES)
                    : rest;
        } catch (final org.fuin.porelo.gate.GateException
                | org.fuin.porelo.core.process.CommandException ex) {
            CalledOff.passOn(ex);
            return sourcesUnread(ex);
        }
    }

    /** The start would fail on it too; a question is answered, never broken off. */
    private static Result sourcesUnread(final RuntimeException ex) {
        return refused(Outcome.SOURCES_REFUSED, sourcesUnreadWords(ex));
    }

    /** Says that what a checkout is made of could not be read, naming the failure's kind alone. */
    static String sourcesUnreadWords(final RuntimeException ex) {
        return "the repositories its checkout is made of could not be read ("
                + ex.getClass().getSimpleName()
                + ")";
    }

    /**
     * Why work could not start, or that it could.
     *
     * <p>Values may be added; render an unrecognised one rather than throwing, by the same rule as
     * every other outcome in this contract.
     */
    public enum Outcome {

        /** Nothing is in the way. */
        READY,

        /** The project file is not there, or cannot be read. */
        NO_PROJECT_FILE,

        /** The task name is one Start would refuse. {@code detail} says why. */
        BAD_TASK_NAME,

        /**
         * A value the start hands in is one the project's declaration does not allow, names no
         * declaration, or a required one is missing. {@code detail} names it and what is allowed.
         */
        PARAMETER_REFUSED,

        /**
         * A repository the checkout is made of cannot take part. {@code sources} says which and
         * why.
         */
        SOURCES_REFUSED,

        /**
         * The task's branch at the forge, named outright or made by the project's scheme, is not
         * one its pattern accepts or git can name, or a placeholder in its template has no value.
         * {@code detail} names it and the pattern. Also for a checkout that stands on a task's own
         * branch, from which no task starts.
         */
        BRANCH_REFUSED,

        /** No repository was named, and Start never picks one. {@code detail} names the choices. */
        NO_REPOSITORY_CHOSEN,

        /**
         * The repository is reached over ssh at a host this machine never met: a person confirms
         * its key with {@code porelo credentials trust-host} first. {@link Result#host()} names it.
         */
        UNKNOWN_HOST_KEY,

        /**
         * The upstream's host refused what this machine offered, and there is no mirror yet for the
         * task to start from. {@code detail} says which credential was tried and what stores the
         * one it accepts.
         */
        UPSTREAM_KEY_REFUSED,

        /**
         * The upstream's host answered and has no such repository, or none the credential may read.
         * No mirror.
         */
        UPSTREAM_NOT_FOUND,

        /** The upstream's host could not be reached, and there is no mirror yet to start from. */
        UPSTREAM_UNREACHABLE,

        /**
         * The upstream could not be read for another reason; {@code detail} carries git's own
         * words. No mirror.
         */
        UPSTREAM_UNREADABLE,

        /** A repository was named and the project has none of that name. */
        UNKNOWN_REPOSITORY,

        /**
         * The runtime the project names cannot carry a task on this machine now. {@code detail}
         * says why and what helps.
         */
        RUNTIME_UNAVAILABLE,

        /** Nothing is installed to run. A task with no agent can still be started as a shell. */
        NO_AGENT,

        /** A name was given and nothing is installed under it. */
        UNKNOWN_AGENT,

        /** Several are installed and none was named, so somebody has to choose. */
        SEVERAL_AGENTS,

        /**
         * The agent names no default provider and the run chose none. Pick a provider, not a secret
         * - a different action from the ones below.
         */
        NO_PROVIDER_CHOSEN,

        /** The provider that was asked for is not declared here. */
        UNKNOWN_PROVIDER,

        /** The provider is declared but does not serve the dialect this agent speaks. */
        WRONG_DIALECT,

        /**
         * The agent speaks each provider's own wire format and lists the providers it knows, and
         * the one asked for is not among them. {@code detail} names the agent, the provider and the
         * list.
         */
        UNKNOWN_TO_AGENT,

        /**
         * The vault cannot be read, so this cannot be answered until somebody unlocks it. Never to
         * be shown as a missing credential: unlocking is the action, and telling somebody to store
         * a credential they already have is the one instruction that cannot help.
         */
        VAULT_LOCKED,

        /**
         * The vault is readable and holds nothing under the name this run would look for. {@code
         * credential} names it.
         */
        CREDENTIAL_MISSING,

        /**
         * Something is stored and cannot be brokered - the wrong kind for this provider. {@code
         * detail} says what.
         */
        CREDENTIAL_UNUSABLE,

        /**
         * A credential the project or the run names is for a destination nobody declared here, or
         * the run points one of the project's elsewhere. {@code credential} names it; {@code
         * detail} says which named it.
         */
        UNKNOWN_DESTINATION,

        /**
         * A credential the project or the run names is one a person grants (kind {@code
         * oauth-device} or {@code oauth-code}) and nobody has granted it yet. {@code credential}
         * names the entry; {@code detail} gives the command that grants it. Refuses an unattended
         * or agent run; a shell starts with a warning. A grant that ended at the service is not
         * seen here: it is found when the broker spends it.
         */
        AUTHORIZATION_NEEDED,

        /**
         * The start would have no gate, and the project declares host services, which a task
         * reaches at the gate's address. {@code detail} names them.
         */
        HOST_SERVICES_NEED_A_GATE,

        /**
         * A start that reads every repository was asked beside an option that names one repository
         * or its gate. {@code detail} names them, in the words Start refuses with.
         */
        ALL_REPOSITORIES_REFUSED,

        /**
         * A start that reads its one repository was asked beside an option it cannot go with.
         * {@code detail} names them, in the words Start refuses with.
         */
        READ_ONLY_REFUSED,

        /**
         * The landed work the start names is none it can start on: none that landed in this
         * repository, not said which, another commit than the one pinned, or named beside an option
         * it cannot go with. {@code detail} says which.
         */
        LANDED_REFUSED,

        /**
         * The pull request the start names is none it can go on in: merged or closed, of another
         * repository, from a fork, on a branch no task may work on or that a task holds, or named
         * beside an option it cannot go with. {@code detail} says which.
         */
        PULL_REQUEST_REFUSED,

        /**
         * The start chose online and cannot be: outside {@code default}, with no central address or
         * beside an option it cannot go with; or a file chose a class for a repository of {@code
         * default}, which only a start does. {@code detail} says which.
         */
        ONLINE_REFUSED,

        /**
         * An online start whose task nobody could certify: the person's SSH agent holds no Ed25519
         * key. {@code needs} holds the command that adds one.
         */
        SIGNING_KEY_MISSING,

        /**
         * No credential of the person's answers what the task will need at its forge. {@code needs}
         * says which and the command that helps.
         */
        FORGE_CREDENTIAL_MISSING,

        /** The files a start would be given are refused. {@code detail} says why, as Start does. */
        GIVEN_REFUSED,

        /**
         * The effort names a value the agent does not list, or the agent lists none. {@code detail}
         * names the agent and the values it takes, in the words Start refuses with.
         */
        EFFORT_REFUSED,

        /**
         * The project file asks the task's agent for more subagents at the same time than its
         * definition says it can enforce. {@code detail} names the agent and where the number came
         * from, in the words Start refuses with.
         */
        SUBAGENTS_REFUSED,

        /**
         * The model the start would settle from the repository's or the project's file is one the
         * agent has no flag for. {@code detail} names the model and the file.
         */
        MODEL_REFUSED,

        /**
         * In the default project, the repository's own {@code porelo.yml} or the person's {@code
         * .porelo.yml} beside it sets something other than the project does, outside the image, and
         * this machine has not allowed exactly that. {@code settingsToAllow} lists it, {@code
         * settingsHash} names it for AllowSettings; Start refuses the same case.
         */
        SETTINGS_NOT_ALLOWED,

        /**
         * In an organization's project, a commit that changed the repository's {@code porelo.yml}
         * is not signed by a project admin or a developer valid on its day, or the history was
         * rewritten under the change this machine took last. {@code file} and {@code commit} name
         * it; nothing here can allow it.
         */
        SETTINGS_UNSIGNED,

        /**
         * The host's configuration directory holds a {@code host.yml} the installation's kind
         * cannot be read from, or the directory's owner and mode cannot be read, so whether this
         * machine is a host cannot be said; the directory without {@code host.yml} is no host.
         * {@code detail} names the file and why; Start refuses every start the same way.
         */
        HOST_UNREAD,

        /** The new checkout cannot be made where the start says. */
        CHECKOUT_REFUSED,

        /**
         * The person's memory bound on this host leaves too little free for a task with its agent
         * at rest, or how much it leaves cannot be read. {@code detail} names the bound, what is in
         * use and what is free, as Start does; a later start can succeed.
         */
        MEMORY_SHORT
    }

    /**
     * What a check found.
     *
     * @param outcome Why work could not start, or {@link Outcome#READY}.
     * @param agent The agent this was answered for, or "" when none was settled.
     * @param provider The provider serving it, or "" when it is not brokered or none was settled.
     * @param credential The vault key this run would look for, or "" when it never got that far.
     *     The name that was ACTUALLY looked for, not the one that ought to apply.
     * @param detail Prose for a person. Never parsed.
     * @param host The host it is about, or "".
     * @param agentSource Where the agent was named, as a client reads it, or "" when none was.
     * @param agentFoundIn Where the agent's sign-in was found, or "".
     * @param signedIn The agents found signed in; empty when none was asked.
     * @param importCommand What to run to copy the API key the agent holds into the vault, or
     *     empty.
     * @param settingsToAllow What a repository's own files ask of this machine, as a wire carries
     *     it; empty unless {@link Outcome#SETTINGS_NOT_ALLOWED}.
     * @param settingsHash The hash a yes to them names, or "".
     * @param file With {@link Outcome#SETTINGS_UNSIGNED}, the file relative to the repository, else
     *     "".
     * @param commit With {@link Outcome#SETTINGS_UNSIGNED}, the commit that changed it unsigned,
     *     else "".
     * @param missing Entries missing for optional services beside the agent.
     * @param loginCommand What to run to sign the agent in, which Porelo then renews, or empty;
     *     said before {@code importCommand}, which is the alternative.
     * @param sources What was found of the repositories its checkout is made of.
     * @param checkoutReason With {@link Outcome#CHECKOUT_REFUSED}, the contract's reason, else "".
     */
    public record Result(
            Outcome outcome,
            String agent,
            String provider,
            String credential,
            String detail,
            String host,
            String agentSource,
            String agentFoundIn,
            java.util.List<String> signedIn,
            java.util.List<String> importCommand,
            java.util.List<Map<String, Object>> settingsToAllow,
            String settingsHash,
            String file,
            String commit,
            java.util.List<MissingCredential> missing,
            java.util.List<String> loginCommand,
            java.util.List<org.fuin.porelo.app.task.SourceChecks.Check> sources,
            String checkoutReason,
            StartNeeds.@Nullable Missing needs) {

        /** Creates an answer that lacks nothing of the person's own. */
        public Result(
                Outcome outcome,
                String agent,
                String provider,
                String credential,
                String detail,
                String host,
                String agentSource,
                String agentFoundIn,
                java.util.List<String> signedIn,
                java.util.List<String> importCommand,
                java.util.List<Map<String, Object>> settingsToAllow,
                String settingsHash,
                String file,
                String commit,
                java.util.List<MissingCredential> missing,
                java.util.List<String> loginCommand,
                java.util.List<org.fuin.porelo.app.task.SourceChecks.Check> sources,
                String checkoutReason) {
            this(
                    outcome,
                    agent,
                    provider,
                    credential,
                    detail,
                    host,
                    agentSource,
                    agentFoundIn,
                    signedIn,
                    importCommand,
                    settingsToAllow,
                    settingsHash,
                    file,
                    commit,
                    missing,
                    loginCommand,
                    sources,
                    checkoutReason,
                    null);
        }

        /** Returns this answer with what the start lacks. */
        Result needing(final StartNeeds.Missing lacking) {
            return new Result(
                    outcome,
                    agent,
                    provider,
                    credential,
                    detail,
                    host,
                    agentSource,
                    agentFoundIn,
                    signedIn,
                    importCommand,
                    settingsToAllow,
                    settingsHash,
                    file,
                    commit,
                    missing,
                    loginCommand,
                    sources,
                    checkoutReason,
                    lacking);
        }

        /** Creates an answer before the sources of its checkout have been checked. */
        public Result(
                Outcome outcome,
                String agent,
                String provider,
                String credential,
                String detail,
                String host,
                String agentSource,
                String agentFoundIn,
                java.util.List<String> signedIn,
                java.util.List<String> importCommand,
                java.util.List<Map<String, Object>> settingsToAllow,
                String settingsHash,
                String file,
                String commit,
                java.util.List<MissingCredential> missing,
                java.util.List<String> loginCommand) {
            this(
                    outcome,
                    agent,
                    provider,
                    credential,
                    detail,
                    host,
                    agentSource,
                    agentFoundIn,
                    signedIn,
                    importCommand,
                    settingsToAllow,
                    settingsHash,
                    file,
                    commit,
                    missing,
                    loginCommand,
                    java.util.List.of(),
                    "");
        }

        /** Returns the refusal of a new checkout at its place. */
        static Result checkout(final NewCheckouts.Refused refused) {
            return new Result(
                    Outcome.CHECKOUT_REFUSED,
                    "",
                    "",
                    "",
                    refused.detail(),
                    "",
                    "",
                    "",
                    java.util.List.of(),
                    java.util.List.of(),
                    java.util.List.of(),
                    "",
                    "",
                    "",
                    java.util.List.of(),
                    java.util.List.of(),
                    java.util.List.of(),
                    refused.reason().name());
        }

        /**
         * Returns this answer with what was found of the repositories its checkout is made of.
         *
         * @param checks One check for each.
         * @return The same answer, refused when one of them cannot take part.
         */
        Result sources(final java.util.List<org.fuin.porelo.app.task.SourceChecks.Check> checks) {
            final boolean ready = org.fuin.porelo.app.task.SourceChecks.ready(checks);
            return new Result(
                    ready ? outcome : Outcome.SOURCES_REFUSED,
                    agent,
                    provider,
                    credential,
                    ready ? detail : String.join("\n", SourceLines.refused(checks)),
                    host,
                    agentSource,
                    agentFoundIn,
                    signedIn,
                    importCommand,
                    settingsToAllow,
                    settingsHash,
                    file,
                    commit,
                    missing,
                    loginCommand,
                    checks,
                    checkoutReason);
        }

        /** Creates an answer before optional services have been checked. */
        public Result(
                Outcome outcome,
                String agent,
                String provider,
                String credential,
                String detail,
                String host,
                String agentSource,
                String agentFoundIn,
                java.util.List<String> signedIn,
                java.util.List<String> importCommand,
                java.util.List<Map<String, Object>> settingsToAllow,
                String settingsHash,
                String file,
                String commit) {
            this(
                    outcome,
                    agent,
                    provider,
                    credential,
                    detail,
                    host,
                    agentSource,
                    agentFoundIn,
                    signedIn,
                    importCommand,
                    settingsToAllow,
                    settingsHash,
                    file,
                    commit,
                    java.util.List.of(),
                    java.util.List.of());
        }

        /**
         * Constructor for an answer that names no repository file.
         *
         * @param outcome Why work could not start, or {@link Outcome#READY}.
         * @param agent The agent, or "".
         * @param provider The provider, or "".
         * @param credential The vault key, or "".
         * @param detail Prose for a person.
         * @param host The host it is about, or "".
         * @param agentSource Where the agent was named, or "".
         * @param agentFoundIn Where the agent's sign-in was found, or "".
         * @param signedIn The agents found signed in.
         * @param importCommand What to run to copy the API key the agent holds into the vault, or
         *     empty.
         * @param settingsToAllow What a repository's own files ask of this machine.
         * @param settingsHash The hash a yes to them names, or "".
         */
        public Result(
                Outcome outcome,
                String agent,
                String provider,
                String credential,
                String detail,
                String host,
                String agentSource,
                String agentFoundIn,
                java.util.List<String> signedIn,
                java.util.List<String> importCommand,
                java.util.List<Map<String, Object>> settingsToAllow,
                String settingsHash) {
            this(
                    outcome,
                    agent,
                    provider,
                    credential,
                    detail,
                    host,
                    agentSource,
                    agentFoundIn,
                    signedIn,
                    importCommand,
                    settingsToAllow,
                    settingsHash,
                    "",
                    "");
        }

        /**
         * Constructor for an answer that asks nothing about a repository's own settings.
         *
         * @param outcome Why work could not start, or {@link Outcome#READY}.
         * @param agent The agent, or "".
         * @param provider The provider, or "".
         * @param credential The vault key, or "".
         * @param detail Prose for a person.
         * @param host The host it is about, or "".
         * @param agentSource Where the agent was named, or "".
         * @param agentFoundIn Where the agent's sign-in was found, or "".
         * @param signedIn The agents found signed in.
         * @param importCommand What to run to copy the API key the agent holds into the vault, or
         *     empty.
         */
        public Result(
                Outcome outcome,
                String agent,
                String provider,
                String credential,
                String detail,
                String host,
                String agentSource,
                String agentFoundIn,
                java.util.List<String> signedIn,
                java.util.List<String> importCommand) {
            this(
                    outcome,
                    agent,
                    provider,
                    credential,
                    detail,
                    host,
                    agentSource,
                    agentFoundIn,
                    signedIn,
                    importCommand,
                    java.util.List.of(),
                    "");
        }

        /**
         * Constructor for an answer that says nothing of how its agent was chosen.
         *
         * @param outcome Why work could not start, or {@link Outcome#READY}.
         * @param agent The agent, or "".
         * @param provider The provider, or "".
         * @param credential The vault key, or "".
         * @param detail Prose for a person.
         * @param host The host it is about, or "".
         */
        public Result(
                Outcome outcome,
                String agent,
                String provider,
                String credential,
                String detail,
                String host) {
            this(
                    outcome,
                    agent,
                    provider,
                    credential,
                    detail,
                    host,
                    "",
                    "",
                    java.util.List.of(),
                    java.util.List.of());
        }

        /**
         * Returns this answer naming how its agent was chosen.
         *
         * @param choice The choice.
         * @return The same answer, with its source, the path and who was found signed in.
         */
        Result chosen(final AgentChoice.Choice choice) {
            final AgentChoice.Found found = choice.chosen();
            return new Result(
                    outcome,
                    agent,
                    provider,
                    credential,
                    detail,
                    host,
                    choice.agent() == null ? "" : choice.source().wire(),
                    found == null || found.path() == null ? "" : found.path(),
                    choice.signedIn(),
                    importCommand,
                    settingsToAllow,
                    settingsHash,
                    file,
                    commit,
                    missing,
                    loginCommand);
        }

        /**
         * Returns this answer with the ways that would store what is missing: the sign-in first,
         * the import as the alternative.
         *
         * @param ways The ways.
         * @return The same answer, with each whole command.
         */
        Result importing(final AgentChoice.SignInWays ways) {
            return new Result(
                    outcome,
                    agent,
                    provider,
                    credential,
                    detail,
                    host,
                    agentSource,
                    agentFoundIn,
                    signedIn,
                    whole(ways.importing()),
                    settingsToAllow,
                    settingsHash,
                    file,
                    commit,
                    missing,
                    whole(ways.login()));
        }

        private static java.util.List<String> whole(final java.util.List<String> command) {
            final java.util.List<String> whole = new java.util.ArrayList<>();
            if (!command.isEmpty()) {
                whole.add("porelo");
                whole.addAll(command);
            }
            return java.util.List.copyOf(whole);
        }

        /**
         * Constructor for an answer about anything but a host.
         *
         * @param outcome Why work could not start, or {@link Outcome#READY}.
         * @param agent The agent, or "".
         * @param provider The provider, or "".
         * @param credential The vault key, or "".
         * @param detail Prose for a person.
         */
        public Result(
                Outcome outcome, String agent, String provider, String credential, String detail) {
            this(outcome, agent, provider, credential, detail, "");
        }

        /**
         * @return Whether work could start.
         */
        public boolean ready() {
            return outcome == Outcome.READY;
        }

        /**
         * Returns what to run on this machine to store the credential that is missing.
         *
         * <p>Built here rather than joined together by a client out of the providers: a second
         * place that builds it is a second place it can drift.
         *
         * @return The whole command, or empty when no credential is missing.
         */
        public java.util.List<String> storeCommand() {
            return outcome == Outcome.CREDENTIAL_MISSING && !credential.isEmpty()
                    ? java.util.List.of("porelo", "vault", "put", credential)
                    : java.util.List.of();
        }
    }

    private StartCheck() {
        throw new UnsupportedOperationException("Utility class");
    }

    private static Result refused(Outcome outcome, String detail) {
        return new Result(outcome, "", "", "", detail);
    }

    /**
     * Returns the name of the project's own repository, or {@code null} without a readable file.
     */
    private static @Nullable String ownRepositoryName(
            final ProjectReader projectReader, @Nullable Path projectFile) {
        if (projectFile == null) {
            return null;
        }
        try {
            return projectReader.read(projectFile).ownRepository().name();
        } catch (RuntimeException ex) {
            CalledOff.passOn(ex);
            return null;
        }
    }

    /**
     * Checks optional builds after the start's required choices are settled.
     *
     * @param context Where the vault is.
     * @param rest What the required checks answered.
     * @param projectFile The project, or {@code null} when none was chosen.
     * @param needsRepository Whether the task would have a branch whose builds it follows.
     * @param onHost Whether this machine is a host.
     * @param projects The host's current project files.
     * @param repository The repository the task would work on, or {@code null} for the project's
     *     own.
     * @return The answer with any missing builds credential; a shut vault stays VAULT_LOCKED.
     */
    public static Result withBuilds(
            final PoreloContext context,
            final Result rest,
            final @Nullable Path projectFile,
            final boolean needsRepository,
            final boolean onHost,
            final OrganizationProjects projects,
            final org.fuin.porelo.core.project.@Nullable Repository repository) {
        return withBuilds(
                context,
                rest,
                projectFile,
                needsRepository,
                onHost,
                projects,
                repository,
                HostCentral.ATTRIBUTES);
    }

    /**
     * As above, with the host's forge settings read through the given ownership check.
     *
     * @param context Where the vault is.
     * @param rest What the required checks answered.
     * @param projectFile The project, or {@code null} when none was chosen.
     * @param needsRepository Whether the task would have a branch whose builds it follows.
     * @param onHost Whether this machine is a host.
     * @param projects The host's current project files.
     * @param repository The repository the task would work on, or {@code null} for the project's
     *     own.
     * @param attributes Where the forge settings' ownership is read from.
     * @return The answer with any missing builds credential.
     */
    public static Result withBuilds(
            final PoreloContext context,
            final Result rest,
            final @Nullable Path projectFile,
            final boolean needsRepository,
            final boolean onHost,
            final OrganizationProjects projects,
            final org.fuin.porelo.core.project.@Nullable Repository repository,
            final org.fuin.porelo.wire.RootOwnedFile.Attributes attributes) {
        if (!rest.ready() || projectFile == null || !needsRepository || !onHost) {
            return rest;
        }
        final org.fuin.porelo.core.project.Builds builds;
        final String upstream;
        try {
            final var project = context.projectReader().read(projectFile);
            upstream =
                    repository != null && repository.upstream() != null
                            ? repository.upstream()
                            : project.upstream();
            builds = BuildsWiring.hostBuilds(project, onHost, projects);
        } catch (java.io.IOException | RuntimeException ex) {
            CalledOff.passOn(ex);
            return refused(Outcome.NO_PROJECT_FILE, String.valueOf(ex.getMessage()));
        }
        if (builds == null) {
            return rest;
        }
        if (context.readableCredentials().isEmpty()) {
            return new Result(
                    Outcome.VAULT_LOCKED,
                    rest.agent(),
                    rest.provider(),
                    "",
                    "the vault is shut; run 'porelo vault unlock', then ask again");
        }
        final MissingCredential missing;
        try {
            missing = BuildsWiring.missing(context, builds, upstream, "ask-again", attributes);
        } catch (org.fuin.porelo.core.project.ProjectException ex) {
            return refused(Outcome.NO_PROJECT_FILE, String.valueOf(ex.getMessage()));
        }
        if (missing == null) {
            return rest;
        }
        return new Result(
                rest.outcome(),
                rest.agent(),
                rest.provider(),
                rest.credential(),
                rest.detail(),
                rest.host(),
                rest.agentSource(),
                rest.agentFoundIn(),
                rest.signedIn(),
                rest.importCommand(),
                rest.settingsToAllow(),
                rest.settingsHash(),
                rest.file(),
                rest.commit(),
                java.util.List.of(missing),
                rest.loginCommand());
    }

    /**
     * Returns the answer for a start without a gate: refused when the project declares host
     * services, as Start refuses it, so the two cannot disagree.
     *
     * @param projectReader The reader, including the caller's placement.
     * @param rest What everything else answered.
     * @param projectFile The project file, or {@code null}.
     * @param repository Which repository the task is for, or {@code null}.
     * @return The answer.
     */
    static Result withoutAGate(
            final ProjectReader projectReader,
            Result rest,
            @Nullable Path projectFile,
            @Nullable String repository) {
        // In every outcome but a file that is not there, as a refused value is: no agent, or a
        // credential missing, would be fixed for nothing while this still stands.
        // The daemon's Start refuses an undeclared destination before it opens the launch.
        if (rest.outcome() == Outcome.NO_PROJECT_FILE
                || rest.outcome() == Outcome.BAD_TASK_NAME
                || rest.outcome() == Outcome.PARAMETER_REFUSED
                || rest.outcome() == Outcome.UNKNOWN_DESTINATION
                || rest.outcome() == Outcome.UNKNOWN_REPOSITORY
                || projectFile == null) {
            return rest;
        }
        final org.fuin.porelo.core.project.Project project;
        try {
            project = projectReader.read(projectFile);
        } catch (RuntimeException ex) {
            CalledOff.passOn(ex);
            return rest;
        }
        final String refused = hostServicesWithoutAGate(project);
        return refused == null
                ? rest
                : new Result(
                        Outcome.HOST_SERVICES_NEED_A_GATE,
                        rest.agent(),
                        rest.provider(),
                        "",
                        refused + "; start it with its gate");
    }

    /**
     * Says why a task of this repository cannot run without a gate, when it cannot.
     *
     * @param project The project, whose egress is every repository's.
     * @return The refusal, or {@code null} when the project declares no host service.
     */
    static @Nullable String hostServicesWithoutAGate(org.fuin.porelo.core.project.Project project) {
        final java.util.List<String> hostServices = project.egress().hostServices();
        if (hostServices.isEmpty()) {
            return null;
        }
        // A host service is answered with the gate's address, which a task without one lacks.
        return "the project's host services ("
                + String.join(", ", hostServices)
                + ") are reached at the gate's address, and this task would have no gate";
    }

    /**
     * Returns the answer with the branch of an online task's checkout judged, as the start takes
     * it: a task's branch is none to start from.
     */
    private static Result onlineOffATasksBranch(
            final PoreloContext context, final StartCheckRequest request, final Result rest) {
        final Path file = request.projectFile();
        final String named = request.repository();
        if (rest.outcome() == Outcome.BRANCH_REFUSED
                || file == null
                || named == null
                || named.isBlank()
                || request.from() != null
                || request.fromLanded() != null
                || request.goesOnIn() != null
                || request.readOnly()
                || request.allRepositories()) {
            return rest;
        }
        final String refused;
        try {
            final org.fuin.porelo.core.project.Project project = context.projectReader().read(file);
            final org.fuin.porelo.core.project.Repository repository =
                    GateSupport.repository(project, named);
            final Path checkout = OnlineStart.checkout(context, project, repository);
            final String task = request.taskName();
            if (checkout == null
                    || task != null
                            && !task.isBlank()
                            && new TaskIdentities(context).lookup(task, project.name())
                                    instanceof TaskIdentities.Found) {
                return rest;
            }
            refused =
                    TaskBase.onlineOnATasksBranch(project, TaskBase.checkedOut(context, checkout));
        } catch (final org.fuin.porelo.core.project.ProjectException ex) {
            // The other checks and the start report their own refusals.
            return rest;
        }
        return refused == null
                ? rest
                : new Result(
                        Outcome.BRANCH_REFUSED,
                        rest.agent(),
                        rest.provider(),
                        rest.credential(),
                        refused);
    }

    /**
     * Returns the answer with the task's branch at the forge made and judged as the start would: a
     * branch the forge's pattern refuses must not be found out after the container exists.
     *
     * @param context The machine, where a task named after its repository finds the free name.
     * @param rest What everything else answered.
     * @param projectFile The project file, or {@code null}.
     * @param repository Which repository, or {@code null}.
     * @param taskName The task's name, or {@code null}.
     * @param parameters The values handed in.
     * @param branch The branch named outright, or {@code null}.
     * @param goesOn Whether the task takes a pull request's branch, which is judged once read, and
     *     none of the scheme's.
     * @return The answer.
     */
    static Result withBranch(
            PoreloContext context,
            Result rest,
            @Nullable Path projectFile,
            @Nullable String repository,
            @Nullable String taskName,
            Map<String, org.fuin.porelo.core.project.Parameters.Given> parameters,
            @Nullable String branch,
            boolean goesOn) {
        if (rest.outcome() == Outcome.NO_PROJECT_FILE
                || rest.outcome() == Outcome.BAD_TASK_NAME
                || rest.outcome() == Outcome.PARAMETER_REFUSED
                || projectFile == null
                || repository == null
                || repository.isBlank()) {
            return rest;
        }
        final org.fuin.porelo.core.project.Project project;
        final org.fuin.porelo.core.project.Repository chosen;
        final Map<String, org.fuin.porelo.core.project.Parameters.Given> values;
        try {
            project = context.projectReader().read(projectFile);
            chosen = GateSupport.repository(project, repository);
            values = project.parameters().resolve(parameters);
        } catch (RuntimeException ex) {
            CalledOff.passOn(ex);
            // The repository and parameter checks report their own refusals.
            return rest;
        }
        if (OwnRepository.refused(project, chosen.name())) {
            // The repository check reports why work in the project's own repository is refused.
            return rest;
        }
        // Named as the start names it: a container name taken back to the task its identity
        // names, and without a name, the one its repository gives.
        final String task =
                taskName == null || taskName.isBlank()
                        ? TaskNames.fromRepository(context, project.name(), chosen.name())
                        : new TaskIdentities(context).taskOf(taskName, project.name());
        final TaskBranch.Settled settled =
                TaskBranch.settle(context, project, chosen, task, values, branch, null, true);
        final String refused = goesOn ? null : settled.refused();
        if (refused == null) {
            // A trailer the project asks of each commit is filled as the start fills it, so a value
            // it cannot be filled with is refused here, naming the trailer.
            try {
                project.commits()
                        .filled(project.parameters(), values, task, project.name(), chosen.name());
            } catch (org.fuin.porelo.core.project.ProjectException ex) {
                return new Result(
                        Outcome.PARAMETER_REFUSED,
                        rest.agent(),
                        rest.provider(),
                        rest.credential(),
                        String.valueOf(ex.getMessage()));
            }
            return rest;
        }
        return new Result(
                Outcome.BRANCH_REFUSED, rest.agent(), rest.provider(), rest.credential(), refused);
    }

    /**
     * Returns the answer with the credentials the project and the run name applied: each must be
     * for a destination declared here, and a run may not point one of the project's elsewhere.
     *
     * @param context Where destinations and providers are declared.
     * @param rest What everything else answered.
     * @param projectFile The project file, or {@code null}.
     * @param run The credentials the run adds.
     * @return The answer.
     */
    static Result withCredentials(
            PoreloContext context,
            Result rest,
            @Nullable Path projectFile,
            Map<String, String> run) {
        return withCredentials(
                context,
                rest,
                projectFile,
                run,
                org.fuin.porelo.app.account.RecordLending.of(context));
    }

    /** As above, a person's records lent as given. */
    static Result withCredentials(
            PoreloContext context,
            Result rest,
            @Nullable Path projectFile,
            Map<String, String> run,
            org.fuin.porelo.app.account.RecordLending lending) {
        final Result declared = withDestinations(context, rest, projectFile, run, lending);
        if (declared.outcome() != Outcome.READY) {
            return declared;
        }
        final String ungranted = ungranted(context, projectFile, TaskLoans.withoutLoans(run));
        if (ungranted != null) {
            return new Result(
                    Outcome.AUTHORIZATION_NEEDED,
                    rest.agent(),
                    rest.provider(),
                    ungranted,
                    "nobody has granted '"
                            + ungranted
                            + "' yet; a person authorizes it once with 'porelo vault"
                            + " authorize "
                            + ungranted
                            + "'");
        }
        return rest;
    }

    /** What of the credentials refuses a start in every mode: a destination, or a record lent. */
    private static Result withDestinations(
            final PoreloContext context,
            final Result rest,
            final @Nullable Path projectFile,
            final Map<String, String> run,
            final org.fuin.porelo.app.account.RecordLending lending) {
        // Before the agent's own credential: an undeclared destination refuses a start in every
        // mode, where a missing credential does not stop a shell - an interface told only the
        // second would offer a start that Start then refuses (found on 2026-09-29).
        if (rest.outcome() != Outcome.READY
                && rest.outcome() != Outcome.CREDENTIAL_MISSING
                && rest.outcome() != Outcome.CREDENTIAL_UNUSABLE
                && rest.outcome() != Outcome.VAULT_LOCKED) {
            return rest;
        }
        final String refused = undeclared(context, projectFile, run);
        if (refused != null) {
            final String credential = refused.substring(0, refused.indexOf('\n'));
            return new Result(
                    Outcome.UNKNOWN_DESTINATION,
                    rest.agent(),
                    rest.provider(),
                    credential,
                    refused.substring(refused.indexOf('\n') + 1));
        }
        return withLoans(rest, lending, run);
    }

    /**
     * Returns the answer with the person's records the run asks to be lent: one that cannot be used
     * refuses a start in every mode, so it is said before the agent's own credential, in the words
     * the start refuses with.
     */
    private static Result withLoans(
            final Result rest,
            final org.fuin.porelo.app.account.RecordLending lending,
            final Map<String, String> run) {
        final TaskLoans.Refused refused = TaskLoans.refusal(lending, run);
        return refused == null
                ? rest
                : new Result(
                        refused.locked() ? Outcome.VAULT_LOCKED : Outcome.CREDENTIAL_UNUSABLE,
                        rest.agent(),
                        rest.provider(),
                        refused.name(),
                        refused.why());
    }

    /**
     * Names the first credential the project or the run names that a person grants and nobody has
     * granted.
     *
     * <p>Asks only whether a grant is there: spending it here could rotate it under the broker.
     *
     * @param context Where the vault is.
     * @param projectFile The project file, or {@code null}.
     * @param run The credentials the run adds.
     * @return The entry's name, or {@code null} when every such credential is granted or the vault
     *     is locked.
     */
    static @Nullable String ungranted(
            PoreloContext context, @Nullable Path projectFile, Map<String, String> run) {
        final java.util.Set<String> named = new java.util.LinkedHashSet<>();
        if (projectFile != null) {
            try {
                final org.fuin.porelo.core.project.Project project =
                        context.projectReader().read(projectFile);
                named.addAll(project.credentials().keySet());
                named.addAll(keyedServers(context, project));
            } catch (RuntimeException ex) {
                CalledOff.passOn(ex);
                // An unreadable project file is answered elsewhere.
            }
        }
        named.addAll(run.keySet());
        if (named.isEmpty()) {
            return null;
        }
        final var stored = context.readableCredentials();
        final var grants = context.readableGrants();
        if (stored.isEmpty() || grants.isEmpty()) {
            return null;
        }
        for (final String name : named) {
            final org.fuin.porelo.vault.VaultEntry entry = stored.get().get(name);
            if (entry != null
                    && org.fuin.porelo.vault.oauth.Grants.isGrant(entry.type())
                    && !grants.get().containsKey(name)) {
                return name;
            }
        }
        return null;
    }

    /**
     * Says which credential cannot be had for want of a destination, and why, in the words a person
     * reads.
     *
     * @param context Where destinations and providers are declared.
     * @param projectFile The project file, or {@code null}.
     * @param run The credentials the run adds.
     * @return The credential's name, a newline, and the reason; or {@code null} when every one
     *     resolves.
     */
    /**
     * Returns why the credential names a task would hold cannot all become its token files and
     * variables: a run's name that is no credential name, or two names - the project's, the run's
     * or the task's own porelo-mcp route - that become one variable.
     *
     * @param credentials The credentials the project, as the start reads it, declares.
     * @param servers The MCP servers it names.
     * @param run The names the run adds.
     * @return The offending name, a newline and why; {@code null} when every name has its own.
     */
    static @Nullable String namesRefused(
            java.util.Collection<String> credentials,
            java.util.Collection<String> servers,
            java.util.Collection<String> run) {
        final java.util.Set<String> declared = new java.util.LinkedHashSet<>(credentials);
        declared.addAll(servers);
        for (final String name : run) {
            if (!org.fuin.porelo.core.project.CredentialName.allowed(name)) {
                return name.replace('\n', ' ')
                        + "\nthe run names '"
                        + printable(name)
                        + "', which is no credential name: lower-case letters, digits, '_' and '-',"
                        + " a letter or digit first, at most 31";
            }
            if (servers.contains(name)) {
                return name
                        + "\nthe project names an MCP server '"
                        + name
                        + "'; a credential of the run cannot take its name";
            }
        }
        // The task's MCP route is served beside them, under its destination's name.
        final java.util.Set<String> names = new java.util.LinkedHashSet<>();
        names.add(McpWiring.DESTINATION);
        names.addAll(declared);
        names.addAll(run);
        for (final java.util.List<String> pair :
                org.fuin.porelo.core.project.CredentialName.clashes(names)) {
            return pair.get(1)
                    + "\ncredentials '"
                    + pair.get(0)
                    + "' and '"
                    + pair.get(1)
                    + "' become one variable in a task, PORELO_TOKEN_"
                    + org.fuin.porelo.core.project.CredentialName.variable(pair.get(0))
                    + "; name only one of them";
        }
        if (declared.contains(McpWiring.DESTINATION) || run.contains(McpWiring.DESTINATION)) {
            return McpWiring.DESTINATION
                    + "\n'"
                    + McpWiring.DESTINATION
                    + "' is the task's own MCP route; a credential cannot take its name";
        }
        return null;
    }

    /**
     * Returns the MCP servers of a project that take a key, which is the vault entry of their name.
     *
     * @param context Where destinations and providers are declared.
     * @param project The project.
     * @return Their names.
     */
    static java.util.Set<String> keyedServers(
            final PoreloContext context, final org.fuin.porelo.core.project.Project project) {
        final java.util.Set<String> keyed = new java.util.LinkedHashSet<>();
        if (project.mcpServers().isEmpty()) {
            return keyed;
        }
        final Map<String, Destination> declared =
                Destination.found(context.paths().xdg().data()).inForce();
        project.mcpServers()
                .forEach(
                        (name, server) -> {
                            final Destination destination = declared.get(server);
                            if (destination != null && destination.takesKey()) {
                                keyed.add(name);
                            }
                        });
        return keyed;
    }

    private static String printable(final String name) {
        final StringBuilder shown = new StringBuilder();
        name.codePoints()
                .forEach(
                        c -> {
                            if (c < 0x20 || c == 0x7f) {
                                shown.append(String.format("\\u%04x", c));
                            } else {
                                shown.appendCodePoint(c);
                            }
                        });
        return shown.toString();
    }

    public static @Nullable String undeclared(
            PoreloContext context, @Nullable Path projectFile, Map<String, String> run) {
        Map<String, String> declared = Map.of();
        Map<String, String> servers = Map.of();
        if (projectFile != null) {
            try {
                final org.fuin.porelo.core.project.Project project =
                        context.projectReader().read(projectFile);
                declared = project.credentials();
                servers = project.mcpServers();
            } catch (RuntimeException ex) {
                CalledOff.passOn(ex);
                declared = Map.of();
            }
        }
        final String names = namesRefused(declared.keySet(), servers.keySet(), run.keySet());
        if (names != null) {
            return names;
        }
        for (final Map.Entry<String, String> added : run.entrySet()) {
            final String already = declared.get(added.getKey());
            if (already != null && !already.equals(added.getValue())) {
                return added.getKey()
                        + "\nthe project already names credential '"
                        + added.getKey()
                        + "' for '"
                        + already
                        + "'; a run adds credentials and cannot point one of the project's elsewhere";
            }
        }
        final Destination.Found destinations = Destination.found(context.paths().xdg().data());
        final org.fuin.porelo.agent.api.ProviderDirectory.Found providers =
                context.declaredProviders();
        final java.util.Map<String, String> all = new java.util.LinkedHashMap<>(declared);
        // An instance is a person's record the run asks to be lent, not a destination of that name.
        TaskLoans.withoutLoans(run).forEach(all::putIfAbsent);
        final String misplaced = destinations.misplaced(all, servers, providers);
        if (misplaced != null) {
            return misplaced;
        }
        all.putAll(servers);
        for (final Map.Entry<String, String> named : all.entrySet()) {
            if (destinations.resolve(named.getValue(), providers, null) == null) {
                final String refusal = destinations.refusal(named.getValue(), providers);
                final String who =
                        declared.containsKey(named.getKey()) || servers.containsKey(named.getKey())
                                ? "the project names"
                                : "the run names";
                return named.getKey()
                        + "\n"
                        + who
                        + (servers.containsKey(named.getKey()) ? " MCP server '" : " credential '")
                        + named.getKey()
                        + "' for '"
                        + named.getValue()
                        + "', and "
                        + (refusal != null
                                ? refusal
                                : "no destination or provider of that name is declared here");
            }
        }
        return null;
    }

    /**
     * Returns the answer with the repository question applied, which is asked last.
     *
     * <p><strong>Last, although Start refuses on it first.</strong> Nothing else depends on which
     * repository a task is for, so asking it early only buys a refusal that HIDES the others: an
     * interface asking <em>"can work start in this project at all"</em> would have been told to
     * choose a repository and learned nothing about a missing agent, a locked vault or an absent
     * credential. Asked last, {@link Outcome#NO_REPOSITORY_CHOSEN} means <em>"and nothing else is
     * in the way"</em>, which is the sentence a required choice in a dialog needs - the same shape
     * {@link Outcome#SEVERAL_AGENTS} has.
     *
     * <p>The contract still holds: {@link Outcome#READY} is returned only when a repository was
     * named and exists, so a check that says READY and a Start that refuses cannot disagree.
     *
     * @param rest What everything else answered.
     * @param projectFile The project file, or {@code null} when none was given.
     * @param repository What was named, or {@code null}.
     * @param needsRepository Whether this run would have a gate at all.
     * @return The answer.
     */
    /**
     * Returns the answer with the host of the chosen repository's upstream: one reached over ssh
     * that this machine never met is refused, naming it, before anything is made.
     *
     * <p>It went ahead before: ssh refused the workspace's fetch, the task ran without a gate, and
     * the only trace was a line of prose in the start's output. Asked after the repository, so the
     * host is the one the run would use.
     *
     * @param context Where this machine's known hosts are.
     * @param rest What everything else answered.
     * @param projectFile The project file, or {@code null}.
     * @param repository The chosen repository, or {@code null}.
     * @return The answer.
     */
    static Result withHost(
            PoreloContext context,
            Result rest,
            @Nullable Path projectFile,
            @Nullable String repository) {
        // With no repository chosen the question is not yet which host: READY says one was chosen
        // and exists.
        if (rest.outcome() != Outcome.READY && (repository == null || repository.isBlank())) {
            return rest;
        }
        final String host = unknownHost(context, projectFile, repository);
        // Before the vault's questions, not after: trusting a host needs no vault, and asked last
        // it hid behind a locked one - a person unlocked only to be asked about the host next.
        // After everything else, which a host does not settle.
        if (host == null
                || !(rest.outcome() == Outcome.READY
                        || rest.outcome() == Outcome.VAULT_LOCKED
                        || rest.outcome() == Outcome.CREDENTIAL_MISSING
                        || rest.outcome() == Outcome.CREDENTIAL_UNUSABLE)) {
            return rest;
        }
        return new Result(
                Outcome.UNKNOWN_HOST_KEY,
                rest.agent(),
                rest.provider(),
                rest.credential(),
                "this machine has never met "
                        + host
                        + ", where the repository is, so it stops rather than"
                        + " deciding for you. See what it offers with 'porelo credentials trust-host "
                        + host
                        + "', confirm one against what its owner publishes, and start again.",
                host);
    }

    /**
     * Refuses a start whose upstream cannot be read when there is no mirror yet, so the cause is
     * said before anything is made rather than folded into "no git gate for this task" after it.
     *
     * <p>Asked last and only when everything else is ready: it reaches the network, and a lent key
     * may be in the vault, which the vault's own question opens first. With a mirror there the
     * start goes on from it and says why the upstream could not be read, so this answers ready.
     *
     * @param context The machine.
     * @param rest What everything else answered.
     * @param projectFile The project file, or {@code null}.
     * @param repository The chosen repository, or {@code null}.
     * @param request What is asked, with what a check a moment ago heard.
     * @return The answer.
     */
    static Result withUpstream(
            PoreloContext context,
            Result rest,
            @Nullable Path projectFile,
            @Nullable String repository,
            StartCheckRequest request) {
        if (rest.outcome() != Outcome.READY
                || projectFile == null
                || repository == null
                || repository.isBlank()) {
            return rest;
        }
        final UpstreamProbe.Finding finding;
        try {
            final org.fuin.porelo.core.project.Project project =
                    context.projectReader().read(projectFile);
            final org.fuin.porelo.core.project.Repository chosen =
                    GateSupport.repository(project, repository);
            // With a mirror there the start goes on from it whatever the upstream says, so the
            // answer is ready and the network is not asked: a dialog asks this every few seconds.
            finding =
                    UpstreamProbe.mirrored(context, project, chosen)
                            ? null
                            : UpstreamCheck.of(
                                    context,
                                    project,
                                    chosen,
                                    null,
                                    request.keptFor(context, project.name(), projectFile));
        } catch (RuntimeException ex) {
            CalledOff.passOn(ex);
            return rest;
        }
        if (finding == null || !finding.refuses()) {
            return rest;
        }
        final UpstreamProbe.Answer answer = finding.answer();
        final Outcome outcome =
                switch (answer.cause()) {
                    case UNKNOWN_HOST_KEY -> Outcome.UNKNOWN_HOST_KEY;
                    case KEY_REFUSED -> Outcome.UPSTREAM_KEY_REFUSED;
                    case NOT_FOUND -> Outcome.UPSTREAM_NOT_FOUND;
                    case UNREACHABLE -> Outcome.UPSTREAM_UNREACHABLE;
                    case UNREADABLE -> Outcome.UPSTREAM_UNREADABLE;
                };
        final String upstream =
                String.valueOf(projectUpstream(context.projectReader(), projectFile, repository));
        return new Result(
                outcome,
                rest.agent(),
                rest.provider(),
                rest.credential(),
                said(answer),
                answer.cause() == UpstreamProbe.Cause.UNKNOWN_HOST_KEY
                        ? HostKeys.nameOf(upstream)
                        : "");
    }

    /**
     * Says an answer as one sentence with its fix.
     *
     * @param answer Why the upstream could not be read.
     * @return The sentence.
     */
    public static String said(UpstreamProbe.Answer answer) {
        final String sentence =
                answer.detail() + (answer.fix().isEmpty() ? "" : " Then: '" + answer.fix() + "'");
        return sentence.endsWith(".") ? sentence : sentence + ".";
    }

    private static @Nullable String projectUpstream(
            final ProjectReader projectReader, Path projectFile, String repository) {
        try {
            return GateSupport.repository(projectReader.read(projectFile), repository).upstream();
        } catch (RuntimeException ex) {
            CalledOff.passOn(ex);
            return null;
        }
    }

    /**
     * Returns the host a start will fetch from when it is reached over ssh and this machine never
     * met it: the upstream the start was given, else the repository's in the project file.
     *
     * @param context Where this machine's known hosts are.
     * @param projectFile The project file, or {@code null}.
     * @param repository The repository, or {@code null} for the project's own.
     * @param upstream The upstream the start was given, or {@code null} or blank when none.
     * @return The host as {@code trust-host} takes it, or {@code null} when there is no such
     *     question.
     */
    public static @Nullable String unknownHost(
            PoreloContext context,
            @Nullable Path projectFile,
            @Nullable String repository,
            @Nullable String upstream) {
        return upstream != null && !upstream.isBlank()
                ? unknownHostOf(context, upstream)
                : unknownHost(context, projectFile, repository);
    }

    /**
     * Returns the host of a repository's upstream when it is reached over ssh and this machine
     * never met it.
     *
     * @param context Where this machine's known hosts are.
     * @param projectFile The project file, or {@code null}.
     * @param repository The repository, or {@code null} for the project's own.
     * @return The host as {@code trust-host} takes it, {@code host:port} off port 22, or {@code
     *     null} when there is no such question.
     */
    public static @Nullable String unknownHost(
            PoreloContext context, @Nullable Path projectFile, @Nullable String repository) {
        if (projectFile == null) {
            return null;
        }
        final String upstream;
        try {
            final org.fuin.porelo.core.project.Project project =
                    context.projectReader().read(projectFile);
            upstream = GateSupport.repository(project, repository).upstream();
        } catch (RuntimeException ex) {
            CalledOff.passOn(ex);
            return null;
        }
        return upstream == null ? null : unknownHostOf(context, upstream);
    }

    /**
     * Returns the host of an address reached over ssh when this machine never met it on that port.
     *
     * @param context Where this machine's known hosts are.
     * @param upstream The address.
     * @return The host as {@code trust-host} takes it, {@code host:port} off port 22, or {@code
     *     null} when there is no such question.
     */
    static @Nullable String unknownHostOf(PoreloContext context, String upstream) {
        if (!overSsh(upstream)) {
            return null;
        }
        // On its own port, as ssh looks it up, and named with it: a line for port 22 says nothing
        // about another one, and a hint without the port sent a person to trust the wrong service.
        final HostKeys.Address address = HostKeys.Address.ofUpstream(upstream);
        if (address == null) {
            return null;
        }
        return HostKeys.known(context.paths().xdg(), address.name()) ? null : address.name();
    }

    private static boolean overSsh(String upstream) {
        final String said = upstream.strip();
        // 'user@host:path' and 'host:path' alike: git reads both as ssh, and the second was taken
        // for a local path.
        return said.startsWith("ssh://")
                || !said.contains("://") && said.matches("([^/@:]+@)?[^/:@]+:.*");
    }

    static Result withRepository(
            PoreloContext context,
            Result rest,
            @Nullable Path projectFile,
            @Nullable String repository,
            boolean needsRepository) {

        // A named repository is refused with or without a gate, and before its agent, its provider
        // and its credential, as Start refuses it; only what Start says before it stays. One not
        // named is asked last, so the choice never hides another refusal.
        final boolean named = repository != null && !repository.isBlank();
        if (projectFile == null
                || !named && (!needsRepository || rest.outcome() != Outcome.READY)
                || rest.outcome() == Outcome.NO_PROJECT_FILE
                || rest.outcome() == Outcome.BAD_TASK_NAME
                || rest.outcome() == Outcome.PARAMETER_REFUSED
                || rest.outcome() == Outcome.UNKNOWN_DESTINATION) {
            return rest;
        }
        final org.fuin.porelo.core.project.Project project;
        try {
            project = context.projectReader().read(projectFile);
        } catch (RuntimeException ex) {
            CalledOff.passOn(ex);
            // A file that is there and cannot be read is Start's to report, as it is for the task
            // name. Not this check's to turn into an outcome.
            return rest;
        }
        if (repository == null || repository.isBlank()) {
            return new Result(
                    Outcome.NO_REPOSITORY_CHOSEN,
                    rest.agent(),
                    rest.provider(),
                    rest.credential(),
                    "say which repository this task is for. '"
                            + project.name()
                            + "' works in: "
                            + String.join(", ", project.workRepositoryNames()));
        }
        final org.fuin.porelo.core.project.Repository chosen;
        try {
            chosen = GateSupport.repository(project, repository);
        } catch (org.fuin.porelo.core.project.ProjectException ex) {
            return new Result(
                    Outcome.UNKNOWN_REPOSITORY,
                    rest.agent(),
                    rest.provider(),
                    rest.credential(),
                    String.valueOf(ex.getMessage()));
        }
        if (OwnRepository.refused(project, chosen.name())) {
            return new Result(
                    Outcome.UNKNOWN_REPOSITORY,
                    rest.agent(),
                    rest.provider(),
                    rest.credential(),
                    OwnRepository.refusal(project));
        }
        final String offHost = new HostForgeAddress(context).refusal(project, chosen.name(), null);
        if (offHost != null) {
            return new Result(
                    Outcome.UNKNOWN_REPOSITORY,
                    rest.agent(),
                    rest.provider(),
                    rest.credential(),
                    offHost);
        }
        return rest;
    }

    /**
     * Returns the answer once a repository's own files in the default project are read: refused
     * when they ask for what this machine has not allowed, as Start refuses it. Only a ready answer
     * is asked about; a file that does not read is Start's to report.
     *
     * @param context This machine.
     * @param rest What everything else answered.
     * @param projectFile The project file, or {@code null}.
     * @param repository Which repository the task is for, or {@code null}.
     * @return The answer.
     */
    public static Result withSettings(
            final PoreloContext context,
            final Result rest,
            final @Nullable Path projectFile,
            final @Nullable String repository) {
        if (rest.outcome() != Outcome.READY || projectFile == null) {
            return rest;
        }
        final RepositoryOwnSettings.Found found;
        final String repositoryName;
        try {
            final org.fuin.porelo.core.project.Project project =
                    context.projectReader().read(projectFile);
            final org.fuin.porelo.core.project.Repository chosen =
                    repository == null || repository.isBlank()
                            ? null
                            : GateSupport.repository(project, repository);
            if (chosen == null) {
                return rest;
            }
            repositoryName = chosen.name();
            if (!DefaultProject.is(project.name())) {
                final Result judged = signed(context, rest, project, chosen);
                return judged.outcome() == Outcome.READY
                        ? imageAllowed(context, judged, project, chosen)
                        : judged;
            }
            found = RepositoryOwnSettings.of(context, projectFile, chosen);
        } catch (final OnlineStart.Refused ex) {
            return onlineRefused(String.valueOf(ex.getMessage()));
        } catch (RuntimeException ex) {
            CalledOff.passOn(ex);
            return rest;
        }
        if (found == null) {
            return rest;
        }
        final java.util.List<org.fuin.porelo.core.project.file.RepositorySettings.Asked> toAllow =
                found.toAllow(context, repositoryName);
        if (toAllow.isEmpty()) {
            return rest;
        }
        return new Result(
                Outcome.SETTINGS_NOT_ALLOWED,
                rest.agent(),
                rest.provider(),
                rest.credential(),
                RepositorySettingsText.notAllowed(repositoryName, toAllow),
                rest.host(),
                rest.agentSource(),
                rest.agentFoundIn(),
                rest.signedIn(),
                rest.importCommand(),
                RepositoryOwnSettings.Found.asMaps(toAllow),
                found.hash());
    }

    /**
     * The answer for a project written on this machine: refused as Start refuses it when the
     * repository's unsigned {@code porelo.yml} adds to the image what this machine has not allowed,
     * with what to allow and the hash AllowSettings takes.
     */
    private static Result imageAllowed(
            final PoreloContext context,
            final Result rest,
            final org.fuin.porelo.core.project.Project project,
            final org.fuin.porelo.core.project.Repository repository) {
        try {
            ImageChoice.preview(context, project, repository);
            return rest;
        } catch (ImageChoice.NotAllowed ex) {
            return new Result(
                    Outcome.SETTINGS_NOT_ALLOWED,
                    rest.agent(),
                    rest.provider(),
                    rest.credential(),
                    String.valueOf(ex.getMessage()),
                    rest.host(),
                    rest.agentSource(),
                    rest.agentFoundIn(),
                    rest.signedIn(),
                    rest.importCommand(),
                    RepositoryOwnSettings.Found.asMaps(ex.toAllow()),
                    ex.hash());
        } catch (RuntimeException ex) {
            CalledOff.passOn(ex);
            // A source that does not read is Start's to report.
            return rest;
        }
    }

    /**
     * The answer for an organization's project: refused as Start refuses it when a change to the
     * repository's {@code porelo.yml} may not be taken. A mirror not made yet is Start's to fetch.
     */
    private static Result signed(
            final PoreloContext context,
            final Result rest,
            final org.fuin.porelo.core.project.Project project,
            final org.fuin.porelo.core.project.Repository repository) {
        try {
            final java.nio.file.Path mirror = GateSupport.mirror(context, project, repository);
            if (MirrorFile.defaultBranch(context.runner(), mirror)
                    instanceof MirrorFile.Found found) {
                RepositorySettingsSignature.check(
                        context, project.name(), repository.name(), mirror, found);
            }
            return rest;
        } catch (RepositorySettingsSignature.Unsigned ex) {
            return new Result(
                    Outcome.SETTINGS_UNSIGNED,
                    rest.agent(),
                    rest.provider(),
                    rest.credential(),
                    String.valueOf(ex.getMessage()),
                    rest.host(),
                    rest.agentSource(),
                    rest.agentFoundIn(),
                    rest.signedIn(),
                    rest.importCommand(),
                    java.util.List.of(),
                    "",
                    ex.file(),
                    ex.commit());
        } catch (RuntimeException ex) {
            CalledOff.passOn(ex);
            // A mirror that cannot be read yet is Start's to fetch and report.
            return rest;
        }
    }

    /**
     * Returns the repository a start names, as Start would find it.
     *
     * @param projectFile The project file, or {@code null}.
     * @param repository The name given, or {@code null}.
     * @return The repository, or {@code null} when there is none to find; a file that cannot be
     *     read, a name it does not have or a project's own repository it refuses work in is the
     *     other checks' to say.
     */
    private static org.fuin.porelo.core.project.@Nullable Repository namedRepository(
            final ProjectReader projectReader,
            @Nullable Path projectFile,
            @Nullable String repository) {
        if (projectFile == null || repository == null || repository.isBlank()) {
            return null;
        }
        try {
            final org.fuin.porelo.core.project.Project project = projectReader.read(projectFile);
            final org.fuin.porelo.core.project.Repository chosen =
                    GateSupport.repository(project, repository);
            return OwnRepository.refused(project, chosen.name()) ? null : chosen;
        } catch (RuntimeException ex) {
            CalledOff.passOn(ex);
            return null;
        }
    }

    /**
     * Returns the repository whose agent a start would take, as Start settles it.
     *
     * @param projectFile The project file, or {@code null}.
     * @param repository The name given, or {@code null}.
     * @param needsRepository Whether the run would have a gate.
     * @return The repository; the project's own for a run without a gate and none named; {@code
     *     null} when there is none to take, which the other checks say.
     */
    private static org.fuin.porelo.core.project.@Nullable Repository settledRepository(
            final ProjectReader projectReader,
            @Nullable Path projectFile,
            @Nullable String repository,
            boolean needsRepository) {
        if (projectFile == null) {
            return null;
        }
        if (repository != null && !repository.isBlank()) {
            return namedRepository(projectReader, projectFile, repository);
        }
        if (needsRepository) {
            return null;
        }
        try {
            return projectReader.read(projectFile).ownRepository();
        } catch (RuntimeException ex) {
            CalledOff.passOn(ex);
            return null;
        }
    }

    /**
     * Says why the agent cannot hold the task to the project file's number of subagents.
     *
     * @param projectReader The reader, including the caller's placement.
     * @param agent The task's agent.
     * @param projectFile The project file.
     * @return Start's refusal, or {@code null} when the agent can enforce it.
     */
    private static @Nullable String subagentsRefused(
            final ProjectReader projectReader, InstalledAgent agent, Path projectFile) {
        final int asked;
        try {
            asked = projectReader.read(projectFile).limits().subagents();
        } catch (RuntimeException ex) {
            CalledOff.passOn(ex);
            // A file that cannot be read is the other checks' to say.
            return null;
        }
        return TaskLaunch.subagentsRefused(
                agent.definition(), asked, TaskLaunch.subagentsFrom(null) + " " + asked);
    }

    /**
     * Everything a start needs except which repository it is for and the {@link #firstRules}.
     *
     * @param context The machine.
     * @param projectFile The project file, or {@code null}.
     * @param agentName Agent to run, or {@code null}.
     * @param providerName Provider to route through, or {@code null}.
     * @param credentialType Credential kind override, or {@code null}.
     * @param repository The repository the task is for, whose agent is taken without {@code
     *     agentName} and whose limits the start takes, or {@code null} when there is none yet.
     * @return What was found.
     */
    private static Result checkEverythingElse(
            PoreloContext context,
            @Nullable Path projectFile,
            @Nullable String agentName,
            @Nullable String providerName,
            @Nullable String credentialType,
            org.fuin.porelo.core.project.@Nullable Repository repository) {

        try (InstalledAgents agents = context.agents()) {

            final AgentChoice.Choice chosen =
                    AgentChoice.considerAgent(context, agents, agentName, repository);
            if (chosen.refusal() != null) {
                return refused(
                                switch (chosen.refusal()) {
                                    case UNKNOWN_AGENT -> Outcome.UNKNOWN_AGENT;
                                    case SEVERAL_AGENTS -> Outcome.SEVERAL_AGENTS;
                                },
                                chosen.detail())
                        .chosen(chosen);
            }
            final InstalledAgent agent = chosen.agent();
            if (agent == null) {
                return refused(
                        Outcome.NO_AGENT,
                        "no agent is installed, so there is nothing to"
                                + " run; a task can still be started as a shell");
            }
            return settled(
                            context,
                            projectFile,
                            repository,
                            agentName,
                            providerName,
                            credentialType,
                            chosen,
                            agent)
                    .chosen(chosen);

        } catch (org.fuin.porelo.agent.api.AgentException ex) {
            CalledOff.passOn(ex);
            // An agent that cannot be asked what it is. Not one of the outcomes above, because it
            // is not a choice anybody made - and refusing to answer at all would be worse than
            // saying which agent is broken.
            return refused(Outcome.UNKNOWN_AGENT, CliErrors.reason(ex));
        }
    }

    /**
     * As {@link #checkEverythingElse}, for a start that runs no agent: none is opened. Start asks
     * about the provider of a model the files name before it looks at the agent, so that stays; and
     * it reserves a new task under the vault's lock, so a shut vault refuses one.
     */
    private static Result withoutAnAgent(
            final PoreloContext context,
            final StartCheckRequest request,
            final org.fuin.porelo.core.project.@Nullable Repository repository) {
        final Path projectFile = request.projectFile();
        final org.fuin.porelo.core.project.Project project =
                projectFile == null ? null : withModels(context, projectFile, repository);
        final String unknown =
                project == null
                        ? null
                        : ModelChoice.unknownProvider(project, context.declaredProviders());
        if (unknown != null) {
            return refused(Outcome.UNKNOWN_PROVIDER, unknown);
        }
        final String task = request.taskName();
        if (project != null
                && CredentialWiring.hasVault(context)
                && context.opener().isEmpty()
                && (task == null
                        || !(new TaskIdentities(context).lookup(task, project.name())
                                instanceof TaskIdentities.Found))) {
            return refused(
                    Outcome.VAULT_LOCKED,
                    "the vault is locked, and a new task is made only while it is open; 'porelo"
                            + " vault unlock' at the machine");
        }
        return new Result(Outcome.READY, "", "", "", "no agent runs in this task");
    }

    /** The project with the models its repository's file names, or null when one does not read. */
    private static org.fuin.porelo.core.project.@Nullable Project withModels(
            final PoreloContext context,
            final Path projectFile,
            final org.fuin.porelo.core.project.@Nullable Repository repository) {
        try {
            final org.fuin.porelo.core.project.Project read =
                    context.projectReader().read(projectFile);
            return repository == null
                    ? read
                    : ModelChoice.withRepository(context, projectFile, read, repository);
        } catch (RuntimeException ex) {
            CalledOff.passOn(ex);
            return null;
        }
    }

    /**
     * Refuses as Start refuses: a provider the files name a model for that this machine does not
     * know, and a model they name for the task's provider that its agent has no flag for. A file
     * that does not read is answered elsewhere.
     */
    private static @Nullable Result modelRefused(
            final PoreloContext context,
            final Path projectFile,
            final org.fuin.porelo.core.project.@Nullable Repository repository,
            final InstalledAgent agent,
            final String provider) {
        final org.fuin.porelo.core.project.Project project =
                withModels(context, projectFile, repository);
        if (project == null) {
            return null;
        }
        final String unknown = ModelChoice.unknownProvider(project, context.declaredProviders());
        if (unknown != null) {
            return new Result(Outcome.UNKNOWN_PROVIDER, agent.name(), provider, "", unknown);
        }
        final ModelChoice.Settled settled =
                ModelChoice.settle(null, project, provider.isEmpty() ? null : provider);
        if (settled.model() != null && agent.definition().headless().modelFlag() == null) {
            return new Result(
                    Outcome.MODEL_REFUSED,
                    agent.name(),
                    provider,
                    "",
                    agent.name()
                            + " does not take a model, so "
                            + settled.model()
                            + " named by the "
                            + settled.from()
                            + " file for "
                            + provider
                            + " would change nothing");
        }
        return null;
    }

    /** Answers everything that follows once the agent is settled. */
    private static Result settled(
            PoreloContext context,
            @Nullable Path projectFile,
            org.fuin.porelo.core.project.@Nullable Repository repository,
            @Nullable String agentName,
            @Nullable String asked,
            @Nullable String credentialType,
            AgentChoice.Choice chosen,
            InstalledAgent agent) {
        // A flag wins over the provider the agent was found signed in to.
        final String providerName = asked != null ? asked : chosen.provider();
        // Before the provider and the credential, as Start refuses it.
        final String tooMany =
                projectFile == null || repository == null
                        ? null
                        : subagentsRefused(context.projectReader(), agent, projectFile);
        if (tooMany != null) {
            return new Result(Outcome.SUBAGENTS_REFUSED, agent.name(), "", "", tooMany);
        }
        // Beside the number, as Start refuses it: before the provider and the credential.
        final String effortRefused =
                TaskLaunch.effortRefused(
                        agent.definition(), EFFORT.isBound() ? EFFORT.get() : null);
        if (effortRefused != null) {
            return new Result(Outcome.EFFORT_REFUSED, agent.name(), "", "", effortRefused);
        }

        final org.fuin.porelo.agent.api.ProviderDirectory.Found declaredProviders =
                context.declaredProviders();
        final SelectedProvider.Choice serving =
                SelectedProvider.consider(
                        declaredProviders.providers(),
                        declaredProviders::refusal,
                        agent.definition(),
                        providerName);
        if (serving.refusal() != null) {
            return new Result(
                    switch (serving.refusal()) {
                        case NO_PROVIDER_CHOSEN -> Outcome.NO_PROVIDER_CHOSEN;
                        case UNKNOWN_PROVIDER -> Outcome.UNKNOWN_PROVIDER;
                        case WRONG_DIALECT -> Outcome.WRONG_DIALECT;
                        case UNKNOWN_TO_AGENT -> Outcome.UNKNOWN_TO_AGENT;
                    },
                    agent.name(),
                    serving.wanted() == null ? "" : serving.wanted(),
                    "",
                    serving.detail());
        }

        final CredentialChoice choice =
                new CredentialChoice(context, providerName, credentialType, agentName);
        final String provider = serving.selection() == null ? "" : serving.selection().name();

        // As Start settles and refuses it, before the credential: a model that would be dropped.
        if (projectFile != null) {
            final Result model = modelRefused(context, projectFile, repository, agent, provider);
            if (model != null) {
                return model;
            }
        }

        if (serving.selection() == null || choice.tokenVariable(agent) == null) {
            // Takes no brokered credential, so there is nothing that could be missing.
            return new Result(
                    Outcome.READY,
                    agent.name(),
                    provider,
                    "",
                    "'" + agent.name() + "' needs no brokered credential");
        }

        final String credential = choice.credentialLabel(agent);
        final var stored = context.readableCredentials();
        if (stored.isEmpty()) {
            return new Result(
                    Outcome.VAULT_LOCKED,
                    agent.name(),
                    provider,
                    credential,
                    "the vault is locked, so whether '"
                            + credential
                            + "' is there cannot be"
                            + " answered; 'porelo vault unlock' at the machine");
        }
        final ProviderCredentials.Held held = choice.held(agent);
        if (choice.refusal() != null) {
            return new Result(
                    Outcome.CREDENTIAL_MISSING,
                    agent.name(),
                    provider,
                    credential,
                    choice.refusal());
        }
        if (held != null && CredentialWiring.stateOf(held) == StartCredentials.State.ENDED) {
            return ended(
                    context,
                    agent,
                    provider,
                    credential,
                    held,
                    serving.selection() == null ? null : serving.selection().definition());
        }
        if (held == null) {
            // The sign-in first, for an agent that has one: a new person told only what is
            // missing went on to the one start that needs no credential, a shell where the
            // agent said "Not logged in".
            final AgentChoice.Found found =
                    chosen.chosen() != null ? chosen.chosen() : AgentChoice.found(context, agent);
            final AgentChoice.SignInWays ways =
                    AgentChoice.SignInWays.of(
                            agent.name(),
                            ProviderSignIn.of(
                                            context,
                                            serving.selection() == null
                                                    ? null
                                                    : serving.selection().definition(),
                                            agent.definition())
                                    .command(),
                            AgentChoice.importCommand(
                                    found,
                                    provider,
                                    agent.definition().provider() == null
                                            ? null
                                            : agent.definition().provider().defaultProvider()));
            return new Result(
                            Outcome.CREDENTIAL_MISSING,
                            agent.name(),
                            provider,
                            credential,
                            "the vault holds no credential for '"
                                    + credential
                                    + "'"
                                    + (ways.none() ? "" : "; " + ways.say()))
                    .importing(ways);
        }
        final var unusable = choice.unbrokerable(agent);
        if (unusable != null) {
            return new Result(
                    Outcome.CREDENTIAL_UNUSABLE,
                    agent.name(),
                    provider,
                    credential,
                    unusable.reason());
        }
        return new Result(
                Outcome.READY,
                agent.name(),
                provider,
                credential,
                "'" + credential + "' is stored and usable");
    }

    /** Names what puts a new credential in the place of one that ended, never a copy. */
    private static Result ended(
            final PoreloContext context,
            final InstalledAgent agent,
            final String provider,
            final String credential,
            final ProviderCredentials.Held held,
            final org.fuin.porelo.agent.api.@Nullable ProviderDefinition definition) {
        final java.util.List<String> anew = anew(context, agent, held, definition);
        final AgentChoice.SignInWays ways = waysAnew(agent, anew);
        return new Result(
                        Outcome.CREDENTIAL_MISSING,
                        agent.name(),
                        provider,
                        credential,
                        saidEnded(held, anew, ways))
                .importing(ways);
    }

    /**
     * Says that an agent's model credential ended for good, when, and what puts a new one in its
     * place. Public for {@code porelo setup}, which says it in a start's words.
     *
     * @param context The machine.
     * @param agent The agent.
     * @param held The credential kept for its provider.
     * @param definition The provider, or {@code null} when none is chosen.
     * @return The sentence, or {@code null} while the credential holds or can be renewed.
     */
    public static @Nullable String endedForGood(
            final PoreloContext context,
            final InstalledAgent agent,
            final ProviderCredentials.Held held,
            final org.fuin.porelo.agent.api.@Nullable ProviderDefinition definition) {
        if (CredentialWiring.stateOf(held) != StartCredentials.State.ENDED) {
            return null;
        }
        final java.util.List<String> anew = anew(context, agent, held, definition);
        return saidEnded(held, anew, waysAnew(agent, anew));
    }

    private static java.util.List<String> anew(
            final PoreloContext context,
            final InstalledAgent agent,
            final ProviderCredentials.Held held,
            final org.fuin.porelo.agent.api.@Nullable ProviderDefinition definition) {
        return StartCredentialRefusals.anew(
                held, ProviderSignIn.of(context, definition, agent.definition()));
    }

    private static boolean storesKey(final java.util.List<String> anew) {
        return "put".equals(anew.get(1));
    }

    private static AgentChoice.SignInWays waysAnew(
            final InstalledAgent agent, final java.util.List<String> anew) {
        return AgentChoice.SignInWays.of(
                agent.name(), storesKey(anew) ? java.util.List.of() : anew, java.util.List.of());
    }

    private static String saidEnded(
            final ProviderCredentials.Held held,
            final java.util.List<String> anew,
            final AgentChoice.SignInWays ways) {
        return CredentialWiring.ended(held)
                + "; "
                + (storesKey(anew)
                        ? "store a new one with 'porelo " + String.join(" ", anew) + "'"
                        : ways.say());
    }
}
