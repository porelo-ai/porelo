package org.fuin.porelo.daemon;

import static org.fuin.porelo.daemon.TaskRequestMapper.on;
import static org.fuin.porelo.daemon.TaskRequestMapper.orNull;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.account.ProjectSource;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.WorkTarget;
import org.fuin.porelo.app.task.CertificateWaits;
import org.fuin.porelo.app.task.KeptAnswers;
import org.fuin.porelo.app.task.LaunchRequest;
import org.fuin.porelo.app.task.ProjectTaking;
import org.fuin.porelo.app.task.StartAsks;
import org.fuin.porelo.app.task.StartCheck;
import org.fuin.porelo.app.task.StartCheckRequest;
import org.fuin.porelo.app.task.StartTarget;
import org.fuin.porelo.app.task.StartTold;
import org.fuin.porelo.app.task.TaskControl;
import org.fuin.porelo.app.vault.AgentSignInRuns;
import org.fuin.porelo.contracts.daemon.taskcontrol.CanStartAnswer;
import org.fuin.porelo.contracts.daemon.taskcontrol.CanStartRequest;
import org.fuin.porelo.contracts.daemon.taskcontrol.MissingForgeCredential;
import org.fuin.porelo.contracts.daemon.taskcontrol.NoAgent;
import org.fuin.porelo.contracts.daemon.taskcontrol.RuntimeNotice;
import org.fuin.porelo.contracts.daemon.taskcontrol.SettingToAllow;
import org.fuin.porelo.contracts.daemon.taskcontrol.StartAnswer;
import org.fuin.porelo.contracts.daemon.taskcontrol.StartRequest;
import org.fuin.porelo.contracts.http.Answers;
import org.fuin.porelo.contracts.http.Call;
import org.fuin.porelo.contracts.http.Caller;
import org.fuin.porelo.contracts.http.InvalidParameter;
import org.fuin.porelo.core.process.CalledOff;
import org.jspecify.annotations.Nullable;

/**
 * Answers the calls of the task core that start a task: the check before it and the start itself.
 */
final class TaskStartMethods {

    /** What the checks before a start heard; a start never sees it. */
    private static final KeptAnswers KEPT = new KeptAnswers();

    private TaskStartMethods() {}

    /** Maps the preflight's choices onto the same start validation the CLI uses. */
    static StartCheck.Result checked(
            final PoreloContext context,
            final CanStartRequest asked,
            final StartAsks asks,
            final @Nullable Path projectFile) {
        return StartCheck.check(
                context, choices(asked, asks, projectFile), RunPlaces.pullRequests(context));
    }

    private static StartCheckRequest choices(
            final CanStartRequest asked, final StartAsks asks, final @Nullable Path projectFile) {
        final Map<String, String> credentials = asked.credentials();
        final Map<String, String> given = asked.given();
        return StartCheckRequest.builder()
                .projectFile(projectFile)
                .taskName(orNull(asked.task()))
                .agentName(orNull(asked.agent()))
                .providerName(orNull(asked.provider()))
                .credentialType(orNull(asked.credentialType()))
                .repository(orNull(asked.repository()))
                .needsRepository(!on(asked.noGate()))
                .credentials(credentials == null ? Map.of() : credentials)
                .parameters(asks.values())
                .branch(asks.branchAsked())
                .shortName(asked.short_())
                .allRepositories(asks.everyRepository())
                .readOnly(on(asked.readOnly()))
                .given(given == null ? Map.of() : given)
                .effort(asked.effort())
                .from(orNull(asked.from()))
                .fromLanded(asks.fromLandedAsked())
                .goesOnIn(asks.goesOnInAsked())
                // As Start reads it: a leading dash is InvalidParameter here too.
                .upstream(orNull(StartAsks.address("upstream", asked.upstream())))
                .sources(asks.chosenSources())
                .checkout(asks.newCheckout())
                .online(on(asked.online()))
                .noAgent(asks.noAgent())
                .kept(KEPT)
                .build();
    }

    /**
     * Ends a task's run once the task is stopped or gone; its held items stay for the owner.
     *
     * @param reviews The daemon's review parts.
     * @param container The task's container.
     * @param result What the stop or removal answered.
     */
    static void ended(
            final ReviewParts reviews, final String container, final TaskControl.Stopped result) {
        if (result.outcome() == TaskControl.Outcome.STOPPED
                || result.outcome() == TaskControl.Outcome.NOTHING_TO_STOP) {
            reviews.end(container);
        }
    }

    /**
     * Refuses the parts and place a CanStart names as Start would refuse them: Porelo's own start
     * rules and the account to write as too, with a place named or without one.
     *
     * @param context The machine.
     * @param asked What the call asks.
     * @param projectFile Its project's file.
     * @return The parts and place the run would have.
     */
    static org.fuin.porelo.app.model.StartParts canStartAt(
            final PoreloContext context, final StartAsks asked, final Path projectFile) {
        // Named and placed as Start names and places it, so its own push is the same here and
        // there.
        return RunPlaces.taken(
                context,
                asked,
                projectFile,
                TaskRequestMapper.taskName(asked, TaskRequestMapper.unnamed(asked, context)),
                TaskRequestMapper.repositoryKey(context.projectReader(), projectFile, asked));
    }

    /**
     * Answers {@code CanStart}.
     *
     * <p>The rule lives in one place and this is not it: the check delegates every decision to the
     * same objects a launch uses, so this and an actual start cannot come to different conclusions.
     *
     * @param context The machine.
     * @param inputs Refuses an input of a function the daemon does not offer.
     * @param call The call.
     * @return The answer.
     * @throws IOException When a record cannot be read.
     */
    static CanStartAnswer canStart(
            final PoreloContext context, final StartInputs inputs, final Call<CanStartRequest> call)
            throws IOException {
        // The names sent first: judging reads the whole request, which a malformed value refuses.
        StartAsks.refuseGone(call.sent());
        inputs.judge(call.request());
        final CanStartRequest request = call.request();
        try {
            final CanStartAnswer answer = canStart(context, request, StartAsks.of(request));
            // Nothing below may have taken the caller's going for an answer.
            CalledOff.check();
            return answer;
        } catch (final BadRequest bad) {
            // Members that do not go together.
            throw new InvalidParameter(bad.field());
        } catch (final IOException | RuntimeException ex) {
            // A refusal of a forge that was cut off is none.
            CalledOff.passOn(ex);
            throw ex;
        }
    }

    private static CanStartAnswer canStart(
            final PoreloContext context, final CanStartRequest request, final StartAsks asks)
            throws IOException {
        StartAsks.refuseBesideNoAgent(request);
        final String project = asks.projectNamed();
        // A name this machine does not have is an ANSWER here, not an error: asking
        // whether work can start is a question a client is entitled to ask about a
        // project that turns out not to exist, and making it throw would hand it an
        // exception for asking.
        String refused = null;
        if (!project.isEmpty()) {
            try {
                ProjectTaking.takeToAsk(context, project);
            } catch (final ProjectTaking.Refused ex) {
                refused = ex.reason() + ": " + ex.getMessage();
            }
        }
        final Path named =
                project.isEmpty() || refused != null
                        ? null
                        : ProjectSource.resolve(context, project).file();
        if (!project.isEmpty() && named == null) {
            return answer(
                    context,
                    new StartCheck.Result(
                            StartCheck.Outcome.NO_PROJECT_FILE,
                            "",
                            "",
                            "",
                            refused != null
                                    ? refused
                                    : "no project '"
                                            + project
                                            + "' here. This machine has: "
                                            + String.join(", ", ProjectSource.names(context))),
                    null);
        }
        // Landed work a launch cannot read is refused first, with a project or without one.
        asks.parts();
        final @Nullable WorkTarget target = StartTarget.of(context, choices(request, asks, named));
        if (named != null) {
            try {
                org.fuin.porelo.app.task.StartNeeds.refuseAt(
                        context,
                        named,
                        on(request.online()),
                        TaskRequestMapper.repositoryKey(context.projectReader(), named, asks),
                        RunPlaces.pullRequestNamed(asks),
                        TaskRequestMapper.taskName(asks, TaskRequestMapper.unnamed(asks, context)),
                        asks.parts().rights());
            } catch (final org.fuin.porelo.app.task.StartNeeds.Missing missing) {
                return answer(context, StartCheck.lacking(missing), target);
            }
        }
        // Refused as Start refuses them, and before anything else is asked.
        final org.fuin.porelo.app.model.StartParts parts =
                named == null ? null : canStartInClass(context, request, asks, named);
        final boolean readsAnothersWork = parts != null && parts.parts().readsAnothersWork();
        final CanStartAnswer checked =
                answer(
                        context,
                        readsAnothersWork && asks.fromLandedAsked() != null
                                ? StartCheck.landedRefused(
                                        LaunchRequest.landedBeside("place at another task's work"))
                                : readsAnothersWork && asks.goesOnInAsked() != null
                                        ? StartCheck.pullRequestRefused(
                                                LaunchRequest.goesOnInBeside(
                                                        "place at another task's work"))
                                        : checked(context, request, asks, named),
                        target == null || parts == null || parts.changes() == null
                                ? target
                                : meant(target, parts.changes()));
        return named == null
                ? checked
                : checked.toBuilder().runtimeNotice(runtimeNotice(context, named)).build();
    }

    /** What the person is told once before a task of this project, or null when nothing is. */
    private static @Nullable RuntimeNotice runtimeNotice(
            final PoreloContext context, final Path projectFile) {
        final org.fuin.porelo.core.project.TaskRuntime runtime;
        try {
            runtime = context.projectReader().read(projectFile).runtime();
        } catch (final org.fuin.porelo.core.project.ProjectException ex) {
            // The check answers that the file does not read.
            return null;
        }
        return runtimeNotice(
                context.paths(),
                runtime.word(),
                org.fuin.porelo.app.taskstate.TaskLacks.lacking(runtime, context.facts()));
    }

    /**
     * Returns the notice a start owes the account, as the contract gives it.
     *
     * @param paths Where the account's state is.
     * @param runtime The word of what the task would run under.
     * @param lacks The protections it would not have.
     * @return It, or {@code null} when none is owed.
     */
    static @Nullable RuntimeNotice runtimeNotice(
            final org.fuin.porelo.app.kernel.PoreloPaths paths,
            final String runtime,
            final List<String> lacks) {
        return org.fuin.porelo.app.task.RuntimeNotice.due(paths, runtime, lacks)
                .map(
                        due ->
                                RuntimeNotice.builder()
                                        .runtime(due.runtime())
                                        .lacks(due.lacks())
                                        .id(due.id())
                                        .build())
                .orElse(null);
    }

    /** What a start that changes a pull request's code hands on, and where: an online one there. */
    private static WorkTarget meant(
            final WorkTarget target, final org.fuin.porelo.app.model.StartParts.Changes changes) {
        final org.fuin.porelo.app.model.GoesOnIn onto = changes.onto();
        return (onto == null
                        ? target
                        : new WorkTarget(
                                target.kind(),
                                target.address(),
                                onto.branch(),
                                target.securityClass()))
                .meantFor(changes.pullRequest());
    }

    /**
     * As {@link #canStartAt}, in the class the start chose: an online one at a pull request passes
     * on to its branch, which a guarded one never does.
     */
    private static org.fuin.porelo.app.model.StartParts canStartInClass(
            final PoreloContext context,
            final CanStartRequest request,
            final StartAsks asks,
            final Path projectFile) {
        final org.fuin.porelo.app.model.OnlineStart online;
        try {
            online =
                    on(request.online())
                            ? org.fuin.porelo.app.model.OnlineStart.of(
                                    context,
                                    context.projectReader().read(projectFile).name(),
                                    TaskRequestMapper.repositoryKey(
                                            context.projectReader(), projectFile, asks))
                            : null;
        } catch (final org.fuin.porelo.core.project.ProjectException ex) {
            // The check answers why it cannot be online.
            return canStartAt(context, asks, projectFile);
        }
        return online == null
                ? canStartAt(context, asks, projectFile)
                : online.asked(
                        (viewed, name) ->
                                RunPlaces.taken(
                                        viewed,
                                        asks,
                                        projectFile,
                                        TaskRequestMapper.taskName(
                                                asks, TaskRequestMapper.unnamed(asks, viewed)),
                                        name));
    }

    /** Writes what the check found. */
    private static CanStartAnswer answer(
            final PoreloContext context,
            final StartCheck.Result checked,
            final @Nullable WorkTarget target) {
        try (PublishedHostKeys.Asking asking = PublishedHostKeys.asking(context)) {
            return answer(context, checked, target, asking);
        }
    }

    private static CanStartAnswer answer(
            final PoreloContext context,
            final StartCheck.Result checked,
            final @Nullable WorkTarget target,
            final PublishedHostKeys.Asking asking) {
        final org.fuin.porelo.app.task.StartNeeds.Missing needs = checked.needs();
        return CanStartAnswer.builder()
                .ready(checked.ready())
                .missing(checked.missing().stream().map(TaskAnswers::missingCredential).toList())
                .outcome(checked.outcome().name())
                .agent(checked.agent())
                .provider(checked.provider())
                .credential(checked.credential())
                .storeCommand(checked.storeCommand())
                .loginCommand(checked.loginCommand())
                .importCommand(checked.importCommand())
                .agentSource(checked.agentSource())
                .agentFoundIn(checked.agentFoundIn())
                .signedIn(checked.signedIn())
                .detail(checked.detail())
                .host(checked.host())
                // What the host offers, asked only when it is the question: it reaches the
                // network.
                .hostKeys(
                        checked.outcome() == StartCheck.Outcome.UNKNOWN_HOST_KEY
                                ? TaskAnswers.hostKeys(context, asking, checked.host())
                                : List.of())
                .settingsToAllow(
                        checked.settingsToAllow().stream()
                                .map(setting -> TaskAnswers.written(SettingToAllow.read(setting)))
                                .toList())
                .settingsHash(checked.settingsHash())
                .file(checked.file())
                .commit(checked.commit())
                .sources(TaskAnswers.sourceChecks(context, asking, checked.sources()))
                .checkoutReason(orNull(checked.checkoutReason()))
                .target(WorkTargets.of(target))
                .addKeyCommand(needs == null || needs.need() != null ? List.of() : needs.command())
                .missingForgeCredential(
                        needs == null || needs.need() == null
                                ? null
                                : MissingForgeCredential.builder()
                                        .need(needs.need().name())
                                        .address(needs.address())
                                        .command(needs.command())
                                        .build())
                .build();
    }

    /**
     * What the admission of a task's start settled beside its request, bound around the start; not
     * bound for a start nobody admitted, which is told nothing.
     */
    static final ScopedValue<StartTold> TOLD = ScopedValue.newInstance();

    /**
     * Answers {@code Start}. A start that would bring an agent into a task started without one is
     * the contract's {@code NoAgent}, naming the task, wherever in the start it is refused.
     *
     * @param starting Answers a start.
     * @param inputs Refuses an input of a function the daemon does not offer.
     * @param call The call.
     * @param answers Where the answers go.
     * @throws IOException If an answer cannot be sent.
     */
    static void start(
            final Starting starting,
            final StartInputs inputs,
            final Call<StartRequest> call,
            final Answers<? super StartAnswer> answers)
            throws IOException {
        // The names sent first: judging reads the whole request, which a malformed value refuses.
        StartAsks.refuseGone(call.sent());
        inputs.judge(call.request());
        try {
            starting.answer(call.request(), TOLD.orElse(StartTold.NOTHING), answers, call.caller());
        } catch (final org.fuin.porelo.app.model.NoAgent refused) {
            throw new NoAgent(refused.task());
        }
    }

    /**
     * Makes what a start needs on this server, and the passes that bring back what a restart of the
     * host interrupted, which start tasks as Start does.
     *
     * @param context The machine.
     * @param signIns The daemon's one sign-in registry.
     * @param reviews The daemon's one set of the review's parts.
     * @param sweep What nudges the passes and closes them.
     * @param bringingBack The person, on the person's server; {@code null} on a task's own socket.
     * @return What the start shares with the other functions of a task on this server.
     */
    static Shared shared(
            final PoreloContext context,
            final AgentSignInRuns signIns,
            final ReviewParts reviews,
            final ReadingSweep sweep,
            final Caller.@Nullable Owner bringingBack) {
        final CertificateWaits certificates = new CertificateWaits(context.limits());

        // Only the person's server brings tasks back, once for the daemon: a task's own socket
        // never makes one, whose pass would be a second at the same time.
        final RestartPasses passes =
                bringingBack != null
                        ? new RestartPasses(
                                context,
                                (request, answers, begun) ->
                                        TaskStart.answer(
                                                context,
                                                signIns,
                                                reviews,
                                                certificates,
                                                request,
                                                StartTold.NOTHING,
                                                answers,
                                                bringingBack,
                                                begun))
                        : null;

        if (passes != null) {
            // At the sweep: a task waiting for the vault comes back after the unlock by itself.
            sweep.add(passes::nudge);
            // Shut with the server that made it.
            sweep.closing(passes::close);
            // And now: a porelod restarted while a pass ran, or after a lift at the command line.
            passes.nudge();
        }
        return new Shared(certificates, passes == null ? () -> {} : passes::nudge);
    }

    /**
     * What a start shares with the other functions of a task on its server.
     *
     * @param certificates The server's one set of certificate waits: a start waits in it, and
     *     {@code Certify} answers it.
     * @param afterLift Starts a pass that brings back what a restart's lift listed, without waiting
     *     for it; on a task's own socket, which makes no pass, it does nothing.
     */
    record Shared(CertificateWaits certificates, Runnable afterLift) {}

    /** Answers one {@code Start} with the server's one set of certificate waits. */
    @FunctionalInterface
    interface Starting {

        /**
         * Answers one start.
         *
         * @param request What the call asks.
         * @param told What its admission settled beside it.
         * @param answers Where the answers go.
         * @param caller Who asks.
         * @throws IOException If an answer cannot be sent.
         */
        void answer(
                StartRequest request,
                StartTold told,
                Answers<? super StartAnswer> answers,
                Caller caller)
                throws IOException;
    }
}
