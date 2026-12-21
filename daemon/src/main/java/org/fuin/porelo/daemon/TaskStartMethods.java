package org.fuin.porelo.daemon;

import static org.fuin.porelo.daemon.PoreloDaemon.INTERFACE;
import static org.fuin.porelo.daemon.PoreloDaemon.projectFile;
import static org.fuin.porelo.daemon.TaskRequestMapper.on;
import static org.fuin.porelo.daemon.TaskRequestMapper.orNull;

import java.util.LinkedHashMap;
import java.util.Map;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.task.CanStartRequest;
import org.fuin.porelo.app.task.StartAsks;
import org.fuin.porelo.app.task.StartRequest;
import org.fuin.porelo.app.task.TaskControl;
import org.fuin.porelo.wire.varlink.Allowed;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.fuin.porelo.wire.varlink.VarlinkServer;
import org.jspecify.annotations.Nullable;

/**
 * Registers and answers the methods of the task core that start a task: the check before it and the
 * start itself.
 */
final class TaskStartMethods {

    private TaskStartMethods() {}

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

    /** Who calls: the account the daemon runs as, which is the only one its socket lets in. */
    static String account() {
        return System.getProperty("user.name", "");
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
     *
     * @return What the start shares with the other functions of a task on this server.
     */
    static Shared register(
            VarlinkServer server,
            PoreloContext context,
            org.fuin.porelo.app.vault.AgentSignInRuns signIns,
            ReviewParts reviews,
            ReadingSweep sweep,
            org.fuin.porelo.wire.varlink.Caller.@Nullable Owner bringingBack) {
        return register(
                server,
                context,
                signIns,
                reviews,
                sweep,
                bringingBack,
                (certificates, request, replies, caller) ->
                        TaskStart.answer(
                                context, signIns, reviews, certificates, request, replies, caller));
    }

    /**
     * Registers this part's methods as the {@code register} without an answer does, its {@code
     * Start} answered by the one given: a seam for a test, which sees the waits a start is handed.
     *
     * @return What the start shares with the other functions of a task on this server.
     */
    static Shared register(
            VarlinkServer server,
            PoreloContext context,
            org.fuin.porelo.app.vault.AgentSignInRuns signIns,
            ReviewParts reviews,
            ReadingSweep sweep,
            org.fuin.porelo.wire.varlink.Caller.@Nullable Owner bringingBack,
            StartAnswer starting) {
        TypedMethods.register(
                server,
                TaskRequests.CAN_START,
                Allowed.OWNER,
                (caller, request, replies) -> handleCanStart(context, request, replies));

        final org.fuin.porelo.app.task.CertificateWaits certificates =
                new org.fuin.porelo.app.task.CertificateWaits(context.limits());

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
                                starting.answer(certificates, request, replies, caller)));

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
    record Shared(org.fuin.porelo.app.task.CertificateWaits certificates, Runnable afterLift) {}

    /** Answers one {@code Start} with the server's one set of certificate waits. */
    @FunctionalInterface
    interface StartAnswer {

        /**
         * Answers one start.
         *
         * @param certificates The server's one set of certificate waits.
         * @param request What the call asks.
         * @param replies Where the answer goes.
         * @param caller Who asks.
         * @throws java.io.IOException If a reply cannot be sent.
         */
        void answer(
                org.fuin.porelo.app.task.CertificateWaits certificates,
                StartRequest request,
                VarlinkServer.Replies replies,
                org.fuin.porelo.wire.varlink.Caller caller)
                throws java.io.IOException;
    }
}
