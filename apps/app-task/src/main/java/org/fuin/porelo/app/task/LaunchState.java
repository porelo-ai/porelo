package org.fuin.porelo.app.task;

import org.fuin.porelo.app.agents.AgentChoice;
import org.fuin.porelo.app.base.Destination;
import org.fuin.porelo.app.base.Offer;
import org.fuin.porelo.app.base.SelectedProvider;
import org.fuin.porelo.app.base.TaskHelpers;
import org.fuin.porelo.app.base.TaskReservations;
import org.fuin.porelo.app.base.TaskWiring;
import org.fuin.porelo.app.model.EcosystemDetector;
import org.fuin.porelo.app.model.ImageChoice;
import org.fuin.porelo.app.model.ModelChoice;
import org.fuin.porelo.app.model.PackagesNeed;
import org.fuin.porelo.app.model.RepositoryOwnSettings;
import org.fuin.porelo.app.model.RunPlace;
import org.fuin.porelo.app.model.StartParts;
import org.fuin.porelo.app.model.TaskBase;
import org.fuin.porelo.app.model.UpstreamProbe;
import org.fuin.porelo.app.task.TaskLaunch.BranchTaken;
import org.fuin.porelo.app.task.TaskLaunch.CredentialRefusal;
import org.fuin.porelo.app.task.TaskLaunch.PartsRefused;
import org.fuin.porelo.app.task.TaskLaunch.RunStarts;
import org.fuin.porelo.app.vault.AgentSignInRuns;
import org.fuin.porelo.core.project.Project;
import org.jspecify.annotations.Nullable;

/**
 * What one {@link TaskLaunch} learns, settles and makes while it starts or brings back a task: its
 * request, the choices the start settled, what it holds and what it answers its caller. Owned by
 * the launch, one per launch and never shared; the launch's steps read and write it.
 */
final class LaunchState {

    java.util.function.@Nullable Consumer<String> runLines;

    @Nullable RunResult runResult;

    boolean runBegun;

    /** Called once each time a run begins; nothing by default. */
    Runnable runBegins = () -> {};

    /** Whether a run of a task from its inbox keeps the limit its start recorded. */
    boolean recordedLimit;

    /** Whether the last run was left open because the machine goes down: nothing ends it here. */
    boolean leftOpen;

    /** Whether the last clean-up left something running, or failed. */
    boolean cleanUpFailed;

    /** The last run whose clean-up is still to come, or {@code null}. */
    @Nullable String uncleaned;

    long runLinesDropped;

    /** What to start. Replaced once, when a container name given as the task is taken apart. */
    LaunchRequest request;

    /** What a start without a prompt runs an unattended task's agent with, or {@code null}. */
    @Nullable String inboxPrompt;

    /**
     * The repository the task works on, once the start has settled it; its agent is taken when
     * {@code --agent} names none.
     */
    org.fuin.porelo.core.project.@Nullable Repository workedOn;

    /**
     * The most subagents the task's agent may run at the same time, once the start has settled it
     * from {@code --subagents} or the project file; none until then.
     */
    int subagents;

    /** The model the task runs on, once the start has settled it with its provider. */
    ModelChoice.Settled model = ModelChoice.Settled.AGENTS;

    /** The model this call's run hands its agent: the settled one, or a task's recorded one. */
    @Nullable String runModel;

    /** The effort this call's run hands its agent: the start's, or a task's recorded one. */
    @Nullable String runEffort;

    /** What the start says {@link #subagents} came from, as a refusal names it. */
    String subagentsAsked = "--subagents 0";

    /** Who asks an installed ecosystem adapter for its tool's settings; a test answers it. */
    EcosystemDetector adapters = EcosystemDetector.INSTALLED;

    /** The hash of the repository overrides this start applied before the fetch. */
    String ownSettingsHash = "";

    boolean repositorySettingsRead;

    RepositoryOwnSettings.@Nullable Found repositorySettings;

    /**
     * Starts a task and hands the running thing back to the caller.
     *
     * @param out Where progress is reported.
     * @param err Where refusals and failures are reported.
     * @param after What to do once it is up.
     * @return The exit code.
     */
    /**
     * Who is offered a remedy where the start would name a command: nobody, unless a terminal is
     * there.
     */
    /** Why the upstream could not be read, when that refused this start. */
    UpstreamProbe.@Nullable Answer unreadableUpstream;

    Offer offer = Offer.NOBODY;

    /**
     * The way the person took instead of a refusal: {@code "shell"}, or {@code "name:<name>"}; or
     * none.
     */
    @Nullable String retry;

    /** The line saying the name asked for was held, or {@code null}. */
    @Nullable String nameNote;

    /**
     * Who answers whether a task starts without a certificate on a host in test mode; {@code null}
     * for a start nobody asked for at the command line, as through the daemon, which refuses.
     */
    Offer.@Nullable Asker uncertifiedAsker;

    /** Whether {@code --yes} answered that question. */
    boolean uncertifiedYes;

    /** Whether this start goes on without a certificate, once the host and the person said. */
    @Nullable Boolean uncertified;

    /** The tasks whose landed work this task was started to read; none for every other task. */
    java.util.List<String> reads = java.util.List.of();

    /** The key the program starting this task gave it, or {@code null} when it gave none. */
    @Nullable String callerKey;

    /** The place the start named, with its parts, or {@code null} where it named none. */
    @Nullable RunPlace runPlace;

    /** The parts and place the start took, checked: own work at its own push by default. */
    StartParts startParts = StartParts.ownWork();

    /** Why the start that brought a task back was refused for its parts, or null. */
    @Nullable PartsRefused partsRefused;

    RunStarts runStarts = RunStarts.NONE;

    /** The parts and place this task records once it is made, or {@code null} without a gate. */
    @Nullable RunPlace recordedPlace;

    /** Who is asked whether to take the repository out of {@code default}; nobody by default. */
    Offer leavingDefault = Offer.NOBODY;

    /** The repository of {@code default} the person said to take out once this start is through. */
    @Nullable String leaveDefault;

    /** Whether this launch said already that a project of the organization names its repository. */
    boolean namedInDefaultSaid;

    /** What takes back what the current launch made, run when it ends. */
    LaunchUndo undo = new LaunchUndo();

    /** Where a start from the person's machine asks for its certificate, or {@code null}. */
    java.io.@org.jspecify.annotations.Nullable BufferedReader certifyIn;

    java.io.@org.jspecify.annotations.Nullable PrintWriter certifyOut;

    /** Where a start through the daemon asks for its certificate, or {@code null}. */
    @org.jspecify.annotations.Nullable CertificateWaits certificateWaits;

    CertificateWaits.@org.jspecify.annotations.Nullable Asker certificateAsker;

    TaskReservations.@Nullable Lease reservation;

    TaskReservations.@Nullable ContainerNameTaken nameTaken;

    /** The claim this start made of its caller's key, until the task is made or the claim freed. */
    CallerKeyClaims.@Nullable Held callerKeyClaim;

    /** Whether the claim of the caller's key was told the task is made. */
    boolean callerKeyMade;

    /** The refusal of a start whose caller's key a task of the project has or had. */
    CallerKeyClaims.@Nullable Used callerKeyUsed;

    /** The purpose whose stock this start draws its key from, or {@code null} for none. */
    @Nullable String certifiedAhead;

    /**
     * The key this start drew from the stock, until the task is made from it or it is given back.
     */
    KeyStock.@Nullable Drawn drawn;

    /** The project and the container the drawn key was drawn for. */
    String drawnProject = "";

    String drawnContainer = "";

    /** Whether the container the drawn key belongs to was begun, which spends the key. */
    boolean drawnSpent;

    /** The refusal of a start whose stock had no key of its purpose left. */
    TaskLaunch.@Nullable NoCertifiedKey noCertifiedKey;

    /** Why a start whose reservation found the vault shut is refused. */
    StartRefusal reservationVaultRefusal = StartRefusal.VAULT_LOCKED;

    /** Whether a test takes the host's copy as current, so nothing of it is checked. */
    boolean centralUpToDate;

    /** Asks the host to follow before a new task on a host; a test puts a stand-in here. */
    CentralFreshness.@Nullable Follow follow;

    /** Whether this start has begun to make things under its name: from its enrolment on. */
    boolean enrolling;

    /**
     * Whether a start that made things under its name, but no container, took all of them back: its
     * claim then protects nothing and would block a vault clear and a lockout.
     */
    boolean forgotten;

    boolean agentChoiceReported;

    /** The choice this start made; agents are asked what they find once per start. */
    AgentChoice.@Nullable Choice decision;

    /** What an agent found that a named choice never asked, asked once when an import may help. */
    final java.util.Map<String, AgentChoice.Found> foundLater = new java.util.HashMap<>();

    /**
     * The agent a person chose when several were installed and none was named: asked once per
     * start.
     */
    final String[] chosenAgent = new String[1];

    int credentialCheckCode = 69;

    @Nullable CredentialRefusal credentialRefusal;

    @Nullable String hostRefusal;

    @Nullable AgentSignInRuns signIns;

    boolean waitForSignIn;

    @Nullable TaskBase startingBranch;

    /**
     * The task's branch at the forge, settled when it is launched; {@code null} until then and for
     * a task without a gate.
     */
    @Nullable String forgeBranch;

    /** The values the task was started with, settled when it is launched; empty until then. */
    java.util.Map<String, org.fuin.porelo.core.project.Parameters.Given> values =
            java.util.Map.of();

    /**
     * The values each of the task's commits is asked to carry, by trailer name, settled when it is
     * launched; empty until then and for a task without a gate.
     */
    java.util.Map<String, java.util.List<String>> trailers = java.util.Map.of();

    /** The project's other credentials, resolved when the task is launched; empty until then. */
    java.util.Map<String, Destination> extras = java.util.Map.of();

    /** The branch another task of this machine holds, when that refused the start. */
    @Nullable BranchTaken heldElsewhere;

    /**
     * The commit this task's configuration was applied at, or "" for a project nobody follows.
     * Whether a signature was checked on it is the follow's, and {@link
     * ProjectSource.Found#verified()} says which.
     *
     * <p>A field rather than a local, because the start that labels the container happens inside a
     * scope that captures it - and it is written once, where the project is resolved.
     */
    String verifiedAt = "";

    /**
     * The project this start made what a task has in it for, its mailbox and its conversations, or
     * {@code null} when it made nothing yet.
     */
    @Nullable Project enrolledIn;

    /**
     * Whether this start took the task into its project's conversations: one that reads another
     * task's work is taken into none, and has no account there to retire.
     */
    boolean enrolledInConversations;

    /**
     * Whether the started task was handed on, to a session or a run: before, nobody worked in it.
     */
    boolean handedOver;

    /** Whether a start that fails now removes its container rather than keeping it to resume. */
    boolean discarding;

    /** Whether this launch is making a task, rather than bringing back one that exists. */
    boolean launching;

    /** The id of the container this launch created, or {@code null} while it created none. */
    @Nullable String createdId;

    /** What this run started on the host, written out so a later start can bring them back. */
    final java.util.List<TaskHelpers.Helper> startedHelpers = new java.util.ArrayList<>();

    /**
     * The helpers this attempt started, by their own handles: what a start that lost its name ends,
     * since the pid files in the name's directory are every start's of that name.
     */
    final java.util.List<ProcessHandle> ownHelpers = new java.util.ArrayList<>();

    /** The provider this task was brokered to, once settled, for its profile. */
    @Nullable String servingName;

    /** What a step answers when the launch goes on: no exit code, and never {@code RETRY}. */
    static final int GO_ON = Integer.MIN_VALUE;

    /** What an early step of the start answers when the launch goes on: no end yet. */
    static final java.util.Optional<StartResult> CARRY_ON = java.util.Optional.empty();

    /** What the running {@code launchSteps} call settled so far; made new for every call. */
    Underway underway = new Underway();

    /**
     * The values one start settles in one step and reads in a later one. Each is set once its step
     * has run, {@code null} included where none is the answer; read before that, it fails rather
     * than answer "none", so a step moved before the one that settles its input cannot go on.
     */
    static final class Underway {

        private final Value<Project> project = new Value<>("project");

        private final Value<java.nio.file.Path> projectFile = new Value<>("projectFile");

        private final Value<org.fuin.porelo.core.project.Repository> repository =
                new Value<>("repository");

        private final Value<Boolean> gated = new Value<>("gated");

        private final Value<Project> settled = new Value<>("settled");

        private final Value<Project> asDeclared = new Value<>("asDeclared");

        private final Value<ImageChoice> image = new Value<>("image");

        private final Value<org.fuin.porelo.core.project.ProjectException> previewRefusal =
                new Value<>("previewRefusal");

        private final Value<java.util.Map<String, String>> projectOrigins =
                new Value<>("projectOrigins");

        private final Value<java.util.List<PackagesNeed.Resolved>> readBy = new Value<>("readBy");

        private final Value<java.util.List<org.fuin.porelo.agent.api.ContainerFile>> toolFiles =
                new Value<>("toolFiles");

        private final Value<java.util.Map<String, String>> declaredOrAdded =
                new Value<>("declaredOrAdded");

        private final Value<TaskWorkspace> workspace = new Value<>("workspace");

        private final Value<org.fuin.porelo.runtime.ImageLayers> layers = new Value<>("layers");

        private final Value<org.fuin.porelo.agent.api.InstalledAgent> selected =
                new Value<>("selected");

        private final Value<TaskWiring> taskWiring = new Value<>("taskWiring");

        private final Value<java.util.Map<String, String>> environmentCache =
                new Value<>("environmentCache");

        private final Value<SelectedProvider> serving = new Value<>("serving");

        private final Value<java.util.List<String>> domains = new Value<>("domains");

        private final Value<java.util.Map<String, String>> origins = new Value<>("origins");

        private final Value<McpWiring.Endpoint> mcp = new Value<>("mcp");

        private final Value<CredentialWiring.CredentialPlumbing> plumbing = new Value<>("plumbing");

        private final Value<CredentialWiring.RepositoryPlumbing> repositories =
                new Value<>("repositories");

        private final Value<Boolean> needsRelay = new Value<>("needsRelay");

        private final Value<TaskCertification.Issued> issued = new Value<>("issued");

        /**
         * The project the start reads, its image applied once the image is settled.
         *
         * @return It, as its step settled it.
         */
        Project project() {
            return java.util.Objects.requireNonNull(project.get(), "project");
        }

        /**
         * Settles project.
         *
         * @param value The project the start reads, its image applied once the image is settled.
         */
        void project(final Project value) {
            project.set(value);
        }

        /**
         * The project file the start reads: the organization's when it judged one.
         *
         * @return It, as its step settled it.
         */
        java.nio.file.Path projectFile() {
            return java.util.Objects.requireNonNull(projectFile.get(), "projectFile");
        }

        /**
         * Settles projectFile.
         *
         * @param value The project file the start reads: the organization's when it judged one.
         */
        void projectFile(final java.nio.file.Path value) {
            projectFile.set(value);
        }

        /**
         * The repository the task works on.
         *
         * @return It, as its step settled it.
         */
        org.fuin.porelo.core.project.Repository repository() {
            return java.util.Objects.requireNonNull(repository.get(), "repository");
        }

        /**
         * Settles repository.
         *
         * @param value The repository the task works on.
         */
        void repository(final org.fuin.porelo.core.project.Repository value) {
            repository.set(value);
        }

        /**
         * Whether the task works behind a gate.
         *
         * @return It, as its step settled it.
         */
        boolean gated() {
            return java.util.Objects.requireNonNull(gated.get(), "gated");
        }

        /**
         * Settles gated.
         *
         * @param value Whether the task works behind a gate.
         */
        void gated(final boolean value) {
            gated.set(value);
        }

        /**
         * The project with a repository's own settings added, before its image is applied.
         *
         * @return It, as its step settled it.
         */
        Project settled() {
            return java.util.Objects.requireNonNull(settled.get(), "settled");
        }

        /**
         * Settles settled.
         *
         * @param value The project with a repository's own settings added, before its image is
         *     applied.
         */
        void settled(final Project value) {
            settled.set(value);
        }

        /**
         * The project as its file declares it, before any repository's own settings.
         *
         * @return It, as its step settled it.
         */
        Project asDeclared() {
            return java.util.Objects.requireNonNull(asDeclared.get(), "asDeclared");
        }

        /**
         * Settles asDeclared.
         *
         * @param value The project as its file declares it, before any repository's own settings.
         */
        void asDeclared(final Project value) {
            asDeclared.set(value);
        }

        /**
         * The image the task is built from: the preview's, then the one read after the fetch.
         *
         * @return It, as its step settled it.
         */
        ImageChoice image() {
            return java.util.Objects.requireNonNull(image.get(), "image");
        }

        /**
         * Settles image.
         *
         * @param value The image the task is built from: the preview's, then the one read after the
         *     fetch.
         */
        void image(final ImageChoice value) {
            image.set(value);
        }

        /**
         * Why the preview could not read the image from the mirror, or {@code null}.
         *
         * @return It, as its step settled it.
         */
        org.fuin.porelo.core.project.@Nullable ProjectException previewRefusal() {
            return previewRefusal.get();
        }

        /**
         * Settles previewRefusal.
         *
         * @param value Why the preview could not read the image from the mirror, or {@code null}.
         */
        void previewRefusal(final org.fuin.porelo.core.project.@Nullable ProjectException value) {
            previewRefusal.set(value);
        }

        /**
         * What the project lets the task reach, each with where it came from.
         *
         * @return It, as its step settled it.
         */
        java.util.Map<String, String> projectOrigins() {
            return java.util.Objects.requireNonNull(projectOrigins.get(), "projectOrigins");
        }

        /**
         * Settles projectOrigins.
         *
         * @param value What the project lets the task reach, each with where it came from.
         */
        void projectOrigins(final java.util.Map<String, String> value) {
            projectOrigins.set(value);
        }

        /**
         * The project's tool repositories, each with the credential that reads it.
         *
         * @return It, as its step settled it.
         */
        java.util.List<PackagesNeed.Resolved> readBy() {
            return java.util.Objects.requireNonNull(readBy.get(), "readBy");
        }

        /**
         * Settles readBy.
         *
         * @param value The project's tool repositories, each with the credential that reads it.
         */
        void readBy(final java.util.List<PackagesNeed.Resolved> value) {
            readBy.set(value);
        }

        /**
         * The tool settings placed in a container made now.
         *
         * @return It, as its step settled it.
         */
        java.util.List<org.fuin.porelo.agent.api.ContainerFile> toolFiles() {
            return java.util.Objects.requireNonNull(toolFiles.get(), "toolFiles");
        }

        /**
         * Settles toolFiles.
         *
         * @param value The tool settings placed in a container made now.
         */
        void toolFiles(final java.util.List<org.fuin.porelo.agent.api.ContainerFile> value) {
            toolFiles.set(value);
        }

        /**
         * The credentials the project declares and the run adds, by name.
         *
         * @return It, as its step settled it.
         */
        java.util.Map<String, String> declaredOrAdded() {
            return java.util.Objects.requireNonNull(declaredOrAdded.get(), "declaredOrAdded");
        }

        /**
         * Settles declaredOrAdded.
         *
         * @param value The credentials the project declares and the run adds, by name.
         */
        void declaredOrAdded(final java.util.Map<String, String> value) {
            declaredOrAdded.set(value);
        }

        /**
         * The workspace behind the task's gate, or {@code null} when it has none.
         *
         * @return It, as its step settled it.
         */
        @Nullable TaskWorkspace workspace() {
            return workspace.get();
        }

        /**
         * Settles workspace.
         *
         * @param value The workspace behind the task's gate, or {@code null} when it has none.
         */
        void workspace(final @Nullable TaskWorkspace value) {
            workspace.set(value);
        }

        /**
         * The layers the task's image is built from.
         *
         * @return It, as its step settled it.
         */
        org.fuin.porelo.runtime.ImageLayers layers() {
            return java.util.Objects.requireNonNull(layers.get(), "layers");
        }

        /**
         * Settles layers.
         *
         * @param value The layers the task's image is built from.
         */
        void layers(final org.fuin.porelo.runtime.ImageLayers value) {
            layers.set(value);
        }

        /**
         * The agent the task runs, or {@code null} when none runs in it.
         *
         * @return It, as its step settled it.
         */
        org.fuin.porelo.agent.api.@Nullable InstalledAgent selected() {
            return selected.get();
        }

        /**
         * Settles selected.
         *
         * @param value The agent the task runs, or {@code null} when none runs in it.
         */
        void selected(final org.fuin.porelo.agent.api.@Nullable InstalledAgent value) {
            selected.set(value);
        }

        /**
         * The gate's address, its port and the mailbox the container is wired to.
         *
         * @return It, as its step settled it.
         */
        TaskWiring taskWiring() {
            return java.util.Objects.requireNonNull(taskWiring.get(), "taskWiring");
        }

        /**
         * Settles taskWiring.
         *
         * @param value The gate's address, its port and the mailbox the container is wired to.
         */
        void taskWiring(final TaskWiring value) {
            taskWiring.set(value);
        }

        /**
         * The environment the container is given, filled step by step.
         *
         * @return It, as its step settled it.
         */
        java.util.Map<String, String> environmentCache() {
            return java.util.Objects.requireNonNull(environmentCache.get(), "environmentCache");
        }

        /**
         * Settles environmentCache.
         *
         * @param value The environment the container is given, filled step by step.
         */
        void environmentCache(final java.util.Map<String, String> value) {
            environmentCache.set(value);
        }

        /**
         * The provider the agent is brokered to, or {@code null}.
         *
         * @return It, as its step settled it.
         */
        @Nullable SelectedProvider serving() {
            return serving.get();
        }

        /**
         * Settles serving.
         *
         * @param value The provider the agent is brokered to, or {@code null}.
         */
        void serving(final @Nullable SelectedProvider value) {
            serving.set(value);
        }

        /**
         * The hosts the task may reach.
         *
         * @return It, as its step settled it.
         */
        java.util.List<String> domains() {
            return java.util.Objects.requireNonNull(domains.get(), "domains");
        }

        /**
         * Settles domains.
         *
         * @param value The hosts the task may reach.
         */
        void domains(final java.util.List<String> value) {
            domains.set(value);
        }

        /**
         * What the task may reach, each with where it came from.
         *
         * @return It, as its step settled it.
         */
        java.util.Map<String, String> origins() {
            return java.util.Objects.requireNonNull(origins.get(), "origins");
        }

        /**
         * Settles origins.
         *
         * @param value What the task may reach, each with where it came from.
         */
        void origins(final java.util.Map<String, String> value) {
            origins.set(value);
        }

        /**
         * The task's MCP endpoint, or {@code null} when its project allows none.
         *
         * @return It, as its step settled it.
         */
        McpWiring.@Nullable Endpoint mcp() {
            return mcp.get();
        }

        /**
         * Settles mcp.
         *
         * @param value The task's MCP endpoint, or {@code null} when its project allows none.
         */
        void mcp(final McpWiring.@Nullable Endpoint value) {
            mcp.set(value);
        }

        /**
         * The credential broker started for the task, or {@code null}.
         *
         * @return It, as its step settled it.
         */
        CredentialWiring.@Nullable CredentialPlumbing plumbing() {
            return plumbing.get();
        }

        /**
         * Settles plumbing.
         *
         * @param value The credential broker started for the task, or {@code null}.
         */
        void plumbing(final CredentialWiring.@Nullable CredentialPlumbing value) {
            plumbing.set(value);
        }

        /**
         * The package repositories' broker, or {@code null}.
         *
         * @return It, as its step settled it.
         */
        CredentialWiring.@Nullable RepositoryPlumbing repositories() {
            return repositories.get();
        }

        /**
         * Settles repositories.
         *
         * @param value The package repositories' broker, or {@code null}.
         */
        void repositories(final CredentialWiring.@Nullable RepositoryPlumbing value) {
            repositories.set(value);
        }

        /**
         * Whether the broker is reached through a relay inside the task.
         *
         * @return It, as its step settled it.
         */
        boolean needsRelay() {
            return java.util.Objects.requireNonNull(needsRelay.get(), "needsRelay");
        }

        /**
         * Settles needsRelay.
         *
         * @param value Whether the broker is reached through a relay inside the task.
         */
        void needsRelay(final boolean value) {
            needsRelay.set(value);
        }

        /**
         * The task's certificate and key, or {@code null} when it has none.
         *
         * @return It, as its step settled it.
         */
        TaskCertification.@Nullable Issued issued() {
            return issued.get();
        }

        /**
         * Settles issued.
         *
         * @param value The task's certificate and key, or {@code null} when it has none.
         */
        void issued(final TaskCertification.@Nullable Issued value) {
            issued.set(value);
        }
    }

    /**
     * One value a step settles; read before it is set, it fails.
     *
     * @param <T> What it holds.
     */
    private static final class Value<T> {

        private final String name;

        private boolean set;

        private @Nullable T value;

        private Value(final String name) {
            this.name = name;
        }

        private void set(final @Nullable T value) {
            this.value = value;
            this.set = true;
        }

        private @Nullable T get() {
            if (!set) {
                throw new IllegalStateException(name + " is read before the step that settles it");
            }
            return value;
        }
    }

    /**
     * Holds a launch's request.
     *
     * @param request What to start.
     */
    LaunchState(final LaunchRequest request) {
        this.request = request;
        this.runEffort = request.effort();
    }
}
