package org.fuin.porelo.daemon;

import static org.fuin.porelo.daemon.PoreloDaemon.INTERFACE;
import static org.fuin.porelo.daemon.PoreloDaemon.StreamingWriter;
import static org.fuin.porelo.daemon.PoreloDaemon.projectFile;
import static org.fuin.porelo.daemon.TaskLifecycleMethods.result;
import static org.fuin.porelo.daemon.TaskLogMethods.named;
import static org.fuin.porelo.daemon.TaskRequestMapper.on;
import static org.fuin.porelo.daemon.TaskRequestMapper.orNull;

import java.io.PrintWriter;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.task.AllowSettingsRequest;
import org.fuin.porelo.app.task.CanStartRequest;
import org.fuin.porelo.app.task.CertifyRequest;
import org.fuin.porelo.app.task.ConfirmFirstStartRequest;
import org.fuin.porelo.app.task.FirstStartRequest;
import org.fuin.porelo.app.task.PrepareRequest;
import org.fuin.porelo.app.task.StartAsks;
import org.fuin.porelo.app.task.StartRequest;
import org.fuin.porelo.app.task.TaskControl;
import org.fuin.porelo.app.task.TaskRequest;
import org.fuin.porelo.runtime.ContainerName;
import org.fuin.porelo.wire.varlink.Allowed;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.fuin.porelo.wire.varlink.VarlinkServer;
import org.jspecify.annotations.Nullable;

/**
 * Registers and answers the methods that start a task: its first start, the checks before it, its
 * settings and the start itself.
 */
final class TaskStartMethods {

    private TaskStartMethods() {}

    static org.fuin.porelo.app.task.FirstStart firstStart(final PoreloContext context) {
        return new org.fuin.porelo.app.task.FirstStart(
                context, org.fuin.porelo.app.model.EcosystemDetector.INSTALLED);
    }

    /** A daemon has a directory of its own: a relative path would name something else. */
    static Path checkout(final String named) throws org.fuin.porelo.app.task.FirstStart.Refused {
        final Path checkout;
        try {
            checkout = Path.of(named);
        } catch (java.nio.file.InvalidPathException ex) {
            throw new org.fuin.porelo.app.task.FirstStart.Refused(
                    org.fuin.porelo.app.task.FirstStart.Reason.NOT_A_CHECKOUT,
                    "a checkout is named by a path this machine can hold");
        }
        if (!checkout.isAbsolute()) {
            throw new org.fuin.porelo.app.task.FirstStart.Refused(
                    org.fuin.porelo.app.task.FirstStart.Reason.NOT_A_CHECKOUT,
                    "a checkout is named by its absolute path");
        }
        return checkout;
    }

    static VarlinkException firstStartRefused(
            final org.fuin.porelo.app.task.FirstStart.Refused refused) {
        return new VarlinkException(
                INTERFACE + ".FirstStartRefused",
                Map.of("reason", refused.reason().name(), "detail", refused.detail()));
    }

    /** Maps the wire's preflight choices onto the same start validation the CLI uses. */
    static org.fuin.porelo.app.task.StartCheck.Result canStart(
            PoreloContext context,
            CanStartRequest asked,
            java.nio.file.@org.jspecify.annotations.Nullable Path projectFile) {
        return org.fuin.porelo.app.task.StartCheck.check(
                context,
                org.fuin.porelo.app.task.StartCheckRequest.builder()
                        .projectFile(projectFile)
                        .taskName(orNull(asked.task()))
                        .agentName(orNull(asked.agent()))
                        .providerName(orNull(asked.provider()))
                        .credentialType(orNull(asked.credentialType()))
                        .repository(orNull(asked.repository()))
                        .needsRepository(!on(asked.noGate()))
                        .credentials(asked.credentialsGiven())
                        .parameters(asked.values())
                        .branch(asked.branchAsked())
                        .shortName(asked.shortGiven())
                        .allRepositories(asked.everyRepository())
                        .readOnly(on(asked.readOnly()))
                        .given(asked.givenFiles())
                        .effort(asked.effortAsked())
                        .from(orNull(asked.from()))
                        .fromLanded(asked.fromLandedAsked())
                        .goesOnIn(asked.goesOnInAsked())
                        // As Start reads it: a leading dash is InvalidParameter here too.
                        .upstream(asked.upstreamAsked())
                        .sources(asked.chosenSources())
                        .checkout(asked.newCheckout())
                        .build(),
                RunPlaces.pullRequests(context));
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
            final PoreloContext context,
            final StartAsks asked,
            final java.nio.file.Path projectFile) {
        // Named and placed as Start names and places it, so its own push is the same here and
        // there.
        return RunPlaces.taken(
                context,
                asked,
                projectFile,
                TaskRequestMapper.taskName(asked, TaskRequestMapper.unnamed(asked, context)),
                TaskRequestMapper.repositoryKey(context.projectReader(), projectFile, asked));
    }

    /** Answers {@code Prepare}. */
    static void handlePrepare(
            PoreloContext context,
            PrepareRequest request,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        final java.io.StringWriter collected = new java.io.StringWriter();
        // Streamed as it happens, for the same reason Start is: a build takes minutes.
        final PrintWriter sink =
                replies.streaming()
                        ? new PrintWriter(new StreamingWriter(replies), true)
                        : new PrintWriter(collected, true);

        final String asked = java.util.Objects.requireNonNullElse(request.rebuild(), "");
        final org.fuin.porelo.runtime.container.Rebuild rebuild;
        try {
            rebuild =
                    asked.isEmpty()
                            ? org.fuin.porelo.runtime.container.Rebuild.CACHED
                            : org.fuin.porelo.runtime.container.Rebuild.valueOf(asked);
        } catch (IllegalArgumentException ex) {
            // Refused rather than defaulted: silently doing the cheapest thing when
            // somebody asked for the most expensive is the failure this whole feature
            // exists to avoid.
            throw new VarlinkException(INTERFACE + ".UnknownRebuild", Map.of("rebuild", asked));
        }

        final String given = request.project();
        final String project = preparedName(context, given);
        if (project == null) {
            replies.last(
                    prepareRefused(
                            org.fuin.porelo.app.task.Preparation.Outcome.NO_SUCH_PROJECT,
                            rebuild,
                            "this machine reports no project at " + given));
            return;
        }
        if (context.images().isEmpty()) {
            // Asked before the project is taken: an organization's is cloned or fetched and
            // recorded there, for an image this runtime could never build.
            replies.last(
                    prepareRefused(
                            org.fuin.porelo.app.task.Preparation.Outcome.FAILED,
                            rebuild,
                            org.fuin.porelo.app.base.RuntimeRole.IMAGES.refusal(
                                    "building a project's image")));
            return;
        }
        // As a start does: read anew, and nothing built on what the last start placed.
        final Path file;
        try {
            org.fuin.porelo.app.task.ProjectTaking.take(context, project);
            file = org.fuin.porelo.app.model.ProjectSource.require(context, project);
        } catch (final org.fuin.porelo.app.task.ProjectTaking.Refused ex) {
            replies.last(
                    prepareRefused(
                            org.fuin.porelo.app.task.Preparation.Outcome.FAILED,
                            rebuild,
                            ex.reason() + ": " + ex.getMessage()));
            return;
        } catch (final org.fuin.porelo.core.project.ProjectException ex) {
            replies.last(
                    prepareRefused(
                            org.fuin.porelo.app.task.Preparation.Outcome.NO_SUCH_PROJECT,
                            rebuild,
                            String.valueOf(ex.getMessage())));
            return;
        }
        final org.fuin.porelo.app.task.Preparation.Result result =
                org.fuin.porelo.app.task.Preparation.prepare(
                        context, file, request.agent(), rebuild, on(request.dryRun()), sink);
        sink.flush();
        replies.last(
                Map.of(
                        "outcome",
                        result.outcome().name(),
                        "image",
                        result.image(),
                        "rebuild",
                        result.rebuild().name(),
                        "output",
                        replies.streaming() ? List.of() : collected.toString().lines().toList(),
                        "detail",
                        result.detail()));
    }

    /** Answers {@code ImageSettings}. */
    static void handleImageSettings(
            PoreloContext context,
            TaskRequest request,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        final String task = request.task();
        if (!ContainerName.isTask(task)
                || context.containers().poreloTasks().stream()
                        .noneMatch(each -> each.name().equals(task))) {
            throw new VarlinkException(INTERFACE + ".NoSuchTask", Map.of("task", task));
        }
        try {
            replies.last(org.fuin.porelo.app.task.TaskImageSettings.read(context, task));
        } catch (org.fuin.porelo.runtime.NotATaskException ex) {
            // Named like a task, with no id recorded: no method acts on one of those.
            throw new VarlinkException(INTERFACE + ".NoSuchTask", Map.of("task", task));
        }
    }

    /** Answers {@code CanStart}. */
    static void handleCanStart(
            PoreloContext context,
            CanStartRequest request,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {
        try {
            canStartJudged(context, request, replies);
        } catch (final BadRequest bad) {
            // A field judged on the way, where the check judged it before it read records.
            throw TypedMethods.invalid(bad);
        }
    }

    private static void canStartJudged(
            PoreloContext context,
            CanStartRequest request,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        // The rule lives in one place and this is not it: StartCheck delegates every
        // decision to the same objects a launch uses, so this and an actual Start
        // cannot come to different conclusions. That was the whole argument for a
        // method over a reply field - the rule needs four inputs and a client has one
        // of them.
        final String project = request.projectNamed();
        // A name this machine does not have is an ANSWER here, not an error: asking
        // whether work can start is a question a client is entitled to ask about a
        // project that turns out not to exist, and making it throw would hand it an
        // exception for asking.
        String refused = null;
        if (!project.isEmpty()) {
            try {
                org.fuin.porelo.app.task.ProjectTaking.takeToAsk(context, project);
            } catch (final org.fuin.porelo.app.task.ProjectTaking.Refused ex) {
                refused = ex.reason() + ": " + ex.getMessage();
            }
        }
        final java.nio.file.Path named =
                project.isEmpty() || refused != null
                        ? null
                        : org.fuin.porelo.app.model.ProjectSource.resolve(context, project).file();
        if (!project.isEmpty() && named == null) {
            replies.last(
                    withoutSettings(
                            Map.of(
                                    "ready",
                                    false,
                                    "outcome",
                                    "NO_PROJECT_FILE",
                                    "agent",
                                    "",
                                    "provider",
                                    "",
                                    "credential",
                                    "",
                                    "host",
                                    "",
                                    "hostKeys",
                                    java.util.List.of(),
                                    "detail",
                                    refused != null
                                            ? refused
                                            : "no project '"
                                                    + project
                                                    + "' here. This machine has: "
                                                    + String.join(
                                                            ", ",
                                                            org.fuin.porelo.app.model.ProjectSource
                                                                    .names(context)))));
            return;
        }
        // A member the contract no longer has, or one of the wrong shape, is refused
        // first, with a project or without one.
        RunPlaces.asked(request);
        // Refused as Start refuses them, and before anything else is asked.
        final boolean readsAnothersWork =
                named != null && canStartAt(context, request, named).parts().readsAnothersWork();
        final org.fuin.porelo.app.task.StartCheck.Result checked =
                readsAnothersWork && request.fromLandedAsked() != null
                        ? org.fuin.porelo.app.task.StartCheck.landedRefused(
                                org.fuin.porelo.app.task.LaunchRequest.landedBeside(
                                        "place at another task's work"))
                        : readsAnothersWork && request.goesOnInAsked() != null
                                ? org.fuin.porelo.app.task.StartCheck.pullRequestRefused(
                                        org.fuin.porelo.app.task.LaunchRequest.goesOnInBeside(
                                                "place at another task's work"))
                                : canStart(context, request, named);
        final Map<String, Object> answer = new LinkedHashMap<>(checked.asMap());
        // What the host offers, asked only when it is the question: it reaches the
        // network.
        answer.put(
                "hostKeys",
                "UNKNOWN_HOST_KEY".equals(answer.get("outcome"))
                        ? org.fuin.porelo.app.model.HostKeys.offeredBy(
                                        context, String.valueOf(answer.get("host")))
                                .stream()
                                .map(org.fuin.porelo.app.model.HostKeys.Offered::asMap)
                                .toList()
                        : java.util.List.of());
        answer.put("sources", withHostKeys(context, checked.sources()));
        // A repository's own settings: the fields stand before the logic,
        // which comes with the allowance and the signature check and answers here.
        answer.putIfAbsent("settingsToAllow", java.util.List.of());
        answer.putIfAbsent("settingsHash", "");
        answer.putIfAbsent("file", "");
        answer.putIfAbsent("commit", "");
        replies.last(answer);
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
     * The project a path this machine reports stands for, so that it is judged as its name is: a
     * path the daemon never handed out answers {@code null}, and anything else is taken as a name.
     */
    static @Nullable String preparedName(final PoreloContext context, final String project) {
        if (!project.startsWith("/")) {
            return project;
        }
        final Path asked = Path.of(project).normalize();
        return org.fuin.porelo.app.model.ProjectSource.names(context).stream()
                .filter(
                        name ->
                                asked.equals(
                                        org.fuin.porelo.app.model.ProjectSource.resolve(
                                                        context, name)
                                                .file()))
                .findFirst()
                .orElse(null);
    }

    static Map<String, Object> prepareRefused(
            final org.fuin.porelo.app.task.Preparation.Outcome outcome,
            final org.fuin.porelo.runtime.container.Rebuild rebuild,
            final String detail) {
        return Map.of(
                "outcome",
                outcome.name(),
                "image",
                "",
                "rebuild",
                rebuild.name(),
                "output",
                List.of(),
                "detail",
                detail);
    }

    /**
     * The agent a task runs, from its profile, or {@code null} when it has none or nothing says.
     */
    static @Nullable String agentOf(Path state) {
        try {
            final org.fuin.porelo.wire.TaskProfile profile =
                    org.fuin.porelo.wire.TaskProfile.readFrom(state);
            return profile == null ? null : profile.agent();
        } catch (RuntimeException ex) {
            return null;
        }
    }

    /** Who calls: the account the daemon runs as, which is the only one its socket lets in. */
    static String account() {
        return System.getProperty("user.name", "");
    }

    /** Answers a waiting start, on a connection of its own: its first is streaming. */
    static Map<String, Object> certified(
            final org.fuin.porelo.app.task.CertificateWaits waits, final CertifyRequest request) {
        final String start = request.start();
        try {
            // An empty refusal still ends the start: only the absent parameter is no answer.
            if (!waits.answer(start, request.certificate(), request.refused())) {
                throw new VarlinkException(INTERFACE + ".NoSuchStart", Map.of("start", start));
            }
        } catch (IllegalArgumentException ex) {
            throw new VarlinkException(INTERFACE + ".Failed", Map.of("message", ex.getMessage()));
        }
        return Map.of();
    }

    /**
     * Returns the checks of a checkout's sources as the contract's {@code SourceCheck}, a host this
     * machine never met with the keys it offers now.
     *
     * @param context The machine.
     * @param checks The checks.
     * @return One entry for each.
     */
    static java.util.List<Map<String, Object>> withHostKeys(
            final PoreloContext context,
            final java.util.List<org.fuin.porelo.app.task.SourceChecks.Check> checks) {
        return checks.stream()
                .map(
                        check -> {
                            final Map<String, Object> fields = check.asMap();
                            if (check.host() != null) {
                                fields.put(
                                        "hostKeys",
                                        org.fuin.porelo.app.model.HostKeys.offeredBy(
                                                        context, check.host())
                                                .stream()
                                                .map(
                                                        org.fuin.porelo.app.model.HostKeys.Offered
                                                                ::asMap)
                                                .toList());
                            }
                            return fields;
                        })
                .toList();
    }

    /**
     * An answer that asks nothing about a repository's own settings, in the fields that carry them.
     */
    static Map<String, Object> withoutSettings(final Map<String, Object> answer) {
        final Map<String, Object> all = new LinkedHashMap<>(answer);
        all.put("settingsToAllow", java.util.List.of());
        all.put("settingsHash", "");
        all.put("file", "");
        all.put("commit", "");
        all.put("missing", java.util.List.of());
        all.put("sources", java.util.List.of());
        return all;
    }

    /**
     * Answers a start that would bring an agent into a task started without one as the contract's
     * {@code NoAgent}, naming the task, wherever in the start it is refused.
     *
     * @param method The method.
     * @return It, its refusal of an agent mapped.
     */
    static TypedMethods.Handler<StartRequest> refusingAnAgent(
            final TypedMethods.Handler<StartRequest> method) {
        return (caller, request, replies) -> {
            try {
                method.call(caller, request, replies);
            } catch (org.fuin.porelo.app.model.NoAgent refused) {
                throw new VarlinkException(INTERFACE + ".NoAgent", Map.of("task", refused.task()));
            }
        };
    }

    /**
     * Registers this part's methods, and the passes that bring back what a restart of the host
     * interrupted, which start tasks as Start does.
     */
    static void register(
            VarlinkServer server,
            PoreloContext context,
            org.fuin.porelo.app.vault.AgentSignInRuns signIns,
            ReviewParts reviews,
            ReadingSweep sweep,
            org.fuin.porelo.wire.varlink.Caller.@Nullable Owner bringingBack) {
        TypedMethods.register(
                server,
                TaskRequests.PREPARE,
                Allowed.OWNER,
                (caller, request, replies) -> handlePrepare(context, request, replies));

        TypedMethods.register(
                server,
                TaskRequests.IMAGE_SETTINGS,
                Allowed.OWNER_OR_TASK,
                (caller, request, replies) -> handleImageSettings(context, request, replies));

        TypedMethods.register(
                server,
                TaskRequests.CAN_START,
                Allowed.OWNER,
                (caller, request, replies) -> handleCanStart(context, request, replies));

        TypedMethods.register(
                server,
                TaskRequests.ALLOW_SETTINGS,
                Allowed.OWNER,
                (caller, request, replies) -> handleAllowSettings(context, request, replies));

        final org.fuin.porelo.app.task.CertificateWaits certificates =
                new org.fuin.porelo.app.task.CertificateWaits(context.limits());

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

        TypedMethods.register(
                server,
                TaskRequests.CERTIFY,
                Allowed.OWNER,
                (caller, request, replies) -> replies.last(certified(certificates, request)));

        KeyStockMethods.register(server, context);

        // A start that is not the daemon's own begins its run here, where every task's run is kept.
        TypedMethods.register(
                server,
                TaskRequests.BEGIN_RUN,
                Allowed.OWNER,
                (caller, request, replies) -> replies.last(reviews.begun(request.task())));

        // Only the person's server brings tasks back, once for the daemon: a task's own socket
        // never makes one, whose pass would be a second at the same time.
        final @Nullable RestartPasses passes =
                bringingBack != null
                        ? new RestartPasses(
                                context,
                                (request, replies, begun) ->
                                        TaskStart.answer(
                                                context,
                                                signIns,
                                                reviews,
                                                certificates,
                                                request,
                                                replies,
                                                bringingBack,
                                                begun))
                        : null;
        TypedMethods.register(
                server,
                TaskRequests.LIFT_STARTS_HOLD,
                Allowed.OWNER,
                (caller, request, replies) ->
                        TaskLifecycleMethods.handleLiftStartsHold(
                                context,
                                request.kind(),
                                request.id(),
                                replies,
                                caller,
                                passes == null ? () -> {} : passes::nudge));
        if (passes != null) {
            // At the sweep: a task waiting for the vault comes back after the unlock by itself.
            sweep.add(passes::nudge);
            // Shut with the server that made it.
            sweep.closing(passes::close);
            // And now: a porelod restarted while a pass ran, or after a lift at the command line.
            passes.nudge();
        }

        TypedMethods.register(
                server,
                TaskRequests.START,
                Allowed.OWNER_OR_TASK,
                refusingAnAgent(
                        (caller, request, replies) ->
                                TaskStart.answer(
                                        context,
                                        signIns,
                                        reviews,
                                        certificates,
                                        request,
                                        replies,
                                        caller)));
    }
}
