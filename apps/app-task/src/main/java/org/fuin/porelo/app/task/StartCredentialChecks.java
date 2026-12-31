package org.fuin.porelo.app.task;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Supplier;
import org.fuin.porelo.agent.api.AgentException;
import org.fuin.porelo.agent.api.InstalledAgent;
import org.fuin.porelo.agent.api.InstalledAgents;
import org.fuin.porelo.app.account.Offer;
import org.fuin.porelo.app.account.PoreloBinary;
import org.fuin.porelo.app.account.RecordLending;
import org.fuin.porelo.app.account.RecordLoan;
import org.fuin.porelo.app.account.VaultNames;
import org.fuin.porelo.app.account.VaultReading;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.ProviderViews;
import org.fuin.porelo.app.model.ProviderCredentials;
import org.fuin.porelo.app.model.TaskSecrets;
import org.fuin.porelo.app.taskstate.TaskHelpers;
import org.fuin.porelo.app.vault.AgentSignInRuns;
import org.fuin.porelo.app.vault.AuthorizationsNeeded;
import org.fuin.porelo.app.vault.CredentialChoice;
import org.fuin.porelo.app.vault.ProviderSignIn;
import org.fuin.porelo.app.vault.RecordsState;
import org.fuin.porelo.core.credential.CredentialException;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.wire.TaskMode;
import org.fuin.porelo.wire.TaskProfile;
import org.jspecify.annotations.Nullable;

/**
 * Decides whether a start's credentials are ready: the credentials a project names, the model's
 * credential of the agent, a stopped task's recorded one, and the authorizations a grant needs.
 *
 * <p>It reads what it needs through the ports it is built with and writes nothing of the launch's;
 * what a check finds comes back as a {@link Verdict}, and the caller keeps it.
 */
final class StartCredentialChecks {
    /** What a refusal of an unattended start for a credential says last. */
    private static final String UNATTENDED_REFUSED =
            "nothing was created; an unattended run cannot ask anybody, so it is refused rather than started to fail";

    /**
     * What a check found: the refusal, if any, and what it recorded of a refused credential.
     *
     * @param refused The refusal, or {@code null} when the check refuses nothing.
     * @param credential What the check recorded of the credential it refused, or {@code null} where
     *     it recorded nothing.
     */
    record Verdict(
            StartResult.@Nullable Refused refused,
            TaskLaunch.@Nullable CredentialRefusal credential) {
        static final Verdict NONE = new Verdict(null, null);

        /** Returns whether the check refuses the start. */
        boolean refuses() {
            return refused != null;
        }
    }

    private final PoreloContext context;
    private final Supplier<LaunchRequest> request;
    private final Supplier<CredentialChoice> credentials;
    private final Supplier<CredentialWiring> wiring;
    private final Supplier<Offer> offer;
    private final Supplier<Optional<AgentSignInRuns>> signIns;
    private final RecordLending lending;
    private final BooleanSupplier waitForSignIn;
    private final Function<Project, String> container;
    private final Function<@Nullable InstalledAgent, List<String>> signInCommand;
    private final Function<@Nullable InstalledAgent, String> signIn;

    /**
     * Constructor.
     *
     * @param context Where the vault, the credentials and the paths come from.
     * @param lending Lends the person's records the run asks for.
     * @param request The request of the start, read at each check.
     * @param credentials What the credentials of the start are chosen from.
     * @param wiring What the start's credential wiring says is unavailable.
     * @param offer Who is offered a remedy.
     * @param signIns The daemon's sign-in registry, when there is one.
     * @param waitForSignIn Whether a running sign-in is waited for.
     * @param container The name of the container a project's task runs in.
     * @param signInCommand The command that signs the agent in, as arguments, or empty.
     * @param signIn The sentence that says how to sign the agent in.
     */
    StartCredentialChecks(
            PoreloContext context,
            RecordLending lending,
            Supplier<LaunchRequest> request,
            Supplier<CredentialChoice> credentials,
            Supplier<CredentialWiring> wiring,
            Supplier<Offer> offer,
            Supplier<Optional<AgentSignInRuns>> signIns,
            BooleanSupplier waitForSignIn,
            Function<Project, String> container,
            Function<@Nullable InstalledAgent, List<String>> signInCommand,
            Function<@Nullable InstalledAgent, String> signIn) {
        this.context = context;
        this.lending = lending;
        this.request = request;
        this.credentials = credentials;
        this.wiring = wiring;
        this.offer = offer;
        this.signIns = signIns;
        this.waitForSignIn = waitForSignIn;
        this.container = container;
        this.signInCommand = signInCommand;
        this.signIn = signIn;
    }

    /**
     * Finds the person's record a run asks to be lent, and has its token once.
     *
     * @param instance The instance as the run names it.
     * @return The loan.
     * @throws org.fuin.porelo.core.credential.CredentialRefusal When it cannot be used.
     */
    RecordLoan lent(final String instance) {
        return TaskLoans.usable(lending, instance);
    }

    /**
     * Returns the remedy for a credential a start lacks: the command a refusal would name, run on
     * this terminal - its own code, which asks a key without echo or runs the agent's sign-in - and
     * the credential looked for again after.
     *
     * @param unavailable What is missing, as the refusal says it.
     * @param command The command's arguments after {@code porelo}.
     * @param holds Whether the credential is there.
     * @return The remedy.
     */
    Offer.Remedy credentialRemedy(
            final String unavailable, final List<String> command, final BooleanSupplier holds) {
        final String said = "porelo " + String.join(" ", command);
        return new Offer.Remedy(
                unavailable,
                "Run '" + said + "' now?",
                said,
                "",
                false,
                () -> {
                    final int ended =
                            context.exec()
                                    .applyAsInt(
                                            java.util.stream.Stream.concat(
                                                            java.util.stream.Stream.of(
                                                                    PoreloBinary.path()),
                                                            command.stream())
                                                    .toList());
                    VaultReading.again();
                    return ended == 0;
                },
                holds);
    }

    /**
     * Says whether the agent's credential cannot be brokered, and prints why.
     *
     * @param agent The task's agent, or {@code null}.
     * @param notices Where the refusal's lines are said.
     * @return Whether it cannot.
     */
    boolean refusesCredential(@Nullable InstalledAgent agent, StartNotices notices) {
        return TaskLaunch.printed(credentialRefusal(agent), notices);
    }

    /**
     * Says why the agent's credential cannot be brokered, and what to do about it.
     *
     * @param agent The task's agent, or {@code null}.
     * @return The refusal, or {@code null} when it can be.
     */
    StartResult.@Nullable Refused credentialRefusal(@Nullable InstalledAgent agent) {
        final var refusal = credentials.get().unbrokerable(agent);
        if (refusal == null) {
            return null;
        }
        return new StartResult.Refused(
                StartRefusal.CREDENTIAL_REFUSED,
                List.of(refusal.reason(), refusal.remedy()),
                false);
    }

    /**
     * Refuses every missing non-model credential before considering a wait on the agent, printing
     * the refusal.
     *
     * @param project The project the start reads.
     * @param mode How the task is to run.
     * @param notices Where the refusal's lines are said.
     * @return What the check found.
     */
    Verdict refusesOtherCredentials(Project project, TaskMode mode, StartNotices notices) {
        final Verdict verdict = otherCredentialsRefusal(project, mode);
        TaskLaunch.printed(verdict.refused(), notices);
        return verdict;
    }

    /**
     * Refuses every missing non-model credential before considering a wait on the agent.
     *
     * @param project The project the start reads.
     * @param mode How the task is to run.
     * @return What the check found.
     */
    Verdict otherCredentialsRefusal(Project project, TaskMode mode) {
        final Map<String, String> others = TaskLoans.withoutLoans(request.get().credentials());
        // A destination nobody declared refuses a start in every mode, before whether its
        // credential is there: the same words and the same rule the launch and CanStart answer
        // with, so the earlier check cannot say it otherwise.
        final String undeclared =
                StartCheck.undeclared(
                        context, request.get().projectFile(), request.get().credentials());
        if (undeclared != null) {
            return new Verdict(
                    new StartResult.Refused(
                            StartRefusal.CREDENTIAL_REFUSED,
                            List.of(
                                    undeclared.substring(undeclared.indexOf('\n') + 1),
                                    "nothing was created; declare it in "
                                            + context.paths().xdg().data().resolve("destinations")
                                            + ", or correct what names it"),
                            false),
                    null);
        }
        // In every mode too: a person's record is lent because this run asked for it.
        final TaskLoans.Refused unlent = TaskLoans.refusal(lending, request.get().credentials());
        if (unlent != null) {
            return new Verdict(
                    unlent.start(),
                    unlent.locked() ? new TaskLaunch.CredentialRefusal("", true, null) : null);
        }
        if (mode != TaskMode.UNATTENDED) {
            return Verdict.NONE;
        }
        final java.util.Set<String> names =
                new java.util.LinkedHashSet<>(project.credentials().keySet());
        names.addAll(others.keySet());
        names.addAll(StartCheck.keyedServers(context, project));
        for (final String name : names) {
            final StartCredentials.State state =
                    CredentialWiring.credentialUnavailable(context.namedCredentials(), name);
            if (state == StartCredentials.State.PRESENT && authorizationMissing(name)) {
                // Asked of a person too, not only said here, in the launch's words: somebody else
                // may be the one who can grant it.
                AuthorizationsNeeded.raise(
                        context,
                        name,
                        container.apply(project),
                        project.name(),
                        AuthorizationsNeeded.NEVER);
                return new Verdict(
                        new StartResult.Refused(
                                StartRefusal.CREDENTIAL_REFUSED,
                                List.of(
                                        "credential '"
                                                + name
                                                + "': nobody has granted it yet; a person authorizes it once with"
                                                + " 'porelo vault authorize "
                                                + name
                                                + "'",
                                        UNATTENDED_REFUSED),
                                false),
                        null);
            }
            if (state != StartCredentials.State.PRESENT) {
                final boolean locked = state == StartCredentials.State.VAULT_LOCKED;
                return new Verdict(
                        new StartResult.Refused(
                                locked
                                        ? StartRefusal.VAULT_LOCKED
                                        : StartRefusal.CREDENTIAL_REFUSED,
                                List.of(
                                        "the project names credential '"
                                                + name
                                                + "', and "
                                                + CredentialWiring.reason(state, name),
                                        UNATTENDED_REFUSED),
                                false),
                        locked ? new TaskLaunch.CredentialRefusal("", true, null) : null);
            }
        }
        return Verdict.NONE;
    }

    /**
     * Returns whether every credential the project and the request name, but the agent's, is
     * present and granted: other missing credentials cannot be repaired by the agent's sign-in.
     *
     * @param project The project the start reads.
     * @return Whether they are.
     */
    boolean otherCredentialsPresent(Project project) {
        final java.util.Set<String> names =
                new java.util.LinkedHashSet<>(project.credentials().keySet());
        names.addAll(TaskLoans.withoutLoans(request.get().credentials()).keySet());
        names.addAll(StartCheck.keyedServers(context, project));
        return names.stream()
                .allMatch(
                        name ->
                                CredentialWiring.credentialUnavailable(
                                                        context.namedCredentials(), name)
                                                == StartCredentials.State.PRESENT
                                        && !authorizationMissing(name));
    }

    /**
     * A stopped container keeps its agent; checking its recorded provider needs no installed
     * adapter.
     *
     * @param profile The task's recorded profile.
     * @param container The task's container.
     * @param project The project the start reads.
     * @param mode How the task is to run.
     * @param reporter Where the refusal's lines are said.
     * @return What the check found.
     */
    Verdict refusesRecordedCredentials(
            TaskProfile profile,
            String container,
            Project project,
            TaskMode mode,
            LaunchReporter reporter) {
        final Verdict verdict =
                recordedCredentialsRefusal(profile, container, project, mode, reporter.err());
        TaskLaunch.printed(verdict.refused(), reporter.notices());
        return verdict;
    }

    /**
     * Refuses a stopped task whose recorded agent's credential is missing, as {@link
     * #refusesRecordedCredentials} does.
     *
     * @param asking Where a shut vault asks to be opened.
     * @return The refusal, saying nothing where the daemon's sign-in registry answers it; or no
     *     refusal when the task may start.
     */
    Verdict recordedCredentialsRefusal(
            TaskProfile profile,
            String container,
            Project project,
            TaskMode mode,
            PrintWriter asking) {
        if (!StartCredentialRefusals.refusesWithoutCredential(mode)) {
            return Verdict.NONE;
        }
        final String agent = profile.agent();
        final String provider = profile.provider();
        context.openIfShut(
                provider != null
                        || !project.credentials().isEmpty()
                        || !StartCheck.keyedServers(context, project).isEmpty()
                        || !request.get().credentials().isEmpty(),
                true,
                asking);
        final Verdict others = otherCredentialsRefusal(project, mode);
        if (others.refuses()) {
            return others;
        }
        if (agent == null || provider == null) {
            return Verdict.NONE;
        }
        // The broker's original key wins over a provider alias.
        return modelRefusal(
                agent,
                provider,
                recordedKey(container),
                waitForSignIn.getAsBoolean() && otherCredentialsPresent(project),
                false);
    }

    /**
     * Refuses to run the agent of a task that is up again where the model credential that serves it
     * is missing, ended or in a shut vault, printing the refusal.
     *
     * @param profile The task's recorded profile.
     * @param container The task's container.
     * @param reporter Where the refusal's lines are said.
     * @return What the check found.
     */
    Verdict refusesServingCredential(
            TaskProfile profile, String container, LaunchReporter reporter) {
        final Verdict verdict = servingCredentialRefusal(profile, container, reporter.err());
        TaskLaunch.printed(verdict.refused(), reporter.notices());
        return verdict;
    }

    /**
     * Refuses as {@link #refusesServingCredential} does. The project's other credentials are never
     * asked about: the task runs with the ones it was given.
     *
     * @param profile The task's recorded profile.
     * @param container The task's container.
     * @param asking Where a shut vault asks to be opened.
     * @return What the check found.
     */
    Verdict servingCredentialRefusal(TaskProfile profile, String container, PrintWriter asking) {
        final String agent = profile.agent();
        final String provider = profile.provider();
        if (agent == null || provider == null) {
            return Verdict.NONE;
        }
        final String key = recordedKey(container);
        // A broker of a task without a model credential was started with another one's name.
        final boolean model =
                key != null
                        && (key.startsWith(VaultNames.CREDENTIAL_PREFIX) || key.equals(provider));
        if (!model) {
            return takesCredential(agent, provider)
                    ? notUsable(
                            "the task was started without a credential for '"
                                    + provider
                                    + "' and is given none later; start a new task")
                    : Verdict.NONE;
        }
        context.openIfShut(true, true, asking);
        return modelRefusal(agent, provider, key, waitForSignIn.getAsBoolean(), true);
    }

    /** Whether a new start would give the agent a credential; what cannot be told counts as yes. */
    private boolean takesCredential(String agent, String provider) {
        try (InstalledAgents agents = context.agents()) {
            final InstalledAgent installed = agents.find(agent).orElse(null);
            return installed == null
                    || CredentialWiring.takesCredential(
                            new CredentialChoice(
                                    context, provider, request.get().credentialType(), agent),
                            installed);
        } catch (AgentException ex) {
            return true;
        }
    }

    /**
     * Refuses to run the agent of a task that is up for what no sign-in repairs: nothing is
     * recorded of the credential, which would have the daemon ask for one.
     */
    private static Verdict notUsable(String why) {
        return new Verdict(
                new StartResult.Refused(
                        StartRefusal.CREDENTIAL_REFUSED,
                        List.of(why, "nothing was started"),
                        false),
                null);
    }

    /**
     * Refuses where the credential a running task's broker holds ended and what was stored since is
     * one that broker does not take.
     */
    private Verdict replacedRefusal(ProviderCredentials.Held ended) {
        final String provider = ended.record().instance().adapter();
        try {
            return RecordsState.replaced(context, ended.record())
                    ? notUsable(RecordsState.notTaken(provider))
                    : Verdict.NONE;
        } catch (IOException | CredentialException ex) {
            return notUsable(
                    "whether the running task takes the new credential for '"
                            + provider
                            + "' cannot be read: "
                            + ex.getMessage());
        }
    }

    /** Returns the credential a task's broker was started with, or {@code null}. */
    private @Nullable String recordedKey(String container) {
        final Path runtime = context.paths().tasks().containerState(container);
        return brokerCredential(
                TaskHelpers.readFrom(
                        java.nio.file.Files.isDirectory(runtime)
                                ? runtime
                                : context.paths().tasks().taskRecord(container)));
    }

    /**
     * Refuses a task whose model credential is not usable.
     *
     * @param agent The task's agent.
     * @param provider Its provider.
     * @param recordedKey The credential its broker was started with, or {@code null}.
     * @param waits Whether a running sign-in is waited for.
     * @param up Whether the task is up, so that only its own kind of credential reaches it.
     */
    private Verdict modelRefusal(
            String agent,
            String provider,
            @Nullable String recordedKey,
            boolean waits,
            boolean up) {
        final String[] unsaid = {null};
        final ProviderCredentials.Held[] ended = {null};
        // What the first look found ended: a wait for a sign-in may store another in its place.
        final ProviderCredentials.Held[] endedBefore = {null};
        final Supplier<StartCredentials.State> available =
                () -> {
                    unsaid[0] = null;
                    ended[0] = null;
                    if (recordedKey != null) {
                        final StartCredentials.State state =
                                CredentialWiring.credentialUnavailable(context, recordedKey);
                        if (state == StartCredentials.State.ENDED) {
                            ended[0] = CredentialWiring.recordedModel(context, recordedKey);
                            if (endedBefore[0] == null) {
                                endedBefore[0] = ended[0];
                            }
                        }
                        return state;
                    }
                    final var stored = context.readableCredentials();
                    if (stored.isEmpty()) {
                        return StartCredentials.State.VAULT_LOCKED;
                    }
                    final var definition = context.providers().get(provider);
                    try {
                        final ProviderCredentials.Held held =
                                definition == null
                                        ? null
                                        : new ProviderCredentials(context)
                                                .held(
                                                        definition,
                                                        request.get().credentialType(),
                                                        List.of())
                                                .orElse(null);
                        final StartCredentials.State state = CredentialWiring.stateOf(held);
                        if (state == StartCredentials.State.ENDED) {
                            ended[0] = held;
                        }
                        return state;
                    } catch (org.fuin.porelo.core.credential.CredentialRefusal ex) {
                        unsaid[0] = ex.getMessage();
                        return StartCredentials.State.MISSING;
                    }
                };
        final Optional<AgentSignInRuns> runs = signIns.get();
        final StartCredentials.Refusal refusal =
                StartCredentials.check(agent, available, runs.orElse(null), waits);
        if (refusal == null) {
            final ProviderCredentials.Held before = endedBefore[0];
            return up && before != null ? replacedRefusal(before) : Verdict.NONE;
        }
        final TaskLaunch.CredentialRefusal recorded =
                new TaskLaunch.CredentialRefusal(
                        agent,
                        refusal.state() == StartCredentials.State.VAULT_LOCKED,
                        refusal.running());
        if (runs.isPresent()) {
            // The daemon answers it with the sign-in it waits for, in words of its own.
            return new Verdict(
                    new StartResult.Refused(
                            StartCredentialRefusals.reasonOf(recorded), List.of(), false),
                    recorded);
        }
        final ProviderCredentials.Held gone = ended[0];
        final var definition = context.providers().get(provider);
        final ProviderSignIn way =
                definition == null
                        ? new ProviderSignIn(provider, List.of())
                        : ProviderSignIn.of(context, definition, agent);
        final String kind = up ? kindOf(provider, recordedKey) : null;
        final List<String> command;
        if (kind != null) {
            command = StartCredentialRefusals.anew(provider, kind, way, gone != null);
        } else if (gone != null) {
            command = StartCredentialRefusals.anew(gone, way);
        } else {
            command =
                    way.command().isEmpty()
                            ? StartCredentialRefusals.nextCommand(definition, provider)
                            : way.command();
        }
        return new Verdict(
                new StartResult.Refused(
                        StartCredentialRefusals.reasonOf(recorded),
                        List.of(
                                gone != null
                                        ? CredentialWiring.ended(gone)
                                        : String.valueOf(
                                                CredentialWiring.reason(
                                                        refusal.state(), provider, unsaid[0])),
                                (up ? "nothing was started; " : "nothing was created; ")
                                        + StartCredentialRefusals.nextStep(command)),
                        false),
                recorded);
    }

    /** Returns the kind of a provider's credential a broker was started with, or {@code null}. */
    private static @Nullable String kindOf(String provider, @Nullable String recordedKey) {
        if (recordedKey == null) {
            return null;
        }
        return ProviderViews.KINDS.stream()
                .filter(
                        kind ->
                                recordedKey.equals(
                                        VaultNames.CREDENTIAL_PREFIX + provider + "-" + kind))
                .findFirst()
                .orElse(null);
    }

    private List<String> anew(InstalledAgent agent, ProviderCredentials.Held ended) {
        final var selection = credentials.get().provider(agent);
        return StartCredentialRefusals.anew(
                ended,
                ProviderSignIn.of(
                        context,
                        selection == null ? null : selection.definition(),
                        agent.definition()));
    }

    private static @Nullable String brokerCredential(TaskHelpers helpers) {
        for (final TaskHelpers.Helper helper : helpers.helpers()) {
            if ("vault".equals(helper.name())) {
                final int option = helper.command().indexOf("--credential");
                if (option >= 0 && option + 1 < helper.command().size()) {
                    return helper.command().get(option + 1);
                }
            }
        }
        return null;
    }

    /**
     * Keeps terminal remedies and words on the same gate the daemon reads as values, printing the
     * refusal.
     *
     * @param agent The task's agent, or {@code null}.
     * @param project The project the start reads.
     * @param mode How the task is to run.
     * @param reporter Where a credential put in place and the refusal's lines are said.
     * @return What the check found.
     */
    Verdict refusesStartCredentials(
            @Nullable InstalledAgent agent,
            Project project,
            TaskMode mode,
            LaunchReporter reporter) {
        final Verdict verdict =
                startCredentialsRefusal(agent, project, mode, reporter.notices(), reporter.err());
        TaskLaunch.printed(verdict.refused(), reporter.notices());
        return verdict;
    }

    /**
     * Keeps terminal remedies and words on the same gate the daemon reads as values, as {@link
     * #refusesStartCredentials} does.
     *
     * @param notices Where a credential put in place is said.
     * @param asking Where a shut vault asks to be opened and a remedy is offered.
     * @return The refusal, saying nothing where the daemon's sign-in registry answers it; or no
     *     refusal when the task may start.
     */
    Verdict startCredentialsRefusal(
            @Nullable InstalledAgent agent,
            Project project,
            TaskMode mode,
            StartNotices notices,
            PrintWriter asking) {
        if (!StartCredentialRefusals.refusesWithoutCredential(mode)) {
            return Verdict.NONE;
        }
        context.openIfShut(
                !project.credentials().isEmpty()
                        || !StartCheck.keyedServers(context, project).isEmpty()
                        || !request.get().credentials().isEmpty()
                        || wiring.get().unavailableFor(agent) != StartCredentials.State.PRESENT,
                true,
                asking);
        final Verdict others = otherCredentialsRefusal(project, mode);
        if (others.refuses()) {
            return others;
        }
        final StartResult.Refused unbrokerable = credentialRefusal(agent);
        if (unbrokerable != null) {
            return new Verdict(unbrokerable, null);
        }
        if (agent == null) {
            return Verdict.NONE;
        }
        final Optional<AgentSignInRuns> runs = signIns.get();
        final StartCredentials.Refusal refusal =
                StartCredentials.check(
                        agent.name(),
                        () -> wiring.get().unavailableFor(agent),
                        runs.orElse(null),
                        waitForSignIn.getAsBoolean() && otherCredentialsPresent(project));
        if (refusal == null) {
            return Verdict.NONE;
        }
        final TaskLaunch.CredentialRefusal recorded =
                new TaskLaunch.CredentialRefusal(
                        agent.name(),
                        refusal.state() == StartCredentials.State.VAULT_LOCKED,
                        refusal.running());
        if (runs.isPresent()) {
            // The daemon answers it with the sign-in it waits for, in words of its own.
            return new Verdict(
                    new StartResult.Refused(
                            StartCredentialRefusals.reasonOf(recorded), List.of(), false),
                    recorded);
        }
        final ProviderCredentials.Held ended =
                refusal.state() == StartCredentials.State.ENDED
                        ? credentials.get().held(agent)
                        : null;
        final String unavailable =
                ended != null
                        ? CredentialWiring.ended(ended)
                        : java.util.Objects.requireNonNull(
                                CredentialWiring.reason(
                                        refusal.state(),
                                        credentials.get().credentialLabel(agent),
                                        credentials.get().refusal()),
                                "a refused credential has a reason");
        final List<String> anew = ended == null ? List.of() : anew(agent, ended);
        final Offer offered = offer.get();
        final List<String> command;
        if (offered == Offer.NOBODY) {
            command = List.of();
        } else {
            command = ended == null ? signInCommand.apply(agent) : anew;
        }
        if (!command.isEmpty()
                && offered.resolve(
                        credentialRemedy(
                                unavailable,
                                command,
                                () ->
                                        wiring.get().unavailableFor(agent)
                                                == StartCredentials.State.PRESENT),
                        asking)) {
            notices.notice(
                    Notice.said(
                            "credential "
                                    + String.join(" ", command.subList(1, command.size()))
                                    + " - in place"));
            notices.flush();
            return Verdict.NONE;
        }
        if (command.isEmpty()) {
            final String step =
                    ended == null ? signIn.apply(agent) : StartCredentialRefusals.nextStep(anew);
            return new Verdict(
                    new StartResult.Refused(
                            StartCredentialRefusals.reasonOf(recorded),
                            List.of(
                                    unavailable,
                                    "nothing was created; "
                                            + (mode == TaskMode.UNATTENDED
                                                    ? "an unattended run cannot ask anybody, so it is refused rather than started to fail. "
                                                            + step.replaceFirst("; $", "")
                                                    : "the agent would start without a credential and fail on its first request. "
                                                            + step
                                                            + "'--attach shell' starts the task without one.")),
                            false),
                    recorded);
        }
        return new Verdict(
                new StartResult.Refused(
                        StartCredentialRefusals.reasonOf(recorded), List.of(), true),
                recorded);
    }

    /**
     * Returns whether a declared grant is unusable until a person has authorized it.
     *
     * @param name The credential's vault entry.
     * @return Whether it is granted by a declaration and its authorization is not stored.
     */
    boolean authorizationMissing(String name) {
        return ungrantedAuthorization(name) && !authorizationStored(name);
    }

    /**
     * Returns whether a person has stored the authorization of a grant.
     *
     * @param name The credential's vault entry.
     * @return Whether it is stored.
     */
    boolean authorizationStored(String name) {
        return context.opener()
                .map(
                        opener ->
                                VaultReading.entries(context.vault(), opener)
                                        .containsKey(TaskSecrets.GRANT_PREFIX + name))
                .orElse(false);
    }

    /**
     * Returns whether the entry is a grant, whatever its authorization.
     *
     * @param name The credential's vault entry.
     * @return Whether it is one.
     */
    boolean ungrantedAuthorization(String name) {
        final org.fuin.porelo.vault.VaultEntry entry =
                context.namedCredentials().map(stored -> stored.get(name)).orElse(null);
        return entry != null && org.fuin.porelo.vault.oauth.Grants.isGrant(entry.type());
    }
}
