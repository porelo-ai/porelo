package org.fuin.porelo.app.task;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.fuin.porelo.agent.api.InstalledAgent;
import org.fuin.porelo.app.certify.TaskCertification;
import org.fuin.porelo.app.egress.EgressReport;
import org.fuin.porelo.app.model.StartSteps;
import org.fuin.porelo.app.taskstate.StartSpec;
import org.fuin.porelo.app.taskstate.TaskWiring;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.View;
import org.fuin.porelo.runtime.ViewScreen;
import org.fuin.porelo.wire.ViewKind;
import org.jspecify.annotations.Nullable;

/**
 * Certifies the task, completes its environment, says what it may reach and creates its container.
 *
 * <p>The container's id reaches the clean-up through the runner's {@code onCreated}, as it does for
 * every start; the order stays the start's: the profile is written, then the stock's key is spent,
 * then the container is started.
 */
final class ContainerCreation implements LaunchStep<ContainerAsked, ContainerStarted> {

    /** What the step takes from the launch and from the machine. */
    interface Ports {

        /**
         * Says whose keys certify the project's tasks.
         *
         * @param project The project.
         * @return The answer.
         */
        ProjectCertifiers.Answer certifying(Project project);

        /**
         * Says whether this start drew a certified key from a stock.
         *
         * @return {@code true} when it did.
         */
        boolean drawn();

        /**
         * Takes the key this start drew as its certificate.
         *
         * @param project The project.
         * @return The certificate.
         * @throws TaskCertification.Refused When the checks refuse the key.
         */
        TaskCertification.Issued takenFromStock(Project project);

        /**
         * Certifies the task at its start.
         *
         * @param project The project.
         * @param certifiers The keys that may certify it.
         * @return The certificate, or {@code null} when none was made.
         */
        TaskCertification.@Nullable Issued certifyAtStart(Project project, List<String> certifiers);

        /**
         * Says whether this machine is a host.
         *
         * @return {@code true} for a host.
         */
        boolean hostPresent();

        /**
         * Says whether a person agreed to a start that nobody vouches for.
         *
         * @param notices Where it is said.
         * @return {@code true} when it may go on.
         */
        boolean startsUncertified(StartNotices notices);

        /**
         * Says what the task may reach and what it may not.
         *
         * @param project The project.
         * @param hostServices The names the task reaches on this host.
         * @param origins Where each reachable host came from.
         * @param refusals What the agent's refused hosts are.
         * @param out Where it is said.
         */
        void reportReachable(
                Project project,
                List<String> hostServices,
                Map<String, String> origins,
                Map<String, String> refusals,
                java.io.PrintWriter out);

        /**
         * Asks again whether the account's starts are held.
         *
         * @return What holds them, or {@code null} when none is.
         */
        @Nullable String heldNow();

        /**
         * Returns what the container is made and first started through: for a start that runs an
         * agent with nobody attached, a last look at the account's holds, under the lock an
         * emergency stop sets its hold under.
         *
         * @return The gate.
         */
        org.fuin.porelo.app.taskstate.TaskRunner.StartGate startGate();

        /**
         * Writes what the task is, before its container runs.
         *
         * @param container The task's container name.
         * @param selected The agent, or {@code null}.
         * @param taskRef The ref the task's work goes to, or {@code null}.
         * @param view What its virtual screen holds, or {@code null} for a task without one.
         * @param notices Where a failure to record is said.
         */
        void writeProfile(
                String container,
                @Nullable InstalledAgent selected,
                @Nullable String taskRef,
                @Nullable ViewKind view,
                StartNotices notices);

        /** Spends the key this start drew: from here the container may exist. */
        void spendDrawn();

        /**
         * Starts the task's resolver and proxy, whose ports its firewall opens.
         *
         * @param names What the task reaches.
         * @param wiring What it is wired to so far.
         * @return The wiring with where it reaches them.
         * @throws NetworkServices.Down When they did not come up.
         */
        TaskWiring networkServices(NetworkServices.Names names, TaskWiring wiring);

        /**
         * Creates the container.
         *
         * @param spec What it is started with.
         * @throws IOException When the container cannot be made.
         */
        void start(StartSpec spec) throws IOException;

        /**
         * Returns the directory of this host this start mounts, checked and held open.
         *
         * @return It, or {@code null} for none.
         */
        StartSpec.@Nullable Exchange exchange();

        /**
         * Notes that the task holds nothing to hand on.
         *
         * @param container The task's container name.
         */
        void heldNothing(String container);

        /**
         * Records that a credential was given to the task.
         *
         * @param project The project's name.
         * @param container The task's container name.
         * @param text What is recorded: names only.
         */
        void credentialGiven(String project, String container, String text);
    }

    private final StartSteps steps;

    private final Ports ports;

    /**
     * Creates the step.
     *
     * @param steps Where the start's progress is kept; the runner reports into it.
     * @param ports What it takes from the launch and from the machine.
     */
    ContainerCreation(final StartSteps steps, final Ports ports) {
        this.steps = steps;
        this.ports = ports;
    }

    /** {@inheritDoc} */
    @Override
    public StepOutcome<ContainerStarted> run(final ContainerAsked input, final StartNotices notices)
            throws IOException {
        final Project project = input.project();
        final TaskWorkspace workspace = input.workspace();
        final InstalledAgent selected = input.selected();
        final String container = input.container();
        final LaunchRequest request = input.request();
        final Map<String, String> environmentCache = input.wired().environmentCache();
        final CredentialWiring.CredentialPlumbing plumbing = input.wired().plumbing();
        // Certified before its git is set up, so a task with a key signs from its first commit;
        // one whose starter's agent holds no certifier's key starts as it did, unsigned.
        final ProjectCertifiers.Answer certifying =
                workspace == null
                        ? new ProjectCertifiers.Answer.Listed(List.of())
                        : ports.certifying(project);
        final List<String> certifiers = certifying.keys();
        final TaskCertification.Issued issued =
                ports.drawn()
                        ? ports.takenFromStock(project)
                        : workspace == null ? null : ports.certifyAtStart(project, certifiers);
        // A host records each task's certificate and makes its forge token: it starts none
        // without one, since what it passes on is then vouched for by nobody - unless its root
        // switched on test mode, and the person said yes to that after the warning.
        // Refused where every refusal is, so what was started for it, its vault's broker
        // first, is cleaned up with it.
        if (workspace != null
                && issued == null
                && ports.hostPresent()
                && !ports.startsUncertified(notices)) {
            throw new TaskCertification.Refused(
                    TaskCertifying.noCertificate(
                            project.name(),
                            request.task(),
                            System.getProperty("user.name", ""),
                            certifiers,
                            Objects.requireNonNull(input.workedOn()).name()));
        }
        if (issued == null) {
            final String why =
                    switch (certifying) {
                        case ProjectCertifiers.Answer.Nobody nobody -> nobody.why();
                        case ProjectCertifiers.Answer.Own own ->
                                workspace == null
                                        ? null
                                        : "no ssh agent of yours signs with the key of your"
                                                + " identity card (ssh-add it)";
                        case ProjectCertifiers.Answer.Listed listed -> null;
                    };
            if (why != null) {
                notices.notice(
                        Notice.warning("porelo: the task starts without a certificate: " + why));
            }
        }
        if (workspace != null) {
            if (issued != null) {
                workspace.certified(issued.certificate().line());
            }
            environmentCache.putAll(workspace.environment(project, request.task()));
            if (ReviewerStart.reviewing(input.parts())) {
                // A reviewer's workspace reads its pinned ref, and pushes only with that right.
                environmentCache.remove("PORELO_TASK_REF");
                environmentCache.remove("PORELO_BASE_BRANCH");
                environmentCache.remove("PORELO_BASE_REF");
                environmentCache.putAll(ReviewerStart.workspaceRefs(input.parts(), request.task()));
            }
        }

        final Map<String, String> refusals = EgressReport.refusals(selected, project);
        // A reviewer's container gets no host service of the project, as no other host of it.
        final Project started = ReviewerStart.started(input.parts(), project);
        ports.reportReachable(
                project,
                started.egress().hostServices(),
                input.wired().origins(),
                refusals,
                input.out());

        // Asked again right before the container: a restart while this start went on holds it too.
        // Refused where every refusal is, so what was started for it is cleaned up with it.
        final String heldNow = ports.heldNow();
        if (heldNow != null) {
            throw new StartsHolds.Refused(heldNow);
        }
        // What only this start knows: which agent, how somebody is meant to be involved, what
        // it was asked to do, its model and which ref its work goes to. Written before the
        // container runs, so a listing never reads a running task without it.
        final ViewKind view = view(project);
        if (view != null) {
            // In the container's own environment, so an attended session and an unattended agent
            // alike find the screen, after a stop and a return too.
            environmentCache.put("DISPLAY", ViewScreen.DISPLAY);
        }
        ports.writeProfile(
                container, selected, environmentCache.get("PORELO_TASK_REF"), view, notices);
        // The port is decided before this, so the firewall rule can name it; the gate itself
        // starts afterwards, because its log lives in the state directory that start() creates.
        // Starting it first silently failed to spawn at all.
        ports.spendDrawn();
        final TaskWiring wiring =
                ports.networkServices(
                        new NetworkServices.Names(
                                started.securityClass(),
                                input.wired().domains(),
                                List.copyOf(refusals.keySet()),
                                started.egress().hostServices()),
                        input.wired().taskWiring());
        final boolean containers = ContainerService.wanted(input.parts(), project);
        if (containers) {
            environmentCache.putAll(ContainerService.environment());
        }
        ports.start(
                StartSpec.builder()
                        .project(started)
                        .repository(input.repository())
                        .commit(input.verifiedAt())
                        .container(container)
                        .layers(input.layers())
                        .environment(environmentCache)
                        .allowedDomains(input.wired().domains())
                        .wiring(wiring)
                        .out(input.out())
                        .progress(steps)
                        .task(request.task())
                        .shortName(request.shortName())
                        .startGate(ports.startGate())
                        .containerImages(
                                containers ? ContainerService.names(project) : java.util.List.of())
                        .exchange(ports.exchange())
                        .build());
        if (request.reads()) {
            // What it reads cannot be written, so it holds nothing to hand on: said from the
            // start, so a task killed before any stop asked it is still removed without asking.
            ports.heldNothing(container);
        }

        // Once the container is up, and only one the broker gave a token for: a credential the
        // vault lacks, or one the broker never came up for, was given to nobody. Names only,
        // never a value: which entry, and where.
        final String projectName = project.name();
        input.extras()
                .forEach(
                        (entry, destination) -> {
                            if (plumbing != null
                                    && destination.takesKey()
                                    && plumbing.environment()
                                            .containsKey(
                                                    "PORELO_TOKEN_"
                                                            + CredentialWiring.variableSuffix(
                                                                    entry))) {
                                ports.credentialGiven(
                                        projectName,
                                        container,
                                        entry
                                                + " for "
                                                + destination.named()
                                                + (request.credentials().containsKey(entry)
                                                        ? ", given with --credential"
                                                        : ", named by the project"));
                            }
                        });
        return new StepOutcome.GoOn<>(new ContainerStarted(issued));
    }

    /** What the virtual screen a project asks for holds, or {@code null} for none. */
    static @Nullable ViewKind view(final Project project) {
        final View asked = project.view();
        return asked == null ? null : asked.browser() ? ViewKind.BROWSER : ViewKind.SCREEN;
    }
}
