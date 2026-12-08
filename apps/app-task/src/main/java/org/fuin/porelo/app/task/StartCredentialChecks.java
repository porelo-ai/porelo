package org.fuin.porelo.app.task;

import java.io.PrintWriter;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Supplier;
import org.fuin.porelo.agent.api.InstalledAgent;
import org.fuin.porelo.app.base.Offer;
import org.fuin.porelo.app.base.PoreloBinary;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.TaskHelpers;
import org.fuin.porelo.app.model.ProviderCredentials;
import org.fuin.porelo.app.model.TaskSecrets;
import org.fuin.porelo.app.vault.AgentSignInRuns;
import org.fuin.porelo.app.vault.AuthorizationsNeeded;
import org.fuin.porelo.app.vault.CredentialChoice;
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
    private final BooleanSupplier waitForSignIn;
    private final Function<Project, String> container;
    private final Function<@Nullable InstalledAgent, List<String>> signInCommand;
    private final Function<@Nullable InstalledAgent, String> signIn;

    /**
     * Constructor.
     *
     * @param context Where the vault, the credentials and the paths come from.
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
     * Returns the exit code a refusal answers with.
     *
     * @param refusal Why the credentials are refused, or {@code null} when they are ready.
     * @return The refusal's exit code, or 69 where there is none.
     */
    static int codeOf(@Nullable StartRefusal refusal) {
        return refusal == null ? 69 : refusal.exitCode();
    }

    /**
     * Returns why a refused credential refuses, from what the check recorded of it.
     *
     * @param credential What was recorded, or {@code null}.
     * @return The reason.
     */
    static StartRefusal reasonOf(TaskLaunch.@Nullable CredentialRefusal credential) {
        if (credential == null) {
            return StartRefusal.CREDENTIAL_REFUSED;
        }
        return credential.locked() ? StartRefusal.VAULT_LOCKED : StartRefusal.SIGN_IN_NEEDED;
    }

    /**
     * Returns whether a credential that cannot be had refuses the start.
     *
     * @param mode The mode asked for.
     * @return Whether it does.
     */
    static boolean refusesWithoutCredential(TaskMode mode) {
        return mode == TaskMode.UNATTENDED || mode == TaskMode.AGENT;
    }

    /**
     * Returns the one command that gets a task its credential, said where a start is refused for
     * want of it.
     *
     * @param agent The agent's name, or {@code null} when none is installed.
     * @param logsIn Whether the agent declares a login of its own.
     * @param provider The provider chosen, or {@code null}.
     * @param credential The vault entry the credential would be under.
     * @return The sentence, ending in "; ", or empty when there is nothing to name.
     */
    static String nextStep(
            @Nullable String agent,
            boolean logsIn,
            org.fuin.porelo.agent.api.@Nullable ProviderDefinition provider,
            String credential) {
        final List<String> command = nextCommand(agent, logsIn, provider, credential);
        if (command.isEmpty()) {
            return "";
        }
        final String said = "'porelo " + String.join(" ", command) + "'";
        return switch (command.get(1)) {
            case "authorize" -> "Grant it first with " + said + "; ";
            case "login" -> "Sign in first with " + said + "; ";
            default -> "Store its key first with " + said + "; ";
        };
    }

    /**
     * Returns the one command that gets a task its credential, as {@link #nextStep} says it, as
     * arguments.
     *
     * @param agent The agent's name, or {@code null} when none is installed.
     * @param logsIn Whether the agent declares a login of its own.
     * @param provider The provider chosen, or {@code null}.
     * @param credential The vault entry the credential would be under.
     * @return Its arguments after {@code porelo}, or empty when there is nothing to name.
     */
    static List<String> nextCommand(
            @Nullable String agent,
            boolean logsIn,
            org.fuin.porelo.agent.api.@Nullable ProviderDefinition provider,
            String credential) {
        if (provider != null && !provider.grant().isEmpty()) {
            return List.of("vault", "authorize", provider.name());
        }
        if (agent != null && logsIn) {
            return List.of("vault", "login", agent);
        }
        return credential.isEmpty() ? List.of() : List.of("vault", "put", credential);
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
                () ->
                        context.exec()
                                        .applyAsInt(
                                                java.util.stream.Stream.concat(
                                                                java.util.stream.Stream.of(
                                                                        PoreloBinary.path()),
                                                                command.stream())
                                                        .toList())
                                == 0,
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
        if (mode != TaskMode.UNATTENDED) {
            return Verdict.NONE;
        }
        final java.util.Set<String> names =
                new java.util.LinkedHashSet<>(project.credentials().keySet());
        names.addAll(request.get().credentials().keySet());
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
        names.addAll(request.get().credentials().keySet());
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
        if (!refusesWithoutCredential(mode)) {
            return Verdict.NONE;
        }
        final String agent = profile.agent();
        final String provider = profile.provider();
        context.openIfShut(
                provider != null
                        || !project.credentials().isEmpty()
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
        final Path runtime = context.paths().tasks().containerState(container);
        final TaskHelpers helpers =
                TaskHelpers.readFrom(
                        java.nio.file.Files.isDirectory(runtime)
                                ? runtime
                                : context.paths().tasks().taskRecord(container));
        final String recordedKey = brokerCredential(helpers);
        final String[] unsaid = {null};
        final Supplier<StartCredentials.State> available =
                () -> {
                    unsaid[0] = null;
                    if (recordedKey != null) {
                        return CredentialWiring.credentialUnavailable(context, recordedKey);
                    }
                    final var stored = context.readableCredentials();
                    if (stored.isEmpty()) {
                        return StartCredentials.State.VAULT_LOCKED;
                    }
                    final var definition = context.providers().get(provider);
                    try {
                        return definition != null
                                        && new ProviderCredentials(context)
                                                .held(
                                                        definition,
                                                        request.get().credentialType(),
                                                        List.of())
                                                .isPresent()
                                ? StartCredentials.State.PRESENT
                                : StartCredentials.State.MISSING;
                    } catch (org.fuin.porelo.core.credential.CredentialRefusal ex) {
                        unsaid[0] = ex.getMessage();
                        return StartCredentials.State.MISSING;
                    }
                };
        final Optional<AgentSignInRuns> runs = signIns.get();
        final StartCredentials.Refusal refusal =
                StartCredentials.check(
                        agent,
                        available,
                        runs.orElse(null),
                        waitForSignIn.getAsBoolean() && otherCredentialsPresent(project));
        if (refusal == null) {
            return Verdict.NONE;
        }
        final TaskLaunch.CredentialRefusal recorded =
                new TaskLaunch.CredentialRefusal(
                        agent,
                        refusal.state() == StartCredentials.State.VAULT_LOCKED,
                        refusal.running());
        if (runs.isPresent()) {
            // The daemon answers it with the sign-in it waits for, in words of its own.
            return new Verdict(
                    new StartResult.Refused(reasonOf(recorded), List.of(), false), recorded);
        }
        return new Verdict(
                new StartResult.Refused(
                        reasonOf(recorded),
                        List.of(
                                String.valueOf(
                                        CredentialWiring.reason(
                                                refusal.state(),
                                                recordedKey == null ? provider : recordedKey,
                                                unsaid[0])),
                                "nothing was created; "
                                        + nextStep(
                                                agent,
                                                false,
                                                context.providers().get(provider),
                                                recordedKey == null ? provider : recordedKey)),
                        false),
                recorded);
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
        if (!refusesWithoutCredential(mode)) {
            return Verdict.NONE;
        }
        context.openIfShut(
                !project.credentials().isEmpty()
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
                    new StartResult.Refused(reasonOf(recorded), List.of(), false), recorded);
        }
        final String unavailable =
                java.util.Objects.requireNonNull(
                        CredentialWiring.reason(
                                refusal.state(),
                                credentials.get().credentialLabel(agent),
                                credentials.get().refusal()),
                        "a refused credential has a reason");
        final Offer offered = offer.get();
        final List<String> command =
                offered == Offer.NOBODY ? List.of() : signInCommand.apply(agent);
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
            return new Verdict(
                    new StartResult.Refused(
                            reasonOf(recorded),
                            List.of(
                                    unavailable,
                                    "nothing was created; "
                                            + (mode == TaskMode.UNATTENDED
                                                    ? "an unattended run cannot ask anybody, so it is refused rather than started to fail. "
                                                            + signIn.apply(agent)
                                                                    .replaceFirst("; $", "")
                                                    : "the agent would start without a credential and fail on its first request. "
                                                            + signIn.apply(agent)
                                                            + "'--attach shell' starts the task without one.")),
                            false),
                    recorded);
        }
        return new Verdict(new StartResult.Refused(reasonOf(recorded), List.of(), true), recorded);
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
                                context.vault()
                                        .read(opener)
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
        return entry != null && org.fuin.porelo.supervisor.Grants.isGrant(entry.type());
    }
}
