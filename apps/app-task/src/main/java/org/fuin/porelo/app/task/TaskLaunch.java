package org.fuin.porelo.app.task;

import java.io.PrintWriter;
import java.nio.file.Path;
import java.util.function.IntUnaryOperator;
import org.fuin.porelo.agent.api.InstalledAgent;
import org.fuin.porelo.agent.api.InstalledAgents;
import org.fuin.porelo.app.account.CredentialReadiness;
import org.fuin.porelo.app.account.CredentialWords;
import org.fuin.porelo.app.account.DefaultProject;
import org.fuin.porelo.app.account.GitCredentialNames;
import org.fuin.porelo.app.account.HostKeys;
import org.fuin.porelo.app.account.NeedCredentials;
import org.fuin.porelo.app.account.Offer;
import org.fuin.porelo.app.account.OrganizationProjects;
import org.fuin.porelo.app.account.PackagesNeed;
import org.fuin.porelo.app.account.PoreloBinary;
import org.fuin.porelo.app.account.ProjectRegistry;
import org.fuin.porelo.app.account.VaultReading;
import org.fuin.porelo.app.agents.AgentChoice;
import org.fuin.porelo.app.agents.AgentStaging;
import org.fuin.porelo.app.base.Destination;
import org.fuin.porelo.app.base.EventLog;
import org.fuin.porelo.app.base.PastaFloor;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.certify.Printable;
import org.fuin.porelo.app.certify.StdinCertifier;
import org.fuin.porelo.app.certify.TaskCertification;
import org.fuin.porelo.app.cli.CliErrors;
import org.fuin.porelo.app.egress.EgressReport;
import org.fuin.porelo.app.kernel.OwnRepository;
import org.fuin.porelo.app.kernel.SelectedProvider;
import org.fuin.porelo.app.mailbox.Mailbox;
import org.fuin.porelo.app.messaging.Chat;
import org.fuin.porelo.app.messaging.HostPerson;
import org.fuin.porelo.app.messaging.MailboxGuide;
import org.fuin.porelo.app.messaging.MessageWatch;
import org.fuin.porelo.app.messaging.ReadingTasks;
import org.fuin.porelo.app.messaging.TaskCertificateRecords;
import org.fuin.porelo.app.messaging.TaskConversations;
import org.fuin.porelo.app.messaging.TaskGuideText;
import org.fuin.porelo.app.model.CredentialCheck;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.app.model.GoesOnIn;
import org.fuin.porelo.app.model.HostForgeAddress;
import org.fuin.porelo.app.model.ImageChoice;
import org.fuin.porelo.app.model.ModelChoice;
import org.fuin.porelo.app.model.OnlineStart;
import org.fuin.porelo.app.model.RepositoryAllowance;
import org.fuin.porelo.app.model.RepositoryOwnSettings;
import org.fuin.porelo.app.model.RunLimit;
import org.fuin.porelo.app.model.RunPlace;
import org.fuin.porelo.app.model.StartRules;
import org.fuin.porelo.app.model.StartStep;
import org.fuin.porelo.app.model.StartSteps;
import org.fuin.porelo.app.model.TaskBase;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.app.model.TaskSecrets;
import org.fuin.porelo.app.model.TaskState;
import org.fuin.porelo.app.model.UpstreamProbe;
import org.fuin.porelo.app.model.WorkTarget;
import org.fuin.porelo.app.taskstate.HostDirectories.HostDirectoryRefused;
import org.fuin.porelo.app.taskstate.StartSpec;
import org.fuin.porelo.app.taskstate.TaskCertificates;
import org.fuin.porelo.app.taskstate.TaskGiven;
import org.fuin.porelo.app.taskstate.TaskGuide;
import org.fuin.porelo.app.taskstate.TaskHelpers;
import org.fuin.porelo.app.taskstate.TaskIdentities;
import org.fuin.porelo.app.taskstate.TaskLacks;
import org.fuin.porelo.app.taskstate.TaskLifecycle;
import org.fuin.porelo.app.taskstate.TaskProtection;
import org.fuin.porelo.app.taskstate.TaskRepositories;
import org.fuin.porelo.app.taskstate.TaskReservations;
import org.fuin.porelo.app.taskstate.TaskResult;
import org.fuin.porelo.app.taskstate.TaskRunner;
import org.fuin.porelo.app.vault.AuthorizationsNeeded;
import org.fuin.porelo.app.vault.CredentialChoice;
import org.fuin.porelo.app.vault.HostFollow;
import org.fuin.porelo.app.vault.ProviderSignIn;
import org.fuin.porelo.core.process.CalledOff;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.PersonWait;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.ProjectException;
import org.fuin.porelo.core.project.SecurityClass;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.jspecify.annotations.Nullable;

/**
 * Starting a task: from reading the project file to a container that is up, wired and firewalled.
 *
 * <p>Lifted out of {@code TaskRunCommand} after the six wirings, so that starting a task is
 * something the domain does rather than something a CLI class does. The CLI and the interface have
 * to reach identical behavior through the same calls, and this was the last operation where they
 * did not: the daemon had to spawn the CLI and read a line of its output, because running the
 * command was the only way to start a task.
 *
 * <p><strong>The caller is handed the running task inside this class's own resource scope.</strong>
 * The installed agents are processes this opens and closes, and the paths that follow a start -
 * running the agent to completion, attaching a terminal - use them. Returning before closing them
 * would leak a process per task; closing them first would break the attach.
 *
 * <p>Public, unlike the wirings beside it, because the daemon calls it: that is the whole point of
 * lifting it out of the command.
 */
public final class TaskLaunch {

    /**
     * A task that is up, and what a caller needs to do anything with it.
     *
     * @param runner Runs commands in it.
     * @param agents The installed agents, open only for the duration of the call.
     * @param selected The agent this task runs, or {@code null}.
     * @param container Container name.
     * @param environment What the container was given.
     * @param project The project it belongs to.
     * @param cleanUp Turns an exit code into the final one, removing the container unless the run
     *     asked to keep it. Handed over rather than duplicated: whether a container survives is one
     *     decision, and the attaching path needs it too.
     * @param model The model its agent runs on as the start settled it, or {@code null} for the
     *     agent's own default; an attended start hands it to the agent as the unattended run does.
     * @param effort The reasoning effort its agent is started with, or {@code null} for none; an
     *     attended start hands it to the agent as the unattended run does.
     */
    public record Running(
            TaskRunner runner,
            InstalledAgents agents,
            @Nullable InstalledAgent selected,
            String container,
            java.util.Map<String, String> environment,
            Project project,
            IntUnaryOperator cleanUp,
            @Nullable String model,
            @Nullable String effort) {

        /**
         * Creates a running task whose agent is started with no reasoning effort.
         *
         * @param runner Runs commands in it.
         * @param agents The installed agents.
         * @param selected The agent, or {@code null}.
         * @param container Container name.
         * @param environment What the container was given.
         * @param project The project.
         * @param cleanUp Turns an exit code into the final one.
         * @param model The model its agent runs on, or {@code null}.
         */
        public Running(
                TaskRunner runner,
                InstalledAgents agents,
                @Nullable InstalledAgent selected,
                String container,
                java.util.Map<String, String> environment,
                Project project,
                IntUnaryOperator cleanUp,
                @Nullable String model) {
            this(runner, agents, selected, container, environment, project, cleanUp, model, null);
        }

        /**
         * Creates a running task whose agent runs on its own default model.
         *
         * @param runner Runs commands in it.
         * @param agents The installed agents.
         * @param selected The agent, or {@code null}.
         * @param container Container name.
         * @param environment What the container was given.
         * @param project The project.
         * @param cleanUp Turns an exit code into the final one.
         */
        public Running(
                TaskRunner runner,
                InstalledAgents agents,
                @Nullable InstalledAgent selected,
                String container,
                java.util.Map<String, String> environment,
                Project project,
                IntUnaryOperator cleanUp) {
            this(runner, agents, selected, container, environment, project, cleanUp, null);
        }

        /** Without what it holds, as a line must never carry that. */
        @Override
        public String toString() {
            return "Running[" + container + "]";
        }
    }

    /** How long an unattended agent may run when nothing says otherwise. */
    public static final int DEFAULT_MINUTES = 30;

    /** What a task that reads every repository of its project is named when nobody names it. */
    public static final String ALL_REPOSITORIES_TASK = "all";

    /**
     * What {@link #runAgent} answers when there is no agent to run.
     *
     * <p>Distinct from the agent's own failure on purpose: "nothing was installed to do this" and
     * "the agent tried and failed" need different things from whoever reads it, and a caller that
     * collapsed them would send somebody looking through an empty log for a run that never started.
     */
    public static final int NO_AGENT = 69;

    /**
     * What {@link #runAgentInExisting} answers when the task's recorded effort is one its agent no
     * longer takes: nothing ran, and the way on is a new task.
     */
    public static final int EFFORT_GONE = 64;

    /** Exit code of a run whose time limit passed, or whose podman exec failed. */
    static final int TIMED_OUT = 124;

    /** What happens once a task is up. */
    @FunctionalInterface
    public interface AfterStart {

        /**
         * Takes over a running task.
         *
         * @param running The task, valid only for the duration of this call.
         * @return The exit code the run ends with.
         * @throws Exception If taking over fails; the launch reports it and cleans up.
         */
        int started(Running running) throws Exception;
    }

    private final PoreloContext context;

    private final TaskRecords records;

    private final StartSteps steps;

    private final HostPerson host;

    private final OrganizationProjects projects;

    /** Where the installed agents come from; the context's own, but for a test. */
    private final java.util.function.Supplier<InstalledAgents> installedAgents;

    private final @Nullable Path starterAgent;

    /** How the caller has this launch start, settled before it was made. */
    private final LaunchOptions options;

    /** Notices of a step that is asked ahead and says them when the launch takes it. */
    private static final StartNotices UNSAID =
            new StartNotices() {
                /** {@inheritDoc} */
                @Override
                public void notice(final Notice notice) {}

                /** {@inheritDoc} */
                @Override
                public void ended(final StartResult result) {}
            };

    /** What an early step of the start answers when the launch goes on: no end yet. */
    private static final java.util.Optional<StartResult> CARRY_ON = java.util.Optional.empty();

    // What the start asked and settled: the request, the repository, model, values and branch.

    /** What to start. Replaced once, when a container name given as the task is taken apart. */
    private LaunchRequest request;

    /** What a start without a prompt runs an unattended task's agent with, or {@code null}. */
    private @Nullable String inboxPrompt;

    /**
     * The repository the task works on, once the start has settled it; its agent is taken when
     * {@code --agent} names none.
     */
    private org.fuin.porelo.core.project.@Nullable Repository workedOn;

    /**
     * The most subagents the task's agent may run at the same time, once the start has settled it
     * from {@code --subagents} or the project file; none until then.
     */
    private int subagents;

    /** What the start says {@link #subagents} came from, as a refusal names it. */
    private String subagentsAsked = "--subagents 0";

    /** The model the task runs on, once the start has settled it with its provider. */
    private ModelChoice.Settled model = ModelChoice.Settled.AGENTS;

    /** The model this call's run hands its agent: the settled one, or a task's recorded one. */
    private @Nullable String runModel;

    /** The effort this call's run hands its agent: the start's, or a task's recorded one. */
    private @Nullable String runEffort;

    /** The provider this task was brokered to, once settled, for its profile. */
    private @Nullable String servingName;

    /** The place a task brought back moves to, until it is recorded. */
    private @Nullable RunPlace movedTo;

    /** The hash of the repository overrides this start applied before the fetch. */
    private String ownSettingsHash = "";

    /** Whether the repository's own settings were read, so they are read once per start. */
    private boolean repositorySettingsRead;

    /** The repository's own settings as they were read, or {@code null} when it has none. */
    private RepositoryOwnSettings.@Nullable Found repositorySettings;

    /**
     * The commit this task's configuration was applied at, or "" for a project nobody follows.
     * Whether a signature was checked on it is the follow's, and {@link
     * ProjectSource.Found#verified()} says which.
     *
     * <p>A field rather than a local, because the start that labels the container happens inside a
     * scope that captures it - and it is written once, where the project is resolved.
     */
    private String verifiedAt = "";

    /** The branch and source this task starts from, once settled. */
    private @Nullable TaskBase startingBranch;

    /**
     * The task's branch at the forge, settled when it is launched; {@code null} until then and for
     * a task without a gate.
     */
    private @Nullable String forgeBranch;

    /** The values the task was started with, settled when it is launched; empty until then. */
    private java.util.Map<String, org.fuin.porelo.core.project.Parameters.Given> values =
            java.util.Map.of();

    /**
     * The values each of the task's commits is asked to carry, by trailer name, settled when it is
     * launched; empty until then and for a task without a gate.
     */
    private java.util.Map<String, java.util.List<String>> trailers = java.util.Map.of();

    /** The MCP servers outside of Porelo its broker serves, by name; empty until it runs. */
    private java.util.List<String> servers = java.util.List.of();

    /** The project's other credentials, resolved when the task is launched; empty until then. */
    private java.util.Map<String, Destination> extras = java.util.Map.of();

    /** The parts and place this task records once it is made, or {@code null} without a gate. */
    private @Nullable RunPlace recordedPlace;

    /** Whether this start goes on without a certificate, once the host and the person said. */
    private @Nullable Boolean uncertified;

    /** Asks the host to follow before a new task on a host; a test puts a stand-in here. */
    private CentralFreshness.@Nullable Follow follow;

    /** What the running {@code launchSteps} call settled so far; made new for every call. */
    private Underway underway = new Underway();

    // Why the start was refused, as its caller reads it after.

    /** Why the upstream could not be read, when that refused this start. */
    private UpstreamProbe.@Nullable Answer unreadableUpstream;

    /**
     * The way the person took instead of a refusal: {@code "shell"}, or {@code "name:<name>"}; or
     * none.
     */
    private @Nullable String retry;

    /** Why the start that brought a task back was refused for its parts, or null. */
    private @Nullable PartsRefused partsRefused;

    /** The branch another task of this machine holds, when that refused the start. */
    private @Nullable BranchTaken heldElsewhere;

    /** What the start found of the repositories its checkout is made of. */
    private String sourcesStart = "";

    /** The checkout this start made, or {@code null}. */
    private org.fuin.porelo.app.model.MadeCheckouts.@Nullable Made checkoutMade;

    /** Why the checkout could not be made, or {@code null}. */
    private NewCheckouts.@Nullable Refused checkoutRefused;

    /** Whether the task's container was made, so that what it works on stays. */
    private boolean taskMade;

    private java.util.List<org.fuin.porelo.app.task.SourceChecks.Check> sources =
            java.util.List.of();

    /** The directories of the sources this start's checkout is made from, as they were chosen. */
    private java.util.List<String> chosenDirectories = java.util.List.of();

    /** The exit code of a start refused for its credentials without a typed refusal. */
    private int credentialCheckCode = 69;

    /** The start's refusal for its model credential, or {@code null}. */
    private @Nullable CredentialRefusal credentialRefusal;

    /** What {@link #credentialsReady} found ready, until the launch takes it. */
    private @Nullable CredentialsFound credentialsFound;

    /** The host's refusal of the start in its own words, or {@code null}. */
    private @Nullable String hostRefusal;

    /** The refusal of a start whose caller's key a task of the project has or had. */
    private CallerKeyClaims.@Nullable Used callerKeyUsed;

    /** The refusal of a start whose stock had no key of its purpose left. */
    private @Nullable NoCertifiedKey noCertifiedKey;

    /** The refusal of a start whose stock had keys left, none released for it. */
    private @Nullable NotReleased notReleased;

    /** Why a start whose reservation found the vault shut is refused. */
    private StartRefusal reservationVaultRefusal = StartRefusal.VAULT_LOCKED;

    // What the start holds and made, until it is given back, spent or taken back.

    /** The reservation of the task's name, until the task is made or the reservation freed. */
    private TaskReservations.@Nullable Lease reservation;

    /** Whether a stop of the task called this start off. */
    private boolean stopped;

    /** The task this start reserved last, for the answer when a stop calls it off. */
    private String reservedContainer = "";

    /** What the task this start reserved last is known by as its own, once it let go of it. */
    private TaskReservations.@Nullable ServedStart reservedBy;

    /** The project of the task this start reserved last. */
    private String reservedProject = "";

    /** The directory of this host this start mounts, held open while it goes on. */
    private StartSpec.@Nullable Exchange exchange;

    private @Nullable HostDirectoryRefused hostDirectoryRefused;

    /** The refusal of a start whose container name another task holds, or {@code null}. */
    private TaskReservations.@Nullable ContainerNameTaken nameTaken;

    /** The claim this start made of its caller's key, until the task is made or the claim freed. */
    private CallerKeyClaims.@Nullable Held callerKeyClaim;

    /** Whether the claim of the caller's key was told the task is made. */
    private boolean callerKeyMade;

    /**
     * The key this start drew from the stock, until the task is made from it or it is given back.
     */
    private KeyStock.@Nullable Drawn drawn;

    /** The project the drawn key was drawn for. */
    private String drawnProject = "";

    /** The container the drawn key was drawn for. */
    private String drawnContainer = "";

    /** What {@link #namedContainer} was worked out from, or {@code null} before the first time. */
    private @Nullable NamedFor namedFor;

    /** The task's name as the step log's last line said it. */
    private @Nullable String namedContainer;

    /** What the start the key was drawn for needs its release to name. */
    private KeyStock.Need drawnNeed = KeyStock.Need.WHOLE_PROJECT;

    /** Whether the container the drawn key belongs to was begun, which spends the key. */
    private boolean drawnSpent;

    /** Whether this start has begun to make things under its name: from its enrolment on. */
    private boolean enrolling;

    /**
     * Whether a start that made things under its name, but no container, took all of them back: its
     * claim then protects nothing and would block a vault clear and a lockout.
     */
    private boolean forgotten;

    /**
     * The project this start made what a task has in it for, its mailbox and its conversations, or
     * {@code null} when it made nothing yet.
     */
    private @Nullable Project enrolledIn;

    /**
     * Whether this start took the task into its project's conversations: one that reads another
     * task's work is taken into none, and has no account there to retire.
     */
    private boolean enrolledInConversations;

    /** Whether a start that fails now removes its container rather than keeping it to resume. */
    private boolean discarding;

    /** What this run started on the host, written out so a later start can bring them back. */
    private final java.util.List<TaskHelpers.Helper> startedHelpers = new java.util.ArrayList<>();

    /** The probe's rollback, armed from a probe that held until the start is handed over. */
    private NetworkBlockCheck.@Nullable Armed networkBlock;

    /**
     * The rules this start prepared for its container, which the hook loaded as it started, or
     * {@code null} before the container is started.
     */
    private org.fuin.porelo.shield.EgressEnforcement.@Nullable Prepared prepared;

    /** Where this start's resolver and proxy listen, or {@code null} before they are up. */
    private NetworkServices.@Nullable Ports networkPorts;

    /** What takes back what the current launch made, run when it ends. */
    private LaunchUndo undo = new LaunchUndo();

    // How the last run ended, for the clean-up after it.

    /** Whether the last run was left open because the machine goes down: nothing ends it here. */
    private boolean leftOpen;

    /** Whether the last clean-up left something running, or failed. */
    private boolean cleanUpFailed;

    /** The last run whose clean-up is still to come, or {@code null}. */
    private @Nullable String uncleaned;

    private final LaunchCleanup cleanup;

    /** Decides whether the start's credentials are ready. */
    private final StartCredentialChecks credentialChecks;

    /** Chooses the agent the start works with, for the whole launch. */
    private final AgentSelection agentSelection;

    /** The agent's run, in a started or an existing task. */
    private final AgentRun agentRun;

    /**
     * Settles the model with the provider and refuses one the start cannot take: a model that is no
     * word, a provider the files name that this machine does not know, a model the agent has no
     * flag for, and, for a start through a task's MCP endpoint, one the project file's list does
     * not allow for the agent, whichever file named it.
     *
     * @return Whether the start is refused, which is said.
     */
    private boolean refusesModel(
            final @Nullable InstalledAgent agent,
            final Project project,
            final java.nio.file.Path projectFile,
            final StartNotices notices) {
        return modelRefusal(agent, project, projectFile, notices) != null;
    }

    /**
     * Settles the model as {@link #refusesModel} does, saying what it says as notices.
     *
     * @return Why the start is refused, which is said, or {@code null} when the model is settled.
     */
    private @Nullable StartRefusal modelRefusal(
            final @Nullable InstalledAgent agent,
            final Project project,
            final java.nio.file.Path projectFile,
            final StartNotices notices) {
        final String refused = modelRefused(agent, project, projectFile, notices);
        return refused == null ? null : refuse(notices, StartRefusal.AGENT_REFUSED, true, refused);
    }

    /**
     * Settles the model as {@link #modelRefusal} does, saying its progress but not its refusal.
     *
     * @return Why the start is refused, or {@code null} when the model is settled.
     */
    private @Nullable String modelRefused(
            final @Nullable InstalledAgent agent,
            final Project project,
            final java.nio.file.Path projectFile,
            final StartNotices notices) {
        String refused = ModelChoice.refusal(request.model(), "the model asked for");
        if (refused == null) {
            refused = ModelChoice.unknownProvider(project, context.declaredProviders());
        }
        if (refused == null && agent == null && request.model() != null) {
            // Recorded on a task no agent runs in, it would be shown as a model nothing uses.
            refused =
                    "no agent runs in this task, so the model "
                            + request.model()
                            + " would change nothing; start it without --model";
        }
        SelectedProvider serving = null;
        if (refused == null && agent != null) {
            try {
                serving = credentials().provider(agent);
            } catch (org.fuin.porelo.agent.api.AgentException ex) {
                refused = CliErrors.reason(ex);
            }
        }
        if (refused == null) {
            model =
                    ModelChoice.settle(
                            request.model(), project, serving == null ? null : serving.name());
            runModel = model.model();
        }
        if (refused == null
                && model.model() != null
                && agent != null
                && agent.definition().headless().modelFlag() == null) {
            refused =
                    agent.name()
                            + " does not take a model, so "
                            + model.model()
                            + (org.fuin.porelo.core.project.ModelDefault.START.equals(model.from())
                                    ? " would change nothing; start it without --model"
                                    : " named by the "
                                            + model.from()
                                            + " file for "
                                            + (serving == null ? "its provider" : serving.name())
                                            + " would change nothing; start another agent, or"
                                            + " remove it from the file");
        }
        if (refused == null && request.parent() != null && agent != null) {
            // A file that allows no endpoint has no list to hold a start to; one that cannot be
            // read allows nothing.
            java.util.@Nullable Optional<org.fuin.porelo.core.project.McpEndpoint> endpoint;
            try {
                endpoint = ProjectReader.endpoint(projectFile);
            } catch (ProjectException ex) {
                endpoint = null;
            }
            if (endpoint == null
                    || endpoint.isPresent()
                            && !endpoint.get().allows(agent.name(), model.model())) {
                refused =
                        "the project file's mcp.agents does not allow "
                                + agent.name()
                                + (model.model() == null
                                        ? " on its own default model"
                                        : " with model " + model.model());
            }
        }
        if (refused != null) {
            return refused;
        }
        if (model.model() != null) {
            say(
                    notices,
                    "model          "
                            + model.model()
                            + (model.label().isEmpty() ? "" : " (" + model.label() + ")")
                            + "  (from "
                            + model.from()
                            + ")");
        }
        return null;
    }

    /** Says a line of progress and shows it. */
    static void say(final StartNotices notices, final String line) {
        notices.notice(Notice.said(line));
        notices.flush();
    }

    /** Says lines that warn, each as it is, and shows them. */
    static void warn(final StartNotices notices, final String... lines) {
        for (final String line : lines) {
            notices.notice(Notice.warning(line));
        }
        notices.flush();
    }

    /**
     * Says a refusal as {@link #refuse(StartNotices, StartRefusal, boolean, String...)} does, after
     * what the reporter's writers hold of a line.
     */
    private static StartRefusal refuse(
            final LaunchReporter reporter,
            final StartRefusal reason,
            final boolean nothingCreated,
            final String... detail) {
        return reporter.say(reason, nothingCreated, detail);
    }

    /** Notices without the progress a start says: only its warnings and refusals go on. */
    private record WarningsOnly(StartNotices notices) implements StartNotices {

        /** {@inheritDoc} */
        @Override
        public void notice(final Notice notice) {
            if (notice.stream() == Notice.Stream.ERR) {
                notices.notice(notice);
            }
        }

        /** {@inheritDoc} */
        @Override
        public void ended(final StartResult result) {
            notices.ended(result);
        }

        /** {@inheritDoc} */
        @Override
        public void flush() {
            notices.flush();
        }
    }

    /**
     * Says a refusal: its lines are written by {@link StartLines}, once, here.
     *
     * @param notices Where they go.
     * @param reason Why.
     * @param nothingCreated Whether a person is told that nothing of the task was made.
     * @param detail The lines about it, without Porelo's prefix.
     * @return {@code reason}.
     */
    private static StartRefusal refuse(
            final StartNotices notices,
            final StartRefusal reason,
            final boolean nothingCreated,
            final String... detail) {
        warn(
                notices,
                StartLines.lines(
                                new StartResult.Refused(
                                        reason, java.util.List.of(detail), nothingCreated))
                        .toArray(String[]::new));
        return reason;
    }

    /**
     * Constructor.
     *
     * @param context Where podman, the paths and the vault come from.
     * @param request What to start.
     */
    public TaskLaunch(PoreloContext context, LaunchRequest request) {
        this(context, request, new StartSteps(step -> {}));
    }

    /**
     * Creates a launch with progress.
     *
     * @param context The machine.
     * @param request What to start.
     * @param steps Where progress goes.
     */
    public TaskLaunch(PoreloContext context, LaunchRequest request, StartSteps steps) {
        this(context, request, steps, new HostPerson(context), agentSocket(context));
    }

    /**
     * Creates a launch with progress, started as its options say.
     *
     * @param context The machine.
     * @param request What to start.
     * @param steps Where progress goes.
     * @param options How the caller has it start.
     */
    public TaskLaunch(
            PoreloContext context, LaunchRequest request, StartSteps steps, LaunchOptions options) {
        this(
                context,
                request,
                steps,
                new HostPerson(context),
                agentSocket(context),
                OrganizationProjects.of(context),
                context::agents,
                options);
    }

    /** Creates a launch with the host's helper and the starter's SSH agent. */
    TaskLaunch(
            PoreloContext context,
            LaunchRequest request,
            StartSteps steps,
            HostPerson host,
            @Nullable Path starterAgent) {
        this(context, request, steps, host, starterAgent, OrganizationProjects.of(context));
    }

    /** Creates a launch with the host's project files and helpers. */
    TaskLaunch(
            PoreloContext context,
            LaunchRequest request,
            StartSteps steps,
            HostPerson host,
            @Nullable Path starterAgent,
            OrganizationProjects projects) {
        this(context, request, steps, host, starterAgent, projects, context::agents);
    }

    /** Creates a launch with the host's project files and helpers, and the agents it opens. */
    TaskLaunch(
            PoreloContext context,
            LaunchRequest request,
            StartSteps steps,
            HostPerson host,
            @Nullable Path starterAgent,
            OrganizationProjects projects,
            java.util.function.Supplier<InstalledAgents> agents) {
        this(
                context,
                request,
                steps,
                host,
                starterAgent,
                projects,
                agents,
                LaunchOptions.builder(request).build());
    }

    /**
     * Creates a launch with the host's project files and helpers, the agents it opens and the
     * options its caller gave.
     */
    TaskLaunch(
            PoreloContext context,
            LaunchRequest request,
            StartSteps steps,
            HostPerson host,
            @Nullable Path starterAgent,
            OrganizationProjects projects,
            java.util.function.Supplier<InstalledAgents> agents,
            LaunchOptions options) {
        this.context = context;
        this.options = options;
        this.records = new TaskRecords(context);
        this.installedAgents = agents;
        this.request = request;
        this.runEffort = request.effort();
        this.cleanup = new LaunchCleanup(context, cleanupPort());
        this.credentialChecks =
                new StartCredentialChecks(
                        context,
                        org.fuin.porelo.app.account.RecordLending.of(context),
                        () -> this.request,
                        this::credentials,
                        this::wiring,
                        () -> options.offer(),
                        () -> java.util.Optional.ofNullable(options.signIns()),
                        () -> options.waitForSignIn(),
                        this::startContainer,
                        this::signInCommand,
                        this::signIn);
        this.agentSelection = new AgentSelection(agents, agentSelectionPorts());
        this.steps = steps;
        this.host = host;
        this.projects = projects;
        this.starterAgent = starterAgent;
        this.agentRun = new AgentRun(context, agents, agentRunPorts(), options.runLines());
    }

    private LaunchCleanup.Port cleanupPort() {
        return new LaunchCleanup.Port() {
            /** {@inheritDoc} */
            @Override
            public boolean keep() {
                return request.keep();
            }

            /** {@inheritDoc} */
            @Override
            public boolean reads(final String container) {
                return TaskLaunch.this.reads(container);
            }

            /** {@inheritDoc} */
            @Override
            public boolean discarding() {
                return discarding;
            }

            /** {@inheritDoc} */
            @Override
            public @Nullable Project enrolledIn() {
                return enrolledIn;
            }

            /** {@inheritDoc} */
            @Override
            public boolean enrolledInConversations() {
                return enrolledInConversations;
            }

            /** {@inheritDoc} */
            @Override
            public void cleanUpFailed() {
                cleanUpFailed = true;
            }

            /** {@inheritDoc} */
            @Override
            public void forgotten(final boolean all) {
                forgotten = all;
            }

            /** {@inheritDoc} */
            @Override
            public void writeResumeRecord(final String container, final StartNotices notices) {
                TaskLaunch.this.writeResumeRecord(container, notices);
            }
        };
    }

    private AgentSelection.Ports agentSelectionPorts() {
        return new AgentSelection.Ports() {
            /** {@inheritDoc} */
            @Override
            public LaunchRequest request() {
                return request;
            }

            /** {@inheritDoc} */
            @Override
            public org.fuin.porelo.core.project.@Nullable Repository workedOn() {
                return workedOn;
            }

            /** {@inheritDoc} */
            @Override
            public Offer offer() {
                return options.offer();
            }

            /** {@inheritDoc} */
            @Override
            public boolean noAgent() {
                return options.startParts().parts().noAgent();
            }

            /** {@inheritDoc} */
            @Override
            public AgentChoice.Choice consider(
                    final InstalledAgents installed,
                    final @Nullable String agentName,
                    final org.fuin.porelo.core.project.@Nullable Repository repository) {
                return AgentChoice.considerAgent(context, installed, agentName, repository);
            }

            /** {@inheritDoc} */
            @Override
            public AgentChoice.Choice decided(
                    final InstalledAgents installed,
                    final @Nullable String agentName,
                    final org.fuin.porelo.core.project.@Nullable Repository repository) {
                return AgentChoice.decided(context, installed, agentName, repository);
            }

            /** {@inheritDoc} */
            @Override
            public AgentChoice.Found found(final InstalledAgent agent) {
                return AgentChoice.found(context, agent);
            }

            /** {@inheritDoc} */
            @Override
            public Path home() {
                return context.paths().xdg().home();
            }

            /** {@inheritDoc} */
            @Override
            public java.util.List<String> signIn(
                    final org.fuin.porelo.agent.api.AgentDefinition definition,
                    final @Nullable SelectedProvider provider) {
                return ProviderSignIn.of(
                                context,
                                provider == null ? null : provider.definition(),
                                definition)
                        .command();
            }

            /** {@inheritDoc} */
            @Override
            public @Nullable SelectedProvider provider(final InstalledAgent agent) {
                return credentials().provider(agent);
            }
        };
    }

    /** Says when a stopped task's recorded repository settings differ from the file now. */
    private void settingsMovedOn(
            final java.nio.file.Path projectFile,
            final String project,
            final org.fuin.porelo.core.project.Repository repository,
            final StartNotices notices) {
        final org.fuin.porelo.wire.TaskProfile earlier =
                keptProfile(startContainer(context.projectReader().read(projectFile)));
        if (earlier == null || earlier.settingsHash() == null || earlier.settingsHash().isEmpty()) {
            return;
        }
        final RepositoryOwnSettings.Found now =
                DefaultProject.is(project)
                        ? RepositoryOwnSettings.of(context, projectFile, repository)
                        : RepositoryOwnSettings.ofOrganization(
                                context, projectFile, project, repository);
        final String hash = now == null ? "" : now.hash();
        if (!hash.equals(earlier.settingsHash())) {
            say(
                    notices,
                    "settings       "
                            + ImageChoice.FILE
                            + " of "
                            + repository.name()
                            + " changed since this task was created; this task keeps the egress and the other"
                            + " settings it held before, and a new task takes the new ones");
        }
    }

    /** A start uses the same settings snapshot to check credentials and to admit its files. */
    private RepositoryOwnSettings.@Nullable Found repositorySettings(
            Project project, Path file, org.fuin.porelo.core.project.Repository repository) {
        if (!repositorySettingsRead) {
            repositorySettings =
                    DefaultProject.is(project.name())
                            ? RepositoryOwnSettings.of(context, file, repository)
                            : RepositoryOwnSettings.ofOrganization(
                                    context, file, project.name(), repository);
            repositorySettingsRead = true;
        }
        return repositorySettings;
    }

    private Project credentialProject(
            Project project, Path file, org.fuin.porelo.core.project.Repository repository) {
        final RepositoryOwnSettings.Found own = repositorySettings(project, file, repository);
        return own == null ? project : own.project();
    }

    /**
     * Checks the credentials of a new start, saying what refuses it as notices.
     *
     * @return Why the start is refused, which is said, or {@code null} when its credentials are
     *     ready; the exit code the daemon answers is {@link #credentialCheckCode()}.
     */
    private @Nullable StartRefusal credentialRefusal(
            Project project,
            Path file,
            org.fuin.porelo.core.project.Repository repository,
            LaunchReporter reporter) {
        credentialCheckCode = 69;
        credentialRefusal = null;
        final StartRefusal refusal =
                VaultReading.once(
                        () -> credentialRefusalSteps(project, file, repository, reporter));
        credentialCheckCode = StartCredentialRefusals.codeOf(refusal);
        return refusal;
    }

    /**
     * Checks the credentials of a new start, unless {@link #credentialsReady} found them ready for
     * the same project and repository in this launch.
     */
    private @Nullable StartRefusal credentialRefusalOnce(
            Project project,
            Path file,
            org.fuin.porelo.core.project.Repository repository,
            LaunchReporter reporter) {
        final CredentialsFound found = credentialsFound;
        credentialsFound = null;
        return new CredentialsFound(project, file, repository).equals(found)
                ? null
                : credentialRefusal(project, file, repository, reporter);
    }

    /** What a check of the credentials found ready. */
    private record CredentialsFound(
            Project project, Path file, org.fuin.porelo.core.project.Repository repository) {}

    /** Why a refused credential refuses, from what the check recorded of it. */
    private StartRefusal credentialReason() {
        return StartCredentialRefusals.reasonOf(credentialRefusal);
    }

    private @Nullable StartRefusal credentialRefusalSteps(
            Project project,
            Path file,
            org.fuin.porelo.core.project.Repository repository,
            LaunchReporter reporter) {
        final Project effective = credentialProject(project, file, repository);
        if (!newArgumentsReady(effective, repository, reporter)) {
            return StartRefusal.WRONG_USE;
        }
        final boolean descriptionNeededForUsage =
                subagents != 0
                        || request.model() != null
                        || request.effort() != null
                        || !effective.providers().isEmpty()
                        || request.parent() != null;
        // With no description-dependent usage to refuse, a missing other credential needs no
        // adapter.
        if (!descriptionNeededForUsage && !otherCredentialsReady(effective, reporter)) {
            return credentialReason();
        }
        try (InstalledAgents agents = installedAgents.get()) {
            final InstalledAgent agent = agentSelection.select(agents);
            agentSelection.reportAgentChoice(reporter.notices());
            if (agent != null && refusesSubagents(agent, reporter.notices())) {
                return StartRefusal.WRONG_USE;
            }
            if (refusesEffort(agent, reporter.notices())) {
                return StartRefusal.WRONG_USE;
            }
            if (refusesOpening(agent, reporter.notices())) {
                return StartRefusal.WRONG_USE;
            }
            // What the model says as progress is said where the launch settles it, not here.
            reporter.flushSaid();
            if (modelRefusal(agent, effective, file, new WarningsOnly(reporter.notices()))
                    != null) {
                return StartRefusal.AGENT_REFUSED;
            }
            if (descriptionNeededForUsage && !otherCredentialsReady(effective, reporter)) {
                return credentialReason();
            }
            if (refusesCredential(agent, reporter.notices())) {
                return StartRefusal.CREDENTIAL_REFUSED;
            }
            return refusesStartCredentials(agent, effective, request.mode(), reporter)
                    ? credentialReason()
                    : null;
        } catch (org.fuin.porelo.agent.api.AgentException ex) {
            return refuse(
                    reporter,
                    StartRefusal.CREDENTIAL_REFUSED,
                    false,
                    String.valueOf(ex.getMessage()));
        } catch (org.fuin.porelo.core.credential.CredentialException ex) {
            // The records the model's credential is found in: cannot say, nothing was made.
            return refuse(
                    reporter,
                    StartRefusal.CREDENTIAL_REFUSED,
                    true,
                    effective.toolRepositories().isEmpty()
                            ? "the records of this machine's credentials cannot be read, so"
                                    + " the model's credential cannot be found: "
                                    + ex.getMessage()
                            : "the credentials this machine records cannot be read, so the"
                                    + " project's tool repositories cannot be matched to one: "
                                    + ex.getMessage());
        }
    }

    private boolean otherCredentialsReady(Project project, LaunchReporter reporter) {
        context.openIfShut(
                !project.credentials().isEmpty()
                        || !StartCheck.keyedServers(context, project).isEmpty()
                        || !request.credentials().isEmpty(),
                true,
                reporter.err());
        return !refusesOtherCredentials(project, request.mode(), reporter.notices());
    }

    /** Invalid usage must not be hidden by a missing or incompatible credential. */
    private boolean newArgumentsReady(
            Project project,
            org.fuin.porelo.core.project.Repository repository,
            LaunchReporter reporter) {
        try {
            values = project.parameters().resolve(request.parameters());
            trailers = filledTrailers(project, repository);
        } catch (ProjectException ex) {
            refuse(reporter, StartRefusal.WRONG_USE, true, String.valueOf(ex.getMessage()));
            return false;
        }
        if (!settleSubagents(project, new WarningsOnly(reporter.notices()))) {
            return false;
        }
        final boolean ungated = request.noGate() || request.reads();
        final String refused =
                ungated
                        ? StartCheck.hostServicesWithoutAGate(project)
                        : settleForgeBranch(project, repository);
        if (refused == null) {
            return true;
        }
        refuse(
                reporter,
                StartRefusal.WRONG_USE,
                true,
                (request.allRepositories()
                                ? "--all-repositories: "
                                : request.readOnly()
                                        ? "--read-only: "
                                        : request.noGate() ? "--no-gate: " : "")
                        + refused
                        + (request.allRepositories()
                                ? "; a task that reads them all has none"
                                : request.readOnly()
                                        ? "; a task that reads its repository has none"
                                        : request.noGate() ? "; start it with its gate" : ""));
        return false;
    }

    /** Takes the container a task name gives for the task it is of, saying so as a notice. */
    private void adopt(Project project, StartNotices notices) {
        request = ProjectReading.adopted(request, project, launchParts().taskLookup(), notices);
    }

    private LaunchParts launchParts() {
        return LaunchParts.of(context, this::givenFilter, this::onHost);
    }

    /** Whether this machine is a host, read once for the launch; {@code null} until it is. */
    private @Nullable Boolean onHost;

    /**
     * Says whether this machine is a host, as its installation's record says, read once so every
     * step of the launch acts on one answer.
     *
     * @throws HostPerson.Refused When that cannot be read.
     */
    private boolean onHost() {
        final Boolean known = onHost;
        if (known != null) {
            return known;
        }
        final boolean read = host.present();
        onHost = read;
        return read;
    }

    /**
     * Refuses a start on a machine whose installation kind cannot be read, before anything is made:
     * a start never guesses whether it runs on a host.
     */
    private java.util.Optional<StartResult> refusedUnreadHost(final LaunchReporter reporter) {
        try {
            onHost();
            return CARRY_ON;
        } catch (HostPerson.Refused ex) {
            hostRefusal = ex.getMessage();
            return java.util.Optional.of(
                    reporter.refuse(
                            StartRefusal.HOST_REFUSED, true, String.valueOf(ex.getMessage())));
        }
    }

    /**
     * What Start did with a task whose container was up and whose agent's run had ended: its run
     * goes on in that container.
     */
    public static final String RERUN = BringBackOutcome.RERUN;

    /**
     * Says whether the task's agent may run in its container: a process of its binary is there,
     * started by a run or by a person in the session alike, or the container's processes or the
     * agent's binary cannot be read.
     */
    boolean agentMayRunIn(final String container, final String agent) {
        return RunEndedReading.agentMayRunIn(context, installedAgents, container, agent);
    }

    /**
     * Brings an existing task back, or says it is running, and says what it does as notices.
     *
     * <p>A refusal is answered with its {@link StartRefusal} in {@link LaunchExisting#reason()},
     * and said once, in the words of {@link StartLines}; a caller needs no text to know why. A
     * question for the person, where one is asked, stays with the command.
     *
     * @param notices Where progress, warnings and refusals go, as they happen.
     * @param goingIn Whether the caller goes into a running task itself, as a person's start at a
     *     terminal does: then a running task is answered with code 0 and {@code RUNNING}, and
     *     nothing is said of it here.
     * @return What happened, or {@code null} when there is nothing to bring back and the task has
     *     to be created.
     */
    public @Nullable LaunchExisting startExisting(final StartNotices notices, boolean goingIn) {
        stopped = false;
        broughtUp = false;
        steps.reopen();
        final BringBackOutcome outcome;
        final SaidLast saidLast = new SaidLast(notices);
        try {
            outcome =
                    new TaskBringBack(launchParts(), context, request, bringBackPorts())
                            .bringBack(saidLast, goingIn);
            if (outcome instanceof BringBackOutcome.Answered there
                    && BringBackOutcome.RUNNING.equals(there.action())) {
                // Another start brought it up meanwhile: it is not this one's to stop.
                broughtUp = false;
            }
            endIfStopped();
        } catch (RuntimeException ex) {
            if (!settledByStop()) {
                steps.failedFor(
                        StartRefusal.START_FAILED.word(),
                        StartRefusal.START_FAILED.exitCode(),
                        java.util.List.of(String.valueOf(ex.getMessage())));
                throw ex;
            }
            return notBroughtBack(notices);
        }
        if (stopped) {
            return notBroughtBack(notices);
        }
        final LaunchExisting existing = answered(outcome);
        if (existing != null && existing.code() == 0 && !steps.handedOver()) {
            settledByStop();
            return notBroughtBack(notices);
        }
        if (existing != null && existing.code() != 0) {
            final StartRefusal reason =
                    java.util.Objects.requireNonNullElse(
                            existing.reason(), StartRefusal.START_FAILED);
            steps.failedFor(reason.word(), existing.code(), saidLast.lines());
        }
        return existing;
    }

    /**
     * Lets go of a task whose bringing back was called off. A stop of the task then stops it; where
     * the start itself was stopped, the task is stopped here, with its work kept, unless it was
     * running before: then it runs on as this start found it.
     *
     * @param notices Where the end is said.
     */
    private LaunchExisting notBroughtBack(final StartNotices notices) {
        releaseReservation();
        if (steps.calledOff() && broughtUp) {
            stopBroughtBack();
        }
        final StartResult.Failed ended = saidStopped(notices);
        return new LaunchExisting(
                reservedContainer, reservedProject, ended.exitCode(), null, ended.reason());
    }

    /** Stops a task this start had begun to bring back, and says what of it still runs. */
    private void stopBroughtBack() {
        try {
            final TaskReservations.ServedStart own = reservedBy;
            // Decided under the name lock: another start that has the task since keeps it.
            final TaskControl.Stopped ended =
                    own == null
                            ? null
                            : new TaskReservations(context)
                                    .mutateLeft(
                                            reservedContainer,
                                            own,
                                            () -> new TaskControl(context).stop(reservedContainer))
                                    .orElse(null);
            if (ended == null) {
                return;
            }
            if (ended.outcome() == TaskControl.Outcome.STILL_RUNNING
                    || !ended.surviving().isEmpty()) {
                steps.leftOver(
                        reservedContainer
                                + " could not be stopped whole"
                                + (ended.detail() == null ? "" : ": " + ended.detail()));
            }
        } catch (final java.io.IOException | RuntimeException ex) {
            steps.leftOver(reservedContainer + " may still run: " + ex.getMessage());
        }
    }

    /** Whether this start began to bring its task's container up again. */
    private boolean broughtUp;

    /** Keeps the warnings a bring-back says since its last line of progress: why it was refused. */
    private static final class SaidLast implements StartNotices {

        /** The most lines that are kept. */
        private static final int MOST = 20;

        private final StartNotices notices;

        private final java.util.ArrayDeque<String> lines = new java.util.ArrayDeque<>();

        SaidLast(final StartNotices notices) {
            this.notices = notices;
        }

        /** {@inheritDoc} */
        @Override
        public void notice(final Notice notice) {
            if (notice.stream() == Notice.Stream.ERR) {
                notice.text()
                        .lines()
                        .filter(line -> !line.isBlank())
                        .map(
                                line ->
                                        line.startsWith(StartLines.PREFIX)
                                                ? line.substring(StartLines.PREFIX.length())
                                                : line.strip())
                        .forEach(lines::add);
                while (lines.size() > MOST) {
                    lines.removeFirst();
                }
            } else if (notice.kind() == Notice.Kind.SAID) {
                lines.clear();
            }
            notices.notice(notice);
        }

        /** {@inheritDoc} */
        @Override
        public void ended(final StartResult result) {
            notices.ended(result);
        }

        /** {@inheritDoc} */
        @Override
        public void flush() {
            notices.flush();
        }

        java.util.List<String> lines() {
            return java.util.List.copyOf(lines);
        }
    }

    private static @Nullable LaunchExisting answered(final BringBackOutcome outcome) {
        return outcome instanceof BringBackOutcome.Answered answered
                ? new LaunchExisting(
                        answered.container(),
                        answered.project(),
                        answered.code(),
                        answered.action(),
                        answered.reason())
                : null;
    }

    /** What the agent's run asks of this launch. */
    private AgentRunPorts agentRunPorts() {
        return new AgentRunPorts() {
            /** {@inheritDoc} */
            @Override
            public StartSteps steps() {
                return steps;
            }

            /** {@inheritDoc} */
            @Override
            public LaunchRequest request() {
                return request;
            }

            /** {@inheritDoc} */
            @Override
            public void request(final LaunchRequest request) {
                TaskLaunch.this.request = request;
            }

            /** {@inheritDoc} */
            @Override
            public @Nullable String inboxPrompt() {
                return inboxPrompt;
            }

            /** {@inheritDoc} */
            @Override
            public void inboxPrompt(final @Nullable String prompt) {
                inboxPrompt = prompt;
            }

            /** {@inheritDoc} */
            @Override
            public @Nullable String runModel() {
                return runModel;
            }

            /** {@inheritDoc} */
            @Override
            public @Nullable String runEffort() {
                return runEffort;
            }

            /** {@inheritDoc} */
            @Override
            public int subagents() {
                return subagents;
            }

            /** {@inheritDoc} */
            @Override
            public void profiled(
                    final int subagents,
                    final @Nullable String model,
                    final @Nullable String effort) {
                TaskLaunch.this.subagents = subagents;
                runModel = model;
                runEffort = effort;
            }

            /** {@inheritDoc} */
            @Override
            public boolean recordedLimit() {
                return options.recordedLimit();
            }

            /** {@inheritDoc} */
            @Override
            public Runnable runBegins() {
                return options.runBegins();
            }

            /** {@inheritDoc} */
            @Override
            public boolean leftOpen() {
                return leftOpen;
            }

            /** {@inheritDoc} */
            @Override
            public void leftOpen(final boolean leftOpen) {
                TaskLaunch.this.leftOpen = leftOpen;
            }

            /** {@inheritDoc} */
            @Override
            public @Nullable String uncleaned() {
                return uncleaned;
            }

            /** {@inheritDoc} */
            @Override
            public void uncleaned(final @Nullable String run) {
                uncleaned = run;
            }

            /** {@inheritDoc} */
            @Override
            public boolean cleanUpFailed() {
                return cleanUpFailed;
            }

            /** {@inheritDoc} */
            @Override
            public void handOver() {
                cleanup.handOver();
            }

            /** {@inheritDoc} */
            @Override
            public @Nullable String held() {
                return TaskLaunch.this.held();
            }

            /** {@inheritDoc} */
            @Override
            public void settleStart() {
                TaskLaunch.this.settleStart();
            }

            /** {@inheritDoc} */
            @Override
            public void releaseReservation() {
                TaskLaunch.this.releaseReservation();
            }

            /** {@inheritDoc} */
            @Override
            public int promptEnded(
                    final String container, final int code, final StartNotices notices) {
                return TaskLaunch.this.promptEnded(container, code, notices);
            }

            /** {@inheritDoc} */
            @Override
            public boolean reads(final String container) {
                return TaskLaunch.this.reads(container);
            }

            /** {@inheritDoc} */
            @Override
            public org.fuin.porelo.wire.@Nullable TaskProfile keptProfile(final String container) {
                return TaskLaunch.this.keptProfile(container);
            }
        };
    }

    /** What bringing a task back asks of this launch. */
    private BringBackPorts bringBackPorts() {
        return new BringBackPorts() {
            /** {@inheritDoc} */
            @Override
            public void bringsUp() {
                broughtUp = true;
            }

            /** {@inheritDoc} */
            @Override
            public java.util.function.Supplier<InstalledAgents> installedAgents() {
                return installedAgents;
            }

            /** {@inheritDoc} */
            @Override
            public StartSteps steps() {
                return steps;
            }

            /** {@inheritDoc} */
            @Override
            public boolean certifiedAhead() {
                return options.certifiedAhead() != null;
            }

            /** {@inheritDoc} */
            @Override
            public @Nullable CheckedTask again() {
                return options.again();
            }

            /** {@inheritDoc} */
            @Override
            public void credentialRefusal(final @Nullable CredentialRefusal refusal) {
                credentialRefusal = refusal;
            }

            /** {@inheritDoc} */
            @Override
            public void hostDirectoryRefused(final HostDirectoryRefused refusal) {
                hostDirectoryRefused = refusal;
            }

            /** {@inheritDoc} */
            @Override
            public LaunchRequest adopt(final Project project, final StartNotices notices) {
                TaskLaunch.this.adopt(project, notices);
                return request;
            }

            /** {@inheritDoc} */
            @Override
            public String startContainer(final Project project) {
                final String name = TaskLaunch.this.startContainer(project);
                namedContainer = name;
                namedFor = namedFor(project);
                return name;
            }

            /** {@inheritDoc} */
            @Override
            public @Nullable String opening() {
                return TaskLaunch.this.opening();
            }

            /** {@inheritDoc} */
            @Override
            public boolean continuesFromInbox(final String container) {
                return TaskLaunch.this.continuesFromInbox(container);
            }

            /** {@inheritDoc} */
            @Override
            public boolean runsUnattended() {
                return TaskLaunch.this.runsUnattended();
            }

            /** {@inheritDoc} */
            @Override
            public @Nullable String held(final boolean unattended) {
                return TaskLaunch.this.held(unattended);
            }

            /** {@inheritDoc} */
            @Override
            public void reserveTask(
                    final Project project, final String container, final PrintWriter err)
                    throws java.io.IOException {
                TaskLaunch.this.reserveTask(project, container, err);
            }

            /** {@inheritDoc} */
            @Override
            public void startingBranch(final @Nullable TaskBase base) {
                startingBranch = base;
            }

            /** {@inheritDoc} */
            @Override
            public @Nullable String broughtBackAt(final String project, final String container)
                    throws java.io.IOException {
                return TaskLaunch.this.broughtBackAt(project, container);
            }

            /** {@inheritDoc} */
            @Override
            public void placeMoved(final String container) throws java.io.IOException {
                final RunPlace moved = movedTo;
                movedTo = null;
                if (moved != null) {
                    moved.writeTo(context.paths().tasks().containerState(container));
                }
            }

            /** {@inheritDoc} */
            @Override
            public @Nullable PartsRefused partsRefused() {
                return partsRefused;
            }

            /** {@inheritDoc} */
            @Override
            public org.fuin.porelo.wire.@Nullable TaskProfile keptProfile(final String container) {
                return TaskLaunch.this.keptProfile(container);
            }

            /** {@inheritDoc} */
            @Override
            public @Nullable StartRefusal credentialsRefused(
                    final Project project,
                    final org.fuin.porelo.core.project.@Nullable Repository worked,
                    final org.fuin.porelo.wire.@Nullable TaskProfile profile,
                    final String container,
                    final LaunchReporter reporter) {
                final Project effective =
                        worked == null
                                ? project
                                : credentialProject(project, request.projectFile(), worked);
                if (profile != null) {
                    final org.fuin.porelo.wire.TaskMode mode =
                            StartCredentialRefusals.refusesWithoutCredential(request.mode())
                                    ? request.mode()
                                    : profile.mode();
                    return refusesRecordedCredentials(profile, container, effective, mode, reporter)
                            ? credentialReason()
                            : null;
                }
                return refusesOtherCredentials(effective, request.mode(), reporter.notices())
                        ? credentialReason()
                        : null;
            }

            /** {@inheritDoc} */
            @Override
            public @Nullable StartRefusal servingCredentialRefused(
                    final org.fuin.porelo.wire.TaskProfile profile,
                    final String container,
                    final LaunchReporter reporter) {
                return taken(
                                credentialChecks.refusesServingCredential(
                                        profile, container, reporter))
                        ? credentialReason()
                        : null;
            }

            /** {@inheritDoc} */
            @Override
            public boolean hooksReady(final StartNotices notices) {
                return TaskLaunch.this.hooksReady(notices);
            }

            /** {@inheritDoc} */
            @Override
            public void settingsMovedOn(
                    final Path projectFile,
                    final String project,
                    final org.fuin.porelo.core.project.Repository repository,
                    final StartNotices notices) {
                TaskLaunch.this.settingsMovedOn(projectFile, project, repository, notices);
            }

            /** {@inheritDoc} */
            @Override
            public void informed(final Project project, final String container)
                    throws java.io.IOException {
                TaskLaunch.this.informed(project, container, false);
            }

            /** {@inheritDoc} */
            @Override
            public void beginRun(final String container, final RunPlace place) {
                options.runStarts().begin(container, place);
            }

            /** {@inheritDoc} */
            @Override
            public @Nullable String unwatched() {
                return options.runStarts().unwatched();
            }

            /** {@inheritDoc} */
            @Override
            public @Nullable String atPinnedHead(final String container, final RunPlace place) {
                return TaskLaunch.this.atPinnedHead(
                        TaskRunner.of(context), container, place, java.util.Map.of());
            }

            /** {@inheritDoc} */
            @Override
            public PrintWriter reporting(final PrintWriter err) {
                return TaskLaunch.this.reporting(err);
            }

            /** {@inheritDoc} */
            @Override
            public void nameTaken(final TaskReservations.ContainerNameTaken taken) {
                nameTaken = taken;
            }

            /** {@inheritDoc} */
            @Override
            public StartRefusal reservationVaultRefusal() {
                return reservationVaultRefusal;
            }

            /** {@inheritDoc} */
            @Override
            public void releaseReservation() {
                TaskLaunch.this.releaseReservation();
            }
        };
    }

    private org.fuin.porelo.wire.@Nullable TaskProfile keptProfile(String container) {
        final org.fuin.porelo.wire.TaskProfile profile =
                org.fuin.porelo.wire.TaskProfile.readFrom(
                        context.paths().tasks().containerState(container));
        // After a reboot, before the resume puts the runtime directory's records back.
        return profile != null
                ? profile
                : org.fuin.porelo.wire.TaskProfile.readFrom(
                        context.paths().tasks().taskRecord(container));
    }

    static @Nullable String ofAnotherProject(
            org.fuin.porelo.runtime.ContainerSummary found, String project) {
        return TaskInventory.ofAnotherProject(found, project);
    }

    /**
     * What a start returns when the person took another way to start: {@link #retry()} says which.
     */
    static final int RETRY = -2;

    /**
     * Returns the line that says the task's name is not the first choice.
     *
     * @return The line, or {@code null}.
     */
    public @Nullable String nameNote() {
        return options.nameNote();
    }

    /**
     * Returns the way the person took instead of a refusal, for the caller to start again with.
     *
     * @return {@code "shell"}, {@code "name:<name>"}, or {@code null}.
     */
    @Nullable String retry() {
        return retry;
    }

    /**
     * Asks whether to start under the next free name, where earlier work of this name waits at the
     * gate.
     *
     * @param earlier The refusal.
     * @param free The next free name, or {@code null} when none was found.
     * @param offer Who is asked.
     * @return {@code "name:<free>"} on a yes, or {@code null}.
     */
    static @Nullable String nameInstead(
            final String earlier, final @Nullable String free, final Offer offer) {
        return free != null
                        && offer != Offer.NOBODY
                        && offer.confirm(earlier, "Start it as '" + free + "' instead?", "", false)
                ? "name:" + free
                : null;
    }

    /**
     * Asks whether to start a shell in the task instead of an agent that cannot work.
     *
     * @param missing What is missing.
     * @param offer Who is asked.
     * @return {@code "shell"} on a yes, or {@code null}.
     */
    static @Nullable String shellInstead(final String missing, final Offer offer) {
        return offer != Offer.NOBODY
                        && offer.confirm(missing, "Start a shell in the task instead?", "", false)
                ? "shell"
                : null;
    }

    /**
     * Whether this start goes on without a certificate: the host holds {@code start-uncertified},
     * the warning was said, and the person or {@code --yes} said yes. Asked once per start.
     */
    /**
     * Whether this start goes on without a certificate, saying the warning as a notice; the
     * question after it is asked of the person by the command, as before.
     */
    private boolean startsUncertified(final StartNotices notices) {
        if (uncertified == null) {
            final Offer.Asker asker = options.uncertifiedAsker();
            boolean going = false;
            if (asker != null && host.switches().contains(HostPerson.START_UNCERTIFIED)) {
                warn(
                        notices,
                        StartLines.PREFIX
                                + "this host is in test mode, so the task starts WITHOUT a"
                                + " certificate: what it passes on is vouched for by nobody");
                if (options.uncertifiedYes()) {
                    going = true;
                } else {
                    final String answer = asker.ask("Start the task without the check? y/N");
                    final String given =
                            answer == null ? "" : answer.strip().toLowerCase(java.util.Locale.ROOT);
                    going = given.equals("y") || given.equals("yes");
                }
            }
            uncertified = going;
        }
        return uncertified;
    }

    /** A task's name as a reader gives it: one ref component, no pattern. */
    private static final java.util.regex.Pattern READABLE =
            java.util.regex.Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]*");

    /**
     * Returns the first name a reader may not give, or {@code null} when every one is a task's.
     *
     * @param tasks The names.
     * @return The first that is no task's name, or {@code null}.
     */
    public static @Nullable String unreadable(final java.util.List<String> tasks) {
        for (final String task : tasks) {
            if (task == null || !READABLE.matcher(task).matches()) {
                return String.valueOf(task);
            }
        }
        return null;
    }

    /** The most characters a caller's key may have. */
    public static final int CALLER_KEY_MOST = 200;

    /**
     * Says why a caller's key cannot be kept, or {@code null} when it can.
     *
     * <p>The key is the caller's own and opaque to Porelo, so nothing else of it is judged: only
     * what a listing could not give back as it was given.
     *
     * @param key The key, as given.
     * @return The reason, or {@code null}.
     */
    public static @Nullable String callerKeyRefusal(final String key) {
        if (key.codePointCount(0, key.length()) > CALLER_KEY_MOST) {
            return "is longer than " + CALLER_KEY_MOST + " characters";
        }
        if (key.codePoints().anyMatch(Character::isISOControl)) {
            return "holds a control character";
        }
        return null;
    }

    /**
     * A start's purpose found no certified key left in the project's stock; the start waits for the
     * person to certify more.
     */
    public static final class NoCertifiedKey extends RuntimeException {
        private static final long serialVersionUID = 1L;

        /** The project whose stock is empty. */
        public final String project;

        /** The purpose the start asked for. */
        public final String purpose;

        /**
         * The refusal.
         *
         * @param project The project.
         * @param purpose The purpose.
         */
        public NoCertifiedKey(final String project, final String purpose) {
            super(
                    "project "
                            + project
                            + "'s stock holds no certified key for this purpose; certify more"
                            + " (porelo task certify --stock) and start again");
            this.project = project;
            this.purpose = purpose;
        }
    }

    /**
     * A start's purpose found keys left in the project's stock, and none released for the
     * repository the start is settled on, or for reading the whole project; the start waits for the
     * person to certify keys for it.
     */
    public static final class NotReleased extends RuntimeException {
        private static final long serialVersionUID = 1L;

        /** The project whose stock was drawn from. */
        public final String project;

        /** The purpose the start asked for. */
        public final String purpose;

        /**
         * The repository the start is settled on, or {@code null} for reading the whole project.
         */
        public final @Nullable String repository;

        /**
         * The refusal.
         *
         * @param project The project.
         * @param purpose The purpose.
         * @param repository The repository, or {@code null} for reading the whole project.
         */
        public NotReleased(
                final String project, final String purpose, final @Nullable String repository) {
            super(sentence(purpose, repository));
            this.project = project;
            this.purpose = purpose;
            this.repository = repository;
        }

        /** The sentence a person reads, its purpose and repository made printable where made. */
        private static String sentence(final String purpose, final @Nullable String repository) {
            final String quoted = "\"" + Printable.text(purpose) + "\"";
            if (repository == null) {
                return "Reading the whole project is not released for " + quoted + ".";
            }
            return Printable.text(repository)
                    + " is not released for "
                    + quoted
                    + ": the keys left are for other repositories. Certify keys for it first.";
        }
    }

    /**
     * Says why a start cannot draw its key from a stock, or {@code null} when it can.
     *
     * @param purpose The purpose, as given.
     * @param callerKey The caller's key, or {@code null} or {@code ""} for none.
     * @param taskNamed Whether the start names its task.
     * @return The reason, or {@code null}.
     */
    public static @Nullable String certifiedAheadRefusal(
            final String purpose, final @Nullable String callerKey, final boolean taskNamed) {
        final String refused = KeyStock.purposeRefusal(purpose);
        if (refused != null) {
            return "the purpose " + refused;
        }
        if (callerKey == null || callerKey.isEmpty()) {
            return "a start that draws its key from a stock needs a caller key";
        }
        if (taskNamed) {
            return "a start that draws its key from a stock takes no task name: the key names the"
                    + " task";
        }
        return null;
    }

    /**
     * The refusal of a start whose stock had no certified key of its purpose left.
     *
     * @return The project and purpose, or {@code null} when the start was not refused for it.
     */
    public @Nullable NoCertifiedKey noCertifiedKey() {
        return noCertifiedKey;
    }

    /**
     * The refusal of a start whose stock had keys left, none released for what it needs.
     *
     * @return The project, purpose and repository, or {@code null} when the start was not refused
     *     for it.
     */
    public @Nullable NotReleased notReleased() {
        return notReleased;
    }

    /**
     * Why a start that brings a task back was refused for its parts.
     *
     * @param rule The rule of Porelo's own the recorded parts break with this start, or {@code
     *     null} when the start names other parts or another place than the task recorded, the
     *     contract's {@code RightsChanged}.
     */
    public record PartsRefused(org.fuin.porelo.gate.review.TaskParts.@Nullable Broken rule) {}

    /**
     * Returns why the start that brought a task back was refused for its parts, so a caller answers
     * it as the contract's error.
     *
     * @return The refusal, or {@code null} when it was not refused for them.
     */
    public @Nullable PartsRefused partsRefused() {
        return partsRefused;
    }

    /**
     * Starts a task's run at its place once the task is made or brought back and before its agent
     * runs: the review's, which this area does not know.
     */
    @FunctionalInterface
    public interface RunStarts {

        /** Starts nothing: a launch made without the review's parts. */
        RunStarts NONE = (container, place) -> {};

        /**
         * Starts the run; a place where no run begins ({@link RunPlace#beginsRun()}) starts
         * nothing.
         *
         * @param container The task's container.
         * @param place Its role and place.
         * @throws RuntimeException When the run cannot start, in the words the caller answers with;
         *     the start is refused then.
         */
        void begin(String container, RunPlace place);

        /**
         * Says why nothing would end a task that ends by itself once nothing of it is held.
         *
         * @return The refusal, in the words the caller answers with, or {@code null} when the
         *     daemon that ends it answers, or is this process.
         */
        default @Nullable String unwatched() {
            return null;
        }

        /** A run that could not begin, said in the start's words; the start is refused. */
        final class Refused extends RuntimeException {

            private static final long serialVersionUID = 1L;

            /**
             * Constructor.
             *
             * @param said Why, for a person.
             * @param cause What refused it, or null.
             */
            public Refused(final String said, final @Nullable Throwable cause) {
                super(said, cause);
            }
        }
    }

    private TaskCertification.@org.jspecify.annotations.Nullable Certifier remoteCertifier(
            final String project, final boolean onAHost, final java.util.List<String> certifiers) {
        if (options.certifyIn() != null) {
            return new StdinCertifier(
                    options.certifyIn(),
                    java.util.Objects.requireNonNull(options.certifyOut()),
                    certifiers);
        }
        return options.certificateWaits() == null || !TaskCertifying.asksThePerson(project, onAHost)
                ? null
                : options.certificateWaits()
                        .certifier(
                                java.util.Objects.requireNonNull(options.certificateAsker()),
                                certifiers);
    }

    /**
     * Shows what a host this machine never met offers as notices, and records its key when a person
     * says it is the one its owner publishes; the question is asked of the person by the command,
     * as before.
     *
     * @param host The host.
     * @param notices Where what it offers and a refusal go.
     * @return Whether the host is known now, and why no key of it was read.
     */
    HostCheck.Trusted trustUnmet(final String host, final StartNotices notices) {
        if (options.offer() == Offer.NOBODY) {
            return new HostCheck.Trusted(false, null);
        }
        final HostKeys.Scan scan = HostKeys.scan(context, host);
        final java.util.List<HostKeys.Offered> offered = scan.offered();
        if (offered.isEmpty()) {
            return new HostCheck.Trusted(false, scan.unread());
        }
        final java.util.concurrent.atomic.AtomicReference<HostKeys.@Nullable Confirmed> confirmed =
                new java.util.concurrent.atomic.AtomicReference<>();
        final HostKeys.Offered key =
                offered.stream()
                        .filter(one -> one.type().equals("ssh-ed25519"))
                        .findFirst()
                        .orElse(offered.get(0));
        warn(
                notices,
                java.util.stream.Stream.concat(
                                java.util.stream.Stream.of(StartLines.PREFIX + host + " offers:"),
                                offered.stream()
                                        .map(
                                                one ->
                                                        String.format(
                                                                "    %-20s %s",
                                                                one.type(), one.fingerprint())))
                        .toArray(String[]::new));
        final NoticeWriter err = NoticeWriter.of(notices, Notice.Stream.ERR);
        final boolean known =
                options.offer()
                        .resolve(
                                new Offer.Remedy(
                                        "this machine has never met " + host,
                                        "Trust its "
                                                + key.type()
                                                + " key "
                                                + key.fingerprint()
                                                + ", as its owner publishes it?",
                                        "porelo credentials trust-host " + host,
                                        "",
                                        true,
                                        () -> {
                                            try {
                                                final HostKeys.Confirmed answer =
                                                        HostKeys.trust(
                                                                context,
                                                                context.paths().xdg(),
                                                                host,
                                                                key.fingerprint());
                                                confirmed.set(answer);
                                                return answer.recorded() != null;
                                            } catch (final java.io.IOException ex) {
                                                warn(
                                                        notices,
                                                        StartLines.PREFIX
                                                                + "the key could not be recorded: "
                                                                + ex.getMessage());
                                                return false;
                                            }
                                        },
                                        () -> HostKeys.known(context.paths().xdg(), host)),
                                err);
        final HostKeys.Confirmed answer = confirmed.get();
        return new HostCheck.Trusted(known, known || answer == null ? null : answer.unread());
    }

    /**
     * Returns why the upstream could not be read, when that is what refused this start.
     *
     * @return The answer, or {@code null} when the start was not refused for it.
     */
    public UpstreamProbe.@Nullable Answer unreadableUpstream() {
        return unreadableUpstream;
    }

    /** How long the upstream's silent host was waited for, or {@code null} when it answered. */
    private java.time.@Nullable Duration silentFor;

    /**
     * Reads the upstream of the repository this start is for, as the gate will.
     *
     * @param project The project.
     * @return What is in the way, or {@code null} when nothing is.
     */
    UpstreamProbe.@Nullable Finding upstreamFinding(final Project project) {
        final String upstream = request.upstream();
        if (project.securityClass() == org.fuin.porelo.core.project.SecurityClass.OFFLINE
                && upstream != null) {
            // Refused as itself when the workspace is opened: an offline project takes no
            // --upstream.
            return null;
        }
        try {
            final UpstreamProbe.Finding found =
                    UpstreamProbe.forStart(
                            context,
                            project,
                            GateSupport.repository(project, request.repository()),
                            upstream);
            silentFor = found == null ? null : found.silentFor();
            return found;
        } catch (final RuntimeException ex) {
            // A repository that is not there is refused as itself, by the check before this one.
            return null;
        }
    }

    /**
     * Offers to store a key for an upstream that refused this machine with nothing stored for it,
     * and reads it again.
     *
     * <p>Only where nothing is stored: with a key declared and refused, which key the forge expects
     * is the forge's to know, so nothing is offered that could only be a guess. Never taken by
     * {@code --yes}: there is no harmless default for a path.
     *
     * @param finding What the first read found.
     * @param project The project.
     * @param err Where it is asked and said.
     * @return What a second read found, or the first finding when nothing was stored.
     */
    public UpstreamProbe.@Nullable Finding storeRefusedKey(
            final UpstreamProbe.Finding finding, final Project project, final PrintWriter err) {
        final String url =
                request.upstream() != null && !request.upstream().isBlank()
                        ? request.upstream()
                        : GateSupport.repository(project, request.repository()).upstream();
        if (options.offer() == Offer.NOBODY
                || url == null
                || finding.answer().cause() != UpstreamProbe.Cause.KEY_REFUSED
                || GitCredentialNames.kindOf(url) != GitCredentialNames.Kind.KEY) {
            return finding;
        }
        final CredentialReadiness.Check check = CredentialCheck.git(context, url);
        if (check.outcome() == CredentialReadiness.Outcome.READY
                || check.outcome() == CredentialReadiness.Outcome.VAULT_LOCKED
                || (check.credential() != null
                        && check.credential().source()
                                != org.fuin.porelo.core.credential.Credential.Source.VAULT)) {
            return finding;
        }
        final org.fuin.porelo.core.credential.Credential record = check.credential();
        if (record == null) {
            // Nothing is declared yet, so there is no id, instance or holder to run a declaration
            // with; the finding already tells what to type.
            return finding;
        }
        final String entry = record.id();
        final String path =
                options.offer()
                        .text(
                                finding.answer().detail(),
                                "Path of a private key to store as '"
                                        + entry
                                        + "' for it ('porelo credentials keys' lists this account's):",
                                CredentialWords.storeCommandFor(record, "<the private key file>"));
        if (path == null) {
            return finding;
        }
        // The command's own code, on this terminal: it asks for the vault's passphrase where it has
        // to.
        final java.util.List<String> declare =
                new java.util.ArrayList<>(CredentialWords.storeArgumentsFor(record, path));
        declare.set(0, PoreloBinary.path());
        context.exec().applyAsInt(declare);
        return upstreamFinding(project);
    }

    /**
     * Returns the text an attended task's agent takes as its session's first turn: the prompt of a
     * start whose mode is {@code AGENT}, which runs nothing at the start.
     *
     * @return The text, or {@code null} for any other start.
     */
    public @Nullable String opening() {
        return request.mode() == org.fuin.porelo.wire.TaskMode.AGENT ? request.prompt() : null;
    }

    /**
     * Says, for an attended start given a prompt, that its agent cannot take the prompt as its
     * session's first turn. A usage error, refused before any credential is asked for.
     *
     * @param agent The selected agent, or {@code null} for none.
     * @param err Where the refusal is said.
     * @return Whether the start is refused.
     */
    private boolean refusesOpening(
            final @Nullable InstalledAgent agent, final StartNotices notices) {
        final String opening = opening();
        if (opening == null || agent == null) {
            return false;
        }
        try {
            agent.definition().attendedCommand(null, opening);
            return false;
        } catch (final org.fuin.porelo.agent.api.AgentException ex) {
            warn(notices, StartLines.PREFIX + ex.getMessage());
            return true;
        }
    }

    /** The refusal shared by terminal, daemon and child starts. */
    public TaskReservations.@Nullable ContainerNameTaken containerNameTaken() {
        return nameTaken;
    }

    /**
     * The task's name as {@code task status --json} says it, or {@code null} until the project is
     * read. Kept for what it was worked out from: that asks podman, which every line of the step
     * log would pay for, and which a start called off can no longer ask. A start on a key certified
     * ahead takes that key's name, so another task is worked out anew.
     */
    private @Nullable String taskNamed() {
        final Project project = underway.projectRead();
        if (project == null) {
            return null;
        }
        final NamedFor now = namedFor(project);
        if (!now.equals(namedFor)) {
            namedContainer = startContainer(project);
            namedFor = now;
        }
        return namedContainer;
    }

    /** The task's name where it was worked out already, or {@code null}. */
    private @Nullable String alreadyNamed(final Project project) {
        return namedFor(project).equals(namedFor) ? namedContainer : null;
    }

    private NamedFor namedFor(final Project project) {
        return new NamedFor(project.name(), request.task(), request.shortName());
    }

    /** What a task's container name is worked out from. */
    private record NamedFor(String project, String task, @Nullable String shortName) {}

    private String startContainer(Project project) {
        final TaskIdentities.Result result =
                new TaskIdentities(context).lookup(request.task(), project.name());
        if (result instanceof TaskIdentities.Found found) {
            return found.identity().container();
        }
        try {
            return TaskRunner.of(context)
                    .containerName(project, request.task(), request.shortName());
        } catch (IllegalArgumentException unnamed) {
            // A name no task can have is refused by the start in its own words, before anything
            // is made; until then the name it would have had is only looked at.
            if (new TaskIdentities(context)
                    .newTaskRefusal(project.name(), request.task())
                    .isPresent()) {
                return org.fuin.porelo.core.project.ContainerName.of(project, request.task());
            }
            throw unnamed;
        }
    }

    /**
     * What a shut vault refuses this start as: needed by its messages or its shell, else locked.
     */
    private StartRefusal vaultRefusal(final Project project) {
        return request.conversation() != null
                        || request.mode() == org.fuin.porelo.wire.TaskMode.SHELL
                ? StartRefusal.VAULT_NEEDED
                : StartRefusal.VAULT_LOCKED;
    }

    private void reserveTask(Project project, String container, PrintWriter err)
            throws java.io.IOException {
        reservationVaultRefusal = vaultRefusal(project);
        context.openIfShut(
                context.vault().exists() && context.recordedId(container) == null, true, err);
        enrolling = false;
        forgotten = false;
        stopped = false;
        reservedContainer = container;
        reservedProject = project.name();
        reservation =
                new TaskReservations(context)
                        .start(project.name(), request.task(), container, steps.startId());
        reservedBy = reservation.served();
    }

    /**
     * Claims the caller's key for the task this start makes, before anything is made: a key that a
     * task of the project has or had refuses the start.
     */
    private void claimCallerKey(final Project project, final String container)
            throws java.io.IOException {
        final String key = options.callerKey();
        callerKeyMade = false;
        if (key == null) {
            return;
        }
        callerKeyClaim = new CallerKeyClaims(context).claim(project.name(), key, container);
    }

    /**
     * Claims the caller's key and, for a start that draws from a stock, draws the key: the oldest
     * certified key of exactly the purpose whose release covers the start names the task and leaves
     * the stock. The claim is made first, so a start refused for its caller's key draws nothing.
     *
     * <p>A start that reads every repository needs a key released for the whole project; every
     * other start a key released for the repository it is settled on. Keys left and none released
     * for it refuses the start {@link NotReleased}; a key's name held by state no task owns refuses
     * it for that name, as any start is; none left, or only ones other starts took, {@link
     * NoCertifiedKey}. Each is thrown before a name is reserved, with the caller's key free.
     *
     * <p>A start that draws reserves the key's task name before the draw: the draw keeps the key in
     * the vault under the task's name, which a reservation made after it would read as another
     * task's.
     *
     * @return Whether the task's name is reserved already, by the draw.
     */
    private boolean claimCallerKeyAndDraw(
            final Project project,
            final org.fuin.porelo.core.project.Repository repository,
            final PrintWriter err)
            throws java.io.IOException {
        final String purpose = options.certifiedAhead();
        drawn = null;
        drawnSpent = false;
        if (purpose == null) {
            claimCallerKey(project, startContainer(project));
            return false;
        }
        final String refused =
                certifiedAheadRefusal(purpose, options.callerKey(), request.named() != null);
        if (refused != null) {
            throw new StockUse(refused);
        }
        final KeyStock stock = KeyStock.of(context);
        // The refusal a shut vault gets is this start's own, known before the vault is asked.
        reservationVaultRefusal = vaultRefusal(project);
        // Only the vault holds a key's private half, and a start draws from a stock with one shut
        // no more than any other start that needs it.
        context.openIfShut(true, true, err);
        final KeyStock.Need need =
                request.allRepositories()
                        ? KeyStock.Need.WHOLE_PROJECT
                        : KeyStock.Need.of(repository.name());
        // The request as asked: a refusal names no key's task name it only looked at.
        final LaunchRequest asked = request;
        final java.util.Set<String> tried = new java.util.HashSet<>();
        // The first name held by state no task owns, as opposed to another start's reservation.
        TaskReservations.@Nullable ContainerNameTaken ownerless = null;
        while (true) {
            final java.util.List<KeyStock.Left> left = stock.left(project.name(), purpose);
            final java.util.Optional<KeyStock.Left> oldest =
                    left.stream()
                            .filter(each -> !tried.contains(each.name()))
                            .filter(each -> each.cover().covers(need))
                            .findFirst();
            if (oldest.isEmpty()) {
                request = asked;
                if (tried.isEmpty()
                        && left.stream()
                                .anyMatch(
                                        each -> each.cover() instanceof KeyStock.Cover.Released)) {
                    throw new NotReleased(project.name(), purpose, need.repository());
                }
                break;
            }
            final String name = oldest.get().name();
            tried.add(name);
            if (new TaskIdentities(context).lookup(name, project.name())
                    instanceof TaskIdentities.Found) {
                // A task carries that name already: a key named so would take that task's place.
                continue;
            }
            request = request.withTask(name);
            claimCallerKey(project, startContainer(project));
            try {
                reserveTask(project, startContainer(project), err);
            } catch (final TaskReservations.ContainerNameTaken held) {
                // Another start, or what is left of one, holds the name: its key stays for a
                // later start, and the next oldest is looked at.
                releaseCallerKey();
                if (held.ownerTask == null && ownerless == null) {
                    ownerless = held;
                }
                continue;
            }
            try {
                final java.util.Optional<KeyStock.Drawn> drawn =
                        stock.draw(project.name(), purpose, name, startContainer(project), need);
                if (drawn.isPresent()) {
                    this.drawn = drawn.get();
                    steps.named(name);
                    drawnProject = project.name();
                    drawnContainer = startContainer(project);
                    drawnNeed = need;
                    return true;
                }
            } catch (final KeyStock.VaultLocked locked) {
                releaseLease();
                releaseCallerKey();
                throw new org.fuin.porelo.vault.VaultException(
                        String.valueOf(locked.getMessage()), locked);
            }
            // That key cannot be used, or another start took it between the listing and the
            // draw: the name and the claim are freed and the next oldest is looked at.
            releaseLease();
            releaseCallerKey();
        }
        if (ownerless != null) {
            // State no task owns held a key's name: certifying more keys would not help, and the
            // refusal names what to clear instead.
            request = asked;
            throw ownerless;
        }
        throw new NoCertifiedKey(project.name(), purpose);
    }

    /** A start that asked to draw from a stock and gave what cannot. */
    private static final class StockUse extends RuntimeException {
        private static final long serialVersionUID = 1L;

        StockUse(final String message) {
            super(message);
        }
    }

    /**
     * Puts the key this start drew back into its stock when the container was not begun, so that a
     * start refused before it spent nothing. Best effort: a key that cannot be put back is lost to
     * the stock, and the refusal is still the start's answer.
     */
    /**
     * Takes the key this start drew as its certificate. One the checks refuse - a signer that is no
     * certifier any more, a key past its end - is dropped for good, not given back to be drawn
     * again.
     */
    private TaskCertification.Issued takenFromStock(
            final Project project, final KeyStock.Drawn drawn) {
        try {
            return KeyStock.fromStock(
                    drawn,
                    System.getProperty("user.name", ""),
                    project.name(),
                    java.util.Objects.requireNonNull(
                            options.certifiedAhead(), "a drawn key has the start's purpose"),
                    drawnNeed,
                    TaskCertifying.certifiers(context, project),
                    TaskCertification.validity(context),
                    java.time.Clock.systemUTC());
        } catch (TaskCertification.Refused refused) {
            this.drawn = null;
            KeyStock.of(context).discard(drawnProject, drawn, drawnContainer);
            throw refused;
        }
    }

    private void spendDrawn() {
        final KeyStock.Drawn drawn = this.drawn;
        if (drawn == null) {
            return;
        }
        // From here the container may exist, and the key is the task's: the stock keeps no copy.
        drawnSpent = true;
        this.drawn = null;
        KeyStock.of(context).spent(drawnProject, drawn);
    }

    private void giveBackDrawn() {
        final KeyStock.Drawn drawn = this.drawn;
        final String purpose = options.certifiedAhead();
        if (drawn == null || purpose == null || drawnSpent) {
            return;
        }
        this.drawn = null;
        try {
            KeyStock.of(context).giveBack(drawnProject, purpose, drawn, drawnContainer);
        } catch (RuntimeException ex) {
            // The stock keeps no copy of it: the person certifies another, which the refusal says.
        }
    }

    /**
     * Gives the claim of the caller's key back when this start made no task, as the name's claim is
     * withdrawn.
     */
    private void releaseCallerKey() {
        final CallerKeyClaims.Held held = callerKeyClaim;
        if (held == null || callerKeyMade && !forgotten) {
            return;
        }
        callerKeyClaim = null;
        try {
            held.free();
        } catch (java.io.IOException | RuntimeException ex) {
            // Best effort: a claim whose holder is gone is taken over by the next start.
        }
    }

    /**
     * The refusal of a start whose caller's key a task of the project has or had.
     *
     * @return The task that holds the key, or {@code null} when the start was not refused for it.
     */
    public CallerKeyClaims.@Nullable Used callerKeyUsed() {
        return callerKeyUsed;
    }

    private void releaseReservation() {
        try {
            releaseLease();
        } finally {
            // Only now: a key in the stock never names a task another start still holds, and the
            // name's reservation is gone before another start can draw the key.
            giveBackDrawn();
            releaseCallerKey();
        }
    }

    /**
     * Lets no stop of the task interrupt this start any more: before it cleans up, which an
     * interrupt would cut short, and before it hands its task over.
     *
     * @return Whether a stop called this start off.
     */
    private boolean settledByStop() {
        final TaskReservations.Lease held = reservation;
        if (held != null && held.settle()) {
            stopped = true;
        }
        if (steps.settle()) {
            stopped = true;
        }
        return stopped;
    }

    /** Ends a start here that a stop of its task called off, where no wait heard the interrupt. */
    private void endIfStopped() {
        final TaskReservations.Lease held = reservation;
        if (held != null && held.calledOff() || steps.calledOff()) {
            throw new CalledOff(null);
        }
    }

    /** Takes no stop from here on, and ends the start when one called it off before. */
    private void settleStart() {
        if (settledByStop()) {
            throw new CalledOff(null);
        }
    }

    /** How a start ends that a stop of its task called off. */
    private StartResult.Failed stoppedWhileStarting() {
        steps.stopped();
        return new StartResult.Failed(
                steps.calledOff() ? StartRefusal.START_STOPPED : StartRefusal.START_FAILED,
                java.util.List.of(request.task() + " was stopped while it was being started"));
    }

    private void releaseLease() {
        // Between a bring-back and a launch the start can still be called off, never while it lets
        // go of its name.
        steps.uninterrupted(this::releaseLeaseSettled);
    }

    private void releaseLeaseSettled() {
        settledByStop();
        final TaskReservations.Lease held = reservation;
        reservation = null;
        if (held != null) {
            try {
                if (!enrolling || forgotten) {
                    // Refused before it made anything, or with all it made taken back: its claim
                    // would only hold the project, the vault clear and the lockout.
                    // Best effort: a claim that cannot be ended stays unfinished, and the refusal
                    // is still the start's answer.
                    try {
                        held.withdraw();
                    } catch (java.io.IOException | RuntimeException ex) {
                        // Left as an unfinished start, which 'porelo task remove' ends.
                    }
                }
                held.close();
            } catch (java.io.IOException ex) {
                throw new java.io.UncheckedIOException(ex);
            }
        }
    }

    /**
     * Starts a task and reports every entered stage to its listener.
     *
     * @param notices Where what the start says goes, as it says it, and how it ended.
     * @param after The action once running.
     * @return How it ended.
     */
    public StartResult launch(StartNotices notices, AfterStart after) {
        // What this start asks a person names its task in the step log.
        try (PersonWait.Within _ = PersonWait.start(this::taskNamed)) {
            return launched(notices, after);
        }
    }

    private StartResult launched(final StartNotices notices, final AfterStart after) {
        undo = new LaunchUndo();
        stopped = false;
        credentialRefusal = null;
        callerKeyUsed = null;
        noCertifiedKey = null;
        notReleased = null;
        checkoutMade = null;
        checkoutRefused = null;
        hostDirectoryRefused = null;
        taskMade = false;
        namedFor = null;
        steps.reopen();
        steps.logged(this::taskNamed);
        progress = judged();
        if (request.checkout() == null) {
            steps.started(StartStep.Step.SOURCE);
        }
        final StartNotices fed = new StepsFed(notices, steps);
        final NoticeWriter out = NoticeWriter.of(fed, Notice.Stream.OUT);
        final NoticeWriter err = NoticeWriter.of(fed, Notice.Stream.ERR);
        try {
            final LaunchReporter reporter = new LaunchReporter(fed, out, err);
            final StartResult result = launchUnlessStopped(reporter, after);
            // A start that failed once it made something said its end before its clean-up.
            if (!reporter.endSaid()) {
                fed.ended(result);
            }
            if (result.exitCode() == RETRY) {
                // Nothing failed: the start begins again.
                steps.canceled();
            }
            failedFor(result);
            steps.finish(result.exitCode());
            if (result.exitCode() == 0) {
                // A preview, which makes no task; every other start said so when its task was up.
                steps.taskUp();
            }
            return result;
        } catch (TaskReservations.ContainerNameTaken ex) {
            nameTaken = ex;
            return ended(
                    notices,
                    new StartResult.Refused(
                            StartRefusal.NAME_TAKEN,
                            java.util.List.of(String.valueOf(ex.getMessage())),
                            false));
        } catch (final CallerKeyClaims.Used ex) {
            callerKeyUsed = ex;
            return ended(
                    notices,
                    new StartResult.Refused(
                            StartRefusal.CALLER_KEY_USED,
                            java.util.List.of(String.valueOf(ex.getMessage())),
                            false));
        } catch (final NoCertifiedKey ex) {
            noCertifiedKey = ex;
            return ended(
                    notices,
                    new StartResult.Refused(
                            StartRefusal.NO_CERTIFIED_KEY,
                            java.util.List.of(String.valueOf(ex.getMessage())),
                            false));
        } catch (final NotReleased ex) {
            notReleased = ex;
            return ended(
                    notices,
                    new StartResult.Refused(
                            StartRefusal.NOT_RELEASED,
                            java.util.List.of(String.valueOf(ex.getMessage())),
                            false));
        } catch (final StockUse ex) {
            return ended(
                    notices,
                    new StartResult.Refused(
                            StartRefusal.WRONG_USE,
                            java.util.List.of(String.valueOf(ex.getMessage())),
                            true));
        } catch (final TaskReservations.LeftoverNotDeleted ex) {
            final StartResult.Failed failed =
                    new StartResult.Failed(
                            StartRefusal.LEFTOVER_NOT_DELETED, java.util.List.of(ex.detail()));
            steps.reasoned(failed.detail());
            return ended(notices, failed);
        } catch (org.fuin.porelo.vault.VaultException ex) {
            credentialRefusal = new CredentialRefusal("", true, null);
            return ended(
                    notices,
                    new StartResult.Refused(
                            reservationVaultRefusal,
                            java.util.List.of(String.valueOf(ex.getMessage())),
                            true));
        } catch (java.io.IOException ex) {
            steps.canceledBy(ex);
            throw new java.io.UncheckedIOException(ex);
        } catch (RuntimeException ex) {
            steps.canceledBy(ex);
            steps.reasoned(java.util.List.of(String.valueOf(ex.getMessage())));
            steps.failedFor(
                    StartRefusal.START_FAILED.word(),
                    StartRefusal.START_FAILED.exitCode(),
                    java.util.List.of(String.valueOf(ex.getMessage())));
            steps.finish(70);
            throw ex;
        } finally {
            settledByStop();
            // An error no catch above takes, or one that ended no stage; before the clean-up,
            // whose time is not the step's.
            steps.unlogged();
            closeExchange();
            // However it ended: the helpers of a task not handed on are nobody's.
            cleanup.endUnhanded();
            undo.run();
            steps.clear();
        }
    }

    /** Hands a launch's end to its notices and ends its active stage with its exit code. */
    private StartResult ended(final StartNotices notices, final StartResult result) {
        notices.ended(result);
        failedFor(result);
        steps.finish(result.exitCode());
        return result;
    }

    /** Keeps for the list of starts why this one was refused or failed; one that ran has none. */
    private void failedFor(final StartResult result) {
        switch (result) {
            case StartResult.Refused refused ->
                    steps.failedFor(refused.reason().word(), refused.exitCode(), refused.detail());
            case StartResult.Failed failed ->
                    steps.failedFor(failed.reason().word(), failed.exitCode(), failed.detail());
            default -> {}
        }
    }

    /**
     * A start's notices that also hand each line on the error stream to the start's steps, which
     * keep the first as the cause of a stage that fails. Printed text reaches them once its line is
     * ended, as a line printed whole did before.
     */
    static final class StepsFed implements StartNotices {

        private final StartNotices notices;

        private final StartSteps steps;

        private final StringBuilder begun = new StringBuilder();

        StepsFed(final StartNotices notices, final StartSteps steps) {
            this.notices = notices;
            this.steps = steps;
        }

        /** {@inheritDoc} */
        @Override
        public void notice(final Notice notice) {
            if (notice.stream() == Notice.Stream.ERR) {
                if (notice.kind() == Notice.Kind.PRINTED) {
                    begun.append(notice.text());
                    int end;
                    while ((end = begun.indexOf("\n")) >= 0) {
                        steps.refusal(begun.substring(0, end));
                        begun.delete(0, end + 1);
                    }
                } else {
                    StartLines.lines(notice).forEach(steps::refusal);
                }
            }
            notices.notice(notice);
        }

        /** {@inheritDoc} */
        @Override
        public void ended(final StartResult result) {
            StartLines.lines(result).forEach(steps::refusal);
            notices.ended(result);
        }

        /** {@inheritDoc} */
        @Override
        public void flush() {
            notices.flush();
        }
    }

    private PrintWriter reporting(PrintWriter err) {
        return LaunchReporter.reported(err, steps);
    }

    /** Launches, and answers a start that a stop called off as that, whatever broke off in it. */
    private StartResult launchUnlessStopped(final LaunchReporter reporter, final AfterStart after)
            throws java.io.IOException {
        final StartResult result;
        try {
            result = launchSteps(reporter, after);
        } catch (java.io.IOException | RuntimeException ex) {
            if (!settledByStop()) {
                throw ex;
            }
            steps.canceled();
            return stoppedWhileStarting();
        }
        return !(result instanceof StartResult.Started) && settledByStop()
                ? stoppedWhileStarting()
                : result;
    }

    private StartResult launchSteps(final LaunchReporter reporter, final AfterStart after)
            throws java.io.IOException {
        underway = new Underway();
        final java.util.Optional<StartResult> early = earlySteps(reporter);
        if (early.isPresent()) {
            return early.orElseThrow();
        }
        final Underway at = underway;
        final Project project = at.project();

        final TaskRunner runner = TaskRunner.of(context);
        final String container = startContainer(project);
        final TaskReservations.Lease claimed = reservation;
        if (claimed != null && claimed.made()) {
            // Another start made the task after this one found nothing to bring back, and its
            // finished attempt is the name's: going on, this start wrote its broker's token, pid
            // and socket over that start's, in the state directory both name, before its own
            // create failed on the taken name. Refused before anything of the task is touched.
            throw new TaskReservations.ContainerNameTaken(
                    container, project.name(), request.task(), project.name(), request.task());
        }
        runner.reserving(reservation);
        runner.onCreated(
                id -> {
                    taskMade = true;
                    cleanup.created(id);
                });
        // Until the task is handed on, a failure is a start that failed, which leaves nothing
        // running whether or not the task was to be kept.
        cleanup.begin();

        return startWithAgents(runner, container, reporter, after);
    }

    /**
     * The steps of a start before anything of the task is made, each refusing or going on in turn.
     *
     * @return The end, or {@link #CARRY_ON} for a start that goes on.
     */
    private java.util.Optional<StartResult> earlySteps(final LaunchReporter reporter)
            throws java.io.IOException {
        final java.util.List<EarlyStep> inOrder =
                java.util.List.of(
                        this::refusedRequest,
                        this::refusedUnreadHost,
                        this::heldStart,
                        this::readProject,
                        this::refusedWithoutHost,
                        this::refusedWithoutProcesses,
                        this::refusedForRuntime,
                        this::refusedForMemory,
                        this::openExchange,
                        this::makeCheckout,
                        this::readPullRequest,
                        this::settleRepository,
                        this::sayTaskAndImage,
                        this::settleValuesAndBranch,
                        this::claimBranch,
                        this::settleProjectEgress,
                        this::dryRun,
                        this::refusedByMachine,
                        this::settleToolSettings);
        for (final EarlyStep step : inOrder) {
            endIfStopped();
            final java.util.Optional<StartResult> ended = step.take(reporter);
            if (ended.isPresent()) {
                return ended;
            }
        }
        return CARRY_ON;
    }

    /**
     * Refuses a new task's run while a hold that applies to it stands, before anything of it is
     * made: any hold for an unattended run, the host's hold for the reason down for every run.
     */
    private java.util.Optional<StartResult> heldStart(final LaunchReporter reporter) {
        final String held = held(runsUnattended());
        return held == null
                ? CARRY_ON
                : java.util.Optional.of(reporter.refuse(StartRefusal.STARTS_HELD, true, held));
    }

    /**
     * Says whether this start runs its agent with nobody attached: it has a prompt and no attended
     * session takes it as its first turn.
     */
    private boolean runsUnattended() {
        return request.prompt() != null && opening() == null;
    }

    /**
     * Checks, for a new task, whether the account's starts are held before anything is asked of the
     * network, the vault or a credential: a held start is refused for the hold, not for a locked
     * vault after the restart that set it.
     *
     * @return true when a hold that applies to this start stands, any hold for an unattended run
     *     and the host's hold for the reason down for every run; then {@link #startsHeld()} names
     *     it.
     */
    public boolean heldBeforeAnything() {
        return held(runsUnattended()) != null;
    }

    /**
     * Reads the account's holds for a run that has nobody attached.
     *
     * @return The line a refused start says, or {@code null} when nothing is held.
     */
    private @Nullable String held() {
        return held(true);
    }

    /**
     * Reads the account's holds that apply to a run; while one stands, keeps them for {@link
     * #startsHeld()} and answers the line a refused start says.
     *
     * @param unattended Whether the run has nobody attached: every hold applies to it, and to an
     *     attended run only the host's hold for the reason down.
     * @return The line, or {@code null} when nothing is held.
     */
    private @Nullable String held(final boolean unattended) {
        final java.util.List<StartsHolds.Hold> holds = new StartsHolds(context).holds(unattended);
        if (holds.isEmpty()) {
            return null;
        }
        startsHeld = holds;
        return StartsHolds.said(holds);
    }

    /** The holds a start was refused for, empty when it was not. */
    private java.util.List<StartsHolds.Hold> startsHeld = java.util.List.of();

    /**
     * Returns what held this start back, for the contract's StartsHeld.
     *
     * @return The holds, empty when the start was not refused for one.
     */
    public java.util.List<StartsHolds.Hold> startsHeld() {
        return startsHeld;
    }

    /** One early step of a start. */
    @FunctionalInterface
    private interface EarlyStep {

        /**
         * Takes the step.
         *
         * @param reporter Where it reports.
         * @return The end, or {@link #CARRY_ON} to go on.
         * @throws java.io.IOException When the step cannot read or write what it needs.
         */
        java.util.Optional<StartResult> take(LaunchReporter reporter) throws java.io.IOException;
    }

    /** The message filter's check of a given file: the options', or the installed one. */
    private GivenScreen.Filter givenFilter() {
        final GivenScreen.Filter set = options.givenFilter();
        return set != null ? set : GivenScreen.installed(context);
    }

    /** Refuses a request whose options cannot go together, or a machine not set up for tasks. */
    private java.util.Optional<StartResult> refusedRequest(final LaunchReporter reporter)
            throws java.io.IOException {
        if (request.fromLanded() != null && options.startParts().parts().readsAnothersWork()) {
            return ended(
                    new StepOutcome.Refused<>(
                            new StartResult.Refused(
                                    StartRefusal.WRONG_USE,
                                    java.util.List.of(
                                            LaunchRequest.landedBeside(
                                                    "place at another task's work")),
                                    false)));
        }
        if (request.goesOnIn() != null && options.startParts().parts().readsAnothersWork()) {
            return refusedGoingOn(
                    StartRefusal.WRONG_USE,
                    LaunchRequest.goesOnInBeside("place at another task's work"));
        }
        final java.util.Optional<StartResult> refused =
                ended(
                        new RequestCheck(launchParts())
                                .run(new Requested(request), reporter.notices()));
        if (refused.isPresent() || request.dryRun() || !request.endWhenSettled()) {
            return refused;
        }
        final String unwatched = options.runStarts().unwatched();
        return unwatched == null
                ? refused
                : ended(
                        new StepOutcome.Refused<>(
                                new StartResult.Refused(
                                        StartRefusal.NOT_SET_UP,
                                        java.util.List.of(unwatched),
                                        false)));
    }

    /** Reads the project file, or the organization's when it judged one, and the task's name. */
    private java.util.Optional<StartResult> readProject(final LaunchReporter reporter)
            throws java.io.IOException {
        final StepOutcome<ProjectRead> outcome =
                new ProjectReading(launchParts()).run(new Requested(request), reporter.notices());
        if (outcome instanceof StepOutcome.GoOn<ProjectRead> goOn) {
            final ProjectRead read = goOn.value();
            request = read.request();
            verifiedAt = read.verifiedAt();
            underway.project(read.project());
            underway.projectFile(read.projectFile());
            return refusedClass(read.project(), reporter);
        }
        return ended(outcome);
    }

    /**
     * Refuses a start that chose online where the project is not read as online for it, or one that
     * did not and would be: a task of {@code default} is online by its own start's choice alone.
     */
    private java.util.Optional<StartResult> refusedClass(
            final Project project, final LaunchReporter reporter) {
        final boolean online =
                DefaultProject.is(project.name())
                        && project.securityClass()
                                == org.fuin.porelo.core.project.SecurityClass.ONLINE;
        if (online != request.online()) {
            return java.util.Optional.of(
                    reporter.refuse(
                            StartRefusal.ONLINE_REFUSED,
                            true,
                            online
                                    ? "'"
                                            + project.name()
                                            + "' reads as online and this start did not choose it"
                                    : "this start chose online and no address was settled for it"));
        }
        final String named = classInFiles(project);
        return named == null
                ? CARRY_ON
                : java.util.Optional.of(reporter.refuse(StartRefusal.ONLINE_REFUSED, true, named));
    }

    /** The refusal of a class a file of the repository names, or {@code null}. */
    private @Nullable String classInFiles(final Project project) {
        final String repository = request.repository();
        if (!DefaultProject.is(project.name()) || repository == null || repository.isBlank()) {
            return null;
        }
        try {
            RepositoryOwnSettings.refuseClass(context, repository);
            return null;
        } catch (final OnlineStart.Refused ex) {
            return ex.getMessage();
        } catch (final ProjectException ex) {
            // A file that does not read is refused as itself, where its settings are taken.
            return null;
        }
    }

    /**
     * Refuses a start whose project names a runtime this machine cannot carry a task on, before
     * anything of it is made; the task never starts on another one instead.
     */
    private java.util.Optional<StartResult> refusedForRuntime(final LaunchReporter reporter) {
        if (request.dryRun()) {
            return CARRY_ON;
        }
        return RuntimeCheck.here()
                .refusal(underway.project().runtime())
                .map(
                        refused ->
                                reporter.refuse(
                                        refused.reason(),
                                        true,
                                        refused.detail().toArray(String[]::new)));
    }

    /**
     * Refuses a start that no longer fits the person's memory on this host, before anything of it
     * is made. The values come first, as {@link StartCheck} asks them: a start they refuse never
     * succeeds, so it is not told to wait for memory.
     */
    private java.util.Optional<StartResult> refusedForMemory(final LaunchReporter reporter) {
        final Project project = underway.project();
        try {
            project.parameters().resolve(request.parameters());
        } catch (ProjectException ex) {
            return java.util.Optional.of(
                    reporter.refuse(StartRefusal.WRONG_USE, true, String.valueOf(ex.getMessage())));
        }
        final String refused =
                request.dryRun() ? null : StartMemory.refusal(context, project.limits());
        return refused == null
                ? CARRY_ON
                : java.util.Optional.of(reporter.refuse(StartRefusal.MEMORY_SHORT, true, refused));
    }

    /** Opens the directory of this host the start names, or refuses it, before a checkout. */
    private java.util.Optional<StartResult> openExchange(final LaunchReporter reporter) {
        final LaunchRequest.HostDirectoryAsked asked = request.hostDirectory();
        if (asked == null) {
            return CARRY_ON;
        }
        final String refused =
                TaskRunner.exchangeRefusal(context.facts(), underway.project().runtime());
        if (refused != null) {
            return java.util.Optional.of(
                    reporter.refuse(StartRefusal.MACHINE_UNSUPPORTED, true, refused));
        }
        try {
            asked.refuseUnaccepted();
            exchange =
                    new StartSpec.Exchange(
                            org.fuin.porelo.app.taskstate.HostDirectories.of(context)
                                    .open(asked.path()),
                            java.time.Instant.now());
            return CARRY_ON;
        } catch (final HostDirectoryRefused ex) {
            hostDirectoryRefused = ex;
            return java.util.Optional.of(
                    reporter.refuse(StartRefusal.WRONG_USE, true, String.valueOf(ex.getMessage())));
        } catch (final java.io.IOException ex) {
            return java.util.Optional.of(
                    reporter.refuse(
                            StartRefusal.SETUP_FAILED, true, String.valueOf(ex.getMessage())));
        }
    }

    /** Lets go of the directory; what a running task has of it is the container's own. */
    private void closeExchange() {
        final StartSpec.Exchange held = exchange;
        exchange = null;
        if (held != null) {
            try {
                held.directory().close();
            } catch (final java.io.IOException ex) {
                // Only the open file is left, which ends with this program.
            }
        }
    }

    /**
     * Returns why the directory of this host the start named was not mounted.
     *
     * @return The refusal, or {@code null}.
     */
    public @Nullable HostDirectoryRefused hostDirectoryRefused() {
        return hostDirectoryRefused;
    }

    /**
     * Refuses a new start that does not fit the person's memory, for the daemon, which asks host
     * keys and credentials before it launches: they come after the memory in every start.
     *
     * @return The refusal; empty when the task fits, and when the launch refuses the start for what
     *     comes before the memory.
     */
    public java.util.Optional<StartResult.Refused> memoryRefusal() {
        // Room for any task: the request and the project are not read a second time.
        if (request.dryRun() || StartMemory.fitsAny(context)) {
            return java.util.Optional.empty();
        }
        try {
            onHost();
            final boolean another =
                    (request.fromLanded() != null || request.goesOnIn() != null)
                            && options.startParts().parts().readsAnothersWork();
            // Judged as the launch judges and reads it, whose own notices say it once.
            if (another
                    || !(new RequestCheck(launchParts()).run(new Requested(request), UNSAID)
                            instanceof StepOutcome.GoOn<?>)
                    || !(new ProjectReading(launchParts()).run(new Requested(request), UNSAID)
                            instanceof StepOutcome.GoOn<ProjectRead> goOn)) {
                return java.util.Optional.empty();
            }
            final Project project = goOn.value().project();
            project.parameters().resolve(request.parameters());
            if (RuntimeCheck.here().refusal(project.runtime()).isPresent()) {
                return java.util.Optional.empty();
            }
            return java.util.Optional.ofNullable(StartMemory.refusal(context, project.limits()))
                    .map(
                            refused ->
                                    new StartResult.Refused(
                                            StartRefusal.MEMORY_SHORT,
                                            java.util.List.of(refused),
                                            true));
        } catch (HostPerson.Refused | ProjectException ex) {
            return java.util.Optional.empty();
        }
    }

    /** Makes the checkout the start names its repositories for, or goes on without one. */
    private java.util.Optional<StartResult> makeCheckout(final LaunchReporter reporter) {
        if (request.checkout() == null) {
            return CARRY_ON;
        }
        final Underway at = underway;
        final NewCheckouts checkouts = new NewCheckouts(context);
        final StepOutcome<ProjectRead> outcome =
                new CheckoutMaking(
                                new CheckoutMaking.Ports() {
                                    /** {@inheritDoc} */
                                    @Override
                                    public Path place(
                                            final Project project, final NewCheckout asked) {
                                        return checkouts.place(project, asked);
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public java.util.List<
                                                    org.fuin.porelo.app.task.SourceChecks.Check>
                                            checks(
                                                    final Project project,
                                                    final String checkout,
                                                    final java.util.List<ChosenSource> chosen) {
                                        final java.util.List<
                                                        org.fuin.porelo.app.task.SourceChecks.Check>
                                                found =
                                                        checkouts.checks(
                                                                project,
                                                                checkout,
                                                                chosen,
                                                                TaskBranch.settle(
                                                                                project,
                                                                                checkout,
                                                                                request.task(),
                                                                                project.parameters()
                                                                                        .resolve(
                                                                                                request
                                                                                                        .parameters()),
                                                                                request.branch())
                                                                        .name(),
                                                                CheckParts.UNWRITTEN);
                                        chosenDirectories =
                                                found.stream()
                                                        .map(
                                                                org.fuin.porelo.app.task
                                                                                .SourceChecks.Check
                                                                        ::directory)
                                                        .toList();
                                        return found;
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public void checked(
                                            final java.util.List<
                                                            org.fuin.porelo.app.task.SourceChecks
                                                                    .Check>
                                                    checks) {
                                        sources = checks;
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public void refused(final NewCheckouts.Refused refused) {
                                        checkoutRefused = refused;
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public org.fuin.porelo.app.model.MadeCheckouts.Made make(
                                            final Project project,
                                            final Path place,
                                            final java.util.List<
                                                            org.fuin.porelo.app.task.SourceChecks
                                                                    .Check>
                                                    checks,
                                            final org.fuin.porelo.gate.SubtreeCheckout.Progress
                                                    progress) {
                                        return checkouts.make(project, place, checks, progress);
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public void made(
                                            final org.fuin.porelo.app.model.MadeCheckouts.Made
                                                    made) {
                                        checkoutMade = made;
                                        undo.add(
                                                () -> {
                                                    if (!taskMade || cleanup.undone()) {
                                                        if (takeBack(checkouts, made, reporter)) {
                                                            checkoutMade = null;
                                                        }
                                                    }
                                                });
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public Project again(final Path projectFile) {
                                        return context.projectReader().read(projectFile);
                                    }
                                },
                                steps)
                        .run(
                                new ProjectRead(
                                        request, at.project(), at.projectFile(), verifiedAt),
                                reporter.notices());
        if (outcome instanceof StepOutcome.GoOn<ProjectRead> goOn) {
            request = goOn.value().request();
            at.project(goOn.value().project());
            steps.started(StartStep.Step.SOURCE);
            return CARRY_ON;
        }
        return ended(outcome);
    }

    /**
     * Takes a checkout back; a failure is said and never replaces what the start answers.
     *
     * @return Whether it did, or began to; false when all of it stays.
     */
    private static boolean takeBack(
            final NewCheckouts checkouts,
            final org.fuin.porelo.app.model.MadeCheckouts.Made made,
            final LaunchReporter reporter) {
        try {
            return checkouts.takeBack(made, line -> LaunchStep.say(reporter.notices(), line));
        } catch (final RuntimeException ex) {
            LaunchStep.say(
                    reporter.notices(),
                    "checkout       "
                            + made.path()
                            + " could not be taken back whole: remove it by hand");
            return true;
        }
    }

    /**
     * Returns the checkout this start made.
     *
     * @return It, or {@code null} when it made none, or took it back.
     */
    public org.fuin.porelo.app.model.MadeCheckouts.@Nullable Made checkoutMade() {
        return checkoutMade;
    }

    /**
     * Returns why the checkout this start names could not be made.
     *
     * @return The contract's reason and the detail, or {@code null} when it was not refused for it.
     */
    public @Nullable CheckoutRefused checkoutRefused() {
        return checkoutRefused == null
                ? null
                : new CheckoutRefused(checkoutRefused.reason().name(), checkoutRefused.detail());
    }

    /**
     * Why a checkout could not be made.
     *
     * @param reason The contract's {@code CheckoutReason}.
     * @param detail It, for a person.
     */
    public record CheckoutRefused(String reason, String detail) {}

    /** Maps a step's outcome that does not go on onto the start's end. */
    private static java.util.Optional<StartResult> ended(final StepOutcome<?> outcome) {
        return switch (outcome) {
            case StepOutcome.GoOn<?> goOn -> CARRY_ON;
            case StepOutcome.Refused<?> refused -> java.util.Optional.of(refused.refusal());
            case StepOutcome.Ended<?> ended -> java.util.Optional.of(ended.result());
        };
    }

    /** The pull request this start goes on in, once read; {@code null} for every other start. */
    private @Nullable GoesOnIn goesOn;

    private java.util.Optional<StartResult> refusedGoingOn(
            final StartRefusal reason, final String detail) {
        return ended(
                new StepOutcome.Refused<>(
                        new StartResult.Refused(reason, java.util.List.of(detail), true)));
    }

    /** Reads the pull request the start goes on in, before the task's name is claimed. */
    private java.util.Optional<StartResult> readPullRequest(final LaunchReporter reporter) {
        final String address = request.goesOnIn();
        if (address == null) {
            return changesPullRequest(reporter);
        }
        final Project project = underway.project();
        final org.fuin.porelo.core.project.Repository repository;
        try {
            repository = chosenRepository(project);
        } catch (ProjectException ex) {
            // Refused by the next step, as for every start.
            return CARRY_ON;
        }
        try {
            if (SourceStart.ofSubtrees(context, project, repository)) {
                return refusedGoingOn(StartRefusal.WRONG_USE, TaskBranch.OF_SUBTREES);
            }
        } catch (final org.fuin.porelo.gate.GateException
                | org.fuin.porelo.core.process.CommandException ex) {
            return refusedGoingOn(StartRefusal.SOURCES_REFUSED, StartCheck.sourcesUnreadWords(ex));
        }
        final GoesOnIn read;
        try {
            read = options.pullRequests().read(project, repository, address);
        } catch (GoesOnIn.Refused ex) {
            return refusedGoingOn(
                    ex.moved()
                            ? StartRefusal.PULL_REQUEST_MOVED
                            : ex.ended() ? StartRefusal.PULL_REQUEST_ENDED : StartRefusal.WRONG_USE,
                    String.valueOf(ex.getMessage()));
        }
        final String refused = TaskBranch.goingOnRefusal(project, repository.name(), read.branch());
        if (refused != null) {
            return refusedGoingOn(StartRefusal.WRONG_USE, refused);
        }
        goesOn = read;
        return CARRY_ON;
    }

    /**
     * Takes the branch an online task's commits go to at the pull request it works at, and says
     * what that means: nobody sees them before they stand there.
     */
    private java.util.Optional<StartResult> changesPullRequest(final LaunchReporter reporter) {
        final org.fuin.porelo.app.model.StartParts.Changes changes = options.startParts().changes();
        final GoesOnIn onto = changes == null ? null : changes.onto();
        if (changes == null || onto == null) {
            return CARRY_ON;
        }
        final String named = request.branch();
        if (named != null && !named.equals(onto.branch())) {
            return refusedGoingOn(
                    StartRefusal.WRONG_USE,
                    "an online task at a pull request pushes to that pull request's branch '"
                            + onto.branch()
                            + "'; leave --branch out");
        }
        if (!org.fuin.porelo.core.project.BranchScheme.refFormat(onto.branch())) {
            return refusedGoingOn(
                    StartRefusal.WRONG_USE, "the pull request's branch has no name git takes");
        }
        goesOn = onto;
        TaskLaunch.warn(
                reporter.notices(),
                StartLines.PREFIX
                        + "what this task commits goes to '"
                        + onto.branch()
                        + "' of "
                        + changes.pullRequest().url()
                        + " at once, before anybody sees it, while its agent reads code nobody"
                        + " checked");
        return CARRY_ON;
    }

    /**
     * Claims the task's branch beside its name, so that of two starts at once one is refused, and
     * then refuses a start that goes on in a pull request whose branch a task holds.
     */
    private java.util.Optional<StartResult> claimBranch(final LaunchReporter reporter)
            throws java.io.IOException {
        final String branch = forgeBranch;
        final org.fuin.porelo.core.project.Repository repository = workedOn;
        if (branch == null || repository == null) {
            return CARRY_ON;
        }
        final TaskReservations.Lease held = reservation;
        // On a host the record its start makes holds the branch, for every account.
        final String claimed =
                held == null || onHost()
                        ? null
                        : held.claimBranch(repository.name(), branch, destination(branch))
                                .orElse(null);
        final GoesOnIn going = goesOn;
        final Project project = underway.project();
        if (going == null) {
            return claimed == null
                    ? CARRY_ON
                    : refusedBranch(branch, branchOfAnother(branch, claimed));
        }
        final String holder =
                claimed != null
                        ? claimed
                        : TaskBranch.heldBy(
                                context,
                                project.name(),
                                repository.name(),
                                destination(branch),
                                branch,
                                startContainer(project));
        return holder == null
                ? CARRY_ON
                : refusedBranch(branch, TaskBranch.goingOnHeld(branch, holder));
    }

    /** Where the task's branch is pushed, "" when nowhere is known. */
    private String destination(final String branch) {
        final org.fuin.porelo.core.project.Repository repository = workedOn;
        final WorkTarget target =
                repository == null
                        ? null
                        : WorkTarget.ofStart(
                                context,
                                underway.project(),
                                repository,
                                branch,
                                request.checkout() != null);
        return target == null ? "" : target.address();
    }

    private java.util.Optional<StartResult> refusedBranch(
            final String branch, final String detail) {
        heldElsewhere = new BranchTaken(request.task(), branch, detail);
        return refusedGoingOn(StartRefusal.BRANCH_TAKEN, detail);
    }

    private static String branchOfAnother(final String branch, final String container) {
        return "the task's branch '"
                + branch
                + "' is "
                + container
                + "'s already, and two tasks would pass their work on onto one; name another"
                + " with --branch or other values";
    }

    /**
     * Settles the repository the task works on, and, for a start that makes something, reserves the
     * task and checks its credentials.
     */
    private java.util.Optional<StartResult> settleRepository(final LaunchReporter reporter)
            throws java.io.IOException {
        final Underway at = underway;
        final ProjectRead read =
                new ProjectRead(request, at.project(), at.projectFile(), verifiedAt);
        final StepOutcome<RepositorySettled> outcome =
                new RepositorySettling(repositoryPorts(reporter), reserving(reporter), undo)
                        .run(read, reporter.notices());
        if (outcome instanceof StepOutcome.GoOn<RepositorySettled> goOn) {
            at.repository(goOn.value().repository());
            return CARRY_ON;
        }
        return ended(outcome);
    }

    private RepositorySettling.Ports repositoryPorts(final LaunchReporter reporter) {
        return new RepositorySettling.Ports() {
            /** {@inheritDoc} */
            @Override
            public org.fuin.porelo.core.project.Repository chosenRepository(final Project project) {
                final org.fuin.porelo.core.project.Repository chosen =
                        TaskLaunch.this.chosenRepository(project);
                workedOn = chosen;
                return chosen;
            }

            /** {@inheritDoc} */
            @Override
            public boolean hostPresent() {
                return onHost();
            }

            /** {@inheritDoc} */
            @Override
            public boolean centralUpToDate() {
                return options.centralUpToDate();
            }

            /** {@inheritDoc} */
            @Override
            public OrganizationProjects.@Nullable Placed placed(final String name)
                    throws java.io.IOException {
                return projects.host(name);
            }

            /** {@inheritDoc} */
            @Override
            public CentralFreshness.Follow follow() {
                final CentralFreshness.Follow asked = follow;
                return asked != null ? asked : () -> HostFollow.now(context);
            }

            /** {@inheritDoc} */
            @Override
            public @Nullable StartRefusal credentialRefusal(
                    final Project project,
                    final Path file,
                    final org.fuin.porelo.core.project.Repository repository) {
                return credentialRefusalOnce(project, file, repository, reporter);
            }

            /** {@inheritDoc} */
            @Override
            public void remember(final String name, final Path file) {
                new ProjectRegistry(context.paths().projects().projectRegistry())
                        .remember(name, file);
            }

            /** {@inheritDoc} */
            @Override
            public LaunchRequest request() {
                return request;
            }
        };
    }

    private RepositorySettling.Reserving reserving(final LaunchReporter reporter) {
        return new RepositorySettling.Reserving() {
            /** {@inheritDoc} */
            @Override
            public boolean claimAndDraw(
                    final Project project, final org.fuin.porelo.core.project.Repository repository)
                    throws java.io.IOException {
                return claimCallerKeyAndDraw(project, repository, reporter.err());
            }

            /** {@inheritDoc} */
            @Override
            public void reserve(final Project project) throws java.io.IOException {
                reserveTask(project, startContainer(project), reporter.err());
            }

            /** {@inheritDoc} */
            @Override
            public void release() {
                releaseReservation();
            }
        };
    }

    /**
     * Says what is started and settles the image: the repository's own settings, the preview of the
     * image, and the project with that image applied.
     */
    private java.util.Optional<StartResult> sayTaskAndImage(final LaunchReporter reporter) {
        final Underway at = underway;
        final RepositorySettled settled =
                new RepositorySettled(request, at.project(), at.projectFile(), at.repository());
        final StepOutcome<ImageNamed> outcome = imageNaming().run(settled, reporter.notices());
        if (outcome instanceof StepOutcome.GoOn<ImageNamed> goOn) {
            final ImageNamed named = goOn.value();
            at.gated(named.gated());
            at.settled(named.settled());
            at.asDeclared(named.asDeclared());
            at.image(named.image());
            at.previewRefusal(named.previewRefusal());
            at.project(named.applied());
            return CARRY_ON;
        }
        return ended(outcome);
    }

    private TaskImageNaming imageNaming() {
        return new TaskImageNaming(
                new TaskImageNaming.Ports() {
                    /** {@inheritDoc} */
                    @Override
                    public LaunchRequest request() {
                        return request;
                    }

                    /** {@inheritDoc} */
                    @Override
                    public @Nullable String nameNote() {
                        return options.nameNote();
                    }

                    /** {@inheritDoc} */
                    @Override
                    public boolean noAgent() {
                        return options.startParts().parts().noAgent();
                    }

                    /** {@inheritDoc} */
                    @Override
                    public void checking() {
                        steps.started(StartStep.Step.CHECKS);
                    }

                    /** {@inheritDoc} */
                    @Override
                    public RepositoryOwnSettings.@Nullable Found repositorySettings(
                            final Project project,
                            final Path file,
                            final org.fuin.porelo.core.project.Repository repository) {
                        return TaskLaunch.this.repositorySettings(project, file, repository);
                    }

                    /** {@inheritDoc} */
                    @Override
                    public void ownSettingsHash(final String hash) {
                        ownSettingsHash = hash;
                    }

                    /** {@inheritDoc} */
                    @Override
                    public Offer offer() {
                        return options.offer();
                    }

                    /** {@inheritDoc} */
                    @Override
                    public java.util.List<
                                    org.fuin.porelo.core.project.file.RepositorySettings.Asked>
                            notAllowed(
                                    final RepositoryOwnSettings.Found own,
                                    final String repository) {
                        return own.toAllow(context, repository);
                    }

                    /** {@inheritDoc} */
                    @Override
                    public void allowSettings(
                            final String repository, final RepositoryOwnSettings.Found own) {
                        new RepositoryAllowance(context).allow(repository, own.asked());
                    }

                    /** {@inheritDoc} */
                    @Override
                    public ImageChoice.Preview preview(
                            final Project project,
                            final org.fuin.porelo.core.project.Repository repository) {
                        return ImageChoice.preview(context, project, repository);
                    }

                    /** {@inheritDoc} */
                    @Override
                    public void allowImage(final ImageChoice.NotAllowed asked) {
                        asked.allow(context);
                    }

                    /** {@inheritDoc} */
                    @Override
                    public void reasoned(final java.util.List<String> lines) {
                        steps.reasoned(lines);
                    }
                });
    }

    private RepositorySettled settledAt() {
        final Underway at = underway;
        return new RepositorySettled(request, at.project(), at.projectFile(), at.repository());
    }

    /** Settles the values the task is started with, its subagents and its forge branch. */
    private java.util.Optional<StartResult> settleValuesAndBranch(final LaunchReporter reporter) {
        final StepOutcome<ValuesSettled> outcome =
                new ValuesAndBranchSettling(
                                new ValuesAndBranchSettling.Ports() {
                                    /** {@inheritDoc} */
                                    @Override
                                    public void values(
                                            final java.util.Map<
                                                            String,
                                                            org.fuin.porelo.core.project.Parameters
                                                                    .Given>
                                                    values) {
                                        TaskLaunch.this.values = values;
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public java.util.Map<String, java.util.List<String>> trailers(
                                            final Project project,
                                            final org.fuin.porelo.core.project.Repository
                                                    repository) {
                                        return filledTrailers(project, repository);
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public boolean subagentsSettled(
                                            final Project project, final StartNotices notices) {
                                        return settleSubagents(project, notices);
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public @Nullable String branchRefusal(
                                            final Project project,
                                            final org.fuin.porelo.core.project.Repository
                                                    repository) {
                                        return settleForgeBranch(project, repository);
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public @Nullable String forgeBranch() {
                                        return forgeBranch;
                                    }
                                })
                        .run(settledAt(), reporter.notices());
        if (outcome instanceof StepOutcome.GoOn<ValuesSettled> goOn) {
            trailers = goOn.value().trailers();
            return CARRY_ON;
        }
        return ended(outcome);
    }

    /** Settles what the project lets the task reach, each with where it came from. */
    private java.util.Optional<StartResult> settleProjectEgress(final LaunchReporter reporter) {
        final StepOutcome<EgressSettled> outcome =
                new ProjectEgressSettling(
                                project ->
                                        EgressReport.projectEgress(
                                                project, context.paths().egress().egressSets()))
                        .run(settledAt(), reporter.notices());
        if (outcome instanceof StepOutcome.GoOn<EgressSettled> goOn) {
            underway.projectOrigins(goOn.value().projectOrigins());
            return CARRY_ON;
        }
        return ended(outcome);
    }

    /** Says what a dry run would start, and ends it; a start that is no dry run goes on. */
    private java.util.Optional<StartResult> dryRun(final LaunchReporter reporter) {
        final StepOutcome<NotPreviewed> outcome =
                new DryRun(
                                agentSelection,
                                new DryRun.Ports() {
                                    /** {@inheritDoc} */
                                    @Override
                                    public boolean noAgent() {
                                        return options.startParts().parts().noAgent();
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public AgentChoice.Choice consider(
                                            final InstalledAgents agents,
                                            final @Nullable String agentName,
                                            final org.fuin.porelo.core.project.Repository
                                                    repository) {
                                        return AgentChoice.considerAgent(
                                                context, agents, agentName, repository);
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public SelectedProvider.Choice provider(
                                            final InstalledAgent agent,
                                            final @Nullable String name) {
                                        final org.fuin.porelo.agent.api.ProviderDirectory.Found
                                                declared = context.declaredProviders();
                                        return SelectedProvider.consider(
                                                declared.providers(),
                                                declared::refusal,
                                                agent.definition(),
                                                name);
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public boolean refusesSubagents(
                                            final InstalledAgent agent,
                                            final StartNotices notices) {
                                        return TaskLaunch.this.refusesSubagents(agent, notices);
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public boolean refusesEffort(
                                            final @Nullable InstalledAgent agent,
                                            final StartNotices notices) {
                                        return TaskLaunch.this.refusesEffort(agent, notices);
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public boolean refusesModel(
                                            final @Nullable InstalledAgent agent,
                                            final Project project,
                                            final Path projectFile,
                                            final StartNotices notices) {
                                        return TaskLaunch.this.refusesModel(
                                                agent, project, projectFile, notices);
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public void reportReachable(
                                            final Project project,
                                            final @Nullable InstalledAgent selected,
                                            final @Nullable SelectedProvider serving) {
                                        final java.util.Map<String, String> origins =
                                                underway.projectOrigins();
                                        EgressReport.reportReachable(
                                                project,
                                                ReviewerStart.reachable(
                                                                options.startParts().parts(),
                                                                selected,
                                                                serving,
                                                                origins)
                                                        .origins(),
                                                EgressReport.refusals(selected, project),
                                                ReviewerStart.started(
                                                                options.startParts().parts(),
                                                                project)
                                                        .egress()
                                                        .hostServices(),
                                                org.fuin.porelo.app.account.ForgeFactsView.shown(
                                                        context),
                                                reporter.out());
                                    }
                                })
                        .run(settledAt(), reporter.notices());
        return ended(outcome);
    }

    /**
     * Refuses a machine whose runtime does not keep every guarantee for a task, one below podman's,
     * OpenSSH's or pasta's floor, one where a task could not reach this host, or one with unset
     * commit hooks.
     */
    private java.util.Optional<StartResult> refusedByMachine(final LaunchReporter reporter) {
        return ended(machineCheck().run(new Requested(request), reporter.notices()));
    }

    /**
     * Refuses a start that needs its gate on a runtime without a host of its own here, before its
     * checkout, its repository or anything of it is made: where a task reaches its gate is asked of
     * the runtime's host, and a gate whose address is guessed does not reach the task. Whether the
     * start needs its gate is the request's alone, so a dry run is not refused.
     */
    private java.util.Optional<StartResult> refusedWithoutHost(final LaunchReporter reporter) {
        final boolean gated = !request.noGate() && !request.reads() && !request.dryRun();
        if (!gated || context.host().isPresent()) {
            return CARRY_ON;
        }
        return java.util.Optional.of(
                reporter.refuse(
                        StartRefusal.MACHINE_UNSUPPORTED,
                        true,
                        org.fuin.porelo.app.base.RuntimeRole.HOST.refusal("a task with its gate")));
    }

    /**
     * Refuses a start on a runtime that tells no process of its tasks, before its checkout, its
     * repository or anything of it is made: every start verifies the egress rules loaded in its
     * task's network namespace, and its forwarder and its clearance watcher enter that namespace
     * too, all through the task's process. A dry run enters nothing, so it is not refused.
     */
    private java.util.Optional<StartResult> refusedWithoutProcesses(final LaunchReporter reporter) {
        return startWithoutProcesses(context, request.dryRun()).map(StartResult.class::cast);
    }

    /**
     * The refusal of a start on a runtime that tells no process of its tasks, the same at the
     * command line, over the daemon and in the launch: asked before an organization's project is
     * taken, a host key probed or a credential checked, since a start that enters nothing of its
     * task cannot be made here. A dry run enters nothing, so it is not refused.
     *
     * @param context The machine.
     * @param dryRun Whether the start only previews.
     * @return The refusal, or empty where the start goes on.
     */
    public static java.util.Optional<StartResult.Refused> startWithoutProcesses(
            final PoreloContext context, final boolean dryRun) {
        if (dryRun || context.processes().isPresent()) {
            return java.util.Optional.empty();
        }
        return java.util.Optional.of(
                new StartResult.Refused(
                        StartRefusal.MACHINE_UNSUPPORTED,
                        java.util.List.of(
                                org.fuin.porelo.app.base.RuntimeRole.PROCESSES.refusal(
                                        "a task's start")),
                        true));
    }

    private MachineCheck machineCheck() {
        return new MachineCheck(
                new MachineCheck.Ports() {
                    /** {@inheritDoc} */
                    @Override
                    public java.util.Set<org.fuin.porelo.runtime.container.Guarantee> guarantees() {
                        return context.facts().guarantees();
                    }

                    /** {@inheritDoc} */
                    @Override
                    public java.util.Optional<String> unsupportedPodman() {
                        return context.facts().unsupported();
                    }

                    /** {@inheritDoc} */
                    @Override
                    public OpenSshFloor.Found openSsh() {
                        return OpenSshFloor.ask(context.runner());
                    }

                    /** {@inheritDoc} */
                    @Override
                    public PastaFloor.Found pasta() {
                        return PastaFloor.ask(context.runner());
                    }

                    /** {@inheritDoc} */
                    @Override
                    public java.util.Optional<String> hostNetwork() {
                        return context.host()
                                .flatMap(
                                        host ->
                                                HostNetwork.refusal(
                                                        host,
                                                        underway.project().baseImage(),
                                                        () ->
                                                                loadImages(
                                                                        org.fuin.porelo.runtime
                                                                                .ImageLayers
                                                                                .none())));
                    }

                    /** {@inheritDoc} */
                    @Override
                    public org.fuin.porelo.runtime.HookInstaller hooks() {
                        return context.hooks();
                    }
                });
    }

    /** Asks each adapter the project names for its tool's settings, with these addresses. */
    private ToolSettings.Answer askTools(
            final Project project, final java.util.Map<String, String> addresses) {
        return ToolSettings.ask(
                project,
                context.paths().adapterRoots(),
                options.adapters(),
                context.limits(),
                addresses);
    }

    /** Settles which credential reads each tool repository, and the tool settings placed. */
    private java.util.Optional<StartResult> settleToolSettings(final LaunchReporter reporter) {
        final StepOutcome<ToolsSettled> outcome =
                new ToolSettingsSettling(
                                new ToolSettingsSettling.Ports() {
                                    /** {@inheritDoc} */
                                    @Override
                                    public java.util.List<PackagesNeed.Resolved> readBy(
                                            final Project project) {
                                        return PackagesNeed.resolve(
                                                new NeedCredentials(context),
                                                project.toolRepositories());
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public ToolSettings.Answer ask(
                                            final Project project,
                                            final java.util.Map<String, String> addresses) {
                                        return askTools(project, addresses);
                                    }
                                })
                        .run(settledAt(), reporter.notices());
        if (outcome instanceof StepOutcome.GoOn<ToolsSettled> goOn) {
            underway.readBy(goOn.value().readBy());
            underway.toolFiles(goOn.value().files());
            return CARRY_ON;
        }
        return ended(outcome);
    }

    /**
     * Starts the task with the installed agents open: every check that needs an agent, then
     * everything made for the task, and the hand-over to {@code after}. A failure on the way is
     * said, and then cleaned up here.
     *
     * @return How it ended: {@link StartResult.Started} with the code of the agent's own run once
     *     {@code after} took it over.
     */
    private StartResult startWithAgents(
            final TaskRunner runner,
            final String container,
            final LaunchReporter reporter,
            final AfterStart after) {
        try (org.fuin.porelo.agent.api.InstalledAgents agents = installedAgents.get()) {
            final java.util.List<AgentStep> inOrder =
                    java.util.List.of(
                            () -> refusedAgentChoice(agents, reporter),
                            () -> refusedHost(reporter),
                            () -> refusedCredentialNames(reporter),
                            () -> settleCredentials(agents, container, reporter),
                            () -> refusedAgentMode(agents, reporter),
                            () -> openWorkspace(reporter),
                            () -> settleFetchedImage(reporter),
                            () -> refusedGateless(reporter),
                            () -> settleLayers(agents, reporter),
                            this::refusedImages,
                            () -> enrollAndRecord(agents, runner, container, reporter),
                            () -> wireBroker(container, reporter),
                            () -> settleEnvironment(agents, runner, container, reporter),
                            () -> certifyAndStart(runner, container, reporter),
                            () -> cardOfTheChat(container),
                            () -> verifyEgressRules(runner, container, reporter),
                            () -> carryIn(runner, container, reporter),
                            () -> forwardNetwork(container),
                            () -> brokerReached(runner, container, reporter),
                            () -> finishStart(runner, container, reporter),
                            () -> startHelpers(runner, container, reporter),
                            () -> showNetworkBlock(runner, container, reporter),
                            () -> keepHostTokens(container, reporter),
                            () -> keepForReboot(container, reporter),
                            () -> beginRunAtPlace(runner, container, reporter));
            for (final AgentStep step : inOrder) {
                endIfStopped();
                final java.util.Optional<StartResult> ended = step.take();
                if (ended.isPresent()) {
                    return ended.orElseThrow();
                }
            }
            // From here a stop waits until the task is handed over, and then stops it as any.
            settleStart();

            // The task is up. What happens next - run the agent to completion, attach a terminal,
            // or simply say so - is the caller's, and it happens inside this scope on purpose: the
            // installed agents are a resource this owns, and the paths that follow a start use
            // them.
            // Only now that nothing can refuse the start: a record or an event of a start that then
            // failed would claim work that never ran.
            final Underway at = underway;
            // Read here, after the image read past the fetch replaced it.
            final Project project = at.project();
            final InstalledAgent selected = at.selected();
            recordStart(container, project, selected, reporter.notices());
            steps.done(StartStep.Step.HELPERS);
            cleanup.handOver();
            // Handed over: from here the session's own ending takes the task down, not the
            // rollback armed for the probe.
            settleNetworkBlock();
            releaseReservation();
            steps.handedOver();
            steps.taskUp();
            keepTimes(project.name());
            final StartNotices cleaningUp = reporter.notices();
            return new StartResult.Started(
                    after.started(
                            new Running(
                                    runner,
                                    agents,
                                    selected,
                                    container,
                                    at.environmentCache(),
                                    project,
                                    code -> cleanup.cleanUp(container, code, cleaningUp),
                                    model.model(),
                                    request.effort())));

        } catch (HostPerson.Refused ex) {
            hostRefusal = ex.getMessage();
            return failed(
                    runner,
                    container,
                    reporter,
                    ex.code() == StartRefusal.HOST_UNREACHABLE.exitCode()
                            ? StartRefusal.HOST_UNREACHABLE
                            : StartRefusal.HOST_REFUSED,
                    String.valueOf(ex.getMessage()));
        } catch (TaskCertification.Refused ex) {
            return failed(
                    runner,
                    container,
                    reporter,
                    StartRefusal.CERTIFICATION_REFUSED,
                    String.valueOf(ex.getMessage()));
        } catch (StartsHolds.Refused ex) {
            return failed(
                    runner,
                    container,
                    reporter,
                    StartRefusal.STARTS_HELD,
                    String.valueOf(ex.getMessage()));
        } catch (HostDirectoryRefused ex) {
            // The container made was removed where it was refused: nobody worked in it.
            hostDirectoryRefused = ex;
            cleanup.removeOnRefusal();
            return failed(
                    runner,
                    container,
                    reporter,
                    StartRefusal.WRONG_USE,
                    String.valueOf(ex.getMessage()));
        } catch (TaskCertificates.Refused ex) {
            return failed(
                    runner,
                    container,
                    reporter,
                    StartRefusal.CERTIFICATES_REFUSED,
                    String.valueOf(ex.getMessage()));
        } catch (CredentialWiring.BrokerDown ex) {
            // Said where it happened; a start without the broker it asked for is no start.
            steps.reasoned(java.util.List.of(String.valueOf(ex.getMessage())));
            return failed(runner, container, reporter, StartRefusal.BROKER_DOWN);
        } catch (BrokerWiring.NoHost ex) {
            // Nothing of it was started, and it could never run here.
            cleanup.removeOnRefusal();
            steps.reasoned(java.util.List.of(String.valueOf(ex.getMessage())));
            return failed(
                    runner,
                    container,
                    reporter,
                    StartRefusal.MACHINE_UNSUPPORTED,
                    String.valueOf(ex.getMessage()));
        } catch (NetworkServices.Down ex) {
            // Removed, never kept: this start made the task, and nobody worked in it.
            cleanup.removeOnRefusal();
            steps.reasoned(java.util.List.of(String.valueOf(ex.getMessage())));
            return failed(
                    runner,
                    container,
                    reporter,
                    StartRefusal.SETUP_FAILED,
                    String.valueOf(ex.getMessage()));
        } catch (McpWiring.Refused ex) {
            steps.reasoned(java.util.List.of(String.valueOf(ex.getMessage())));
            return failed(
                    runner,
                    container,
                    reporter,
                    ex.code() == StartRefusal.MCP_MISSING.exitCode()
                            ? StartRefusal.MCP_MISSING
                            : StartRefusal.MCP_FAILED,
                    String.valueOf(ex.getMessage()));
        } catch (TaskRecords.ProfileNotKept ex) {
            steps.reasoned(java.util.List.of(String.valueOf(ex.getMessage())));
            return failed(
                    runner,
                    container,
                    reporter,
                    StartRefusal.PROFILE_NOT_KEPT,
                    String.valueOf(ex.getMessage()));
        } catch (CommandException ex) {
            steps.canceledBy(ex);
            steps.dependencyFailed(ex.standardError());
            return failed(
                    runner,
                    container,
                    reporter,
                    StartRefusal.COMMAND_FAILED,
                    String.valueOf(ex.getMessage()));
        } catch (org.fuin.porelo.agent.api.AgentException ex) {
            // "Several agents are installed" is a sentence for a person. Printed as an object it
            // reached an interface as a Java class name, which says nothing about what to do.
            return failed(
                    runner,
                    container,
                    reporter,
                    StartRefusal.AGENT_UNAVAILABLE,
                    String.valueOf(ex.getMessage()));
        } catch (org.fuin.porelo.runtime.MadeForAnotherProcessor ex) {
            // The build's own guard: a name moved since the start asked.
            return failed(
                    runner,
                    container,
                    reporter,
                    StartRefusal.MACHINE_UNSUPPORTED,
                    String.valueOf(ex.getMessage()));
        } catch (RunStartRefused ex) {
            // Cleaned up where it refused; its caller answers with the refusal as it was.
            throw ex.refusal();
        } catch (Exception ex) {
            steps.canceledBy(ex);
            return failed(
                    runner, container, reporter, StartRefusal.START_FAILED, String.valueOf(ex));
        } finally {
            // A start that failed after the probe was cleaned up where it failed.
            settleNetworkBlock();
        }
    }

    /**
     * Shows from inside the started task, as its agent's user, that its network block holds, before
     * anything hands it on: a probe that reached something or showed nothing readable refuses the
     * start and removes the task it made. Its rollback stays armed until the hand-over, so a signal
     * on the way takes the task down as the refusal does.
     */
    private java.util.Optional<StartResult> showNetworkBlock(
            final TaskRunner runner, final String container, final LaunchReporter reporter) {
        final StartNotices notices = reporter.notices();
        final NetworkBlockCheck.Checked checked =
                NetworkBlockCheck.of(context, container)
                        .check(
                                container,
                                java.util.List.copyOf(startedHelpers),
                                () -> {
                                    cleanup.removeOnRefusal();
                                    cleanup.cleanUp(
                                            container,
                                            StartRefusal.NETWORK_BLOCK_UNREADABLE.exitCode(),
                                            false,
                                            notices);
                                });
        return switch (checked) {
            case NetworkBlockCheck.Checked.Shown shown -> {
                networkBlock = shown.armed();
                yield CARRY_ON;
            }
            case NetworkBlockCheck.Checked.Refused refused -> {
                // Before the rollback, which gives an interrupt it met back once it is done.
                settledByStop();
                // Removed, never kept: this start made the task, and nobody worked in it.
                cleanup.removeOnRefusal();
                yield java.util.Optional.of(
                        refused.armed()
                                .settle(
                                        () ->
                                                failed(
                                                        runner,
                                                        container,
                                                        reporter,
                                                        refused.reason(),
                                                        refused.line()),
                                        // A signal took the task down already: said, not
                                        // cleaned up a second time.
                                        () -> {
                                            final StartResult result =
                                                    new StartResult.Failed(
                                                            refused.reason(),
                                                            java.util.List.of(refused.line()));
                                            reporter.endNow(result);
                                            return result;
                                        }));
            }
        };
    }

    /** Takes back the rollback armed for the probe, once the start is handed over or ended. */
    private void settleNetworkBlock() {
        final NetworkBlockCheck.Armed armed = networkBlock;
        networkBlock = null;
        if (armed != null) {
            armed.handedOver();
        }
    }

    /** One step of a start once its agents are open. */
    @FunctionalInterface
    private interface AgentStep {

        /**
         * Takes the step.
         *
         * @return The end, or {@link #CARRY_ON} to go on.
         * @throws Exception When the step fails; the start says it and cleans up.
         */
        java.util.Optional<StartResult> take() throws Exception;
    }

    /**
     * Says that a start failed once it began to make the task, and then cleans up what it made,
     * which says its own lines after: a task handed over and asked to be kept is kept.
     *
     * @param reason Why.
     * @param detail What a person is told about it, without Porelo's prefix.
     * @return The failure, its exit code the reason's.
     */
    private StartResult failed(
            final TaskRunner runner,
            final String container,
            final LaunchReporter reporter,
            final StartRefusal reason,
            final String... detail) {
        return cleanedUpAfter(
                runner,
                container,
                reporter,
                new StartResult.Failed(reason, java.util.List.of(detail)),
                cleanup.keptIfHanded());
    }

    /**
     * Says how a start that made something ended, and then cleans up what it made.
     *
     * @param refused How it ended, unless a stop called it off.
     * @param keep Whether the task is left as it is.
     * @return How it ended, whose exit code a clean-up that fails keeps.
     */
    private StartResult cleanedUpAfter(
            final TaskRunner runner,
            final String container,
            final LaunchReporter reporter,
            final StartResult refused,
            final boolean keep) {
        final StartResult result = settledByStop() ? stoppedWhileStarting() : refused;
        reporter.endNow(result);
        // Before the clean-up, whose time is not the step's.
        steps.logEnded();
        if (steps.calledOff()) {
            // Whoever stops the start wants no task of it, not one kept to be brought back.
            cleanup.removeOnRefusal();
        }
        cleanup.cleanUp(container, result.exitCode(), keep, reporter.notices());
        if (steps.calledOff() && (cleanUpFailed || taskMade && !cleanup.undone())) {
            steps.leftOver(
                    "not everything the start had made for "
                            + container
                            + " could be taken away; 'porelo task remove "
                            + container
                            + "' ends it");
        }
        return result;
    }

    private AgentsOpen agentsOpen(final InstalledAgents agents) {
        return new AgentsOpen(settledAt(), agents);
    }

    /** Refuses an agent that cannot hold the task's subagents, effort, model or credential. */
    private java.util.Optional<StartResult> refusedAgentChoice(
            final InstalledAgents agents, final LaunchReporter reporter)
            throws java.io.IOException {
        return ended(
                new AgentChoiceCheck(
                                agentSelection,
                                new AgentChoiceCheck.Ports() {
                                    /** {@inheritDoc} */
                                    @Override
                                    public @Nullable String subagentsRefusal(
                                            final InstalledAgent agent) {
                                        return TaskLaunch.this.subagentsRefusal(agent);
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public @Nullable String effortRefusal(
                                            final @Nullable InstalledAgent agent) {
                                        return TaskLaunch.this.effortRefusal(agent);
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public @Nullable String modelRefusal(
                                            final @Nullable InstalledAgent agent,
                                            final Project project,
                                            final java.nio.file.Path projectFile,
                                            final StartNotices notices) {
                                        return modelRefused(agent, project, projectFile, notices);
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public void reportStaleCredential(
                                            final @Nullable InstalledAgent agent) {
                                        credentials().reportStaleCredential(agent, reporter.out());
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public StartResult.@Nullable Refused credentialRefusal(
                                            final @Nullable InstalledAgent agent) {
                                        return TaskLaunch.this.credentialRefusal(agent);
                                    }
                                })
                        .run(agentsOpen(agents), reporter.notices()));
    }

    /** Refuses a repository at a host this machine never met, or an upstream it cannot read. */
    private java.util.Optional<StartResult> refusedHost(final LaunchReporter reporter)
            throws java.io.IOException {
        return ended(
                new HostCheck(
                                new HostCheck.Ports() {
                                    /** {@inheritDoc} */
                                    @Override
                                    public @Nullable String unknownHost(
                                            final LaunchRequest request) {
                                        return StartCheck.unknownHost(
                                                context,
                                                request.projectFile(),
                                                request.repository(),
                                                request.upstream());
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public HostCheck.Trusted trustUnmet(
                                            final String host, final StartNotices notices) {
                                        return TaskLaunch.this.trustUnmet(host, notices);
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public Offer offer() {
                                        return options.offer();
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public boolean gated() {
                                        return underway.gated();
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public UpstreamProbe.@Nullable Finding upstreamFinding(
                                            final Project project) {
                                        return TaskLaunch.this.upstreamFinding(project);
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public UpstreamProbe.@Nullable Finding storeRefusedKey(
                                            final UpstreamProbe.Finding finding,
                                            final Project project) {
                                        return TaskLaunch.this.storeRefusedKey(
                                                finding, project, reporter.err());
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public void unreadableUpstream(
                                            final UpstreamProbe.Answer answer) {
                                        unreadableUpstream = answer;
                                    }
                                })
                        .run(settledAt(), reporter.notices()));
    }

    /** Refuses a credential the run would point elsewhere, or names that become one variable. */
    private java.util.Optional<StartResult> refusedCredentialNames(final LaunchReporter reporter)
            throws java.io.IOException {
        final StepOutcome<CredentialsNamed> outcome =
                new CredentialNameCheck().run(settledAt(), reporter.notices());
        if (outcome instanceof StepOutcome.GoOn<CredentialsNamed> goOn) {
            underway.declaredOrAdded(goOn.value().declaredOrAdded());
            return CARRY_ON;
        }
        return ended(outcome);
    }

    /** Settles the destinations, then the purchases, with one reading of the vault. */
    private java.util.Optional<StartResult> settleCredentials(
            final InstalledAgents agents, final String container, final LaunchReporter reporter)
            throws java.io.IOException {
        return VaultReading.once(
                () -> {
                    final java.util.Optional<StartResult> refused =
                            settleDestinations(agents, reporter);
                    return refused.isPresent()
                            ? refused
                            : refusedPurchases(agents, container, reporter);
                });
    }

    /** Opens a shut vault where needed and resolves each credential's destination. */
    private java.util.Optional<StartResult> settleDestinations(
            final InstalledAgents agents, final LaunchReporter reporter)
            throws java.io.IOException {
        final StepOutcome<DestinationsSettled> outcome =
                new DestinationSettling(
                                agentSelection,
                                new DestinationSettling.Ports() {
                                    /** {@inheritDoc} */
                                    @Override
                                    public void atCredentials() {
                                        steps.started(StartStep.Step.CREDENTIALS);
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public boolean credentialUnavailable(
                                            final @Nullable InstalledAgent agent) {
                                        return wiring().unavailableFor(agent)
                                                != StartCredentials.State.PRESENT;
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public void openIfShut(final boolean needed) {
                                        context.openIfShut(needed, true, reporter.err());
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public StartResult.@Nullable Refused credentialRefusal(
                                            final @Nullable InstalledAgent agent) {
                                        return TaskLaunch.this.credentialRefusal(agent);
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public @Nullable String kindOf(final String name) {
                                        final org.fuin.porelo.vault.VaultEntry entry =
                                                context.namedCredentials()
                                                        .map(stored -> stored.get(name))
                                                        .orElse(null);
                                        return entry == null ? null : entry.type();
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public @Nullable Destination resolve(
                                            final String name, final @Nullable String kind) {
                                        return Destination.found(context.paths().xdg().data())
                                                .resolve(name, context.declaredProviders(), kind);
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public @Nullable String refusal(final String name) {
                                        return Destination.found(context.paths().xdg().data())
                                                .refusal(name, context.declaredProviders());
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public org.fuin.porelo.app.account.RecordLoan lent(
                                            final String instance) {
                                        return credentialChecks.lent(instance);
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public java.nio.file.Path destinationsFile() {
                                        return context.paths().xdg().data().resolve("destinations");
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public java.util.Map<String, Destination> given(
                                            final java.util.Map<String, Destination> resolved) {
                                        return ReviewerStart.credentials(
                                                options.startParts().parts(), resolved);
                                    }
                                })
                        .run(
                                new DestinationsAsked(
                                        agents,
                                        underway.declaredOrAdded(),
                                        underway.project().mcpServers()),
                                reporter.notices());
        if (outcome instanceof StepOutcome.GoOn<DestinationsSettled> goOn) {
            extras = goOn.value().extras();
            return CARRY_ON;
        }
        return ended(outcome);
    }

    /** Tries once to buy each credential that has to be bought, before anything exists. */
    private java.util.Optional<StartResult> refusedPurchases(
            final InstalledAgents agents, final String container, final LaunchReporter reporter)
            throws java.io.IOException {
        return ended(
                new PurchaseCheck(
                                agentSelection,
                                new PurchaseCheck.Ports() {
                                    /** {@inheritDoc} */
                                    @Override
                                    public @Nullable String credentialName(
                                            final InstalledAgent agent) {
                                        return credentials().credentialName(agent);
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public @Nullable String purchaseRefused(final String name) {
                                        return TaskLaunch.this.purchaseRefused(name);
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public boolean ungranted(final String name) {
                                        return credentialChecks.ungrantedAuthorization(name);
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public void askForGrant(
                                            final String name,
                                            final String container,
                                            final String projectName) {
                                        AuthorizationsNeeded.raise(
                                                context,
                                                name,
                                                container,
                                                projectName,
                                                AuthorizationsNeeded.NEVER);
                                    }
                                })
                        .run(
                                new PurchasesAsked(
                                        agentsOpen(agents),
                                        new DestinationsSettled(extras),
                                        container),
                                reporter.notices()));
    }

    /** Refuses an agent session with no agent, or an opening its agent cannot take. */
    private java.util.Optional<StartResult> refusedAgentMode(
            final InstalledAgents agents, final LaunchReporter reporter)
            throws java.io.IOException {
        return ended(
                new AgentModeCheck(
                                agentSelection,
                                new AgentModeCheck.Ports() {
                                    /** {@inheritDoc} */
                                    @Override
                                    public @Nullable String takeShellInstead(final String missing) {
                                        retry = shellInstead(missing, options.offer());
                                        return retry;
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public org.fuin.porelo.core.project.@Nullable Repository
                                            workedOn() {
                                        return workedOn;
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public boolean refusesOpening(
                                            final @Nullable InstalledAgent agent,
                                            final StartNotices notices) {
                                        return TaskLaunch.this.refusesOpening(agent, notices);
                                    }
                                })
                        .run(agentsOpen(agents), reporter.notices()));
    }

    /**
     * Opens the task's workspace behind its gate, certifies it can be signed, and settles and reads
     * the branch it starts from.
     */
    private java.util.Optional<StartResult> openWorkspace(final LaunchReporter reporter) {
        final Underway at = underway;
        final StepOutcome<WorkspaceOpened> outcome =
                new WorkspaceOpening(
                                new WorkspaceOpening.Ports() {
                                    /** {@inheritDoc} */
                                    @Override
                                    public void opening() {
                                        steps.started(StartStep.Step.WORKSPACE);
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public @Nullable String branchHeld(final Project project) {
                                        return branchHeldElsewhere(project);
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public @Nullable String forgeBranch() {
                                        return forgeBranch;
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public void branchTaken(final BranchTaken taken) {
                                        heldElsewhere = taken;
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public @Nullable TaskWorkspace open(
                                            final Project project, final boolean gated) {
                                        workspace().forgeBranch(forgeBranch);
                                        workspace().silentFor(silentFor);
                                        return workspace()
                                                .openWorkspace(
                                                        project,
                                                        gated,
                                                        reporter.out(),
                                                        reporter.err());
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public boolean hostPresent() {
                                        // A key drawn from a stock certifies the task itself.
                                        return agentMustCertify(
                                                true, onHost(), TaskLaunch.this.drawn != null);
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public java.util.List<String> certifiers(
                                            final Project project) {
                                        return TaskCertifying.certifiers(context, project);
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public boolean canCertify(
                                            final Project project,
                                            final java.util.List<String> certifiers) {
                                        return TaskCertifying.canCertify(
                                                project.name(),
                                                certifiers,
                                                remoteCertifier(project.name(), true, certifiers),
                                                starterAgent,
                                                context.limits());
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public boolean startsUncertified(final StartNotices notices) {
                                        return TaskLaunch.this.startsUncertified(notices);
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public @Nullable String earlierRefusal() {
                                        return workspace().refusal();
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public boolean startsInstead(final String earlier) {
                                        retry =
                                                nameInstead(
                                                        earlier,
                                                        workspace().freeName(),
                                                        options.offer());
                                        return retry != null;
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public String followedCheckout(
                                            final TaskWorkspace workspace,
                                            final java.nio.file.Path checkout,
                                            final String branch) {
                                        return workspace.gate().followCheckout(checkout, branch);
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public @Nullable TaskBase startingBranch(
                                            final TaskWorkspace workspace,
                                            final Project project,
                                            final @Nullable TaskBase base) {
                                        startingBranch =
                                                landedOr(
                                                        workspace.gate(),
                                                        project,
                                                        at.repository(),
                                                        reporter.notices(),
                                                        () ->
                                                                branchOf(
                                                                        project,
                                                                        at.repository(),
                                                                        workspace.gate(),
                                                                        base,
                                                                        reporter.notices()));
                                        if (startingBranch != null) {
                                            workspace.startingFrom(startingBranch);
                                        }
                                        return startingBranch;
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public boolean secretsClean(
                                            final TaskWorkspace workspace,
                                            final Project settled,
                                            final String repository,
                                            final TaskBase base) {
                                        return new SecretCheck(
                                                        context,
                                                        settled,
                                                        reporter.out(),
                                                        reporter.err())
                                                .check(
                                                        repository,
                                                        workspace.gate().mirror(),
                                                        base.ref(request.task()),
                                                        base.branch());
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public org.fuin.porelo.app.task.SourceStart.Found sources(
                                            final TaskWorkspace workspace,
                                            final Project project,
                                            final org.fuin.porelo.core.project.Repository
                                                    repository,
                                            final TaskBase base) {
                                        final org.fuin.porelo.app.task.SourceStart.Found found =
                                                org.fuin.porelo.app.task.SourceStart.of(
                                                        context,
                                                        project,
                                                        repository,
                                                        workspace.gate().mirror(),
                                                        base,
                                                        base.ref(request.task()),
                                                        java.util.Objects.requireNonNull(
                                                                forgeBranch,
                                                                "a gated task has a branch"),
                                                        request.checkout() != null);
                                        sources =
                                                org.fuin.porelo.app.task.SourceChecks.ready(
                                                                found.checks())
                                                        ? found.checks()
                                                        : org.fuin.porelo.app.task.SourceChecks
                                                                .inOrderOf(
                                                                        found.checks(),
                                                                        chosenDirectories);
                                        sourcesStart = found.start();
                                        return found;
                                    }
                                })
                        .run(
                                new WorkspaceToOpen(
                                        request,
                                        at.project(),
                                        at.settled(),
                                        at.repository(),
                                        at.gated(),
                                        at.previewRefusal()),
                                reporter.notices());
        if (outcome instanceof StepOutcome.GoOn<WorkspaceOpened> goOn) {
            at.workspace(goOn.value().workspace());
            return CARRY_ON;
        }
        return ended(outcome);
    }

    /**
     * Settles the image again from the file the fetch brought; only it can settle a refused
     * preview.
     */
    private java.util.Optional<StartResult> settleFetchedImage(final LaunchReporter reporter) {
        final Underway at = underway;
        final StepOutcome<ImageReady> outcome =
                new FetchedImageSettling(
                                new FetchedImageSettling.Ports() {
                                    /** {@inheritDoc} */
                                    @Override
                                    public ImageChoice image(
                                            final Project project,
                                            final org.fuin.porelo.core.project.Repository
                                                    repository) {
                                        return ImageChoice.of(context, project, repository);
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public boolean allowed(
                                            final ImageChoice.NotAllowed asked,
                                            final Project asDeclared,
                                            final org.fuin.porelo.core.project.Repository
                                                    repository,
                                            final StartNotices notices) {
                                        return imageNaming()
                                                .allowedImage(
                                                        asked, asDeclared, repository, notices);
                                    }
                                })
                        .run(
                                new ImageToSettle(
                                        at.workspace() != null,
                                        at.asDeclared(),
                                        at.settled(),
                                        at.project(),
                                        at.image(),
                                        at.previewRefusal(),
                                        at.repository()),
                                reporter.notices());
        if (outcome instanceof StepOutcome.GoOn<ImageReady> goOn) {
            at.project(goOn.value().project());
            at.image(goOn.value().image());
            return CARRY_ON;
        }
        return ended(outcome);
    }

    /** Refuses a gated task whose gate did not open: it would reach nothing it asked for. */
    private java.util.Optional<StartResult> refusedGateless(final LaunchReporter reporter) {
        final Underway at = underway;
        return ended(
                new GatelessCheck()
                        .run(
                                new GateToCheck(
                                        at.project(),
                                        at.gated(),
                                        at.workspace() != null,
                                        request.mode()),
                                reporter.notices()));
    }

    /** Settles the layers the task's image is built from. */
    private java.util.Optional<StartResult> settleLayers(
            final InstalledAgents agents, final LaunchReporter reporter) {
        final Underway at = underway;
        final StepOutcome<LayersSettled> outcome =
                new LayerSettling(
                                new LayerSettling.Ports() {
                                    /** {@inheritDoc} */
                                    @Override
                                    public org.fuin.porelo.agent.api.@Nullable InstalledAgent
                                            agent() {
                                        return agentSelection.select(agents);
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public java.util.List<String> staged(
                                            final org.fuin.porelo.agent.api.InstalledAgent agent,
                                            final Project project,
                                            final NoticeWriter notices) {
                                        if (context.images().isEmpty()) {
                                            // No image is built over this runtime, so nothing is
                                            // staged for one.
                                            return java.util.List.of();
                                        }
                                        return AgentStaging.stage(
                                                agent,
                                                project,
                                                context.paths(),
                                                context.runner(),
                                                notices);
                                    }
                                })
                        .run(new LayersToSettle(at.project(), at.image()), reporter.notices());
        if (outcome instanceof StepOutcome.GoOn<LayersSettled> goOn) {
            at.layers(goOn.value().layers());
            return CARRY_ON;
        }
        return ended(outcome);
    }

    /** Loads the images the task's image is built from, and refuses a project's foreign one. */
    private void loadImages(final org.fuin.porelo.runtime.ImageLayers layers) {
        context.images().ifPresent(images -> images.load(underway.project(), layers));
    }

    /**
     * Refuses an image made for another processor before anything is made or spent for the task:
     * the build would refuse it too, but only after the task's key is spent.
     */
    private java.util.Optional<StartResult> refusedImages() {
        try {
            loadImages(underway.layers());
            return CARRY_ON;
        } catch (final org.fuin.porelo.runtime.MadeForAnotherProcessor ex) {
            return java.util.Optional.of(
                    new StartResult.Refused(
                            StartRefusal.MACHINE_UNSUPPORTED,
                            java.util.List.of(String.valueOf(ex.getMessage())),
                            false));
        }
    }

    /**
     * Enrolls the task in the project's conversations and records, in its state directory, who
     * started it, where it runs and what it reads.
     */
    private java.util.Optional<StartResult> enrollAndRecord(
            final InstalledAgents agents,
            final TaskRunner runner,
            final String container,
            final LaunchReporter reporter)
            throws java.io.IOException {
        final Underway at = underway;
        final StepOutcome<Enrolled> outcome =
                new Enrolling(
                                context,
                                steps,
                                agentSelection,
                                new Enrolling.Ports() {
                                    /** {@inheritDoc} */
                                    @Override
                                    public void enrolling() {
                                        enrolling = true;
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public Enrolling.@Nullable Unreachable enroll(
                                            final Project project,
                                            final String named,
                                            final @Nullable String conversation,
                                            final @Nullable String agent) {
                                        final TaskConversations conversations =
                                                new TaskConversations(context);
                                        final String unreachable =
                                                conversations.enroll(
                                                        project,
                                                        named,
                                                        conversation == null
                                                                ? null
                                                                : new Chat(
                                                                        project.name(),
                                                                        conversation),
                                                        agent,
                                                        steps,
                                                        ReviewerStart.reviewing(
                                                                options.startParts().parts()));
                                        if (unreachable == null) {
                                            return null;
                                        }
                                        // Refused by the conversations themselves, a closed one
                                        // among them: no transport kept anything of the task, so
                                        // its claim is withdrawn as for a start refused before it
                                        // began to enroll, and no unfinished start is left.
                                        enrolling = false;
                                        return new Enrolling.Unreachable(
                                                conversations.refusedWith()
                                                        == StartRefusal.VAULT_NEEDED.exitCode(),
                                                unreachable,
                                                conversations.refusedWith()
                                                        == StartRefusal.CONVERSATION_BEING_TAKEN_OUT
                                                                .exitCode());
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public void enrolledIn(
                                            final Project project, final boolean inConversations) {
                                        enrolledIn = project;
                                        // Only a task enrolled has an account there to retire.
                                        enrolledInConversations = inConversations;
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public void callerKeyMade() {
                                        callerKeyMade = true;
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public void recordedPlace(final @Nullable RunPlace place) {
                                        recordedPlace = place;
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public void recordStartingBranch(
                                            final java.nio.file.Path state,
                                            final TaskWorkspace workspace)
                                            throws java.io.IOException {
                                        final TaskBase branch = startingBranch;
                                        if (branch != null) {
                                            final TaskBase base = reviewedFrom(branch);
                                            base.writeTo(state);
                                            base.writeForGate(
                                                    workspace.gate().mirror(), request.task());
                                            final org.fuin.porelo.app.model.TaskSources settled =
                                                    org.fuin.porelo.app.task.SourceChecks.recorded(
                                                            sourcesStart,
                                                            sources,
                                                            java.util.Objects.requireNonNullElse(
                                                                    forgeBranch, ""));
                                            settled.writeTo(state);
                                            settled.writeForGate(
                                                    workspace.gate().mirror(), request.task());
                                        }
                                        // Of an empty repository too: the record is what says the
                                        // task's class.
                                        recordTarget(state, workspace.gate().mirror());
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public Enrolling.Reading read(
                                            final Project project,
                                            final org.fuin.porelo.core.project.Repository
                                                    repository,
                                            final String named,
                                            final boolean readOnly)
                                            throws java.io.IOException {
                                        final PrintWriter out = reporter.out();
                                        final PrintWriter err = reporter.err();
                                        final TaskRepositories reading =
                                                new TaskRepositories(context.paths(), named);
                                        final SecretCheck secrets =
                                                new SecretCheck(context, project, out, err);
                                        final java.nio.file.Path into = reading.directory(readOnly);
                                        final java.util.List<String> readable =
                                                readOnly
                                                        ? workspace()
                                                                .readAll(
                                                                        project,
                                                                        java.util.List.of(
                                                                                repository),
                                                                        into,
                                                                        secrets,
                                                                        TaskLaunch.this.count(),
                                                                        out,
                                                                        err)
                                                        : workspace()
                                                                .readAll(
                                                                        project,
                                                                        into,
                                                                        secrets,
                                                                        TaskLaunch.this.count(),
                                                                        out,
                                                                        err);
                                        return new Enrolling.Reading(
                                                secrets.refused(),
                                                readable,
                                                workspace().unanswered());
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public StartResult cleanedUpAfter(
                                            final StartResult.Refused refused) {
                                        return TaskLaunch.this.cleanedUpAfter(
                                                runner, container, reporter, refused, false);
                                    }
                                })
                        .run(
                                new EnrollingAsked(
                                        agentsOpen(agents),
                                        container,
                                        at.workspace(),
                                        options.startParts().parts(),
                                        options.callerKey(),
                                        options.readable(),
                                        callerKeyClaim,
                                        options.runPlace(),
                                        workedOn),
                                reporter.notices());
        if (outcome instanceof StepOutcome.GoOn<Enrolled> goOn) {
            at.selected(goOn.value().selected());
            return CARRY_ON;
        }
        return ended(outcome);
    }

    /**
     * Makes the task's mailbox and wiring, and starts its credential broker with its MCP route;
     * records the values and credentials it was started with.
     */
    private java.util.Optional<StartResult> wireBroker(
            final String container, final LaunchReporter reporter) throws java.io.IOException {
        final Underway at = underway;
        final StepOutcome<BrokerWired> outcome =
                new BrokerWiring(
                                context,
                                new BrokerWiring.Ports() {
                                    /** {@inheritDoc} */
                                    @Override
                                    public void informed(final Project project, final String named)
                                            throws java.io.IOException {
                                        TaskLaunch.this.informed(project, named, true);
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public @Nullable SelectedProvider provider(
                                            final @Nullable InstalledAgent agent) {
                                        return credentials().provider(agent);
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public void servingName(final @Nullable String name) {
                                        servingName = name;
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public java.util.Optional<McpWiring.Endpoint> openMcp(
                                            final String named, final String project) {
                                        return McpWiring.open(
                                                context,
                                                named,
                                                project,
                                                options.startParts().parts());
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public String keepMcpKey(final String named, final String key) {
                                        return new TaskSecrets(context).keepMcpKey(named, key);
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public CredentialWiring.@Nullable Brokered brokered(
                                            final @Nullable InstalledAgent selected,
                                            final java.util.Map<String, Destination> extras,
                                            final CredentialWiring.@Nullable McpRoute mcpRoute) {
                                        return wiring().brokered(
                                                        selected,
                                                        extras,
                                                        mcpRoute,
                                                        reporter.out(),
                                                        reporter.err());
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public java.util.List<PackagesNeed.Resolved> servedRepositories(
                                            final java.util.List<PackagesNeed.Resolved> declared) {
                                        return wiring().servedRepositories(
                                                        declared, reporter.out());
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public NetworkServices.Ports held(
                                            final String named,
                                            final org.fuin.porelo.core.project.SecurityClass
                                                    securityClass,
                                            final NetworkServices.Wanted wanted) {
                                        final NetworkServices.Ports made =
                                                taskServices(named)
                                                        .hold(named, securityClass, wanted);
                                        networkPorts = made;
                                        return made;
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public CredentialWiring.CredentialPlumbing startVault(
                                            final CredentialWiring.Brokered brokered,
                                            final String named,
                                            final int port) {
                                        return wiring().startVault(
                                                        brokered,
                                                        named,
                                                        port,
                                                        reporter.out(),
                                                        reporter.err());
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public void writeParameters(
                                            final String named,
                                            final java.util.Map<
                                                            String,
                                                            org.fuin.porelo.core.project.Parameters
                                                                    .Given>
                                                    values,
                                            final StartNotices notices) {
                                        records.writeParameters(named, values, notices);
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public void writeCredentials(
                                            final String named,
                                            final java.util.Map<String, String> given,
                                            final StartNotices notices) {
                                        records.writeCredentials(named, given, notices);
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public void recordGrants(
                                            final String named,
                                            final String project,
                                            final java.util.Set<String> names) {
                                        GrantRecord.record(
                                                context, named, project, names, reporter.err());
                                    }
                                })
                        .run(
                                new BrokerWiringAsked(
                                        at.project(),
                                        container,
                                        at.workspace(),
                                        at.selected(),
                                        at.projectOrigins(),
                                        options.startParts().parts(),
                                        values,
                                        extras,
                                        at.readBy()),
                                reporter.notices());
        if (outcome instanceof StepOutcome.GoOn<BrokerWired> goOn) {
            final BrokerWired wired = goOn.value();
            at.taskWiring(wired.taskWiring());
            at.environmentCache(wired.environmentCache());
            at.serving(wired.serving());
            at.domains(wired.domains());
            at.origins(wired.origins());
            at.mcp(wired.mcp());
            at.plumbing(wired.plumbing());
            at.served(wired.repositories());
            servers =
                    mcpServers(wired.plumbing()).stream()
                            .map(org.fuin.porelo.agent.api.McpServer::name)
                            .toList();
            return CARRY_ON;
        }
        return ended(outcome);
    }

    /**
     * Starts the package repositories' broker and fills the container's environment: the brokers',
     * the agent's and the values the task was started with. The build tools' settings are then
     * written for the addresses it serves.
     */
    private java.util.Optional<StartResult> settleEnvironment(
            final InstalledAgents agents,
            final TaskRunner runner,
            final String container,
            final LaunchReporter reporter)
            throws java.io.IOException {
        final Underway at = underway;
        final StepOutcome<EnvironmentSettled> outcome =
                new EnvironmentSettling(
                                agentSelection,
                                new EnvironmentSettling.Ports() {
                                    /** {@inheritDoc} */
                                    @Override
                                    public CredentialWiring.RepositoryPlumbing startRepositories(
                                            final java.util.List<PackagesNeed.Resolved> served,
                                            final String named,
                                            final int port) {
                                        return wiring().startRepositories(
                                                        served,
                                                        named,
                                                        port,
                                                        reporter.out(),
                                                        reporter.err());
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public @Nullable String tokenVariable(
                                            final InstalledAgent agent) {
                                        return credentials().tokenVariable(agent);
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public EnvironmentSettling.@Nullable Held held(
                                            final InstalledAgent agent) {
                                        final var held = credentials().held(agent);
                                        if (held == null) {
                                            return null;
                                        }
                                        final java.util.Map<String, String> secrets =
                                                new java.util.LinkedHashMap<>();
                                        context.credentials()
                                                .forEach(
                                                        (key, entry) ->
                                                                secrets.put(key, entry.value()));
                                        secrets.put(held.record().vaultName(), held.view().value());
                                        return new EnvironmentSettling.Held(
                                                held.record().vaultName(), secrets);
                                    }
                                })
                        .run(
                                new EnvironmentAsked(
                                        agents,
                                        at.project(),
                                        container,
                                        request,
                                        options.startParts().parts(),
                                        values,
                                        wiredAt(at)),
                                reporter.notices());
        if (outcome instanceof StepOutcome.GoOn<EnvironmentSettled> goOn) {
            at.repositories(goOn.value().repositories());
            return settleToolAddresses(runner, container, reporter);
        }
        return ended(outcome);
    }

    /**
     * Asks the adapters once more, now that the repository broker is up, with the address the task
     * reaches each repository at. What {@link #settleToolSettings} asked with was a stand-in, so
     * its files are never placed; a repository the broker does not serve is given with its own
     * address, and its build meets the repository's own refusal.
     */
    private java.util.Optional<StartResult> settleToolAddresses(
            final TaskRunner runner, final String container, final LaunchReporter reporter) {
        final Underway at = underway;
        if (at.readBy().stream().noneMatch(PackagesNeed.Resolved::brokered)) {
            return CARRY_ON;
        }
        final CredentialWiring.RepositoryPlumbing served = at.repositories();
        return switch (askTools(
                at.project(), served == null ? java.util.Map.of() : served.addresses())) {
            case ToolSettings.Answer.Files files -> {
                at.toolFiles(files.files());
                yield CARRY_ON;
            }
            case ToolSettings.Answer.Refused refused -> {
                // Removed, never kept: this start made the task, and nobody worked in it.
                cleanup.removeOnRefusal();
                steps.reasoned(java.util.List.of(refused.reason()));
                yield java.util.Optional.of(
                        failed(
                                runner,
                                container,
                                reporter,
                                StartRefusal.TOOL_SETTINGS_REFUSED,
                                refused.reason()));
            }
        };
    }

    /** What the broker's wiring made, as the later steps read it. */
    private static BrokerWired wiredAt(final Underway at) {
        return new BrokerWired(
                at.taskWiring(),
                at.environmentCache(),
                at.serving(),
                at.domains(),
                at.origins(),
                at.mcp(),
                at.plumbing(),
                at.served());
    }

    /**
     * Certifies the task, completes its environment, says what it may reach and starts its
     * container.
     */
    private java.util.Optional<StartResult> certifyAndStart(
            final TaskRunner runner, final String container, final LaunchReporter reporter)
            throws java.io.IOException {
        prepared = null;
        final Underway at = underway;
        final StepOutcome<ContainerStarted> outcome =
                new ContainerCreation(
                                steps,
                                new ContainerCreation.Ports() {
                                    /** {@inheritDoc} */
                                    @Override
                                    public ProjectCertifiers.Answer certifying(
                                            final Project project) {
                                        return ProjectCertifiers.of(context)
                                                .certifying(project.name());
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public boolean drawn() {
                                        return drawn != null;
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public TaskCertification.Issued takenFromStock(
                                            final Project project) {
                                        return TaskLaunch.this.takenFromStock(
                                                project, java.util.Objects.requireNonNull(drawn));
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public TaskCertification.@Nullable Issued certifyAtStart(
                                            final Project project,
                                            final java.util.List<String> certifiers) {
                                        return TaskCertifying.atStart(
                                                project.name(),
                                                request.task(),
                                                System.getProperty("user.name", ""),
                                                certifiers,
                                                remoteCertifier(
                                                        project.name(), onHost(), certifiers),
                                                starterAgent,
                                                TaskCertification.validity(context),
                                                java.time.Clock.systemUTC(),
                                                context.limits());
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public boolean hostPresent() {
                                        return onHost();
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public boolean startsUncertified(final StartNotices notices) {
                                        return TaskLaunch.this.startsUncertified(notices);
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public void reportReachable(
                                            final Project project,
                                            final java.util.List<String> hostServices,
                                            final java.util.Map<String, String> origins,
                                            final java.util.Map<String, String> refusals,
                                            final PrintWriter out) {
                                        EgressReport.reportReachable(
                                                project,
                                                origins,
                                                refusals,
                                                hostServices,
                                                org.fuin.porelo.app.account.ForgeFactsView.shown(
                                                        context),
                                                out);
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public @Nullable String heldNow() {
                                        return held(runsUnattended());
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public org.fuin.porelo.app.taskstate.TaskRunner.StartGate
                                            startGate() {
                                        return new org.fuin.porelo.app.taskstate.TaskRunner
                                                .StartGate() {
                                            @Override
                                            public String starting(final Start start)
                                                    throws java.io.IOException {
                                                // Every start, attended too: the host's hold for
                                                // the reason down holds them all.
                                                return new StartsHolds(context)
                                                        .unlessHeld(
                                                                () -> {
                                                                    refuseWhileHeld();
                                                                    return start.run();
                                                                });
                                            }

                                            // Without the lock: a stop either took it before
                                            // this start did, or wrote its hold past its bound.
                                            @Override
                                            public void created(final String made) {
                                                refuseWhileHeld();
                                                brokerStillUp(made, reporter);
                                            }

                                            private void refuseWhileHeld() {
                                                final String now = held(runsUnattended());
                                                if (now != null) {
                                                    throw new StartsHolds.Refused(now);
                                                }
                                            }
                                        };
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public void writeProfile(
                                            final String named,
                                            final @Nullable InstalledAgent selected,
                                            final @Nullable String taskRef,
                                            final org.fuin.porelo.wire.@Nullable ViewKind view,
                                            final StartNotices notices) {
                                        TaskLaunch.this.writeProfile(
                                                named, selected, taskRef, view, notices);
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public void spendDrawn() {
                                        TaskLaunch.this.spendDrawn();
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public org.fuin.porelo.app.taskstate.TaskWiring networkServices(
                                            final NetworkServices.Names names,
                                            final org.fuin.porelo.app.taskstate.TaskWiring wiring) {
                                        final NetworkServices.Ports made = heldPorts();
                                        taskServices(container).serve(container, names, made);
                                        records.portsRecorded(container, startedHelpers);
                                        return wiring.withServices(
                                                NetworkServices.endpoints(
                                                        made, names.securityClass()));
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public void start(final StartSpec spec)
                                            throws java.io.IOException {
                                        prepared = runner.start(spec);
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public StartSpec.@Nullable Exchange exchange() {
                                        return exchange;
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public void heldNothing(final String named) {
                                        cleanup.heldNothing(named);
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public void credentialGiven(
                                            final String project,
                                            final String named,
                                            final String text) {
                                        EventLog.record(
                                                context, EventLog.CREDENTIAL, project, named, text);
                                    }
                                })
                        .run(
                                new ContainerAsked(
                                        at.project(),
                                        at.repository(),
                                        container,
                                        at.workspace(),
                                        at.selected(),
                                        request,
                                        options.startParts().parts(),
                                        workedOn,
                                        verifiedAt,
                                        extras,
                                        at.layers(),
                                        wiredAt(at),
                                        reporter.out()),
                                reporter.notices());
        if (outcome instanceof StepOutcome.GoOn<ContainerStarted> goOn) {
            at.issued(goOn.value().issued());
            return CARRY_ON;
        }
        return ended(outcome);
    }

    /**
     * Compares the egress rules loaded in the task's network namespace with the ones this start
     * prepared, once its container runs - the hook loaded them as it started - and before anything
     * else enters it or any helper that serves the agent starts, in the order a resume keeps: its
     * authority, the account's tmux settings and its screen writer go in only after it ({@link
     * #finishStart}), and its gate, its MCP endpoint and its clearance watcher never start for a
     * task whose rules differ.
     *
     * <p>A difference, a container not found running, or a listing that could not be made refuses
     * the start through {@link #failed}, whose clean-up ({@link LaunchCleanup#cleanUp(String, int,
     * boolean, StartNotices)} with the task not handed over) stops the container and the helpers
     * started before it, the broker among them, and keeps the task with its workspace as it keeps
     * any start that failed; a new task that only reads is removed, as every failed start of one
     * is.
     */
    private java.util.Optional<StartResult> verifyEgressRules(
            final TaskRunner runner, final String container, final LaunchReporter reporter) {
        final org.fuin.porelo.shield.EgressEnforcement.Prepared loaded = prepared;
        final java.util.List<String> refused =
                loaded == null
                        ? java.util.List.of(
                                container
                                        + " was started without rules this start prepared, so its"
                                        + " egress rules were not verified")
                        : EgressRulesCheck.of(context, container)
                                .refused(container, loaded.decided());
        if (refused.isEmpty()) {
            return CARRY_ON;
        }
        steps.reasoned(refused);
        return java.util.Optional.of(
                failed(
                        runner,
                        container,
                        reporter,
                        StartRefusal.EGRESS_RULES_DIFFER,
                        refused.toArray(String[]::new)));
    }

    /**
     * Puts what the task is given into its container where its runtime shares no folder with this
     * machine, before anything else enters it: a start with a folder missing runs no agent.
     */
    private java.util.Optional<StartResult> carryIn(
            final TaskRunner runner, final String container, final LaunchReporter reporter) {
        try {
            runner.carryIn(container, false);
            return CARRY_ON;
        } catch (final org.fuin.porelo.app.taskstate.CarriedFolders.NotCarried ex) {
            // Removed, never kept: this start made the task, and nobody worked in it.
            cleanup.removeOnRefusal();
            final String why = String.valueOf(ex.getMessage());
            steps.reasoned(java.util.List.of(why));
            return java.util.Optional.of(
                    failed(runner, container, reporter, StartRefusal.SETUP_FAILED, why));
        }
    }

    /**
     * Starts the task's forwarder to its resolver and its proxy, the first that enters the
     * container: before anything of the agent's user runs there, which could bind its ports.
     */
    private java.util.Optional<StartResult> forwardNetwork(final String container) {
        taskServices(container).forward(container, heldPorts(), underway.project().securityClass());
        return CARRY_ON;
    }

    private NetworkServices.Ports heldPorts() {
        final NetworkServices.Ports ports = networkPorts;
        if (ports == null) {
            throw new NetworkServices.Down("no ports are held for the task");
        }
        return ports;
    }

    private NetworkServices taskServices(final String container) {
        return NetworkServices.of(
                context,
                (name, command, environment, phase) -> {
                    recordHelper(name, command, environment, phase);
                    if (NetworkServices.KEEPER.equals(name)) {
                        // At once: another start chooses its ports from what is written.
                        records.portsRecorded(container, startedHelpers);
                    }
                },
                cleanup::startHelper);
    }

    /** Refuses a container whose broker ended since it came up; an image's build takes minutes. */
    private void brokerStillUp(final String container, final LaunchReporter reporter) {
        final String ended =
                underway.plumbing() == null ? null : CredentialWiring.ended(context, container);
        if (ended != null) {
            reporter.err().println("porelo: " + ended);
            reporter.err().flush();
            throw new CredentialWiring.BrokerDown(ended);
        }
    }

    /** Refuses a task that does not reach its broker by the name its environment holds. */
    private java.util.Optional<StartResult> brokerReached(
            final TaskRunner runner, final String container, final LaunchReporter reporter) {
        final boolean brokered = underway.plumbing() != null;
        final String unreached =
                !brokered && underway.repositories() == null
                        ? null
                        : CredentialWiring.unreached(
                                runner, container, CredentialWiring.called(brokered));
        if (unreached == null) {
            return CARRY_ON;
        }
        // Removed, never kept: this start made the task, and nobody worked in it.
        cleanup.removeOnRefusal();
        steps.reasoned(java.util.List.of(unreached));
        return java.util.Optional.of(
                failed(runner, container, reporter, StartRefusal.SETUP_FAILED, unreached));
    }

    /**
     * Finishes the container's start once its loaded rules are the prepared ones and its forwarder
     * listens: its authority, the account's tmux settings and its screen writer.
     */
    private java.util.Optional<StartResult> finishStart(
            final TaskRunner runner, final String container, final LaunchReporter reporter) {
        runner.finishStart(container, reporter.out(), steps);
        steps.placingFiles();
        return CARRY_ON;
    }

    /**
     * Places the tool settings and the agent's files, and starts every helper the task needs: its
     * builds watch, its gate, its MCP endpoint and its clearance watcher. What did not come up says
     * why where it failed; the start then fails as one whose set-up failed.
     */
    private java.util.Optional<StartResult> startHelpers(
            final TaskRunner runner, final String container, final LaunchReporter reporter)
            throws java.io.IOException {
        final Underway at = underway;
        final org.fuin.porelo.agent.api.InstalledAgent selected = at.selected();
        final java.util.Map<String, String> environmentCache = at.environmentCache();
        final PrintWriter out = reporter.out();
        final PrintWriter err = reporter.err();
        return ended(
                new HelperStarting(
                                new HelperStarting.Ports() {

                                    /** {@inheritDoc} */
                                    @Override
                                    public boolean placeToolSettings(
                                            final java.util.List<
                                                            org.fuin.porelo.agent.api.ContainerFile>
                                                    files,
                                            final StartNotices notices) {
                                        return TaskLaunch.this.placeToolSettings(
                                                runner, container, files, notices);
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public java.util.@Nullable List<
                                                    org.fuin.porelo.agent.api.ContainerFile>
                                            placeAgentFiles(final StartNotices notices) {
                                        return TaskLaunch.this.placeAgentFiles(
                                                runner,
                                                selected,
                                                container,
                                                environmentCache,
                                                mcpServers(at.plumbing()),
                                                notices);
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public void started() {
                                        steps.at(container);
                                        steps.started(StartStep.Step.HELPERS);
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public org.fuin.porelo.core.project.@Nullable Builds hostBuilds(
                                            final Project project) throws java.io.IOException {
                                        return BuildsWiring.hostBuilds(project, onHost(), projects);
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public boolean startBuilds(
                                            final Project project,
                                            final org.fuin.porelo.core.project.Repository
                                                    repository,
                                            final org.fuin.porelo.core.project.@Nullable Builds
                                                    hostBuilds) {
                                        final BuildsWiring buildsWiring =
                                                new BuildsWiring(
                                                        context,
                                                        TaskLaunch.this::recordHelper,
                                                        cleanup::startHelper);
                                        return buildsWiring.start(
                                                project,
                                                repository,
                                                container,
                                                forgeBranch,
                                                hostBuilds,
                                                out,
                                                err);
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public void certifiersKept(
                                            final TaskCertification.Issued issued,
                                            final Project project,
                                            final org.fuin.porelo.core.project.Repository
                                                    repository)
                                            throws java.io.IOException {
                                        certifiedGate(
                                                container,
                                                issued,
                                                hostPushRepository(project, repository));
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public boolean startGate(
                                            final TaskWorkspace workspace,
                                            final TaskCertification.@Nullable Issued issued,
                                            final Project project,
                                            final org.fuin.porelo.core.project.Repository
                                                    repository,
                                            final org.fuin.porelo.core.project.@Nullable Builds
                                                    hostBuilds,
                                            final boolean buildsWatched)
                                            throws java.io.IOException {
                                        return gate().reviewer(
                                                        ReviewerStart.reviewing(
                                                                options.startParts().parts()))
                                                .pushing(
                                                        ReviewerStart.pushing(
                                                                options.startParts().parts()))
                                                .reading(options.reads())
                                                .requiring(trailers)
                                                .followingBuilds(
                                                        BuildsWiring.follows(project, hostBuilds))
                                                .watchingBuilds(buildsWatched)
                                                .startGate(
                                                        runner,
                                                        workspace,
                                                        container,
                                                        request.task(),
                                                        project,
                                                        forgeBranch,
                                                        issued == null
                                                                ? null
                                                                : certifiedGate(
                                                                        container,
                                                                        issued,
                                                                        hostPushRepository(
                                                                                project,
                                                                                repository)),
                                                        out,
                                                        err);
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public boolean prepareWorkspace(final TaskWorkspace workspace) {
                                        return workspace()
                                                .prepareWorkspace(
                                                        runner,
                                                        workspace,
                                                        container,
                                                        environmentCache,
                                                        out,
                                                        err);
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public boolean startContainers(
                                            final Project project, final int port)
                                            throws java.io.IOException {
                                        try {
                                            ContainerService.settle(context, container, project)
                                                    .forEach(
                                                            each ->
                                                                    out.println(
                                                                            "container " + each));
                                        } catch (final java.io.IOException ex) {
                                            err.println(
                                                    "porelo: the containers of a build cannot be"
                                                            + " served: "
                                                            + ex.getMessage());
                                            err.flush();
                                            return false;
                                        }
                                        final String problem =
                                                ContainerService.start(
                                                        context,
                                                        container,
                                                        port,
                                                        TaskLaunch.this::recordHelper,
                                                        cleanup::startHelper);
                                        if (problem != null) {
                                            err.println("porelo: " + problem);
                                            err.flush();
                                        }
                                        return problem == null;
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public void startMcp(
                                            final McpWiring.Endpoint mcp,
                                            final StartNotices notices) {
                                        recordHelper(
                                                McpWiring.HELPER,
                                                McpWiring.start(context, mcp, cleanup::startHelper),
                                                java.util.Map.of(),
                                                TaskHelpers.AFTER);
                                        say(notices, "mcp       " + mcp.socket() + McpWiring.PATH);
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public boolean placeWorkspaceFiles(
                                            final java.util.List<
                                                            org.fuin.porelo.agent.api.ContainerFile>
                                                    inWorkspace,
                                            final StartNotices notices) {
                                        return TaskLaunch.this.placeWorkspaceFiles(
                                                runner, selected, container, inWorkspace, notices);
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public boolean startClearance(final Project project) {
                                        return clearance()
                                                .startClearance(
                                                        runner, project, container, out, err);
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public StartResult setupFailed() {
                                        return cleanedUpAfter(
                                                runner,
                                                container,
                                                reporter,
                                                new StartResult.Failed(
                                                        StartRefusal.SETUP_FAILED,
                                                        java.util.List.of()),
                                                false);
                                    }
                                })
                        .run(
                                new HelpersToStart(
                                        at.project(),
                                        at.repository(),
                                        at.workspace(),
                                        at.toolFiles(),
                                        at.issued(),
                                        at.mcp(),
                                        heldPorts().containers(),
                                        startingBranch != null),
                                reporter.notices()));
    }

    /**
     * Keeps a host's task key and forge token, and the certificate past the task: refused here, a
     * start is removed rather than kept, since nobody worked in it yet.
     */
    private java.util.Optional<StartResult> keepHostTokens(
            final String container, final LaunchReporter reporter) {
        final Underway at = underway;
        return ended(
                new HostTokenKeeping(
                                new HostTokenKeeping.Ports() {
                                    /** {@inheritDoc} */
                                    @Override
                                    public void discarding(final boolean discarding) {
                                        TaskLaunch.this.discarding = discarding;
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public String keepSigning(
                                            final TaskCertification.Issued issued) {
                                        return new TaskSecrets(context)
                                                .keepSigning(
                                                        container,
                                                        new TaskSecrets.Signing(
                                                                issued.key().seedBase64(),
                                                                issued.certificate().line()));
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public boolean hostPresent() {
                                        return onHost();
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public String keepForgeToken(
                                            final @Nullable String certificate) {
                                        final String forgeToken =
                                                certificate == null
                                                        ? host.startUncertified(
                                                                request.task(), goesOnBranch())
                                                        : host.start(
                                                                request.task(),
                                                                certificate,
                                                                goesOnBranch());
                                        return forgeToken.isEmpty()
                                                ? ""
                                                : new TaskSecrets(context)
                                                        .keepForgeToken(container, forgeToken);
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public void keepCertificate(
                                            final TaskCertification.Issued issued)
                                            throws java.io.IOException {
                                        new TaskCertificateRecords(context)
                                                .keep(
                                                        request.task(),
                                                        System.getProperty("user.name", ""),
                                                        issued.certificate());
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public boolean startsUncertified(final StartNotices notices) {
                                        return TaskLaunch.this.startsUncertified(notices);
                                    }
                                })
                        .run(
                                new HostTokensToKeep(
                                        at.issued(),
                                        at.workspace() != null,
                                        options.startParts().parts().noAgent()),
                                reporter.notices()));
    }

    /**
     * Keeps what brings the task back after a reboot: its resume record, its description and its
     * tokens.
     */
    private java.util.Optional<StartResult> keepForReboot(
            final String container, final LaunchReporter reporter) {
        final McpWiring.Endpoint mcp = underway.mcp();
        return ended(
                new RebootKeeping(
                                new RebootKeeping.Ports() {
                                    /** {@inheritDoc} */
                                    @Override
                                    public void writeResumeRecord(final StartNotices notices) {
                                        TaskLaunch.this.writeResumeRecord(container, notices);
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public void saveState() {
                                        new TaskState(context).save(container);
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public String keepTokens() {
                                        return new TaskSecrets(context)
                                                .keep(
                                                        container,
                                                        TaskSecrets.fromRuntime(
                                                                context.paths()
                                                                        .tasks()
                                                                        .containerState(container)),
                                                        () -> existingTasks(container));
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public String keepMcpKey(final String key) {
                                        return new TaskSecrets(context).keepMcpKey(container, key);
                                    }
                                })
                        .run(
                                new RebootToKeep(mcp == null ? null : mcp.token()),
                                reporter.notices()));
    }

    /**
     * Begins the task's run at its pull request or at another task's waiting push, pinned at the
     * head it was named for; refused, the task is cleaned up and the refusal thrown.
     */
    private java.util.Optional<StartResult> beginRunAtPlace(
            final TaskRunner runner, final String container, final LaunchReporter reporter) {
        final StartNotices notices = reporter.notices();
        return ended(
                new RunBeginning(
                                new RunBeginning.Ports() {
                                    /** {@inheritDoc} */
                                    @Override
                                    public void begin(final RunPlace place) {
                                        options.runStarts().begin(container, place);
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public @Nullable String atPinnedHead(final RunPlace place) {
                                        return TaskLaunch.this.atPinnedHead(
                                                runner,
                                                container,
                                                place,
                                                underway.environmentCache());
                                    }

                                    /** {@inheritDoc} */
                                    @Override
                                    public void cleanUp(final int code) {
                                        settledByStop();
                                        cleanup.cleanUp(container, code, false, notices);
                                    }
                                })
                        .run(
                                new RunToBegin(
                                        recordedPlace,
                                        options.startParts().commit(),
                                        context.paths().tasks().containerState(container)),
                                notices));
    }

    /**
     * Takes the parts and place a start that brings a task back was given. Its parts never change:
     * a start naming other parts than the task recorded is refused as {@code RightsChanged}, and
     * one naming none keeps them. Its place stays too, but for a task at its own gate push moved to
     * its own pull request, which is then recorded. Porelo's own start rules are held against the
     * recorded parts again, so nothing that leads out is added to a task that reads another's work.
     *
     * @return Why it is refused, or null when the task may come back there.
     */
    private @Nullable String broughtBackAt(final String project, final String container)
            throws java.io.IOException {
        partsRefused = null;
        movedTo = null;
        final java.nio.file.Path state = context.paths().tasks().containerState(container);
        final org.fuin.porelo.gate.review.TaskParts kept;
        final RunPlace recordedAt;
        try {
            recordedAt = RunPlace.recordedPlace(context, container);
            final org.fuin.porelo.gate.review.TaskParts inState = RunPlace.partsIn(state);
            kept =
                    inState != null
                            ? inState
                            : RunPlace.partsIn(context.paths().tasks().taskRecord(container));
        } catch (IllegalStateException ex) {
            return "its record of what it may do does not read, so it is not started: "
                    + ex.getMessage();
        }
        if (kept == null) {
            return "it has no record of what it may do, as a task made by an older Porelo has"
                    + " none; remove it and start a new task";
        }
        final java.util.Optional<org.fuin.porelo.gate.review.TaskParts.Broken> broken =
                StartRules.broken(
                        kept,
                        !request.credentials().isEmpty(),
                        request.clearance(),
                        StartRules.takesChanges(project, recordedAt));
        if (broken.isPresent()) {
            partsRefused = new PartsRefused(broken.get());
            return StartRules.said(broken.get());
        }
        // A part the start does not name keeps the recorded one; only a part named otherwise is
        // a change.
        if (options.startParts().asked().changes(kept)) {
            partsRefused = new PartsRefused(null);
            return "RightsChanged: what it may do was fixed when it was first started and stays as"
                    + " it was; start a new task for other rights";
        }
        final RunPlace given = options.runPlace();
        if (given == null) {
            return null;
        }
        final RunPlace recorded = RunPlace.readFrom(state);
        if (recorded == null) {
            partsRefused = new PartsRefused(null);
            return "RightsChanged: it was started without a gate and has no place to work at;"
                    + " start a new task for one";
        }
        // The same place, whatever its run pinned there.
        if (java.util.Objects.equals(given.repository(), recorded.repository())
                && given.name().equals(recorded.name())
                && java.util.Objects.equals(given.pullRequest(), recorded.pullRequest())) {
            return null;
        }
        if (kept.worksOnItsOwn()
                && recorded.pullRequest() == null
                && given.pullRequest() != null
                && given.parts().worksOnItsOwn()) {
            // Its own gate push moved to its own pull request, with the parts it has: written once
            // nothing refuses the start.
            movedTo = new RunPlace(kept, null, given.name(), null, given.pullRequest());
            return null;
        }
        partsRefused = new PartsRefused(null);
        return "RightsChanged: it works at "
                + (recorded.pullRequest() != null ? recorded.pullRequest() : "its gate push")
                + ", which stays as it was; start a new task for another place";
    }

    /**
     * Moves the workspace of a task that reads another task's work to the head its run was just
     * pinned to, before its agent runs.
     *
     * @param runner Runs it in the container, as the agent's user.
     * @param container The task's container, running.
     * @param place The place its run began at.
     * @param environment What the start hands the container; empty where the container has it.
     * @return Why the workspace could not be moved, naming it, or {@code null} when it stands at
     *     the head or the place is no reviewer's.
     */
    private @Nullable String atPinnedHead(
            final TaskRunner runner,
            final String container,
            final RunPlace place,
            final java.util.Map<String, String> environment) {
        if (!place.parts().readsAnothersWork()) {
            return null;
        }
        final Path log =
                context.paths().tasks().containerState(container).resolve("workspace-pinned.log");
        boolean moved;
        String unended = "";
        try {
            // What an earlier run left is not what this one says, should the command not begin.
            java.nio.file.Files.deleteIfExists(log);
            final org.fuin.porelo.runtime.container.CommandOutcome outcome =
                    runner.execute(
                            container,
                            environment,
                            TaskWorkspace.pinnedHeadCommand(),
                            log,
                            context.limits().services(java.time.Duration.ofMinutes(2)));
            moved = outcome.done();
            unended = WorkspaceSetup.unended(outcome);
        } catch (java.io.IOException | RuntimeException ex) {
            // A runtime that could not run it, or a fetch past its time, leaves the head unreached.
            moved = false;
        }
        return moved
                ? null
                // Not the log's name: a task that only reads goes with it.
                : CredentialWiring.commandLogEnd(
                        context,
                        "the workspace "
                                + TaskWorkspace.MOUNT
                                + " of "
                                + container
                                + " could not be moved to the head its run was pinned to"
                                + unended,
                        log,
                        environment);
    }

    /**
     * Runs the agent against the prompt this task was started with.
     *
     * @param runner Runs the container.
     * @param selected The agent, or {@code null} when none is installed.
     * @param container Container name.
     * @param environment What the container was given, so the agent runs with the same.
     * @param notices Where what the run says goes, and how it ended.
     * @return {@link StartResult.Started} with the agent's own exit code, or why it did not run.
     */
    public StartResult runAgent(
            TaskRunner runner,
            @Nullable InstalledAgent selected,
            String container,
            java.util.Map<String, String> environment,
            StartNotices notices) {
        return agentRun.runAgent(runner, selected, container, environment, notices);
    }

    /**
     * Returns what this start's own run answered, read at its end.
     *
     * @return The result, or {@code null} when this start ran no agent.
     */
    public @Nullable RunResult runResult() {
        return agentRun.runResult();
    }

    /**
     * Says whether this start's own agent run began: its log restarted and its time limit open.
     *
     * @return {@code false} when the start ran no agent, or one refused before its run began.
     */
    public boolean runBegun() {
        return agentRun.runBegun();
    }

    /**
     * Returns how many of the run's lines were not sent to a caller that read too slowly.
     *
     * @return The count, 0 when nothing was followed or all was sent.
     */
    public long runLinesDropped() {
        return agentRun.runLinesDropped();
    }

    /**
     * Ends a run whose time limit passed as a stop ends a task.
     *
     * @param context The machine.
     * @param container The task.
     * @param minutes The limit that passed.
     * @param notices Where a failure is said, and what the stop left running.
     * @return Whether the stop went through: a task stopped, with nothing of it left running.
     * @see AgentRunSettling#endAtLimit
     */
    public static boolean endAtLimit(
            PoreloContext context, String container, int minutes, StartNotices notices) {
        return AgentRunSettling.endAtLimit(context, container, minutes, notices);
    }

    /**
     * Asks an agent for its definition.
     *
     * @param agent Its name, or {@code null}.
     * @param err Where a failure is reported.
     * @return The definition, or {@code null}.
     */
    org.fuin.porelo.agent.api.@Nullable AgentDefinition definitionOf(
            @Nullable String agent, PrintWriter err) {
        return agentRun.settling().definitionOf(agent, err);
    }

    /**
     * Keeps what a run leaves whose waiter is gone, as the wait for it would have.
     *
     * @param container The task.
     * @param definition Its agent's, or {@code null}.
     * @param err Where a failure is reported.
     */
    void settledOutcome(
            String container,
            org.fuin.porelo.agent.api.@Nullable AgentDefinition definition,
            PrintWriter err) {
        agentRun.settling().settledOutcome(container, definition, err);
    }

    /**
     * Ends a run whose waiter is gone as {@link #promptEnded} ends one that was waited on.
     *
     * @param container The task.
     * @param code The run's exit code.
     * @param out Where the removal is said.
     * @param err Where what survived it is said.
     * @return Whether its clean-up went through, or none was to do.
     */
    boolean settledRunEnded(
            final String container, final int code, final PrintWriter out, final PrintWriter err) {
        return agentRun.settling().settledRunEnded(container, code, out, err);
    }

    /**
     * Runs the prompt in a task that existed already and is up again, with the agent it was made
     * with.
     *
     * @param container The task's container, running.
     * @param rendered What shows the run to a person afterwards, given the agent; the daemon passes
     *     nothing.
     * @param notices Where what the run says goes, and how it ended.
     * @return {@link StartResult.BroughtBack} with the agent's own exit code, or why it did not
     *     run.
     */
    public StartResult runAgentInExisting(
            String container,
            java.util.function.@Nullable BiConsumer<InstalledAgent, String> rendered,
            StartNotices notices) {
        return ranUnlessStopped(
                () -> agentRun.runAgentInExisting(container, rendered, notices), notices);
    }

    /**
     * Says whether a start of this task without a prompt runs its agent: the task is unattended, so
     * nobody is at a terminal to go in, and what waits in its inbox is what the agent is for.
     *
     * @param container The task's container.
     * @return Whether its profile records the unattended mode.
     */
    public boolean continuesFromInbox(final String container) {
        return agentRun.continuesFromInbox(container);
    }

    /** Lets go of a task brought back for a run that its caller does not begin. */
    void runsNothing() {
        releaseReservation();
    }

    /**
     * Runs the agent of a task that existed already with the one fixed line that tells it to read
     * its inbox and go on, continuing its session where the agent can.
     *
     * @param container The task's container, running.
     * @param rendered What shows the run to a person afterwards, given the agent; the daemon passes
     *     nothing.
     * @param notices Where what the run says goes, and how it ended.
     * @return {@link StartResult.BroughtBack} with the agent's own exit code, or why it did not
     *     run.
     */
    public StartResult runAgentFromInbox(
            String container,
            java.util.function.@Nullable BiConsumer<InstalledAgent, String> rendered,
            StartNotices notices) {
        return ranUnlessStopped(
                () -> agentRun.runAgentFromInbox(container, rendered, notices), notices);
    }

    /** Runs the agent of a task brought back; a stop before its run began is the start's end. */
    private StartResult ranUnlessStopped(
            final java.util.function.Supplier<StartResult> run, final StartNotices notices) {
        final StartResult result;
        try {
            result = run.get();
        } catch (RuntimeException ex) {
            if (!stopped || agentRun.runBegun()) {
                throw ex;
            }
            return saidStopped(notices);
        }
        return stopped && !agentRun.runBegun() ? saidStopped(notices) : result;
    }

    private StartResult.Failed saidStopped(final StartNotices notices) {
        final StartResult.Failed ended = stoppedWhileStarting();
        notices.ended(ended);
        return ended;
    }

    /**
     * Writes down what this task is, for anything that asks about it later.
     *
     * <p>Fails the run only when a session end was chosen: that choice is read back from here
     * alone, so a task that started without it would end otherwise than it was asked to. Otherwise
     * never: a task that cannot describe itself is worse than one that can, and far better than one
     * that did not start.
     *
     * <p>A task another task started records its parent.
     *
     * @param container Container name.
     * @param selected The agent, or {@code null} when the task has none.
     * @param branch Ref the work goes to, or {@code null}.
     * @param view What its virtual screen holds, or {@code null} for a task without one.
     * @param notices Where a failure to record is said.
     * @throws TaskRecords.ProfileNotKept When a session end was chosen and cannot be recorded.
     */
    private void writeProfile(
            String container,
            @Nullable InstalledAgent selected,
            @Nullable String branch,
            org.fuin.porelo.wire.@Nullable ViewKind view,
            StartNotices notices) {
        records.writeProfile(
                container,
                new org.fuin.porelo.wire.TaskProfile(
                        org.fuin.porelo.wire.TaskProfile.VERSION,
                        selected == null ? null : selected.definition().name(),
                        request.mode(),
                        request.prompt(),
                        branch,
                        java.time.Instant.now().toString(),
                        request.clearance(),
                        null,
                        servingName,
                        model.model(),
                        forgeBranch,
                        subagents,
                        request.parent(),
                        model.from(),
                        model.label().isEmpty() ? null : model.label(),
                        request.named(),
                        ownSettingsHash.isEmpty() ? null : ownSettingsHash,
                        options.callerKey(),
                        request.effort(),
                        request.stopOnExit(),
                        request.endWithAgent(),
                        request.conversation(),
                        request.whenSettled(),
                        view,
                        options.readable()),
                notices);
    }

    /**
     * Starts the task's work record and writes the event log's {@code started} event for a task
     * another task started, once it runs.
     *
     * @param container Container name.
     * @param project Its project.
     * @param selected The agent, or {@code null} when the task has none.
     * @param notices Where a failure to record is said.
     */
    private void recordStart(
            String container,
            Project project,
            @Nullable InstalledAgent selected,
            StartNotices notices) {
        // As it stands once the run began there: with the state and the number it was pinned with.
        final RunPlace begun =
                recordedPlace == null ? null : RunPlace.recordedPlace(context, container);
        records.recordStart(
                container,
                project.name(),
                workedOn == null ? null : workedOn.name(),
                values,
                selected == null ? null : selected.definition().name(),
                model.model(),
                model.from(),
                request.effort(),
                options.callerKey(),
                options.startParts().parts(),
                begun == null ? recordedPlace : begun,
                TaskProtection.of(
                        project.runtime().word(),
                        TaskLacks.read(context.paths().tasks().containerState(container))
                                .orElse(null)),
                request.parent(),
                notices);
    }

    /**
     * Records a helper, so a resumed task can start the same thing rather than guess at it.
     *
     * @param name Helper name, matching its pid file.
     * @param command How it was started.
     * @param environment Extra variables it was given.
     * @param phase Whether it has to be up before the container, or needs the running container.
     */
    private void recordHelper(
            String name,
            java.util.List<String> command,
            java.util.Map<String, String> environment,
            String phase) {
        startedHelpers.add(
                new TaskHelpers.Helper(
                        name,
                        java.util.List.copyOf(command),
                        java.util.Map.copyOf(environment),
                        phase));
    }

    private Project project(PrintWriter out, PrintWriter err) {
        // A key this Porelo does not know is refused by the reader, with its line.
        return context.projectReader().read(request.projectFile());
    }

    /**
     * Settles how many subagents the task's agent may run at the same time: {@code --subagents},
     * else the project's {@code limits.subagents}, else none.
     *
     * @param project The project.
     * @param notices Where the number is said and a number below none is refused.
     * @return {@code false} when refused.
     */
    private boolean settleSubagents(Project project, StartNotices notices) {
        return !printed(subagentsSettled(project, notices), notices);
    }

    /**
     * Settles the number of subagents as {@link #settleSubagents} does, saying it.
     *
     * @param project The project.
     * @param notices Where the number is said.
     * @return Why a number below none is refused, or {@code null} once it is settled.
     */
    private StartResult.@Nullable Refused subagentsSettled(Project project, StartNotices notices) {
        final Integer flag = request.subagents();
        if (flag != null && flag < 0) {
            return new StartResult.Refused(
                    StartRefusal.WRONG_USE,
                    java.util.List.of("--subagents takes 0 or more, not " + flag),
                    true);
        }
        subagents = flag != null ? flag : project.limits().subagents();
        final String from = subagentsFrom(flag);
        subagentsAsked = from + " " + subagents;
        notices.notice(
                Notice.said(
                        "subagents      "
                                + (subagents == 0 ? "none" : subagents + " at the same time")
                                + (subagents == 0 && from.equals("limits.subagents")
                                        ? ""
                                        : " (from " + from + ")")));
        return null;
    }

    /**
     * Says where a start's number of subagents comes from, as a refusal names it.
     *
     * @param flag Value of {@code --subagents}, or {@code null}.
     * @return The option or the key.
     */
    /**
     * Says why a start that reads found nothing it could read.
     *
     * @param readOnly Whether the start reads one repository only.
     * @param repository That repository.
     * @param project The project.
     * @return The line.
     */
    static String nothingToRead(
            final boolean readOnly, final String repository, final String project) {
        return (readOnly
                        ? "repository '" + repository + "' could not be read here"
                        : "no repository of '" + project + "' could be read here")
                + ", so this task would have nothing to"
                + " read; fix what is said above and start again";
    }

    /**
     * Whether a start's own agent must be able to certify its task before the workspace's
     * credential is held: on a host, for a task with a workspace, unless the start drew a key the
     * person certified ahead, which certifies the task itself.
     *
     * @param workspace Whether the start opened a workspace.
     * @param host Whether this machine is a host.
     * @param drawn Whether the start drew a key from a stock.
     * @return Whether the agent must certify.
     */
    static boolean agentMustCertify(
            final boolean workspace, final boolean host, final boolean drawn) {
        return workspace && host && !drawn;
    }

    static String subagentsFrom(@Nullable Integer flag) {
        return flag != null ? "--subagents" : "limits.subagents";
    }

    /**
     * Refuses a start with an effort its agent does not list, or with one and no agent.
     *
     * @param agent The task's agent, or {@code null}.
     * @param notices Where the refusal is said.
     * @return {@code true} when refused.
     */
    private boolean refusesEffort(@Nullable InstalledAgent agent, StartNotices notices) {
        return printedRefusal(effortRefusal(agent), notices);
    }

    /**
     * Says why a start's effort is refused for its agent, as {@link #effortRefused} says it.
     *
     * @param agent The task's agent, or {@code null}.
     * @return Why, or {@code null} when none was asked or the agent lists it.
     */
    private @Nullable String effortRefusal(@Nullable InstalledAgent agent) {
        return effortRefused(agent == null ? null : agent.definition(), request.effort());
    }

    /**
     * Prints a refusal of what was asked, for the parts of a start that still end on a boolean.
     *
     * @param detail Why, or {@code null} for none.
     * @param notices Where it is said.
     * @return Whether there was one.
     */
    private static boolean printedRefusal(
            final @Nullable String detail, final StartNotices notices) {
        if (detail == null) {
            return false;
        }
        return printed(
                new StartResult.Refused(StartRefusal.WRONG_USE, java.util.List.of(detail), true),
                notices);
    }

    /**
     * Says why an agent cannot be started with a reasoning effort, if it cannot, in the words every
     * interface refuses it with.
     *
     * @param definition The task's agent, or {@code null} for a task no agent runs in.
     * @param effort The effort asked for, or {@code null} for none.
     * @return The refusal, or {@code null} when none was asked or the agent lists it.
     */
    public static @Nullable String effortRefused(
            org.fuin.porelo.agent.api.@Nullable AgentDefinition definition,
            @Nullable String effort) {
        if (effort == null) {
            return null;
        }
        if (definition == null) {
            return "no agent runs in this task, so the effort "
                    + effort
                    + " would change nothing; start it without --effort";
        }
        try {
            definition.effort().argumentsFor(definition.name(), effort);
            return null;
        } catch (org.fuin.porelo.agent.api.AgentException ex) {
            return String.valueOf(ex.getMessage())
                    + (definition.effort().values().isEmpty()
                            ? "; start it without --effort"
                            : "; start it with one of those, or without --effort");
        }
    }

    /**
     * Refuses a task whose agent cannot hold it to its number of subagents.
     *
     * @param agent The task's agent.
     * @param notices Where the refusal is said.
     * @return {@code true} when refused.
     */
    private boolean refusesSubagents(InstalledAgent agent, StartNotices notices) {
        return printedRefusal(subagentsRefusal(agent), notices);
    }

    /**
     * Says why a task's agent cannot hold it to its number of subagents, if it cannot.
     *
     * @param agent The task's agent.
     * @return Why, or {@code null} when its adapter can enforce the number.
     */
    private @Nullable String subagentsRefusal(InstalledAgent agent) {
        return subagentsRefused(agent.definition(), subagents, subagentsAsked);
    }

    /**
     * Says why an agent cannot be started for a number of subagents, if it cannot.
     *
     * @param definition The agent's definition.
     * @param subagents The most subagents the task allows at the same time.
     * @param asked Where the number came from, as the person wrote it.
     * @return Why not, or {@code null} when its adapter can enforce the number.
     */
    static @Nullable String subagentsRefused(
            org.fuin.porelo.agent.api.AgentDefinition definition, int subagents, String asked) {
        if (definition.subagents().enforces(subagents)) {
            return null;
        }
        return definition.name()
                + " can only switch its subagents off, so it can enforce 0 and not "
                + asked
                + "; start it with --subagents 0, or with an agent whose definition declares"
                + " 'subagents: count'";
    }

    /**
     * Returns the agent a start works with: the one named, else the one a person chooses when
     * several are installed, asked once and kept for the rest of the start.
     *
     * @param installed The installed agents' names.
     * @param named The one named, or {@code null}.
     * @param offer Who is asked.
     * @param chosen Where the choice is kept for this start.
     * @return The name, or {@code null} to leave it to the agent choice, which takes the only one
     *     or refuses.
     */
    static @Nullable String agentName(
            final java.util.List<String> installed,
            final @Nullable String named,
            final Offer offer,
            final @Nullable String[] chosen) {
        return AgentSelection.agentName(installed, named, offer, chosen);
    }

    private static java.util.List<org.fuin.porelo.agent.api.McpServer> mcpServers(
            final CredentialWiring.@Nullable CredentialPlumbing plumbing) {
        return plumbing == null ? java.util.List.of() : plumbing.mcpServers();
    }

    /**
     * Writes whatever the agent needs before it will run in a container it has never seen.
     *
     * <p>A vendor's tool expects to have been used once already - a wizard answered, a folder
     * trusted, a credential where its own login would have put it. None of that exists in a fresh
     * container, so the tool stops and asks a person. The agent says what to write; this writes it,
     * understanding none of it.
     *
     * <p>A file in the workspace waits for its checkout, which refuses to overwrite a file its
     * repository tracks: placed before, it stopped the checkout, and the workspace was left without
     * the push that reaches the gate.
     *
     * @param runner Runs the container.
     * @param agent The selected agent, or {@code null}.
     * @param container Container name.
     * @param environment Variables already prepared for the task.
     * @param mcpServers The MCP servers outside of Porelo the task reaches.
     * @param notices Where progress and problems are said.
     * @return The files in the workspace, still to be placed once it is checked out; {@code null}
     *     when the files could not be placed for an agent started attended, whose setup is the only
     *     place it hears its number of subagents, and the task must not start then.
     */
    private java.util.@org.jspecify.annotations.Nullable List<
                    org.fuin.porelo.agent.api.ContainerFile>
            placeAgentFiles(
                    TaskRunner runner,
                    org.fuin.porelo.agent.api.@org.jspecify.annotations.Nullable InstalledAgent
                            agent,
                    String container,
                    java.util.Map<String, String> environment,
                    java.util.List<org.fuin.porelo.agent.api.McpServer> mcpServers,
                    StartNotices notices) {

        if (agent == null) {
            return java.util.List.of();
        }
        final String variable = credentials().tokenVariable(agent);
        final String named = variable == null ? null : environment.get(variable);
        // An empty token rather than an early return. Two of the three files an agent declares
        // - onboarding done, this folder is trusted - have nothing to do with a credential, and
        // returning here withheld those too: somebody who starts a task without one and logs in
        // inside it met every dialog this requirement exists to remove. What to write without a
        // token is the agent's own decision, made against a blank one, not Porelo's to infer.
        final String token = named == null ? "" : named;
        try {
            final SelectedProvider selection = credentials().provider(agent);
            final var files =
                    agent.containerSetup(
                            new org.fuin.porelo.agent.api.SetupContext(
                                    token,
                                    credentials().credentialType(agent),
                                    TaskWorkspace.MOUNT,
                                    wiring().endpointFor(agent, heldPorts().broker()),
                                    selection == null ? "" : selection.name(),
                                    subagents,
                                    mcpServers));
            final java.util.List<org.fuin.porelo.agent.api.ContainerFile> inWorkspace =
                    files.stream()
                            .filter(file -> file.path().startsWith(TaskWorkspace.MOUNT + "/"))
                            .toList();
            for (final var file : files) {
                if (!inWorkspace.contains(file)) {
                    runner.place(container, file);
                }
            }
            if (files.size() > inWorkspace.size()) {
                notices.notice(
                        Notice.said(
                                "prepared  "
                                        + (files.size() - inWorkspace.size())
                                        + " file(s) the agent needs to start"
                                        + " without being asked"));
            }
            return inWorkspace;
        } catch (java.io.IOException | RuntimeException ex) {
            return agentFilesFailed(agent, ex, notices) ? null : java.util.List.of();
        }
    }

    /**
     * Writes the settings files the project's build tools need, as their adapters answered them.
     *
     * @param runner Runs the container.
     * @param container Container name.
     * @param files What {@link ToolSettings} answered.
     * @param notices Where progress and problems are said.
     * @return {@code false} when they could not be placed: a build without them asks hosts the
     *     egress refuses, so the task must not start.
     */
    private boolean placeToolSettings(
            TaskRunner runner,
            String container,
            java.util.List<org.fuin.porelo.agent.api.ContainerFile> files,
            StartNotices notices) {
        if (files.isEmpty()) {
            return true;
        }
        try {
            for (final var file : files) {
                runner.place(container, file);
            }
        } catch (java.io.IOException | RuntimeException ex) {
            warn(
                    notices,
                    StartLines.PREFIX
                            + "could not place the build tools' settings: "
                            + ex.getMessage());
            return false;
        }
        notices.notice(
                Notice.said(
                        "prepared  "
                                + files.size()
                                + " settings file(s) for the build tools' repositories"));
        notices.flush();
        return true;
    }

    /**
     * Writes the agent's files in the workspace, once it is checked out.
     *
     * @param runner Runs the container.
     * @param agent The selected agent, or {@code null}.
     * @param container Container name.
     * @param files What {@link #placeAgentFiles} left for the workspace.
     * @param notices Where progress and problems are said.
     * @return {@code false} when they could not be placed and the task must not start, as {@link
     *     #placeAgentFiles} answers it.
     */
    private boolean placeWorkspaceFiles(
            TaskRunner runner,
            org.fuin.porelo.agent.api.@org.jspecify.annotations.Nullable InstalledAgent agent,
            String container,
            java.util.List<org.fuin.porelo.agent.api.ContainerFile> files,
            StartNotices notices) {
        if (agent == null || files.isEmpty()) {
            return true;
        }
        if (request.reads()) {
            // Its workspace is mounted read only, so a copy into it fails and, attended, refused
            // the start; the agent asks what these would have answered, which is said once here.
            notices.notice(
                    Notice.said(
                            "skipped   "
                                    + files.size()
                                    + " file(s) the agent wants in "
                                    + TaskRepositories.MOUNT
                                    + ", which a task that reads its project cannot write; it may ask"
                                    + " what they answer"));
            notices.flush();
            return true;
        }
        try {
            for (final var file : files) {
                runner.place(container, file);
            }
            notices.notice(
                    Notice.said(
                            "prepared  "
                                    + files.size()
                                    + " file(s) in the workspace the agent needs to start"
                                    + " without being asked"));
            return true;
        } catch (java.io.IOException | RuntimeException ex) {
            return !agentFilesFailed(agent, ex, notices);
        }
    }

    /**
     * Says that the agent's files could not be placed.
     *
     * @param agent The selected agent.
     * @param ex What went wrong.
     * @param notices Where it is said.
     * @return Whether the task must not start: an agent started attended hears its number of
     *     subagents only from these files.
     */
    private boolean agentFilesFailed(
            org.fuin.porelo.agent.api.InstalledAgent agent, Exception ex, StartNotices notices) {
        notices.notice(
                Notice.warning(
                        StartLines.PREFIX
                                + "could not prepare the agent's files: "
                                + ex.getMessage()));
        if (request.mode() == org.fuin.porelo.wire.TaskMode.AGENT) {
            // Started attended, its agent has no run request: without its setup it would run
            // with its subagents as its own default has them, not as the task asks.
            warn(
                    notices,
                    StartLines.PREFIX
                            + agent.name()
                            + " is started attended and hears how many subagents it may run ("
                            + (subagents == 0 ? "none" : subagents + " at the same time")
                            + ") only from these files, so the task is not started without"
                            + " them");
            return true;
        }
        // Otherwise not fatal: the run request carries the number, and the agent only asks the
        // questions this would have answered. Saying so beats a task that looks wired up and
        // then stops for input.
        notices.flush();
        return false;
    }

    /**
     * Makes sure podman will run Porelo's hooks, repairing what a command may repair.
     *
     * @param notices Where a repair and a refusal are said.
     * @return {@code true} if a task may start.
     */
    private boolean hooksReady(StartNotices notices) {
        return machineCheck().hooksReady(notices);
    }

    /**
     * Writes down what this run started, so the task can be resumed after it is stopped.
     *
     * @param container Container name.
     * @param err Where a failure is reported.
     */
    private java.util.Set<String> existingTasks(String container) {
        final java.util.Set<String> existing = new java.util.HashSet<>();
        existing.add(container);
        context.containers().poreloTasks().forEach(task -> existing.add(task.name()));
        return existing;
    }

    private void writeResumeRecord(String container, StartNotices notices) {
        records.writeResumeRecord(container, startedHelpers, notices);
    }

    /**
     * Says how to sign in, for an agent that has a sign-in of its own: the way out a person is told
     * first, because the other one - a shell - is where an agent with no credential says "Not
     * logged in".
     *
     * @param agent The agent, or {@code null}.
     * @return The sentence, ending in a space, or "".
     */
    private java.util.List<String> signInCommand(@Nullable InstalledAgent agent) {
        final AgentChoice.SignInWays ways = agentSelection.signInWays(agent);
        if (!ways.login().isEmpty()) {
            return ways.login();
        }
        if (!ways.importing().isEmpty()) {
            return ways.importing();
        }
        final SelectedProvider selection = agent == null ? null : credentials().provider(agent);
        final org.fuin.porelo.agent.api.ProviderDefinition provider =
                selection == null ? null : context.providers().get(selection.name());
        return StartCredentialRefusals.nextCommand(
                provider, agent == null ? "" : credentials().credentialLabel(agent));
    }

    private String signIn(@Nullable InstalledAgent agent) {
        final AgentChoice.SignInWays ways = agentSelection.signInWays(agent);
        if (!ways.none()) {
            final String said = ways.say();
            return Character.toUpperCase(said.charAt(0)) + said.substring(1) + "; ";
        }
        final SelectedProvider selection = agent == null ? null : credentials().provider(agent);
        final org.fuin.porelo.agent.api.ProviderDefinition provider =
                selection == null ? null : context.providers().get(selection.name());
        return StartCredentialRefusals.nextStep(
                StartCredentialRefusals.nextCommand(
                        provider, agent == null ? "" : credentials().credentialLabel(agent)));
    }

    /**
     * Returns the remedy for a credential a start lacks: the command a refusal would name, run on
     * this terminal, and the credential looked for again after.
     *
     * @param unavailable What is missing, as the refusal says it.
     * @param command The command's arguments after {@code porelo}.
     * @param holds Whether the credential is there.
     * @return The remedy.
     */
    Offer.Remedy credentialRemedy(
            final String unavailable,
            final java.util.List<String> command,
            final java.util.function.BooleanSupplier holds) {
        return credentialChecks.credentialRemedy(unavailable, command, holds);
    }

    private boolean refusesCredential(
            org.fuin.porelo.agent.api.@Nullable InstalledAgent agent, StartNotices notices) {
        return credentialChecks.refusesCredential(agent, notices);
    }

    private StartResult.@Nullable Refused credentialRefusal(
            org.fuin.porelo.agent.api.@Nullable InstalledAgent agent) {
        return credentialChecks.credentialRefusal(agent);
    }

    /**
     * A refusal whose lines were said already, as notices: it names its reason and prints nothing
     * more.
     *
     * @param reason Why.
     * @return The refusal, with no lines of its own.
     */
    private static StartResult.Refused said(final StartRefusal reason) {
        return new StartResult.Refused(reason, java.util.List.of(), false);
    }

    /**
     * Prints a refusal, for the parts of a start that still end on a boolean.
     *
     * @param refused The refusal, or {@code null} for none.
     * @param notices Where its lines are said, each as a warning.
     * @return Whether there was one.
     */
    static boolean printed(
            final StartResult.@Nullable Refused refused, final StartNotices notices) {
        if (refused == null) {
            return false;
        }
        warn(notices, StartLines.lines(refused).toArray(String[]::new));
        return true;
    }

    /** The provider the agent this start took was found signed in to; a flag still wins. */
    private @Nullable String foundProvider() {
        final AgentChoice.Choice decision = agentSelection.decision();
        if (decision == null) {
            return null;
        }
        final String chosenAgent = agentSelection.chosenAgent();
        if (chosenAgent == null) {
            return decision.provider();
        }
        final AgentChoice.Found chosen = decision.foundBy(chosenAgent);
        return chosen == null ? null : chosen.provider();
    }

    /**
     * Checks a new start's credentials before the daemon asks an upstream for a host key, saying
     * what refuses it as notices.
     *
     * <p>The refusal's lines are said once, as the check finds it; the answer names the reason, and
     * the typed values the daemon reads ({@link #credentialRefusal()}, {@link
     * #credentialCheckCode()}) are filled from it in one place.
     *
     * @param notices Where progress and the refusal's lines go.
     * @return The refusal, with the reason, or empty when the credentials are ready or the start
     *     has none to check.
     */
    public java.util.Optional<StartResult.Refused> credentialsReady(final StartNotices notices) {
        credentialCheckCode = 69;
        credentialRefusal = null;
        credentialsFound = null;
        if (request.dryRun()) {
            return java.util.Optional.empty();
        }
        // A project file or repository the start cannot settle is the launch's own refusal, in
        // its own order (a task name it would refuse first); the credential gate answers only for
        // credentials.
        final Project project;
        final org.fuin.porelo.core.project.Repository repository;
        try {
            project = context.projectReader().read(request.projectFile());
            repository = chosenRepository(project);
        } catch (ProjectException ex) {
            return java.util.Optional.empty();
        }
        if (classInFiles(project) != null) {
            // The launch's own refusal too, before a credential is asked for.
            return java.util.Optional.empty();
        }
        workedOn = repository;
        final NoticeWriter out = NoticeWriter.of(notices, Notice.Stream.OUT);
        final NoticeWriter err = NoticeWriter.of(notices, Notice.Stream.ERR);
        try (PersonWait.Within _ = PersonWait.start(() -> alreadyNamed(project))) {
            final StartRefusal refusal =
                    credentialRefusal(
                            project,
                            request.projectFile(),
                            repository,
                            new LaunchReporter(notices, out, err));
            if (refusal == null) {
                credentialsFound = new CredentialsFound(project, request.projectFile(), repository);
            }
            return java.util.Optional.ofNullable(refusal)
                    .map(reason -> new StartResult.Refused(reason, java.util.List.of(), false));
        } finally {
            out.flush();
            err.flush();
        }
    }

    /**
     * Returns the ordinary refusal's exit code when credential preflight did not raise a typed
     * error.
     */
    public int credentialCheckCode() {
        return credentialCheckCode;
    }

    /** A start refused before making anything because its model credential cannot be read. */
    public record CredentialRefusal(String agent, boolean locked, @Nullable String running) {}

    /**
     * Returns the host's refusal of the start in its own words, or null when the host refused
     * nothing.
     */
    public @Nullable String hostRefusal() {
        return hostRefusal;
    }

    /** Returns the credential refusal, or null when the start was not refused for it. */
    public @Nullable CredentialRefusal credentialRefusal() {
        return credentialRefusal;
    }

    /** Refuses every missing non-model credential before considering a wait on the agent. */
    private boolean refusesOtherCredentials(
            Project project, org.fuin.porelo.wire.TaskMode mode, StartNotices notices) {
        return taken(credentialChecks.refusesOtherCredentials(project, mode, notices));
    }

    /**
     * A stopped container keeps its agent; checking its recorded provider needs no installed
     * adapter.
     */
    private boolean refusesRecordedCredentials(
            org.fuin.porelo.wire.TaskProfile profile,
            String container,
            Project project,
            org.fuin.porelo.wire.TaskMode mode,
            LaunchReporter reporter) {
        return taken(
                credentialChecks.refusesRecordedCredentials(
                        profile, container, project, mode, reporter));
    }

    /** Keeps terminal remedies and words on the same gate the daemon reads as values. */
    private boolean refusesStartCredentials(
            @Nullable InstalledAgent agent,
            Project project,
            org.fuin.porelo.wire.TaskMode mode,
            LaunchReporter reporter) {
        return taken(credentialChecks.refusesStartCredentials(agent, project, mode, reporter));
    }

    /**
     * Keeps what a check recorded of a refused credential where the daemon reads it.
     *
     * @param verdict What the check found.
     * @return Whether it refuses the start.
     */
    private boolean taken(StartCredentialChecks.Verdict verdict) {
        if (verdict.credential() != null) {
            credentialRefusal = verdict.credential();
        }
        return verdict.refuses();
    }

    private CredentialChoice credentials() {
        if (credentials == null) {
            credentials =
                    new CredentialChoice(
                                    context,
                                    request.providerName() != null
                                            ? request.providerName()
                                            : foundProvider(),
                                    request.credentialType(),
                                    request.agentName())
                            .offering(options.offer());
        }
        return credentials;
    }

    /**
     * Tries to buy a token with a credential of the kind the broker buys with, once, before
     * anything exists.
     *
     * @param name The credential's vault entry.
     * @return Why it could not be bought, or {@code null} when it could or is not of that kind.
     */
    private @Nullable String purchaseRefused(String name) {
        final org.fuin.porelo.vault.VaultEntry entry =
                context.namedCredentials().map(stored -> stored.get(name)).orElse(null);
        if (entry != null && org.fuin.porelo.vault.oauth.Grants.isGrant(entry.type())) {
            // Only whether a person has granted it: spending it here could rotate it under the
            // broker.
            final boolean granted = credentialChecks.authorizationStored(name);
            return granted
                    ? null
                    : "nobody has granted it yet; a person authorizes it once with 'porelo vault authorize "
                            + name
                            + "'";
        }
        if (entry == null || !org.fuin.porelo.vault.oauth.TokenPurchase.KIND.equals(entry.type())) {
            return null;
        }
        try {
            new org.fuin.porelo.vault.oauth.TokenPurchase(
                            org.fuin.porelo.vault.oauth.TokenPurchase.Client.of(
                                    entry.value(), entry.settings()),
                            org.fuin.porelo.app.model.EntryService.reached(
                                    context,
                                    name,
                                    org.fuin.porelo.core.net.TrustedCertificates.http(
                                            org.fuin.porelo.core.net.TrustedCertificates.file(
                                                    context.paths().xdg()),
                                            context.limits()
                                                    .services(java.time.Duration.ofSeconds(30)),
                                            org.fuin.porelo.core.process.RunningTelemetry
                                                    .observer())),
                            java.time.Clock.systemUTC())
                    .current();
            return null;
        } catch (IllegalArgumentException ex) {
            return ex.getMessage();
        } catch (org.fuin.porelo.vault.oauth.TokenPurchase.Refused ex) {
            return ex.getMessage();
        }
    }

    /** Keeps the landed work this start names as its base, or settles another. */
    private @Nullable TaskBase landedOr(
            final org.fuin.porelo.gate.GitGate gate,
            final Project project,
            final org.fuin.porelo.core.project.Repository repository,
            final StartNotices notices,
            final java.util.function.Supplier<@Nullable TaskBase> other) {
        final GoesOnIn going = goesOn;
        if (going != null) {
            gate.goOnIn(request.task(), going.branch(), going.head());
            if (options.startParts().changes() != null) {
                gate.keepsStartingHead(request.task(), going.branch(), going.head());
            }
            undo.add(
                    () -> {
                        if (!taskMade || forgotten) {
                            takeBackGoingOn(gate, request.task(), going, notices);
                        }
                    });
            // Before its first mirror this machine could not tell.
            if (SourceStart.ofSubtreesAt(context, project, repository, going.head())) {
                throw new ProjectException(TaskBranch.OF_SUBTREES);
            }
            return new TaskBase(going.branch(), TaskBase.PULL_REQUEST);
        }
        if (request.fromLanded() == null) {
            return other.get();
        }
        final org.fuin.porelo.gate.GitGate.Landed kept = workspace().keepLandedWork(gate);
        undo.add(
                () -> {
                    if (!taskMade || forgotten) {
                        takeBackBase(gate, request.task(), kept.commit(), notices);
                    }
                });
        baseBehind = gate.behind(kept.commit());
        return new TaskBase(kept.branch(), TaskBase.LANDED);
    }

    /**
     * Returns the branch asked for, else for a start in a local checkout the one checked out there,
     * so a start through the daemon begins where one typed in the checkout does.
     */
    private @Nullable TaskBase checkoutsBranch(
            final Project project,
            final org.fuin.porelo.core.project.Repository repository,
            final @Nullable TaskBase asked) {
        final java.nio.file.Path own = OnlineStart.checkout(context, project, repository);
        if (own != null) {
            if (asked != null) {
                return asked;
            }
            if (!java.nio.file.Files.isDirectory(own)) {
                throw new ProjectException(
                        "the checkout "
                                + own
                                + " is no longer there to say the starting branch; name one with"
                                + " --from");
            }
            return TaskBase.checkedOut(context, own);
        }
        final String checkout = repository.upstream();
        if (asked != null || project.securityClass() == SecurityClass.ONLINE) {
            return asked;
        }
        return checkout != null && WorkTarget.intoCheckout(context, project, repository)
                ? TaskBase.requested(context, project, repository, Path.of(checkout), null)
                : tasksBranchOf(project, repository);
    }

    /**
     * Returns the task's branch the checkout stands on that a named project's repository is, for a
     * start that says no branch: through the daemon it goes on there as one typed in the checkout
     * does. {@code null} for every other branch, for which the project and its mirror decide.
     */
    private @Nullable TaskBase tasksBranchOf(
            final Project project, final org.fuin.porelo.core.project.Repository repository) {
        final String upstream = repository.upstream();
        final Path place =
                upstream != null
                        ? org.fuin.porelo.gate.SourceInputs.isLocal(upstream)
                                ? Path.of(upstream)
                                : null
                        : request.projectFile().toAbsolutePath().getParent();
        if (place == null || !java.nio.file.Files.isDirectory(place)) {
            return null;
        }
        final String branch = TaskBase.branchOf(context.runner(), place);
        return branch != null && branch.startsWith("porelo/")
                ? TaskBase.requested(context, project, repository, place, null)
                : null;
    }

    /**
     * Tells whether a start works at a pull request or another task's push, where the task's branch
     * its checkout stands on is no part of its work. An online start there is refused as any other.
     */
    private boolean worksElsewhere(final Project project, final @Nullable TaskBase from) {
        return from != null
                && from.tasksBranchCheckedOut()
                && project.securityClass() != SecurityClass.ONLINE
                && ReviewerStart.reviewing(options.startParts().parts());
    }

    /** Settles the starting branch, which for an online task holds all its checkout's does. */
    private @Nullable TaskBase branchOf(
            final Project project,
            final org.fuin.porelo.core.project.Repository repository,
            final org.fuin.porelo.gate.GitGate gate,
            final @Nullable TaskBase asked,
            final StartNotices notices) {
        final Path mirror = gate.mirror();
        final boolean chooses = OnlineStart.choosesBranch(project, repository.name());
        final String named = request.branch();
        if (chooses && named == null && forgeBranch != null && !forgeBranch.startsWith("porelo/")) {
            OnlineStart.refuseDefaultBranch(context, mirror, forgeBranch);
        }
        final TaskBase from = checkoutsBranch(project, repository, asked);
        final TaskBase chosen =
                TaskBase.select(
                        context,
                        project,
                        mirror,
                        chooses
                                        && asked == null
                                        && named != null
                                        && TaskBase.holds(context, mirror, named)
                                // Its work can only be added to that branch, so it starts there.
                                ? new TaskBase(named, TaskBase.BRANCH)
                                : worksElsewhere(project, from) ? null : from);
        if (chosen != null && chosen.tasksBranchCheckedOut()) {
            keepCheckoutsBase(gate, chosen, notices);
            return chosen;
        }
        final Path checkout = OnlineStart.checkout(context, project, repository);
        if (chosen != null && checkout != null) {
            OnlineStart.requirePublished(context, checkout, mirror, chosen.branch());
        }
        return chosen;
    }

    /** Has the gate keep the commit of the task's branch the checkout stands on, or refuses. */
    private void keepCheckoutsBase(
            final org.fuin.porelo.gate.GitGate gate,
            final TaskBase chosen,
            final StartNotices notices) {
        final Path checkout =
                java.util.Objects.requireNonNull(
                        chosen.checkout(), "a branch checked out has its checkout");
        final String commit;
        try {
            commit = gate.keepCheckoutsBase(request.task(), checkout, chosen.branch());
        } catch (final org.fuin.porelo.gate.GateException ex) {
            throw new ProjectException(
                    "the commit of '"
                            + chosen.branch()
                            + "' could not be taken from your checkout "
                            + checkout
                            + ": "
                            + ex.getMessage());
        }
        undo.add(
                () -> {
                    if (!taskMade || forgotten) {
                        takeBackBase(gate, request.task(), commit, notices);
                    }
                });
    }

    /**
     * Returns the base the task's work is reviewed against: at a pull request the head it started
     * from, which the gate keeps with each push, so the pull request's own commits are not shown as
     * the task's.
     */
    private TaskBase reviewedFrom(final TaskBase chosen) {
        final org.fuin.porelo.app.model.StartParts.Changes changes = options.startParts().changes();
        if (changes == null || chosen.kept() && !chosen.tasksBranchCheckedOut()) {
            return chosen;
        }
        final String from = changes.pullRequest().branch();
        return new TaskBase(
                from != null && org.fuin.porelo.core.project.BranchScheme.refFormat(from)
                        ? from
                        : chosen.branch(),
                TaskBase.PULL_REQUEST);
    }

    /** Keeps with the task and its gate where the work goes and the class the start chose. */
    private void recordTarget(final Path state, final Path mirror) {
        final WorkTarget target =
                WorkTarget.ofStart(
                        context,
                        underway.project(),
                        underway.repository(),
                        java.util.Objects.requireNonNullElse(forgeBranch, ""),
                        request.checkout() != null);
        if (target == null) {
            return;
        }
        final org.fuin.porelo.app.model.StartParts.Changes changes = options.startParts().changes();
        final WorkTarget kept = changes == null ? target : target.meantFor(changes.pullRequest());
        kept.writeTo(state);
        kept.writeForGate(mirror, request.task());
        undo.add(
                () -> {
                    if (!taskMade || forgotten) {
                        WorkTarget.takeBackForGate(mirror, request.task());
                    }
                });
    }

    private @Nullable String goesOnBranch() {
        final GoesOnIn going = goesOn;
        return going == null ? null : going.branch();
    }

    /** As {@link #takeBackBase}, with where the task's work would have gone. */
    private static void takeBackGoingOn(
            final org.fuin.porelo.gate.GitGate gate,
            final String task,
            final GoesOnIn going,
            final StartNotices notices) {
        try {
            gate.takeBackGoingOn(task, going.branch(), going.head());
            TaskBase.takeBackForGate(gate.mirror(), task);
        } catch (final org.fuin.porelo.gate.GateException | java.io.UncheckedIOException ex) {
            baseStays(task, notices);
        }
    }

    private static void baseStays(final String task, final StartNotices notices) {
        TaskLaunch.warn(
                notices,
                StartLines.PREFIX
                        + "the gate still keeps the base of "
                        + task
                        + ", which did not start; the next start of that name forgets it");
    }

    /** Takes a kept base back; a failure is said and never replaces what the start answers. */
    private static void takeBackBase(
            final org.fuin.porelo.gate.GitGate gate,
            final String task,
            final String commit,
            final StartNotices notices) {
        try {
            gate.takeBackBase(task, commit);
        } catch (final org.fuin.porelo.gate.GateException ex) {
            baseStays(task, notices);
        }
    }

    private org.fuin.porelo.gate.GitGate.@Nullable Behind baseBehind;

    /**
     * Returns how far the landed work this start began on is behind the upstream's main branch.
     *
     * @return It, or {@code null} for a start on no landed work.
     */
    public org.fuin.porelo.gate.GitGate.@Nullable Behind baseBehind() {
        return baseBehind;
    }

    /**
     * Returns the commit this start made its task's workspace from.
     *
     * @return The full commit, or {@code null} when it made none.
     */
    public @Nullable String baseCommit() {
        return workspace == null ? null : workspace.startedFrom();
    }

    /** Returns the branch and source this task starts from, once settled. */
    public @Nullable TaskBase startingBranch() {
        return startingBranch;
    }

    /**
     * Fills the trailers the project asks of every commit from the task's values.
     *
     * @param project The project.
     * @param repository The repository the task works on.
     * @return The accepted values by trailer name; none for a task without a gate.
     * @throws ProjectException Naming a trailer whose filled value is no trailer value.
     */
    private java.util.Map<String, java.util.List<String>> filledTrailers(
            final Project project, final org.fuin.porelo.core.project.Repository repository) {
        if (request.noGate() || request.reads()) {
            return java.util.Map.of();
        }
        return project.commits()
                .filled(
                        project.parameters(),
                        values,
                        request.task(),
                        project.name(),
                        repository.name());
    }

    /**
     * Makes the task's branch at the forge from {@code --branch} or the repository's scheme, and
     * checks it is one the forge accepts and git can name.
     *
     * @param project The project.
     * @param repository The repository the task works on.
     * @return Why it is refused, or {@code null} once {@link #forgeBranch} holds it.
     */
    private @Nullable String settleForgeBranch(
            final Project project, final org.fuin.porelo.core.project.Repository repository) {
        if (request.goesOnIn() != null || goesOn != null) {
            // The pull request's, judged when it was read; unknown until then.
            forgeBranch = goesOn == null ? null : goesOn.branch();
            return null;
        }
        final TaskBranch.Settled settled =
                TaskBranch.settle(
                        context,
                        project,
                        repository,
                        request.task(),
                        values,
                        request.branch(),
                        request.base() == null ? null : request.base().branch(),
                        request.fromLanded() != null || options.startParts().changes() != null);
        if (settled.refused() != null) {
            return settled.refused();
        }
        final String name = java.util.Objects.requireNonNull(settled.name());
        forgeBranch = name;
        return null;
    }

    /**
     * Says why the task's branch is another task's already: two tasks of one repository on one
     * branch would pass their work on onto one, and one would move the other's. Asked just before
     * the workspace opens, once the runtime is known to be there.
     *
     * @param project The project.
     * @return Why it is refused, or {@code null}.
     */
    private @Nullable String branchHeldElsewhere(final Project project) {
        if (forgeBranch == null || workedOn == null) {
            return null;
        }
        final String other =
                TaskBranch.heldBy(
                        context,
                        project.name(),
                        workedOn.name(),
                        destination(forgeBranch),
                        forgeBranch,
                        startContainer(project));
        return other == null ? null : branchOfAnother(forgeBranch, other);
    }

    private CredentialWiring wiring() {
        if (wiring == null) {
            wiring =
                    new CredentialWiring(
                            context,
                            credentials(),
                            this::recordHelper,
                            request.task(),
                            request.tokenHours(),
                            request.upstream(),
                            cleanup::startHelper);
        }
        return wiring;
    }

    private GateWiring gate() {
        if (gate == null) {
            gate =
                    new GateWiring(
                            context,
                            this::recordHelper,
                            request.projectFile(),
                            request.upstream(),
                            request.repository(),
                            cleanup::startHelper);
        }
        return gate;
    }

    /**
     * Returns what the start found of the repositories its checkout is made of: which of them
     * refused it, or those the task works on.
     *
     * @return One check for each; none for a repository without subtrees.
     */
    public java.util.List<org.fuin.porelo.app.task.SourceChecks.Check> sources() {
        return sources;
    }

    /**
     * Returns the branch an online start found the upstream holding already, when the start was
     * refused for it.
     *
     * @return The branch and why, or {@code null}.
     */
    public @Nullable BranchTaken branchTaken() {
        if (heldElsewhere != null) {
            return heldElsewhere;
        }
        if (workspace == null || workspace.takenBranch() == null) {
            return null;
        }
        return new BranchTaken(
                request.task(),
                java.util.Objects.requireNonNull(workspace.takenBranch()),
                String.valueOf(workspace.refusal()));
    }

    /**
     * The branch a start found taken - at the upstream, or by another task here - and why it was
     * refused.
     *
     * @param task The task's name, as the start settled it.
     * @param branch The branch.
     * @param detail What the refusal said.
     */
    public record BranchTaken(String task, String branch, String detail) {}

    /**
     * Returns the earlier work of this task's name that waits at the gate, when the start was
     * refused for it.
     *
     * @return The work, or {@code null}.
     */
    public org.fuin.porelo.gate.GitGate.@Nullable Waiting earlierWork() {
        return workspace == null ? null : workspace.earlierWork();
    }

    /**
     * Returns whether the {@link #earlierWork} was rescued from its task, so that it waits under
     * the task's name with {@link org.fuin.porelo.gate.GitGate#RESCUED} after it.
     *
     * @return Whether it was.
     */
    public boolean earlierRescued() {
        return workspace != null && workspace.earlierRescued();
    }

    /**
     * How far this start is, by the starts of its project before it; {@code null} for a preview.
     */
    private @Nullable StartProgress progress;

    /** Has the start judged from its first step on; one whose project does not read is refused. */
    private @Nullable StartProgress judged() {
        if (request.dryRun()) {
            return null;
        }
        final String project;
        try {
            project = context.projectReader().read(request.projectFile()).name();
        } catch (final RuntimeException ex) {
            // The start reads the file itself and says what is wrong with it.
            return null;
        }
        final StartProgress judge = new StartProgress(times().of(project), System::nanoTime);
        steps.judgedBy(judge);
        return judge;
    }

    /** Keeps how long this start took, which the next ones of its project are judged by. */
    private void keepTimes(final String project) {
        final StartProgress judge = progress;
        if (judge == null) {
            return;
        }
        try {
            times().keep(project, judge.taken());
        } catch (final java.io.IOException ex) {
            // The task is up: the next start is judged by the ones before this.
        }
    }

    private StartTimes times() {
        return new StartTimes(context.paths().xdg().state(), context.limits());
    }

    /** Tells the start's steps how many of its repositories are done. */
    private WorkspaceSetup.RepositoryCount count() {
        return new WorkspaceSetup.RepositoryCount() {
            /** {@inheritDoc} */
            @Override
            public void reading(final java.util.List<String> names) {
                steps.reading(names);
            }

            /** {@inheritDoc} */
            @Override
            public void counted(
                    final int done, final int of, final StartSteps.@Nullable Fetched last) {
                steps.counted(done, of, last);
            }
        };
    }

    private WorkspaceSetup workspace() {
        if (workspace == null) {
            workspace =
                    new WorkspaceSetup(
                            context, request.task(), request.upstream(), request.repository());
            workspace.onLandedWork(request.fromLanded());
            workspace.goingOn(request.goesOnIn() != null || goesOn != null);
        }
        return workspace;
    }

    /**
     * Returns the repository this task works on, refusing a request that names none.
     *
     * <p><strong>There is no case where Porelo picks</strong>, not even when the project has
     * exactly one. A default would be paid for later and somewhere else: a project that grows a
     * second repository would silently change what an existing command does, and a command whose
     * meaning depends on how many repositories exist today is one nobody can read. Naming it is one
     * word.
     *
     * <p>A task with no gate is the exception, and not really one: it gets an empty directory and
     * cannot commit anywhere, so there is no repository for it to be about.
     *
     * @param project The project.
     * @return The repository.
     * @throws ProjectException When none was named, or none of that name exists. The message names
     *     what there is to choose from.
     */
    private org.fuin.porelo.core.project.Repository chosenRepository(Project project) {
        if (request.repository() == null || request.repository().isBlank()) {
            if (request.checkout() != null) {
                // Asked before the checkout is made: what it will be has the project's own agent,
                // image and egress.
                return project.ownRepository();
            }
            // A task that reads them all takes its agent, image and egress from the project's own,
            // as one without a gate does: it works in none of them.
            if (request.noGate() || request.allRepositories() || request.dryRun()) {
                // A dry run starts nothing, so there is no task to start on a guessed repository -
                // which is the only thing the refusal below protects. What it reports without one
                // is the project's own repository, and that is not a pick: its egress and limits
                // ARE the project's block, so the answer is the project-level plan, true of every
                // repository. A repository of its own adds to it, which is why naming one shows
                // more rather than something else.
                return project.ownRepository();
            }
            // Ready to paste, because the first run of all is the one that cannot know the answer:
            // the wizard writes the project file moments earlier, and being told what there is to
            // choose from without being told how to say it would make the improvement into an
            // obstacle.
            throw new ProjectException(
                    "say which repository this task is for."
                            + System.lineSeparator()
                            + "       '"
                            + project.name()
                            + "' works in: "
                            + String.join(", ", project.workRepositoryNames())
                            // No task name in it: an unnamed task is named after the repository it
                            // gets, and the placeholder it carries until then is nothing a person
                            // chose.
                            + System.lineSeparator()
                            + "       porelo task start --repository "
                            + project.workRepositoryNames().get(0));
        }
        if (org.fuin.porelo.app.account.DefaultProject.is(project.name())) {
            new org.fuin.porelo.app.account.DefaultProject(context)
                    .refuseUnclear(request.repository());
        }
        final org.fuin.porelo.core.project.Repository chosen =
                GateSupport.repository(project, request.repository());
        if (OwnRepository.refused(project, chosen.name())) {
            throw new ProjectException(OwnRepository.refusal(project));
        }
        final String offHost =
                new HostForgeAddress(context).refusal(project, chosen.name(), request.upstream());
        if (offHost != null) {
            throw new ProjectException(offHost);
        }
        return chosen;
    }

    private ClearanceWiring clearance() {
        if (clearanceWiring == null) {
            clearanceWiring =
                    new ClearanceWiring(
                            context,
                            this::recordHelper,
                            request.task(),
                            request.clearance(),
                            cleanup::startHelper);
        }
        return clearanceWiring;
    }

    /**
     * Which credential this task uses, and what to say about it. Built on first use because it
     * reads the options, and those are not set until picocli has parsed them.
     */
    private @Nullable CredentialChoice credentials;

    /** The brokers this task needs. Built on first use. */
    private @Nullable CredentialWiring wiring;

    /** How the git gate is bound and firewalled for this task. Built on first use. */
    private @Nullable GateWiring gate;

    /** The repository the agent works in. Built on first use. */
    private @Nullable WorkspaceSetup workspace;

    /** The watcher that asks about blocked connections. Built on first use. */
    private @Nullable ClearanceWiring clearanceWiring;

    /**
     * Writes a certified task's certifiers beside its state, where its gate and a resume find them,
     * and names them for the gate.
     */
    private GateWiring.Certified certifiedGate(
            String container, TaskCertification.Issued issued, String hostRepository)
            throws java.io.IOException {
        final java.nio.file.Path file =
                records.writeCertifiers(
                        container,
                        issued.signers(),
                        issued.certificate().validBefore(),
                        options.certificateMeantToEnd()
                                && org.fuin.porelo.app.certify.KeyRelease.of(issued.certificate())
                                        .isPresent());
        return new GateWiring.Certified(
                issued.principal(),
                file,
                // The host's own forge names a project's organization after the project.
                onHost() ? hostRepository : null,
                goesOnBranch());
    }

    /** The agent of the person starting the task, or {@code null} when there is none. */
    static java.nio.file.@org.jspecify.annotations.Nullable Path agentSocket(
            final PoreloContext context) {
        final String socket = context.environment().apply("SSH_AUTH_SOCK");
        return socket == null || socket.isBlank() ? null : java.nio.file.Path.of(socket);
    }

    /**
     * Returns where a host's forge keeps the copy an online task's push goes to: the repository
     * part of its placed address, {@code <project>/<central's last part>}, as the host's follow
     * made it, never the row's name.
     *
     * @param project The project, as the host placed it.
     * @param repository The task's repository.
     * @return {@code <project>/<repo>}.
     */
    public static String hostPushRepository(
            Project project, org.fuin.porelo.core.project.Repository repository) {
        // Before a certified gate is made the start refused a row without a central on a host.
        final String copy =
                OrganizationProjects.copyOf(
                        project.name(),
                        repository.central() != null
                                ? repository.central()
                                : repository.upstream());
        return copy != null ? copy : project.name() + "/" + repository.name();
    }

    /**
     * Ends what a start made for a task once no container of it runs: its helpers, by their pid
     * files, and its MCP endpoint.
     *
     * <p>Only when no container is running: a start that failed fires no poststop hook, and the
     * helpers of one that runs belong to it.
     *
     * <p>A task the runtime could not be asked about keeps them, as a running one does: stopped,
     * their pid files would be gone while its container may still run.
     *
     * @param context Where the task's state and podman come from.
     * @param container The task.
     * @return What the runtime answered; the helpers were stopped only for {@link
     *     org.fuin.porelo.runtime.container.RunAnswer#ENDED}.
     */
    public static org.fuin.porelo.runtime.container.RunAnswer reapOrphans(
            PoreloContext context, String container) {
        // A task whose removal took its record runs nothing of Porelo's, and podman is asked about
        // a task by its recorded id alone: asking by the name refuses it as no task Porelo made.
        final org.fuin.porelo.runtime.container.RunAnswer answer =
                context.recordedId(container) == null
                        ? org.fuin.porelo.runtime.container.RunAnswer.ENDED
                        : context.containers().runs(container);
        if (answer != org.fuin.porelo.runtime.container.RunAnswer.ENDED) {
            return answer;
        }
        TaskLifecycle.stopHelpers(context.paths().tasks().containerState(container));
        // Its porelo-mcp went with the helpers; the daemon socket opened for it lives in porelod,
        // which no pid file reaches. Before the state goes: the stop finds porelo-mcp by its file.
        McpWiring.stop(context, container);
        // Kept as the container's own state is: a stop or a removal asks again and says it.
        ContainerService.clean(context, container);
        return answer;
    }

    static boolean reportStop(TaskControl.Stopped stopped, StartNotices notices) {
        for (final String alive : stopped.surviving()) {
            notices.notice(Notice.warning(StartLines.PREFIX + "still running: " + alive));
        }
        notices.flush();
        return stopped.clean();
    }

    /** Whether the task reads its whole project: asked for now, or made so. */
    private boolean reads(final String container) {
        return request.reads() || new TaskRepositories(context.paths(), container).exists();
    }

    /**
     * Ends a run with a prompt: a task that reads its project is stopped and kept at its run's end,
     * any other removed, as at a terminal.
     *
     * @param container The task.
     * @param code The run's exit code.
     * @param notices Where the removal is said, and what survived it.
     * @return The run's code, or 70 when a run that succeeded could not be removed.
     */
    public int promptEnded(final String container, final int code, final StartNotices notices) {
        settledByStop();
        final String run = uncleaned;
        uncleaned = null;
        cleanUpFailed = false;
        if (leftOpen || !reads(container)) {
            return code;
        }
        final Path state = context.paths().tasks().containerState(container);
        try {
            if (run == null) {
                return cleanup.cleanUp(container, code, request.keep(), notices);
            }
            // Under the task's lock, as a start takes it: never a later run's task.
            return new TaskReservations(context)
                    .mutate(
                            container,
                            () -> {
                                final RunLimit.CleanUp due = RunLimit.cleanUp(state);
                                if (due == null || !due.run().run().id().equals(run)) {
                                    return code;
                                }
                                final int ended =
                                        cleanup.cleanUp(container, code, request.keep(), notices);
                                if (!cleanUpFailed) {
                                    RunLimit.cleanedUp(state, run);
                                }
                                return ended;
                            });
        } catch (final TaskReservations.ContainerNameTaken ex) {
            // A start has it: its task is in use again.
            return code;
        } catch (final java.io.IOException ex) {
            warn(
                    notices,
                    StartLines.PREFIX + "could not record this run's clean-up: " + ex.getMessage());
            return code;
        } finally {
            if (run != null) {
                // One that did not go through is tried again by what settles a run.
                RunLimit.released(state, run);
            }
        }
    }

    /**
     * What a task's recorded gate judges by: whether it has one, and the trailers on its command
     * line.
     *
     * @param gated Whether the task was started with a gate.
     * @param trailers The accepted values by trailer name its gate refuses pushes without; empty
     *     for none.
     */
    record RecordedGate(boolean gated, java.util.Map<String, java.util.List<String>> trailers) {}

    /**
     * Reads the task's gate from the helpers its start recorded, as a resume starts it again: the
     * runtime directory's first, the durable record's after a reboot.
     */
    private RecordedGate recordedGate(final String container) {
        return recordedGate(recordedHelpers(container));
    }

    private TaskHelpers recordedHelpers(final String container) {
        TaskHelpers saved = TaskHelpers.readFrom(context.paths().tasks().containerState(container));
        if (saved.helpers().isEmpty()) {
            saved = TaskHelpers.readFrom(context.paths().tasks().taskRecord(container));
        }
        return saved;
    }

    /**
     * Reads a gate from recorded helpers.
     *
     * @param saved The helpers a start recorded.
     * @return Whether a gate is among them, and the trailers its command line names.
     */
    static RecordedGate recordedGate(final TaskHelpers saved) {
        return saved.helpers().stream()
                .filter(helper -> "gate".equals(helper.name()))
                .findFirst()
                .map(gate -> new RecordedGate(true, GateWiring.recordedTrailers(gate.command())))
                .orElse(new RecordedGate(false, java.util.Map.of()));
    }

    /**
     * Writes the card of a task in a chat again: the first one is written before the task's record
     * names its chat, and an agent that reads no room and no peers in it sends nothing.
     */
    private java.util.Optional<StartResult> cardOfTheChat(final String container)
            throws java.io.IOException {
        if (request.conversation() != null) {
            final Mailbox mailbox = new Mailbox(context.paths().messaging().mailbox(container));
            if (mailbox.exists()) {
                writeCard(mailbox, underway.project(), container);
            }
        }
        return CARRY_ON;
    }

    private void informed(final Project project, final String container, final boolean created)
            throws java.io.IOException {
        final Mailbox mailbox = new Mailbox(context.paths().messaging().mailbox(container));
        final TaskGuide guide = new TaskGuide(context.paths(), container);
        final TaskResult result = new TaskResult(context.paths());
        final TaskGiven files = new TaskGiven(context.paths());
        if (created) {
            // What an earlier task of this name handed back goes with this one's making.
            result.forget(container);
            if (request.result() != null) {
                result.prepare(container, request.result());
            }
            // And what it was given: this one has only its own.
            files.prepare(container, request.given());
        }
        if (created || guide.exists()) {
            // A task brought back has no values in hand; its record has the ones it was made with,
            // so the guide says the same after a resume.
            final java.util.Map<String, String> started = new java.util.LinkedHashMap<>();
            if (!values.isEmpty()) {
                values.forEach((name, given) -> started.put(name, given.joined()));
            } else {
                TaskInventory.parametersGiven(context.paths().tasks().containerState(container))
                        .forEach(
                                (name, given) ->
                                        started.put(name, String.join("\n", given.values())));
            }
            final java.util.Map<String, java.util.Map.Entry<String, String>> told =
                    new java.util.LinkedHashMap<>();
            started.forEach(
                    (name, value) -> {
                        final var declared = project.parameters().declared().get(name);
                        told.put(
                                name,
                                new java.util.AbstractMap.SimpleImmutableEntry<>(
                                        value, declared == null ? null : declared.env()));
                    });
            // What it reads is what its directory holds, so a task brought back is told the same.
            final TaskRepositories reading = new TaskRepositories(context.paths(), container);
            // Its endpoint from the file the daemon reads for it, so a task brought back is told
            // what it has now.
            // A new task's from its start; one brought back is told what its recorded gate judges
            // by.
            final java.util.Map<String, java.util.List<String>> trailers =
                    created
                            ? (request.gatedAtStart() ? this.trailers : java.util.Map.of())
                            : recordedGate(container).trailers();
            // A new task's from its project, since its record is written after this; one brought
            // back is told of the screen it was made with, never of what its project says by now.
            final org.fuin.porelo.wire.TaskProfile made = created ? null : keptProfile(container);
            final org.fuin.porelo.wire.ViewKind view =
                    created ? ContainerCreation.view(project) : made == null ? null : made.view();
            TaskGuideText.write(
                    guide,
                    mailbox.exists(),
                    told,
                    reading.exists()
                            ? new TaskGuideText.Reading(reading.names(), reading.single())
                            : null,
                    result.hasBox(container) ? result.name(container) : null,
                    files.names(container),
                    McpWiring.told(context, container, project.name()),
                    trailers,
                    created
                            ? servers
                            : CredentialWiring.recordedMcpServers(recordedHelpers(container)),
                    view);
        }
        if (!mailbox.exists()) {
            return;
        }
        mailbox.create();
        // After its record, which a new start writes before its mailbox: a removal forgets the
        // record before the mailbox goes, and what is left in it stays a reader's.
        ReadingTasks.mark(context, container);
        writeCard(mailbox, project, container);
    }

    private void writeCard(final Mailbox mailbox, final Project project, final String container)
            throws java.io.IOException {
        final MessageWatch watch = new MessageWatch(context, java.time.Duration.ZERO);
        MailboxGuide.write(
                mailbox,
                watch.withSiblings(project, container),
                watch.self(container, project.name()));
    }
}
