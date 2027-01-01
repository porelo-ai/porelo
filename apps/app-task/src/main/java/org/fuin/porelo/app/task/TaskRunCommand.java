package org.fuin.porelo.app.task;

import java.io.PrintWriter;
import java.nio.file.Path;
import java.util.concurrent.Callable;
import org.fuin.porelo.app.account.DefaultProject;
import org.fuin.porelo.app.account.EcosystemDetector;
import org.fuin.porelo.app.account.EcosystemLookup;
import org.fuin.porelo.app.account.MachineName;
import org.fuin.porelo.app.account.Offer;
import org.fuin.porelo.app.account.OrganizationProjects;
import org.fuin.porelo.app.account.ProjectSource;
import org.fuin.porelo.app.account.TerminalQuestions;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import org.fuin.porelo.app.base.Teardown;
import org.fuin.porelo.app.certify.OrganizationHostPin;
import org.fuin.porelo.app.certify.RemoteStart;
import org.fuin.porelo.app.certify.TaskCertification;
import org.fuin.porelo.app.cli.CliErrors;
import org.fuin.porelo.app.cli.TerminalText;
import org.fuin.porelo.app.kernel.ConversationName;
import org.fuin.porelo.app.messaging.HostPerson;
import org.fuin.porelo.app.model.DefaultNamed;
import org.fuin.porelo.app.model.DefaultProposal;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.app.model.NoAgent;
import org.fuin.porelo.app.model.OnlineStart;
import org.fuin.porelo.app.model.RunLimit;
import org.fuin.porelo.app.model.RunPlace;
import org.fuin.porelo.app.model.StartParts;
import org.fuin.porelo.app.model.StartSteps;
import org.fuin.porelo.app.model.TaskBase;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.app.model.TaskSession;
import org.fuin.porelo.app.model.TaskTarget;
import org.fuin.porelo.app.model.ToolsDraft;
import org.fuin.porelo.app.model.WorkOrigin;
import org.fuin.porelo.app.taskstate.AgentBinary;
import org.fuin.porelo.app.taskstate.HostDirectories;
import org.fuin.porelo.app.taskstate.TaskGiven;
import org.fuin.porelo.app.taskstate.TaskGuide;
import org.fuin.porelo.app.taskstate.TaskIdentities;
import org.fuin.porelo.app.taskstate.TaskLacks;
import org.fuin.porelo.app.taskstate.TaskRepositories;
import org.fuin.porelo.app.taskstate.TaskResult;
import org.fuin.porelo.app.taskstate.TaskRunner;
import org.fuin.porelo.core.project.ProjectException;
import org.fuin.porelo.core.project.TaskRuntime;
import org.fuin.porelo.runtime.ContainerSummary;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.Spec;

/**
 * Starts one agent task against a project, and hands the terminal to a shell inside it.
 *
 * <p><strong>One verb for two cases.</strong> A task that does not exist is created; one that
 * exists and is stopped is brought back with the workspace, the branch and the uncommitted changes
 * it has. The caller cannot know which case they are in - that is what {@code startAction} on the
 * listing is for - and pressing should not be how they find out. A task that is already running is
 * refused rather than started twice.
 *
 * <p><strong>The container is kept unless {@code --rm} says otherwise.</strong> This used to be the
 * other way round: the command a person reaches for first removed what it had just made, which is
 * how an operator lost a task by typing the obvious thing.
 */
@Command(
        name = "start",
        mixinStandardHelpOptions = true,
        exitCodeOnInvalidInput = 64,
        description =
                "Starts a task: creates it, brings back the one that is stopped, or at a terminal goes into"
                        + " the one that is running.")
public class TaskRunCommand implements Callable<Integer>, PoreloFactory.ContextAware {

    /**
     * Exit code recorded for a run that was signalled rather than ended.
     *
     * <p>128 plus SIGINT, the shell's own convention. The value matters less than that it is not
     * zero: {@code cleanUp} stops and keeps a task that ended badly, and an interrupted run is one
     * - the workspace may hold commits that never reached the gate.
     */
    static final int INTERRUPTED = 130;

    @Parameters(
            index = "0",
            arity = "0..1",
            paramLabel = "<task>",
            description =
                    "Name of the task. Without one, in a checkout a task was started from, that task;"
                            + " otherwise the repository's name - or the next free one, such as my-first-2 - and the start"
                            + " says which.")
    private String task = "shell";

    /** Whether the person gave another name in answer to a refusal. */
    private boolean nameGiven;

    /** The held-name line already printed by this command, so a second start says it no more. */
    private @Nullable String nameNoteSaid;

    @Option(
            names = "--short",
            paramLabel = "<name>",
            description =
                    "Optional container spelling: lowercase letters, digits and hyphens, starting with a letter; at most 16 characters and no porelo- prefix.")
    private @Nullable String shortName;

    @Option(
            names = {"-p", "--project"},
            paramLabel = "<name>",
            description =
                    "Project name, as 'porelo project list' prints it. Default: the one that names the"
                            + " checkout you stand in, else 'default'.")
    private @Nullable String projectName;

    @Option(
            names = "--agent",
            paramLabel = "<name>",
            description = "Agent to install in the image. Default: the only one installed.")
    private @Nullable String agentName;

    @Option(
            names = "--provider",
            paramLabel = "<name>",
            description = "Provider to serve the models. Default: the agent's own.")
    private @Nullable String providerName;

    @Option(
            names = "--set",
            paramLabel = "<name>[=<value>]",
            description =
                    "A value the project declares under 'parameters': NAME=VALUE, or NAME alone for the"
                            + " value of its variable in this shell. Repeatable: for a list parameter each adds a"
                            + " value, in the order given; for any other the last wins. Wins over --set-file and"
                            + " --set-env.")
    private java.util.List<String> sets = new java.util.ArrayList<>();

    @Option(
            names = "--set-file",
            paramLabel = "<file>",
            description =
                    "Values from a YAML file of NAME: VALUE, or NAME: [VALUE, ...] for a list parameter."
                            + " Repeatable, the last file naming a parameter winning; wins over --set-env.")
    private java.util.List<Path> setFiles = new java.util.ArrayList<>();

    @Option(
            names = "--set-env",
            description =
                    "Every declared value whose variable is set in this shell; a list parameter's variable is"
                            + " split at newlines. Nothing is taken from the shell without this or --set NAME.")
    private boolean setEnv;

    @Option(
            names = "--credential",
            paramLabel = "<entry>=<destination>",
            description =
                    "Another credential this task holds, beyond the agent's own and the project's: a vault"
                            + " entry and the destination or provider it is for. As NAME=ADAPTER@ADDRESS it"
                            + " lends the task your signed-in credential of that instance, for reading"
                            + " alone. Repeatable. It reaches the task as"
                            + " PORELO_TOKEN_<ENTRY> and PORELO_URL_<ENTRY>, a token worthless anywhere else. An entry is"
                            + " lower-case letters, digits, '_' and '-'.")
    private java.util.Map<String, String> credentials = new java.util.LinkedHashMap<>();

    @Option(
            names = "--credential-type",
            paramLabel = "<type>",
            description = "Overrides the kind recorded with the credential when it was stored.")
    private @Nullable String credentialType;

    @Option(
            names = "--token-hours",
            paramLabel = "<n>",
            description = "How long the phantom token is accepted. Default: ${DEFAULT-VALUE}")
    private int tokenHours = 8;

    @Option(
            names = "--shell",
            paramLabel = "<path>",
            description = "Shell to attach. Default: ${DEFAULT-VALUE}")
    private String shell = "/bin/bash";

    @Option(
            names = "--attach",
            paramLabel = "<what>",
            description = "What to start on attach: agent or shell. Default: ${DEFAULT-VALUE}")
    private String attach = "agent";

    @Option(
            names = "--rm",
            description = "Removes the container when the session ends. Default: it is kept.")
    private boolean rm;

    @Option(
            names = "--stop-on-exit",
            description =
                    "Stops and keeps the task when its shell exits normally. Not with --rm."
                            + " Default: off.")
    private boolean stopOnExit;

    @Option(
            names = "--end-with-agent",
            description =
                    "Ends the session when the agent ends, with no shell left, and stops and"
                            + " keeps the task. Implies --stop-on-exit; not with --rm. Only with"
                            + " --attach agent; refused with --attach shell and --prompt."
                            + " Default: off.")
    private boolean endWithAgent;

    @Option(
            names = "--end-when-settled",
            description =
                    "Stops and keeps the task, or removes it with --rm, once its agent has ended"
                            + " and nothing of it is held, waiting, or released and not yet sent;"
                            + " porelod does it, whether or not this terminal is open. Not with"
                            + " --attach shell, --no-agent, --stop-on-exit or --end-with-agent."
                            + " Default: off.")
    private boolean endWhenSettled;

    @Option(
            names = "--notes",
            description =
                    "At a first start, says everything the ecosystem adapters found: each note"
                            + " whole, with what to add to project.yml, and each finding with its"
                            + " file. Without it the question comes after one line.")
    private boolean notes;

    @Option(
            names = "--dry-run",
            description = "Reports what would be done without starting anything.")
    private boolean dryRun;

    @Option(
            names = {"-P", "--prompt"},
            paramLabel = "<text>",
            description = "Runs the agent with this prompt instead of attaching a shell.")
    private @Nullable String prompt;

    @Option(
            names = "--model",
            paramLabel = "<name>",
            description = "Model to ask the agent for. Only if the agent declares a model flag.")
    private @Nullable String model;

    @Option(
            names = "--effort",
            paramLabel = "<value>",
            description =
                    "Reasoning effort to start the agent with: one of the values 'porelo agents"
                            + " --verbose' lists for it. Without it nothing is passed and the agent"
                            + " runs on its own.")
    private @Nullable String effort;

    @Option(
            names = "--max-turns",
            paramLabel = "<n>",
            description = "Turn limit. Only if the agent declares one.")
    private @Nullable Integer maxTurns;

    @Option(
            names = "--subagents",
            paramLabel = "<n>",
            description =
                    "The most subagents the agent may run at the same time inside the task; 0 for"
                            + " none. Default: the project file's limits.subagents, else 0.")
    private @Nullable Integer subagents;

    @Option(
            names = "--read-landed",
            paramLabel = "<task>",
            description =
                    "Starts this task to read the named task's work where it landed, once its gate"
                            + " forwarded it: its gate shows it that, read only, as"
                            + " origin/landed/<task>/<branch>, and nothing else of any other task."
                            + " Repeatable.")
    private java.util.@Nullable List<String> readLanded;

    @Option(
            names = "--caller-key",
            paramLabel = "KEY",
            description =
                    "A key of the starting program's own, kept with the task from its creation and"
                            + " given back by the daemon's List and Watch, so a program that restarts"
                            + " finds every task it started. Opaque to Porelo, never a caption, never"
                            + " changed by a label; at most "
                            + TaskLaunch.CALLER_KEY_MOST
                            + " characters, no control characters. A key names one task of the"
                            + " project for ever: a start with a key that a task has or had,"
                            + " running, ended or removed, makes nothing, names that task and"
                            + " exits non-zero.")
    private @Nullable String callerKey;

    @Option(
            names = "--certified-ahead",
            paramLabel = "<purpose>",
            description =
                    "Draws the task's key from the project's stock of keys certified ahead: the oldest"
                            + " key of exactly this purpose names the task and leaves the stock, and the"
                            + " task starts certified, with no ssh agent asked. Needs --caller-key and"
                            + " takes no task name, and always creates a new task, never the one this"
                            + " checkout started. With no key left the start is refused and waits for"
                            + " you to certify more. Without it nothing changes.")
    private @Nullable String certifiedAhead;

    @Option(
            names = "--conversation",
            paramLabel = "<name>",
            description = "The conversation of its project the task is put into. Default: none.")
    private @Nullable String conversation;

    @Option(
            names = "--minutes",
            paramLabel = "<n>",
            description =
                    "How long the agent may run, in minutes; then the task is stopped and its log,"
                            + " workspace and result are kept. Default: the project file's"
                            + " mcp.minutes where it names one, otherwise 30.")
    private @Nullable String minutesGiven;

    /** The limit as read from {@link #minutesGiven}, once it is a whole number from 1 up. */
    private int minutes = TaskLaunch.DEFAULT_MINUTES;

    @Option(
            names = "--upstream",
            paramLabel = "<url>",
            description = "Upstream the gate forwards approved pushes to.")
    private @Nullable String upstream;

    @Option(
            names = {"-r", "--repository"},
            paramLabel = "<name>",
            description =
                    "Which of the project's repositories the task works on. Required:"
                            + " there is no default, and the project's own repository is one of the"
                            + " choices.")
    private @Nullable String repository;

    @Option(
            names = "--branch",
            paramLabel = "<name>",
            description =
                    "The task's branch at the forge, named outright instead of by the project's"
                            + " branch.template; it must match branch.pattern too.")
    private @Nullable String branch;

    @Option(
            names = "--from",
            paramLabel = "<branch>",
            description =
                    "Starting branch. Default: your checkout, base_branch, then the repository default.")
    private @Nullable String from;

    @Option(
            names = "--no-gate",
            description =
                    "Runs without a workspace or a git gate. The agent gets an empty"
                            + " directory and cannot commit anywhere.")
    private boolean noGate;

    @Option(
            names = "--online",
            description =
                    "Makes this one task of 'default' online: every push goes on to the central"
                            + " forge at once, with no approval. That is the 'central' your"
                            + " checkout's .porelo.yml or porelo.yml names, else its origin; the"
                            + " start says it before it makes anything. Default: guarded.")
    private boolean online;

    @Option(
            names = "--source",
            paramLabel = "<address>[@<branch>][=<directory>]",
            description =
                    "A repository the task works on, in a new checkout of all that are named: its"
                            + " address, or with -p its name in the project. Its default branch and"
                            + " its own name unless others are given; can be given several times,"
                            + " with --checkout.")
    private java.util.List<String> sources = new java.util.ArrayList<>();

    @Option(
            names = "--checkout",
            paramLabel = "[<folder>/]<name>",
            description =
                    "Where the checkout of the repositories --source names is made. The folder has"
                            + " to be there; without one it is the account's place for checkouts.")
    private @Nullable String checkout;

    @Option(
            names = "--all-repositories",
            description =
                    "Gives the task every repository of the project, its own among them, each at its"
                            + " main as this machine takes it, under /workspace/<repository>/, read"
                            + " only. No gate, nothing pushed; at its end the task is stopped and"
                            + " kept, or removed with --rm.")
    private boolean allRepositories;

    @Option(
            names = "--read-only",
            description =
                    "Gives the task its one repository to read instead of to work on: its main as"
                            + " this machine takes it, under /workspace/<repository>/, read only and"
                            + " without .git, with the repository's own agent, image and egress. No"
                            + " gate, nothing pushed; at its end the task is stopped and kept, or"
                            + " removed with --rm.")
    private boolean readOnly;

    @Option(
            names = "--given",
            paramLabel = "<name>=<file>",
            description =
                    "Gives the task a file to read under /run/porelo/given/<name>, read only: the"
                            + " UTF-8 text of <file> on this machine. At most 16, each at most"
                            + " 1 MiB. Screened by the message filter unless --no-screen-given.")
    private java.util.List<String> givenFiles = new java.util.ArrayList<>();

    @Option(
            names = "--screen-given",
            negatable = true,
            description =
                    "Whether the message filter screens each --given file before anything is made;"
                            + " on by default. A file it withholds or cannot judge stops the start,"
                            + " naming the file alone.")
    private boolean screenGiven;

    /**
     * Whether the message filter screens the given files: on unless {@code --no-screen-given} is
     * among the arguments. Picocli sets a negatable option's field to its regular form's value, so
     * the field alone cannot tell an absent option from the negated one.
     */
    private boolean screeningGiven() {
        return !spec.commandLine().getParseResult().hasMatchedOption("--screen-given")
                || screenGiven;
    }

    @Option(
            names = "--result",
            paramLabel = "<file>",
            description =
                    "Names the one file the task hands back at its end: its agent writes it into"
                            + " /run/porelo/result/, and the host keeps it, at most 1 MiB of text,"
                            + " until the next start of the task. A name, no directory.")
    private @Nullable String result;

    @Option(
            names = "--clearance",
            paramLabel = "<mode>",
            description =
                    "What to do with a blocked connection: prompt, allow, deny, or off."
                            + " Default: ${DEFAULT-VALUE}")
    private String clearance = "prompt";

    @Option(
            names = "--raw",
            description = "Shows the agent's output as it came, without its own formatter.")
    private boolean raw;

    @Option(
            names = "--detach",
            description = "Starts the task and returns, instead of handing over a shell.")
    private boolean detach;

    @Option(
            names = "--no-input",
            description =
                    "Asks nothing: what is missing is refused and named, as without a terminal.")
    private boolean noInput;

    @Option(
            names = "--yes",
            description =
                    "Takes a harmless remedy for what is missing without asking; never trusts or discards."
                            + " On a host in test mode it also starts a task without a certificate.")
    private boolean yes;

    @Option(
            names = "--host",
            paramLabel = "<login>@<host>",
            description =
                    "Starts the task on that host over SSH, its key certified here by your own agent,"
                            + " which is never forwarded. Starts it detached; paths and files are the host's.")
    private @Nullable String host;

    @Option(
            names = "--host-directory",
            paramLabel = "<dir>",
            description =
                    "Mounts this directory, an absolute path on the host the task runs on, into a new"
                            + " task at /porelo/exchange. Potentially insecure: the task can change and"
                            + " delete everything in it. A terminal asks first.")
    private @Nullable String hostDirectory;

    @Option(
            names = "--accept-reminder",
            description =
                    "Accepts the reminder of --host-directory without being asked; --yes never does.")
    private boolean acceptReminder;

    @Option(
            names = "--certify-stdin",
            hidden = true,
            description =
                    "Asks for the task's certificate on standard output and reads it from standard"
                            + " input. Under --json its request lines share standard output with"
                            + " the one answer, ahead of it; a start on a host reads them there.")
    private boolean certifyStdin;

    @Option(
            names = "--restarted",
            description =
                    "Brings back every task the machine took down when it restarted, each whole or not at"
                            + " all, without naming them; a task started with a prompt stays stopped, its session kept.")
    private boolean restarted;

    @Option(
            names = "--right",
            paramLabel = "<right>",
            description =
                    "A right the task holds: push, reply, openThreads, resolveThreads, start, stop,"
                            + " done, report or reject. Repeatable; any --right replaces the default"
                            + " rights, push and reply at its own work. A start at another task's work"
                            + " names its rights.")
    private java.util.@Nullable List<String> rights;

    @picocli.CommandLine.Mixin private final GrantOptions grantOptions = new GrantOptions();

    @Option(
            names = "--no-agent",
            description =
                    "Starts the task with no agent and no right: no agent files, provider, phantom"
                            + " token or MCP endpoint, a shell attached. At another task's waiting push"
                            + " it gets the project's services; an agent can never be started in it.")
    private boolean noAgent;

    @Option(
            names = "--json",
            description =
                    "Prints one JSON object on standard output: once the task stands task, commit,"
                            + " mode, noAgent and sidecar; for a refused start refused, exit, detail"
                            + " and, for AGENT_REFUSED, provider. Only with --detach.")
    private boolean json;

    @Option(
            names = "--place",
            paramLabel = "<url>|own|push:<name>[@<commit>]",
            description =
                    "Where the task's run works: a pull request by its https address, own for the"
                            + " pull request from the task's own branch, or push:<name> for the task's"
                            + " own gate push, the default. push:<name>@<commit> names another task's"
                            + " waiting push only while its head is that commit.")
    private @Nullable String place;

    /** Checks the parts and place; a start is refused until the binary plugs its check in. */
    private @Nullable StartPlaces places;

    /**
     * Asks and pulls the sources that moved; a start says nothing of them until it is plugged in.
     */
    private @Nullable MovedSources movedSources;

    /** Whether this start asked about moved sources, so that one tried again asks once. */
    private boolean movedAsked;

    /** Called each time a run this start makes begins; nothing by default. */
    private Runnable runBegins = () -> {};

    /** Told why each start this command refuses itself is refused, once it has said so. */
    private java.util.function.Consumer<StartRefusal> refusals = reason -> {};

    /** The one answer under {@code --json}, made once for every try of the start. */
    private @Nullable StartAnswer jsonAnswer;

    @Spec private CommandSpec spec;

    /** Whether a person is at a terminal; a test says so, since it has none. */
    java.util.function.BooleanSupplier terminal = Offer::atTerminal;

    /**
     * Where a start with no project named looks; a test has no directory of its own to stand in.
     */
    Path standing = Path.of(".");

    /** Takes an organization's project anew before a start; a test refuses it. */
    java.util.function.Function<PoreloContext, TaskStarting> starting = TaskStarting::of;

    /** Reads the organization whose card may pin a host; a test answers it. */
    OrganizationHostPin.Reader organization = OrganizationHostPin.ORGANIZATION;

    /** Who asks a build-tool plugin what a repository needs. */
    EcosystemDetector detector = EcosystemDetector.INSTALLED;

    /** Who answers a first start's question. */
    Offer.Asker firstStartAsker = TerminalQuestions.asker();

    /**
     * Asks whether to start a task without a certificate on a host in test mode; a test answers it.
     */
    Offer.Asker uncertifiedAsker = TerminalQuestions.asker();

    /** Who is asked to accept the reminder of a directory of the host. */
    private Offer.Asker reminderAsker = TerminalQuestions.asker();

    /** Whether the reminder was accepted, so that a start tried again asks once. */
    private boolean reminded;

    /** The host's helper for this machine; a test names one whose files read as root's. */
    java.util.function.Function<PoreloContext, HostPerson> hosts = HostPerson::new;

    /**
     * Asks whether to propose an UNASKED repository's tools in {@code default}; a test answers it.
     */
    Offer.Asker proposalAsker = TerminalQuestions.asker();

    /**
     * Whether this start's first look already put the adapters' findings, or none, to the person.
     */
    private boolean adaptersSpoken;

    /** Asks whether to go into the task this checkout already has; a test answers it. */
    Offer.Asker taskAsker = TerminalQuestions.asker();

    private PoreloContext context = PoreloContext.UNSET;

    /** The phantom-token environment, kept so the agent run gets the same one the container has. */
    private java.util.Map<String, String> environmentCache = java.util.Map.of();

    @Override
    public void setContext(PoreloContext context) {
        this.context = context;
    }

    /**
     * Has the reason of every start this command or its launch refuses told to a listener, as well
     * as said: the words and the exit code do not tell one reason from another with the same code.
     *
     * @param listener Told each reason once it has been said.
     * @return This command.
     */
    TaskRunCommand refusingTo(final java.util.function.Consumer<StartRefusal> listener) {
        this.refusals = java.util.Objects.requireNonNull(listener, "listener");
        return this;
    }

    /**
     * Has the reminder of a directory of the host asked of this instead of the terminal's person.
     *
     * @param asker Who is asked.
     * @return This command.
     */
    TaskRunCommand remindingBy(final Offer.Asker asker) {
        this.reminderAsker = java.util.Objects.requireNonNull(asker, "asker");
        return this;
    }

    private GivenScreen.@Nullable Filter givenFilter;

    /**
     * Screens the files a start gives by this instead of the installed message filter.
     *
     * @param filter The check.
     * @return This command.
     */
    TaskRunCommand screeningGivenBy(final GivenScreen.Filter filter) {
        this.givenFilter = java.util.Objects.requireNonNull(filter, "filter");
        return this;
    }

    /**
     * Checks the parts and place a start names with this check.
     *
     * @param check The check.
     * @return This command.
     */
    public TaskRunCommand placedBy(final StartPlaces check) {
        this.places = java.util.Objects.requireNonNull(check, "check");
        return this;
    }

    /**
     * Asks and pulls the sources that moved past the person's checkout with this.
     *
     * @param sources What does it.
     * @return This command.
     */
    public TaskRunCommand pullingBy(final MovedSources sources) {
        this.movedSources = java.util.Objects.requireNonNull(sources, "sources");
        return this;
    }

    /**
     * Says what is called each time a run this start makes begins, so a caller that does not wait
     * for the run's end knows when the task works again.
     *
     * @param begins What is called, on the run's own thread.
     * @return This command.
     */
    public TaskRunCommand whenRunBegins(final Runnable begins) {
        this.runBegins = java.util.Objects.requireNonNull(begins, "begins");
        return this;
    }

    /**
     * Builds the command line a start of one task runs through, as the person's own {@code task
     * start} would: the whole command tree, built from the root class, with the check of the parts
     * and place the root's own start was given.
     *
     * @param root The command line this was reached through.
     * @param context The account.
     * @param begins Called each time a run this start makes begins.
     * @return The command line, its output not yet directed.
     */
    public static picocli.CommandLine startThrough(
            final picocli.CommandLine root, final PoreloContext context, final Runnable begins) {
        final picocli.CommandLine start =
                new picocli.CommandLine(root.getCommand().getClass(), new PoreloFactory(context))
                        .setParameterExceptionHandler(CliErrors.handler())
                        .setExecutionExceptionHandler(CliErrors.failures(context.paths()));
        final TaskRunCommand given = startOf(root);
        if (start.getSubcommands().get("task") instanceof picocli.CommandLine group
                && group.getSubcommands().get("start") instanceof picocli.CommandLine nested
                && nested.getCommand() instanceof TaskRunCommand run) {
            if (given != null && given.places != null) {
                run.placedBy(given.places);
            }
            if (given != null && given.movedSources != null) {
                run.pullingBy(given.movedSources);
            }
            run.whenRunBegins(begins);
        }
        return start;
    }

    static @Nullable StartPlaces placesOf(final picocli.CommandLine root) {
        final TaskRunCommand start = startOf(root);
        return start == null ? null : start.places;
    }

    static @Nullable MovedSources movedSourcesOf(final picocli.CommandLine root) {
        final TaskRunCommand start = startOf(root);
        return start == null ? null : start.movedSources;
    }

    private static @Nullable TaskRunCommand startOf(final picocli.CommandLine root) {
        return root.getSubcommands().get("task") instanceof picocli.CommandLine group
                        && group.getSubcommands().get("start") instanceof picocli.CommandLine nested
                        && nested.getCommand() instanceof TaskRunCommand run
                ? run
                : null;
    }

    /**
     * Returns how somebody is meant to be involved in this task.
     *
     * <p>Derived here, once, from what was asked for: a prompt means nobody is expected to be
     * watching, and otherwise it is whichever session was asked to be attached. Written down at
     * start rather than re-derived later, because a task that has finished no longer has flags to
     * derive it from.
     *
     * @return The mode.
     */
    private org.fuin.porelo.wire.TaskMode mode() {
        if (noAgent) {
            return org.fuin.porelo.wire.TaskMode.SHELL;
        }
        if (prompt != null) {
            return org.fuin.porelo.wire.TaskMode.UNATTENDED;
        }
        return "shell".equals(attach)
                ? org.fuin.porelo.wire.TaskMode.SHELL
                : org.fuin.porelo.wire.TaskMode.AGENT;
    }

    /**
     * What a detached start answers a program under {@code --json}: the task, the commit its
     * workspace was frozen at when it reads another task's work ("" otherwise), its mode and
     * whether it runs without an agent.
     *
     * @param container The task's container.
     * @return The answer's fields, in their order.
     */
    private java.util.Map<String, Object> started(final String container) {
        final RunPlace place = RunPlace.readFrom(context.paths().tasks().containerState(container));
        final RunPlace.Pin pin = place == null ? null : place.pinned();
        final java.util.Map<String, Object> answer = new java.util.LinkedHashMap<>();
        // The container name task list shows, which attach, stop and remove take as given.
        answer.put("task", container);
        answer.put("commit", pin == null ? "" : pin.head());
        answer.put("mode", mode().name());
        answer.put("noAgent", noAgent);
        // The file the printed sidecar line names, in the task's state folder.
        answer.put(
                "sidecar",
                context.paths()
                        .tasks()
                        .containerState(container)
                        .resolve("sidecar.json")
                        .toString());
        return answer;
    }

    /**
     * The one answer under {@code --json}, or {@code null} without it.
     *
     * @return The answer, the same for every try of the start.
     */
    private @Nullable StartAnswer jsonAnswer() {
        if (!json) {
            return null;
        }
        if (jsonAnswer == null) {
            jsonAnswer = new StartAnswer(spec.commandLine().getOut(), providerName);
        }
        return jsonAnswer;
    }

    /**
     * Where a line for a person goes: standard output, or under {@code --json} standard error,
     * since standard output holds the one answer alone.
     */
    private PrintWriter said() {
        return json ? spec.commandLine().getErr() : spec.commandLine().getOut();
    }

    /**
     * Answers, under {@code --json}, an agent's run that ended otherwise than well as a failed
     * command, unless its refusal was answered already; without it, nothing.
     *
     * @param container The task's container, which stands.
     * @param code The run's exit code, answered as it is.
     * @return {@code code}.
     */
    int ranUnderJson(final String container, final int code) {
        final StartAnswer answering = jsonAnswer();
        if (answering != null
                && !answering.given()
                && code == StartRefusal.COMMAND_FAILED.exitCode()) {
            answering.ranBadly(
                    container,
                    code,
                    java.util.List.of("the agent's run ended otherwise than well"));
            lastRefusal = StartRefusal.COMMAND_FAILED;
        }
        return code;
    }

    /**
     * Answers a started task under {@code --json}; without it, nothing.
     *
     * @param container The task's container.
     * @param code The start's exit code, answered as it is.
     * @return {@code code}.
     */
    private int answeredStarted(final String container, final int code) {
        final StartAnswer answering = jsonAnswer();
        if (answering != null && code == 0) {
            answering.started(started(container));
        }
        return code;
    }

    /**
     * Returns the one existing task the given name means, when the directory is in no checkout;
     * else {@code null}. In a checkout the checkout says the project, and a name there may be a new
     * task's.
     */
    private @Nullable ContainerSummary existingOutsideACheckout() {
        if (TaskTarget.fromCheckout(context, standing) != null) {
            return null;
        }
        final String container = TaskTarget.spelled(context, task);
        return context.containers().poreloTasks().stream()
                .filter(summary -> summary.name().equals(container))
                .findFirst()
                .orElse(null);
    }

    /**
     * Returns the host's arguments for a start: the same ones less {@code --host}, certified and
     * detached there.
     *
     * @param spec The parsed start.
     * @param reminded Whether the person accepted here the reminder of a directory of the host,
     *     which nobody can be asked there.
     * @return The host's Porelo arguments.
     */
    static java.util.List<String> hostArguments(final CommandSpec spec, final boolean reminded) {
        final java.util.List<String> host =
                java.util.List.of("--certify-stdin", "--detach", "--no-input");
        final java.util.List<String> arguments =
                new java.util.ArrayList<>(java.util.List.of("task", "start"));
        // From what was parsed, not from the words given: each value goes with its own option, as
        // "--name=value", so no word can pair with another option there or slip behind a "--".
        final picocli.CommandLine.ParseResult parsed = spec.commandLine().getParseResult();
        // Each option once, however often it was given: its values hold every occurrence.
        for (final picocli.CommandLine.Model.OptionSpec option :
                new java.util.LinkedHashSet<>(parsed.matchedOptions())) {
            final String name = option.longestName();
            if (name.equals("--host")
                    || host.contains(name)
                    || reminded && name.equals(HostDirectoryReminder.ACCEPT)) {
                continue;
            }
            if (option.arity().max() == 0) {
                // Its value, not its name alone: "--x=false" and a negated "--no-x" stay false.
                arguments.add(name + "=" + option.getValue());
                continue;
            }
            for (final String value : option.originalStringValues()) {
                arguments.add(name + "=" + value);
            }
        }
        if (reminded) {
            arguments.add(HostDirectoryReminder.ACCEPT);
        }
        arguments.addAll(host);
        final java.util.List<String> positionals = new java.util.ArrayList<>();
        for (final picocli.CommandLine.Model.PositionalParamSpec positional :
                parsed.matchedPositionals()) {
            positionals.addAll(positional.originalStringValues());
        }
        if (!positionals.isEmpty()) {
            arguments.add("--");
            arguments.addAll(positionals);
        }
        return arguments;
    }

    /**
     * Reads the files {@code --given} names, each {@code <name>=<file>}, as UTF-8 text, and checks
     * them as the launch does.
     *
     * @param into Where each is put, by its name, in the order given.
     * @return Why they cannot be given, or {@code null}.
     */
    private @Nullable String readGiven(final java.util.Map<String, String> into) {
        for (final String each : givenFiles) {
            final int at = each.indexOf('=');
            if (at <= 0 || at == each.length() - 1) {
                return "takes <name>=<file>, not '" + each + "'";
            }
            final String name = each.substring(0, at);
            final java.nio.file.Path file = java.nio.file.Path.of(each.substring(at + 1));
            if (into.containsKey(name)) {
                return "'" + name + "' is given twice";
            }
            if (!java.nio.file.Files.isRegularFile(file)) {
                return file + " is no file to read";
            }
            final byte[] bytes;
            try (java.io.InputStream input = java.nio.file.Files.newInputStream(file)) {
                bytes = input.readNBytes(TaskGiven.MOST + 1);
            } catch (java.io.IOException ex) {
                return file + " cannot be read: " + ex.getMessage();
            }
            if (bytes.length > TaskGiven.MOST) {
                return "'" + name + "' is more than the 1 MiB a given file may have";
            }
            try {
                into.put(
                        name,
                        java.nio.charset.StandardCharsets.UTF_8
                                .newDecoder()
                                .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                                .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                                .decode(java.nio.ByteBuffer.wrap(bytes))
                                .toString());
            } catch (java.nio.charset.CharacterCodingException ex) {
                return "'" + name + "' is not UTF-8 text";
            }
        }
        return TaskGiven.refusal(into);
    }

    /**
     * Starts the task on a host, by the same arguments less {@code --host}, certified here.
     *
     * @param out Where the host's output goes.
     * @param err Where its errors go.
     * @return The host's exit code.
     */
    private int onHost(final PrintWriter out, final PrintWriter err) {
        final String refused = hostRefusal();
        if (refused != null) {
            // --host is this command's own option; the start never sees it.
            return refused(err, StartRefusal.WRONG_USE, refused);
        }
        final java.nio.file.Path agent = RemoteStart.agent(context);
        if (agent == null) {
            // --host is this command's own option; the start never sees it.
            return refused(
                    err,
                    StartRefusal.WRONG_USE,
                    "--host certifies the task's key with your agent: run it on your own"
                            + " computer, where your card's key is in your ssh-agent; none is"
                            + " running here");
        }
        final String destination = java.util.Objects.requireNonNull(host);
        // Whether its task is there already, and what its path holds, only that host can say.
        final String unreminded = reminderRefusal(destination, err);
        if (unreminded != null) {
            // The host's start is never asked: nobody is at a terminal there.
            return refused(err, StartRefusal.WRONG_USE, unreminded, true);
        }
        final java.util.List<String> arguments = hostArguments(spec, reminded);
        final OrganizationHostPin.@Nullable Pin pin;
        try {
            pin = OrganizationHostPin.choose(destination, organization.read(context));
        } catch (OrganizationHostPin.Refused ex) {
            // The organization's card of the host refuses it, with its own code.
            return refused(
                    err,
                    StartRefusal.ORGANIZATION_REFUSED,
                    ex.code(),
                    String.valueOf(ex.getMessage()));
        } catch (java.io.IOException ex) {
            // --host runs on another machine; the start never sees it.
            return refused(
                    err,
                    StartRefusal.ORGANIZATION_REFUSED,
                    "your organization could not be read; check it with porelo org --json");
        }
        try (RemoteStart.Connection connection =
                RemoteStart.connection(context, destination, pin)) {
            return new RemoteStart(
                            connection.command(),
                            agent,
                            pin,
                            TaskCertification.validity(context),
                            context.limits())
                    .answering(jsonAnswer())
                    .run(arguments, java.util.Objects.requireNonNull(projectName), task, out, err);
        } catch (java.io.IOException ex) {
            // --host runs on another machine; the start never sees it.
            return refused(
                    err,
                    StartRefusal.HOST_UNREACHABLE,
                    "could not reach " + host + ": " + ex.getMessage());
        }
    }

    /**
     * Says why a start cannot be run on a host as given, or {@code null}. The host runs the same
     * start in its own account, with no checkout and its own environment, so whatever this machine
     * would take from either has to be given.
     */
    private @Nullable String hostRefusal() {
        if (!java.util.Objects.requireNonNull(host).matches(RemoteStart.HOST)) {
            return "--host takes <login>@<host>";
        }
        if (restarted) {
            return "--host does not take --restarted";
        }
        if (certifiedAhead != null && !certifiedAhead.isEmpty()) {
            return "--host does not take --certified-ahead: a host starts with a key of its own";
        }
        // Named, not defaulted: the host would pick its own name, and the certificate this one.
        if (!spec.commandLine().getParseResult().hasMatchedPositional(0)
                || task.isBlank()
                || task.startsWith("@")
                || task.startsWith("-")) {
            return "--host needs the task's name, which its certificate names";
        }
        if (projectName == null || projectName.isBlank()) {
            return "--host needs --project: the host has no checkout to take it from";
        }
        if (!projectName.matches(RemoteStart.PROJECT)) {
            return "--host needs a project's name, " + RemoteStart.PROJECT;
        }
        // The host would take a container's spelling for the task it names, and certify that.
        if (org.fuin.porelo.core.project.ContainerName.isPorelo(task)) {
            return "--host needs the task's own name, not its container's";
        }
        final java.util.Optional<String> misnamed =
                org.fuin.porelo.core.project.ContainerName.refusal(projectName, task);
        if (misnamed.isPresent()) {
            return misnamed.get();
        }
        if (!setFiles.isEmpty()) {
            return "--host does not take --set-file: the host would read it from its own files";
        }
        if (!givenFiles.isEmpty()) {
            return "--host does not take --given: the host would read it from its own files, and"
                    + " a file's text goes to a host on a start's input, never as arguments";
        }
        if (setEnv || sets.stream().anyMatch(each -> !each.contains("="))) {
            return "--host takes --set NAME=VALUE only: the host's environment is not this shell's";
        }
        return null;
    }

    /**
     * Has the person accept the reminder of the directory the start names, once for all its tries.
     *
     * @param on The host the directory is on.
     * @param err Where the reminder is shown.
     * @return Why the start does not go on, or {@code null} when it does.
     */
    private @Nullable String reminderRefusal(final String on, final PrintWriter err) {
        final String directory = hostDirectory;
        if (directory == null || acceptReminder || reminded) {
            return null;
        }
        final HostDirectoryReminder reminder = new HostDirectoryReminder(directory, on);
        // --yes is not asked about: it takes harmless remedies, and this is none.
        if (noInput || dryRun || !terminal.getAsBoolean()) {
            return reminder.unaccepted();
        }
        reminded = reminder.accepted(reminderAsker, err);
        return reminded ? null : reminder.declined();
    }

    /** Says why the directory named cannot be one of this host's, or {@code null}. */
    private @Nullable String hostDirectoryRefusal() {
        final String directory = hostDirectory;
        if (directory == null) {
            return null;
        }
        if (restarted) {
            return "--restarted brings back tasks with the directory each was made with, so it"
                    + " takes no --host-directory";
        }
        if (!directory.startsWith("/") || HostDirectories.unmountable(directory)) {
            return "--host-directory takes an absolute path without a colon or a control character,"
                    + " not "
                    + TerminalText.line(directory);
        }
        return null;
    }

    /**
     * Tells whether the task named is there already, as far as that shows before its project is
     * read, so that nobody accepts a reminder for a start that is refused; {@link #exists} has the
     * last word.
     */
    private boolean namedAndThere() {
        if (!spec.commandLine().getParseResult().hasMatchedPositional(0)) {
            return false;
        }
        if (projectName == null
                && (existingOutsideACheckout() != null
                        || WorkOrigin.startedHere(context, standing, task) != null)) {
            return true;
        }
        final String project =
                projectName == null ? org.fuin.porelo.app.account.DefaultProject.NAME : projectName;
        return new TaskIdentities(context).lookup(task, project)
                        instanceof TaskIdentities.Found found
                && context.containers().poreloTasks().stream()
                        .anyMatch(each -> each.name().equals(found.identity().container()));
    }

    /** Refuses a directory for a task that is there: it was mounted when it was made, or never. */
    private int directoryKept(final PrintWriter err) {
        return refused(
                err,
                StartRefusal.TASK_KEPT_AS_MADE,
                task
                        + " is there already and keeps the directory it was made with, or none;"
                        + " start it again without --host-directory, or start a new task under"
                        + " another name");
    }

    @Override
    public Integer call() {
        try {
            return started(this::startOnceOrRefused, context.limits());
        } finally {
            // Once for all its tries: one the person answered with another way is no failed start.
            final StartUnderWay accepted = listed;
            if (accepted != null) {
                accepted.over();
            }
        }
    }

    /**
     * One start, a run that could not begin at its pull request refusing it. Under {@code --json} a
     * start that ended otherwise than well without its answer is answered by the refusal it said
     * last, or as a start that failed.
     */
    private int startOnceOrRefused() {
        return oneTry(this::startOnceOrSaid);
    }

    /**
     * Runs one try of the start and answers it under {@code --json} as {@link #startOnceOrRefused}
     * says.
     *
     * @param start The try.
     * @return Its exit code.
     */
    int oneTry(final java.util.function.IntSupplier start) {
        // A try is answered by its own refusal, never by one an earlier try said.
        lastRefusal = null;
        final int code = start.getAsInt();
        final StartAnswer answering = jsonAnswer();
        if (answering != null && code != 0 && code != TaskLaunch.RETRY && !answering.given()) {
            new PrintedNotices(spec.commandLine().getErr(), spec.commandLine().getErr(), answering)
                    .refused(lastRefusal == null ? StartRefusal.START_FAILED : lastRefusal, code);
        }
        return code;
    }

    /** The reason of the last refusal this command said or was told, for its answer. */
    @Nullable StartRefusal lastRefusal;

    private int startOnceOrSaid() {
        try {
            final int code = startOnce();
            final StartUnderWay accepted = listed;
            return code != 0
                            && accepted != null
                            && accepted.calledOff()
                            && lastRefusal != StartRefusal.START_STOPPED
                            && !answered()
                    ? stoppedByItsId(accepted)
                    : code;
        } catch (RuntimeException ex) {
            final StartUnderWay accepted = listed;
            if (accepted != null && accepted.calledOff()) {
                return stoppedByItsId(accepted);
            }
            return endedBy(ex);
        } finally {
            final StartSteps.Whole begun = whole;
            whole = null;
            if (begun != null) {
                begun.close();
            }
        }
    }

    /** Whether a program was given this start's one answer already. */
    private boolean answered() {
        final StartAnswer answering = jsonAnswer();
        return answering != null && answering.given();
    }

    /** Says that this start was stopped by its id before its launch could say so. */
    private int stoppedByItsId(final StartUnderWay accepted) {
        accepted.settle();
        return refused(
                spec.commandLine().getErr(),
                StartRefusal.START_STOPPED,
                task + " was stopped while it was being started");
    }

    private int endedBy(final RuntimeException failure) {
        try {
            throw failure;
        } catch (NoAgent noAgent) {
            return refused(
                    spec.commandLine().getErr(), StartRefusal.WRONG_USE, noAgent.getMessage());
        } catch (TaskLaunch.RunStarts.Refused refusal) {
            return refused(
                    spec.commandLine().getErr(),
                    StartRefusal.RUN_PLACE_NOT_REACHED,
                    refusal.getMessage());
        } catch (RuntimeException ex) {
            final StartUnderWay accepted = listed;
            if (accepted != null) {
                accepted.broke(ex);
            }
            throw ex;
        }
    }

    /** This command's start in the account's list, for all its tries; {@code null} before one. */
    private @Nullable StartUnderWay listed;

    /** Lists this start from now on, or says anew what it starts. */
    private void accepted(final String project) {
        // A start that draws a certified key is named by it, and says so once it has it.
        final String name = certifiedAhead == null || certifiedAhead.isEmpty() ? task : "";
        final StartEntry.Described described =
                new StartEntry.Described(
                        project,
                        name,
                        "",
                        java.util.Objects.requireNonNullElse(agentName, ""),
                        mode().name(),
                        java.util.Objects.requireNonNullElse(callerKey, ""));
        final StartUnderWay before = listed;
        if (before == null) {
            listed = StartsUnderWay.of(context).begin(described);
        } else {
            before.accepted(described);
        }
    }

    /** Keeps for the list of starts why this one was refused. */
    private void failedFor(
            final StartRefusal reason, final int exit, final java.util.List<String> detail) {
        final StartUnderWay accepted = listed;
        if (accepted != null) {
            accepted.failed(reason.word(), exit, detail);
        }
    }

    /** The start under way, from its request on; {@code null} outside a try. */
    private StartSteps.@Nullable Whole whole;

    /** How often a start begins again after the person chose another way, at factor 1.0. */
    static final int REPEATS = 3;

    /**
     * Starts, and starts again while the person answered a refusal with another way to start -
     * another name, or a shell - at most {@link #REPEATS} times under the account's {@code retries}
     * factor, so answers that each lead to another refusal end rather than loop.
     *
     * @param start One start, answering {@link TaskLaunch#RETRY} for another.
     * @param limits The account's time factors.
     * @return What the last start answered; 69 when it still asked for another.
     */
    static int started(
            final java.util.function.IntSupplier start,
            final org.fuin.porelo.wire.LimitFactors limits) {
        final int repeats = limits.tries(REPEATS);
        int code = start.getAsInt();
        for (int tries = 0; code == TaskLaunch.RETRY && tries < repeats; tries++) {
            code = start.getAsInt();
        }
        // The retry loop is this command's own: a start never says it gave up asking.
        return code == TaskLaunch.RETRY ? 69 : code;
    }

    /** Says once what a task under a runtime with less protection does without, and goes on. */
    private void tellOfRuntime(final TaskRuntime runtime, final PrintWriter err) {
        RuntimeNotice.due(
                        context.paths(),
                        runtime.word(),
                        TaskLacks.lacking(runtime, context.facts()))
                .ifPresent(
                        notice -> {
                            err.println(notice.line());
                            try {
                                notice.said(context.paths(), notice.id());
                            } catch (final java.io.IOException ex) {
                                err.println(
                                        "porelo: warning: could not keep that this was said, so it"
                                                + " is said again: "
                                                + ex.getMessage());
                            }
                            err.flush();
                        });
    }

    /**
     * Names an unnamed task after a repository and says, before the task line the caller prints
     * next, when the repository's own name was held and another was taken.
     *
     * @param project The project's name.
     * @param repository The repository's name.
     * @return The name.
     */
    private String named(final String project, final String repository) {
        final TaskNames.Chosen chosen = TaskNames.choose(context, project, repository);
        // Once: a start the person answered with another way runs this again for the same name.
        if (chosen.note() != null && !chosen.note().equals(nameNoteSaid)) {
            said().println(chosen.note());
            nameNoteSaid = chosen.note();
        }
        return chosen.name();
    }

    /**
     * Says a refusal this command line makes where the start could not: its words and its code come
     * from the start's own, as {@link StartLines} makes them.
     *
     * @param err Where it goes.
     * @param reason Why.
     * @param detail What a person is told, without Porelo's prefix.
     * @return The reason's exit code.
     */
    private int refused(
            final PrintWriter err, final StartRefusal reason, final @Nullable String detail) {
        return refused(err, reason, detail, false);
    }

    private int refused(
            final PrintWriter err,
            final StartRefusal reason,
            final @Nullable String detail,
            final boolean nothingCreated) {
        new PrintedNotices(err, err, jsonAnswer())
                .ended(
                        new StartResult.Refused(
                                reason, java.util.List.of(String.valueOf(detail)), nothingCreated));
        failedFor(reason, reason.exitCode(), java.util.List.of(String.valueOf(detail)));
        lastRefusal = reason;
        refusals.accept(reason);
        return reason.exitCode();
    }

    /**
     * Says a refusal whose exit code is not its reason's own, as an organization's refusal carries
     * the organization's code: printed as {@link #refused(PrintWriter, StartRefusal, String)}
     * prints it, and answered under {@code --json} with that code.
     *
     * @param err Where it goes.
     * @param reason Why.
     * @param exit The exit code.
     * @param detail What a person is told, without Porelo's prefix.
     * @return {@code exit}.
     */
    private int refused(
            final PrintWriter err, final StartRefusal reason, final int exit, final String detail) {
        final java.util.List<String> lines =
                StartLines.lines(new StartResult.Refused(reason, java.util.List.of(detail), false));
        lines.forEach(err::println);
        err.flush();
        final StartAnswer answering = jsonAnswer();
        if (answering != null) {
            answering.refused(reason, exit, lines);
        }
        failedFor(reason, exit, java.util.List.of(detail));
        lastRefusal = reason;
        refusals.accept(reason);
        return exit;
    }

    /**
     * Answers, under {@code --json}, a refusal this command said in words of its own or not at all;
     * without it, nothing is added to what was said.
     *
     * @param reason Why.
     * @param exit The exit code.
     * @param lines What a person was told, or a line that names it where nothing was said.
     * @return {@code exit}.
     */
    private int answeredRefusal(
            final StartRefusal reason, final int exit, final java.util.List<String> lines) {
        final StartAnswer answering = jsonAnswer();
        if (answering != null) {
            answering.refused(reason, exit, lines);
        }
        failedFor(reason, exit, lines);
        lastRefusal = reason;
        return exit;
    }

    /** The reason of a start's parts-and-place refusal, by the exit code it carries. */
    private static StartRefusal placesReason(final int exit, final boolean ruleBroken) {
        if (exit == StartRefusal.PARTS_BROKEN.exitCode()) {
            return ruleBroken ? StartRefusal.PARTS_BROKEN : StartRefusal.WRONG_USE;
        }
        if (exit == StartRefusal.RIGHTS_CHANGED.exitCode()) {
            return StartRefusal.RIGHTS_CHANGED;
        }
        throw new IllegalStateException(
                "a parts and place check refuses with 64 or 69, not " + exit);
    }

    /**
     * The exit code of a run in a task brought back: a refusal keeps the code it owns, and a run
     * that ended otherwise than well is a failed command.
     */
    private static int runEnded(final StartResult result) {
        if (result instanceof StartResult.Refused || result instanceof StartResult.Failed) {
            return result.exitCode();
        }
        return result.exitCode() == 0 ? 0 : StartRefusal.COMMAND_FAILED.exitCode();
    }

    /**
     * Takes the way the person chose instead of a refusal, for the next start.
     *
     * @param launch The start.
     * @param result How it ended; {@link StartResult.Ended} with {@link TaskLaunch#RETRY} says the
     *     person chose another way.
     * @return The code, {@link TaskLaunch#RETRY} when the next start is to go another way.
     */
    private int retried(final TaskLaunch launch, final StartResult result) {
        // A start the launch refused, at its container's gate too, is told by its reason as one
        // this command refuses itself: its code alone does not tell one reason from another.
        if (result instanceof StartResult.Refused refusal) {
            lastRefusal = refusal.reason();
            refusals.accept(refusal.reason());
        } else if (result instanceof StartResult.Failed failure) {
            lastRefusal = failure.reason();
            refusals.accept(failure.reason());
        }
        final int code = result.exitCode();
        final String chosen = launch.retry();
        final boolean another =
                result instanceof StartResult.Ended ended && ended.exitCode() == TaskLaunch.RETRY;
        if (!another || chosen == null) {
            // The retry is this command's own: a start never says it gave up asking.
            return another ? 69 : code;
        }
        if (chosen.equals("shell")) {
            attach = "shell";
        } else if (chosen.startsWith("name:")) {
            task = chosen.substring("name:".length());
            nameGiven = true;
        }
        return code;
    }

    /**
     * Asks a person at a terminal whether to go into a task this checkout already has: a running
     * one is attached to, a stopped one started again.
     *
     * @param started The checkout's tasks, the running ones first.
     * @return The task chosen; empty when the person chose a new task.
     * @throws IllegalArgumentException When the answer chooses nothing.
     * @throws IllegalStateException When there is no answer.
     */
    private java.util.Optional<TaskTarget.CheckoutTask> checkoutTaskChosen(
            final java.util.List<TaskTarget.CheckoutTask> started) {
        final String question;
        if (started.size() == 1) {
            final TaskTarget.CheckoutTask only = started.getFirst();
            question =
                    only.running()
                            ? only.task() + " is running. Attach to it instead? [Y/n]"
                            : only.task() + " is stopped. Start it again? [Y/n]";
        } else {
            final StringBuilder listed = new StringBuilder("This checkout has");
            for (int i = 0; i < started.size(); i++) {
                final TaskTarget.CheckoutTask each = started.get(i);
                listed.append(i == 0 ? " " : ", ")
                        .append(i + 1)
                        .append(") ")
                        .append(each.task())
                        .append(each.running() ? " (running)" : " (stopped)");
            }
            question = listed + ". Which one, by number, or n for a new task? [1/n]";
        }
        final String answer = taskAsker.ask(question);
        if (answer == null) {
            throw new IllegalStateException("no answer");
        }
        final String said = answer.strip().toLowerCase(java.util.Locale.ROOT);
        if (said.equals("n") || said.equals("no")) {
            return java.util.Optional.empty();
        }
        if (said.isEmpty() || (started.size() == 1 && (said.equals("y") || said.equals("yes")))) {
            return java.util.Optional.of(started.getFirst());
        }
        if (started.size() > 1 && said.matches("[1-9][0-9]{0,2}")) {
            final int number = Integer.parseInt(said);
            if (number <= started.size()) {
                return java.util.Optional.of(started.get(number - 1));
            }
        }
        throw new IllegalArgumentException(
                started.size() == 1
                        ? "answer y or n"
                        : "answer a number from 1 to " + started.size() + ", or n");
    }

    /**
     * Starts nothing for a checkout that has tasks when nobody answers which, and names each way
     * in.
     *
     * @param started The checkout's tasks, the running ones first.
     * @return 75: try again, by name.
     */
    private int nothingStarted(final java.util.List<TaskTarget.CheckoutTask> started) {
        final PrintWriter err = spec.commandLine().getErr();
        final java.util.List<String> lines = new java.util.ArrayList<>();
        lines.add(
                "porelo: nothing started: this checkout has "
                        + (started.size() == 1 ? "a task" : "tasks")
                        + " already; go into "
                        + (started.size() == 1 ? "it" : "one")
                        + " by name, or give a new name to start another:");
        started.forEach(
                each ->
                        lines.add(
                                "  porelo task "
                                        + (each.running() ? "attach " : "start ")
                                        + each.task()));
        lines.forEach(err::println);
        err.flush();
        // The command's own answer to its own question about this checkout's tasks.
        return answeredRefusal(
                StartRefusal.TASK_NOT_CHOSEN, StartRefusal.TASK_NOT_CHOSEN.exitCode(), lines);
    }

    /**
     * Offers once to propose the tools of a repository of {@code default} nobody was asked about:
     * at a terminal, a yes writes the tools draft its image reads and a no keeps nothing, each
     * recorded as asked; {@code --yes} never answers it, and a start nobody is asked in names
     * {@code porelo project init} in one line. A repository answered or configured, one with
     * nothing to read yet - its checkout gone, or added by address and its mirror with no default
     * branch - whose answer could be neither acted on nor recorded, and every other project, and a
     * task brought back, go as they did.
     *
     * @param project The project the start runs in.
     * @param err Where it is asked and said.
     */
    private void proposalOffered(
            final org.fuin.porelo.core.project.Project project, final PrintWriter err) {
        if (!DefaultProject.is(project.name()) || repository == null || repository.isBlank()) {
            return;
        }
        final String name = repository;
        final DefaultProject defaults = new DefaultProject(context);
        final DefaultProject.Entry entry =
                defaults.usableEntries().stream()
                        .filter(each -> each.name().equals(name))
                        .findFirst()
                        .orElse(null);
        if (entry == null
                || DefaultNamed.proposal(context, entry) != DefaultProject.Proposal.UNASKED
                // A task brought back keeps the image it was made with.
                || exists(project)) {
            return;
        }
        final DefaultProposal proposal = new DefaultProposal(context, detector);
        try {
            if (!proposal.readable(entry)) {
                return;
            }
        } catch (java.io.IOException ex) {
            err.println(
                    "porelo: the tools of "
                            + name
                            + " cannot be proposed: "
                            + org.fuin.porelo.vault.RegistryText.printable(
                                    String.valueOf(ex.getMessage()))
                            + "; nothing asked, and this start goes on");
            err.flush();
            return;
        }
        final String where =
                entry.source() == DefaultProject.Source.REMOTE
                        ? ToolsDraft.remote(context, name) + ", for you alone"
                        : java.nio.file.Path.of(entry.checkout()).resolve(ToolsDraft.NAME)
                                + ", kept out of git";
        final String answer =
                yes || noInput || dryRun || !terminal.getAsBoolean()
                        ? null
                        : proposalAsker.ask(
                                "The tools of "
                                        + name
                                        + " are not proposed yet. Propose them from its build"
                                        + " files? A yes writes "
                                        + where
                                        + ", whose lines are asked for before they are built"
                                        + " [y/N]");
        if (answer == null) {
            err.println(
                    "porelo: the tools of "
                            + name
                            + " are not proposed yet; 'porelo project init "
                            + (entry.source() == DefaultProject.Source.REMOTE
                                    ? "CHECKOUT"
                                    : entry.checkout())
                            + "' proposes them from its build files, and a start at a terminal"
                            + " without --yes asks");
            err.flush();
            return;
        }
        final String given = answer.strip().toLowerCase(java.util.Locale.ROOT);
        final boolean taken = given.equals("y") || given.equals("yes");
        try {
            final DefaultProposal.Taken done =
                    proposal.take(
                            DefaultProject.NAME,
                            name,
                            taken ? DefaultProposal.Choice.TOOLS : DefaultProposal.Choice.NONE);
            err.println(
                    "porelo: "
                            + (!taken
                                    ? "nothing proposed for " + name + ", and no start asks again"
                                    : done.tools() == null
                                            ? "the adapters found no tools for " + name
                                            : "tools of " + name + " written to " + done.tools()));
        } catch (DefaultProposal.NotProposable ex) {
            err.println(
                    "porelo: the tools of "
                            + name
                            + " cannot be proposed ("
                            + ex.reason()
                            + "); nothing recorded, and this start goes on");
        } catch (DefaultProposal.NoSuchRepository ex) {
            err.println(
                    "porelo: the tools of "
                            + name
                            + " cannot be proposed: default has no such repository; nothing"
                            + " recorded, and this start goes on");
        } catch (java.io.IOException | RuntimeException ex) {
            err.println(
                    "porelo: the tools of "
                            + name
                            + " cannot be proposed: "
                            + org.fuin.porelo.vault.RegistryText.printable(
                                    String.valueOf(ex.getMessage()))
                            + "; nothing recorded, and this start goes on");
        }
        err.flush();
    }

    /** Whether a person may be asked: at a terminal, by a start not told to ask nothing. */
    private boolean askable() {
        return !(yes || noInput || dryRun || !terminal.getAsBoolean());
    }

    /** A person is asked only at a terminal, and never by a start that was told to ask nothing. */
    private @Nullable Offer firstStartOffer(final PrintWriter err) {
        return yes || noInput || dryRun || !terminal.getAsBoolean()
                ? null
                : new Offer(firstStartAsker, false, false, err);
    }

    private String firstStartUnasked() {
        return dryRun
                ? "A dry run writes nothing: start without --dry-run at a terminal to be asked."
                : "Start once at a terminal without --yes or --no-input to be asked.";
    }

    private Integer startOnce() {

        final PrintWriter answer = spec.commandLine().getOut();
        final PrintWriter err = spec.commandLine().getErr();
        // Under --json, standard output holds the one answer alone; what a start says goes to
        // standard error, where a person still reads it.
        final PrintWriter out = json ? err : answer;
        // What the start says goes through one printer, whichever part of it says it.
        final PrintedNotices notices = new PrintedNotices(out, err, jsonAnswer());
        // The checks up to the first question to the person stay here, though the start makes some
        // of them too: it runs only after the questions, and a refused option must not be answered
        // by one, nor by a project taken or a name written first.
        if (json && !detach) {
            // --json is this command's own output; the start knows no such option.
            return refused(
                    err,
                    StartRefusal.WRONG_USE,
                    "--json answers a detached start only; add --detach");
        }
        if (json && (restarted || dryRun)) {
            // --json answers one task that stands; neither of these makes one.
            return refused(
                    err,
                    StartRefusal.WRONG_USE,
                    "--json answers the start of one task, which "
                            + (restarted ? "--restarted" : "--dry-run")
                            + " makes none of; leave it out");
        }
        final java.util.Optional<String> badShort =
                org.fuin.porelo.core.project.ShortName.refusal(shortName);
        if (badShort.isPresent()) {
            // Before a question or a project taken; the start refuses it the same way.
            return refused(err, StartRefusal.WRONG_USE, "--short: " + badShort.orElseThrow());
        }
        final String badResult = TaskResult.refusal(result);
        if (badResult != null) {
            // Before a question or a project taken; the start refuses it the same way.
            return refused(err, StartRefusal.WRONG_USE, "--result: " + badResult);
        }
        // Zero or less ended the run before its agent began. Read here, not by picocli: its refusal
        // of a fraction or a word is exit code 2 in its
        // own words, where the call Start refuses the same with 64 in these. An option parse the
        // start never makes: it is given the whole minutes.
        if (minutesGiven != null) {
            final Object givenMinutes = number(minutesGiven);
            final String badMinutes = RunLimit.refusal(givenMinutes);
            if (badMinutes == null) {
                minutes = java.util.Objects.requireNonNull(RunLimit.wholeMinutes(givenMinutes));
            } else {
                return refused(err, StartRefusal.WRONG_USE, "--minutes " + badMinutes);
            }
        }

        if (noAgent) {
            // Before anything is asked or read: each of these brings an agent, its provider or a
            // right, and the start's project services hold only without all of them.
            final java.util.List<String> named = new java.util.ArrayList<>();
            if (agentName != null) named.add("--agent");
            if (providerName != null) named.add("--provider");
            if (credentialType != null) named.add("--credential-type");
            if (prompt != null) named.add("--prompt");
            if (model != null) named.add("--model");
            if (effort != null) named.add("--effort");
            if (subagents != null) named.add("--subagents");
            if (maxTurns != null) named.add("--max-turns");
            if (result != null) named.add("--result");
            if (spec.commandLine().getParseResult().hasMatchedOption("--token-hours")) {
                named.add("--token-hours");
            }
            if (endWithAgent) named.add("--end-with-agent");
            if (endWhenSettled) named.add("--end-when-settled");
            if (rights != null) named.add("--right");
            if (!credentials.isEmpty()) named.add("--credential");
            if (spec.commandLine().getParseResult().hasMatchedOption("--attach")
                    && !"shell".equals(attach)) {
                named.add("--attach " + attach);
            }
            if (!named.isEmpty()) {
                // Before any question; the start never sees these options together.
                return refused(err, StartRefusal.WRONG_USE, LaunchRequest.noAgentBeside(named));
            }
        }

        if (readOnly) {
            // Before anything is asked or read, as the launch refuses them: each of these is a
            // gate, a branch or every repository, and a task that reads its one has none of them.
            final java.util.List<String> named = new java.util.ArrayList<>();
            if (allRepositories) named.add("--all-repositories");
            if (branch != null) named.add("--branch");
            if (from != null) named.add("--from");
            if (noGate) named.add("--no-gate");
            if (upstream != null) named.add("--upstream");
            if (!named.isEmpty()) {
                // Before any question; the start refuses the same, but only after them.
                return refused(err, StartRefusal.WRONG_USE, LaunchRequest.readOnlyBeside(named));
            }
        }

        if (online) {
            // Before anything is asked or read, as the start refuses them.
            try {
                OnlineChoice.refuseBeside(
                        noGate,
                        readOnly,
                        allRepositories,
                        upstream,
                        checkout != null || !sources.isEmpty());
            } catch (final OnlineStart.Refused ex) {
                return refused(err, StartRefusal.ONLINE_REFUSED, ex.getMessage());
            }
        }

        if (allRepositories) {
            // Before anything is asked or read: each of these names one repository or its gate,
            // and a task that reads them all has neither.
            final java.util.List<String> named = new java.util.ArrayList<>();
            if (repository != null && !repository.isBlank()) named.add("--repository");
            if (branch != null) named.add("--branch");
            if (from != null) named.add("--from");
            if (noGate) named.add("--no-gate");
            if (upstream != null) named.add("--upstream");
            if (!named.isEmpty()) {
                // Before any question; the start refuses the same, but only after them.
                return refused(
                        err, StartRefusal.WRONG_USE, LaunchRequest.allRepositoriesBeside(named));
            }
        }

        final java.util.List<ChosenSource> chosenSources;
        final NewCheckout newCheckout;
        try {
            chosenSources = CheckoutOptions.sources(sources);
            newCheckout = CheckoutOptions.checkout(checkout, standing);
        } catch (final ProjectException ex) {
            // An option parse, which the start never makes.
            return refused(err, StartRefusal.WRONG_USE, String.valueOf(ex.getMessage()));
        }
        final String notTogether =
                LaunchRequest.checkoutRefusal(
                        chosenSources,
                        newCheckout,
                        repository,
                        upstream,
                        allRepositories,
                        readOnly,
                        noGate,
                        from != null);
        if (notTogether != null) {
            // Before any question; the start refuses the same, but only after them.
            return refused(err, StartRefusal.WRONG_USE, notTogether);
        }
        if (newCheckout != null && projectName == null) {
            // The checkout stood in says nothing of one that is made of other repositories.
            projectName = org.fuin.porelo.app.account.DefaultProject.NAME;
        }

        final String unclearUpstream = LaunchRequest.upstreamRefusal(upstream);
        if (unclearUpstream != null) {
            // Before any question and before a project is taken, which writes state.
            return refused(err, StartRefusal.WRONG_USE, unclearUpstream);
        }

        // Before --restarted: a start meant for a host never restarts this machine's tasks.
        if (host != null) {
            return onHost(out, err);
        }
        final String badDirectory = hostDirectoryRefusal();
        if (badDirectory != null) {
            // Before a question or a project taken; the start refuses it the same way.
            return refused(err, StartRefusal.WRONG_USE, badDirectory);
        }
        final java.util.Map<String, String> givenRead = new java.util.LinkedHashMap<>();
        final String givenRefused = readGiven(givenRead);
        if (givenRefused != null) {
            // Reads the files named: an option parse the start never makes, and before a question.
            return refused(err, StartRefusal.WRONG_USE, "--given: " + givenRefused);
        }
        if (restarted) {
            return restarted(out, err);
        }

        final StartSteps.Whole start = StartSteps.Whole.begin();
        whole = start;

        // Taking an organization's project can write state before the common launch runs.
        if (!dryRun) {
            final java.util.Optional<String> missingInit = TaskInit.missing(context);
            if (missingInit.isPresent()) {
                // Before a question and before a project is taken, which writes state; the start
                // refuses the same, but only after both.
                return refused(err, StartRefusal.NOT_SET_UP, missingInit.get());
            }
        }

        // An agent attached through pipes instead of a terminal is driven by a program, not
        // attended by a person: held like a start with a prompt. The host's hold for the reason
        // down holds every start, the person's own included.
        if (!dryRun) {
            final boolean piped =
                    prompt == null
                            && !noAgent
                            && !"shell".equals(attach)
                            && !detach
                            && !terminal.getAsBoolean();
            final java.util.List<StartsHolds.Hold> holds = new StartsHolds(context).holds(piped);
            if (!holds.isEmpty()) {
                return refused(err, StartRefusal.STARTS_HELD, StartsHolds.said(holds));
            }
        }

        // Argument checks, before any question or project taken. The start's builder throws for a
        // key or a name it cannot keep instead of ending with a result.
        final String unkeyable = callerKey == null ? null : TaskLaunch.callerKeyRefusal(callerKey);
        if (unkeyable != null) {
            return refused(
                    err,
                    StartRefusal.WRONG_USE,
                    "--caller-key " + unkeyable + ", so it cannot be kept");
        }

        final String unstocked =
                certifiedAhead == null || certifiedAhead.isEmpty()
                        ? null
                        : TaskLaunch.certifiedAheadRefusal(
                                certifiedAhead,
                                callerKey,
                                spec.commandLine().getParseResult().hasMatchedPositional(0));
        if (unstocked != null) {
            return refused(err, StartRefusal.WRONG_USE, "--certified-ahead: " + unstocked);
        }

        if (conversation != null) {
            try {
                ConversationName.check(conversation);
            } catch (final IllegalArgumentException ex) {
                return refused(err, StartRefusal.WRONG_USE, "--conversation: " + ex.getMessage());
            }
        }

        final String unreadable = readLanded == null ? null : TaskLaunch.unreadable(readLanded);
        if (unreadable != null) {
            return refused(
                    err,
                    StartRefusal.WRONG_USE,
                    "'" + unreadable + "' is no task's name, so it cannot be read");
        }
        final org.fuin.porelo.gate.review.TaskParts.Asked asked;
        try {
            asked = asked();
        } catch (IllegalArgumentException ex) {
            // An option parse: --right and its kind, read from the arguments before the start.
            return refused(err, StartRefusal.WRONG_USE, ex.getMessage());
        }
        if (!dryRun) {
            accepted(java.util.Objects.requireNonNullElse(projectName, ""));
            start.listedAt(listed);
        }
        // Before a question and before a project is taken, which clones, fetches and records an
        // organization's: a start that cannot enter its task is refused as the launch refuses it.
        final java.util.Optional<StartResult.Refused> noProcesses =
                TaskLaunch.startWithoutProcesses(context, dryRun);
        if (noProcesses.isPresent()) {
            return refused(
                    err,
                    noProcesses.orElseThrow().reason(),
                    noProcesses.orElseThrow().detail().getFirst(),
                    true);
        }

        if (hostDirectory != null) {
            // Before a project is taken or an entry made: declined, nothing is.
            if (namedAndThere()) {
                return directoryKept(err);
            }
            final String unreminded =
                    reminderRefusal("this host (" + MachineName.hostName() + ")", err);
            if (unreminded != null) {
                return refused(err, StartRefusal.WRONG_USE, unreminded, true);
            }
        }

        final Path projectFile;
        boolean onlineSettled = false;
        try {
            if (projectName == null) {
                // No project named: the checkout stood in goes into 'default', which every machine
                // has. A named project never depends on the directory.
                final ContainerSummary existing =
                        spec.commandLine().getParseResult().hasMatchedPositional(0)
                                ? existingOutsideACheckout()
                                : null;
                // A stopped task goes on on the entry it recorded, found before one is chosen.
                final WorkOrigin.Choice startedHere =
                        existing == null
                                        && spec.commandLine()
                                                .getParseResult()
                                                .hasMatchedPositional(0)
                                ? WorkOrigin.startedHere(context, standing, task)
                                : null;
                if (online && (existing != null || startedHere != null)) {
                    throw new OnlineStart.Refused(OnlineChoice.kept(task));
                }
                if (online && repository == null) {
                    // Settled on the checkout stood in, without an entry of a guarded task made.
                    projectName = org.fuin.porelo.app.account.DefaultProject.NAME;
                    if (spec.commandLine().getParseResult().hasMatchedPositional(0)) {
                        OnlineChoice.refuseExisting(context, projectName, task);
                    }
                    takeOnline(OnlineStart.here(context, standing), asked);
                    onlineSettled = true;
                } else if (existing != null && existing.project() != null) {
                    // Outside a checkout, a name an existing task has is that task, by either of
                    // its names, as for every other task command: a stopped one is brought back
                    // without its project named.
                    projectName = existing.project();
                    task = new TaskIdentities(context).taskOf(existing.name(), projectName);
                    said().println(
                                    "project        "
                                            + projectName
                                            + " - that of the task "
                                            + existing.name());
                } else if (startedHere != null) {
                    projectName = startedHere.project();
                    if (repository == null && !allRepositories) {
                        repository = startedHere.repository();
                    }
                    said().println("project        " + startedHere.said());
                } else {
                    final java.net.URI at = pullRequestNamed();
                    if (at != null) {
                        // Before the checkout is added to 'default', which this start would do.
                        StartNeeds.of(context)
                                .refusePullRequest(
                                        at,
                                        GateSupport.byName(context, DefaultProject.NAME).reviews(),
                                        StartNeeds.rights(asked.rights(), null));
                    }
                    // Before anything is taken from a repository, a person says yes to it; a start
                    // with nobody to ask goes on without it.
                    final FirstStartAtTerminal looking =
                            new FirstStartAtTerminal(new FirstStart(context, detector), err)
                                    .withNotes(notes);
                    final WorkOrigin.Choice first =
                            looking.choose(
                                    standing,
                                    firstStartOffer(err),
                                    firstStartUnasked(),
                                    EcosystemLookup.proxies(context.environment()));
                    adaptersSpoken = looking.spokeOfAdapters();
                    final WorkOrigin.Choice choice =
                            first != null ? first : WorkOrigin.fromCheckout(context, standing);
                    projectName = choice.project();
                    // A task that reads them all takes the checkout's project, not its repository.
                    if (repository == null && !allRepositories) {
                        repository = choice.repository();
                    }
                    said().println("project        " + choice.said());
                }
            }
            // A name, not a path: which project a task belongs to must not depend on which
            // directory somebody was standing in. Where the file comes from is ProjectSource's
            // answer, and it prefers the one a start judged. Every start of an organization's
            // project
            // reads it anew.
            if (online) {
                OnlineStart.refuseProject(projectName);
            }
            try {
                starting.apply(context).take(projectName);
            } catch (final ProjectTaking.Refused ex) {
                // The organization's refusal, with the organization's own code.
                return refused(
                        err,
                        StartRefusal.ORGANIZATION_REFUSED,
                        ex.code(),
                        ex.reason() + ": " + ex.getMessage());
            }
            projectFile = ProjectSource.require(context, projectName);
            if (allRepositories && !spec.commandLine().getParseResult().hasMatchedPositional(0)) {
                // Named for what it reads, or the next free name: never a task on one of them.
                task = named(projectName, TaskLaunch.ALL_REPOSITORIES_TASK);
                said().println(
                                "task           "
                                        + task
                                        + " - reads every repository; give a name to choose another");
            }
            // A task made to read its whole project is brought back as it was made: the
            // checkout's repository names nothing for it, and none is asked for; only one given
            // outright is a start of the other kind, which the launch refuses.
            if (newCheckout != null
                    && !spec.commandLine().getParseResult().hasMatchedPositional(0)) {
                task = named(projectName, newCheckout.name());
                said().println(
                                "task           "
                                        + task
                                        + " - named after its checkout; give a name to choose another");
            }
            final boolean bringsBackAReader =
                    !allRepositories
                            && newCheckout == null
                            && spec.commandLine().getParseResult().hasMatchedPositional(0)
                            && !spec.commandLine().getParseResult().hasMatchedOption("--repository")
                            && reads(context.projectReader().read(projectFile));
            if (bringsBackAReader) {
                repository = null;
            }
            if ((repository == null || repository.isBlank())
                    && !allRepositories
                    && newCheckout == null
                    && !bringsBackAReader
                    && !noGate
                    && !dryRun
                    && !noInput
                    && Offer.atTerminal()) {
                // Asked here, before the task is named, so an unnamed task is named after the
                // repository chosen.
                final org.fuin.porelo.core.project.Project chosenFrom =
                        context.projectReader().read(projectFile);
                if (!chosenFrom.workRepositoryNames().isEmpty()) {
                    repository =
                            repositoryChosen(
                                    chosenFrom,
                                    new Offer(TerminalQuestions.asker(), noInput, yes, err));
                    if (repository == null) {
                        // The person's answer to a question the start never asks: nothing chosen,
                        // ended as the checkout-task question ends when nothing is picked. What the
                        // question said stays all a person reads; a program is told it in a line.
                        return answeredRefusal(
                                StartRefusal.WRONG_USE,
                                StartRefusal.WRONG_USE.exitCode(),
                                java.util.List.of("no repository chosen, so nothing was started"));
                    }
                }
            }
            if (repository != null && !repository.isBlank()) {
                final org.fuin.porelo.core.project.Project named =
                        context.projectReader().read(projectFile);
                try {
                    if (org.fuin.porelo.app.account.DefaultProject.is(named.name())) {
                        new org.fuin.porelo.app.account.DefaultProject(context)
                                .refuseUnclear(repository);
                    }
                    repository = GateSupport.repository(named, repository).name();
                } catch (final ProjectException ex) {
                    // A name the project does not have is a usage error, as the start says it. Said
                    // here because the repository names the task, which is asked for next.
                    return refused(err, StartRefusal.WRONG_USE, ex.getMessage());
                }
            }
            if (online && !onlineSettled) {
                final OnlineStart settled = OnlineStart.of(context, projectName, repository);
                if (spec.commandLine().getParseResult().hasMatchedPositional(0)) {
                    OnlineChoice.refuseExisting(context, projectName, task);
                }
                takeOnline(settled, asked);
            }
            if (!spec.commandLine().getParseResult().hasMatchedPositional(0)
                    && repository != null
                    && !repository.isBlank()) {
                // The task started from this checkout, when there is one, as every other task
                // command takes it; a new one only when the person says so. Only this project's: a
                // task of another one is never taken. A task's own name, never its container's,
                // which is spelled differently.
                final String inProject = projectName;
                final java.util.List<TaskTarget.CheckoutTask> all =
                        // An online start is always a new task's: one that is there keeps its
                        // class.
                        online || certifiedAhead != null && !certifiedAhead.isEmpty()
                                ? java.util.List.of()
                                : TaskTarget.tasksOfCheckout(context, standing);
                final java.util.List<TaskTarget.CheckoutTask> started =
                        all == null
                                ? java.util.List.of()
                                : all.stream()
                                        .filter(each -> each.project().equals(inProject))
                                        .toList();
                if (!started.isEmpty()) {
                    if (!askable()) {
                        return nothingStarted(started);
                    }
                    final java.util.Optional<TaskTarget.CheckoutTask> taken;
                    try {
                        taken = checkoutTaskChosen(started);
                    } catch (final IllegalStateException ex) {
                        // No answer at all, as at the end of the input: nobody to ask after all.
                        return nothingStarted(started);
                    } catch (final IllegalArgumentException ex) {
                        // The answer to this command's own question, which the start never asks.
                        return refused(
                                err, StartRefusal.WRONG_USE, "nothing started: " + ex.getMessage());
                    }
                    if (taken.isPresent()) {
                        task = taken.get().task();
                        said().println(
                                        "task           "
                                                + task
                                                + " - the one started from this checkout, as"
                                                + " chosen");
                    } else {
                        task = named(projectName, repository);
                        said().println("task           " + task + " - a new one, as chosen");
                    }
                } else {
                    task = named(projectName, repository);
                    if (certifiedAhead == null || certifiedAhead.isEmpty()) {
                        said().println(
                                        "task           "
                                                + task
                                                + " - named after its repository; give a name to choose another");
                    }
                }
            }
        } catch (final StartNeeds.Missing ex) {
            // Before the entry of an online task is made.
            return refused(err, ex.reason(), ex.getMessage());
        } catch (final StartPlaces.Refused ex) {
            // Before that entry is made too; the start itself asks again.
            return placeRefused(err, ex);
        } catch (final OnlineStart.Refused ex) {
            // A class a file names, found before the checkout is added to 'default'.
            return refused(err, StartRefusal.ONLINE_REFUSED, ex.getMessage());
        } catch (final ProjectException ex) {
            // The project is read before the start to name its repository and task, which the
            // start takes as given.
            return refused(err, StartRefusal.PROJECT_REFUSED, ex.getMessage());
        }

        // Read here, where the caller's shell and files are; checked against the declarations by
        // the
        // start itself, as a daemon's start is.
        final java.util.Map<String, org.fuin.porelo.core.project.Parameters.Given> given;
        final TaskBase base;
        final org.fuin.porelo.core.project.Project read;
        try {
            read = context.projectReader().read(projectFile);
        } catch (final ProjectException ex) {
            // Its parameters are read from the caller's shell before the start, which needs them.
            return refused(err, StartRefusal.PROJECT_REFUSED, ex.getMessage());
        }
        if (hostDirectory != null && exists(read)) {
            // Its options would be dropped; running, stopping it first would not help either.
            return directoryKept(err);
        }
        try {
            given = given(read.parameters());
        } catch (final ProjectException ex) {
            // What was typed, as an unknown -r is, and as the launch and the daemon's Start
            // refuse a value: one code whichever of them a start wrong twice hears first. An option
            // parse: the values come from the caller's shell and files, which the start never
            // reads.
            return refused(err, StartRefusal.WRONG_USE, ex.getMessage());
        }
        try {
            final var project = read;
            base =
                    from != null
                            ? TaskBase.named(from)
                            // The launch takes an online task's from its entry's checkout.
                            : online || noGate || dryRun || repository == null || exists(project)
                                    ? null
                                    : TaskBase.requested(
                                            context,
                                            project,
                                            GateSupport.repository(project, repository),
                                            standing,
                                            null);
        } catch (final ProjectException ex) {
            // The base is asked of the repository before the start, which is handed it.
            return refused(err, StartRefusal.PROJECT_REFUSED, ex.getMessage());
        }

        // Before the launch reads the repository's settings, so a draft taken here is in its image.
        if (!adaptersSpoken) {
            proposalOffered(read, err);
        }

        if (!dryRun) {
            accepted(read.name());
            java.util.Objects.requireNonNull(listed, "just listed").endIfCalledOff();
        }

        final StartPlaces check = places;
        if (check == null) {
            // A build without the check: this command's wiring, which the start never sees.
            return refused(
                    err,
                    StartRefusal.START_FAILED,
                    "this build checks no start's parts and place; nothing was created");
        }

        // Before anything is made, whether the task runs or not, as the daemon's Start checks them:
        // Porelo's own start rules first, before the place's forge is asked.
        final StartParts runPlace;
        // An existing task is checked at the repository and branch it recorded, whatever -r says
        // (the launch refuses a mismatch in its own words), never at the ones this start's
        // arguments would make for a new task. A pull request's address uses neither but to find
        // the task's own.
        final TaskBranch.Recorded recorded;
        try {
            recorded =
                    place == null && !asked.namesAny()
                            ? null
                            : TaskBranch.recorded(context, projectFile, task);
        } catch (TaskBranch.Unreadable notLooked) {
            // Read before the start to check the place, which the start is handed.
            return refused(
                    err,
                    StartRefusal.RECORD_UNREADABLE,
                    "PlaceUnreadable: Unreachable, " + notLooked.getMessage());
        }
        final java.net.URI atPullRequest = online ? null : pullRequestNamed();
        if (atPullRequest != null) {
            try {
                StartNeeds.of(context)
                        .refusePullRequest(
                                atPullRequest,
                                read.reviews(),
                                StartNeeds.rights(asked.rights(), recorded));
            } catch (final StartNeeds.Missing ex) {
                return refused(err, ex.reason(), ex.getMessage());
            }
        }
        final String placeRepository =
                recorded != null
                                && recorded.repository() != null
                                && !(place != null && place.contains("://"))
                        ? recorded.repository()
                        : repository;
        try {
            runPlace =
                    check.taken(
                            context,
                            projectFile,
                            task,
                            placeRepository,
                            asked,
                            !credentials.isEmpty(),
                            clearance,
                            place,
                            () ->
                                    recorded != null && recorded.branch() != null
                                            ? recorded.branch()
                                            : TaskBranch.of(
                                                    context.projectReader(),
                                                    projectFile,
                                                    placeRepository,
                                                    task,
                                                    given,
                                                    branch),
                            // An existing task without parts that read is never taken for a new
                            // one.
                            () ->
                                    recorded == null
                                            ? null
                                            : recorded.parts() != null
                                                    ? recorded.parts()
                                                    : org.fuin.porelo.gate.review.TaskParts
                                                            .unrecorded());
        } catch (StartPlaces.Refused refused) {
            return placeRefused(err, refused);
        }

        // Starting the task is the domain's job; what this class adds is the terminal. The daemon
        // builds the same request and gets the same behavior without running a CLI.
        final LaunchRequest request =
                LaunchRequest.builder()
                        .task(task)
                        .projectFile(projectFile)
                        .agentName(agentName)
                        .providerName(providerName)
                        .credentialType(credentialType)
                        .tokenHours(tokenHours)
                        .upstream(upstream)
                        .noGate(noGate)
                        .dryRun(dryRun)
                        .clearance(clearance)
                        .keep(!rm)
                        .mode(mode())
                        .prompt(prompt)
                        .model(model)
                        .maxTurns(maxTurns)
                        .minutes(
                                minutesGiven == null
                                        ? StartMinutes.defaultFor(projectFile)
                                        : minutes)
                        .repository(repository)
                        .credentials(credentials)
                        .parameters(given)
                        .branch(branch)
                        .subagents(subagents)
                        .base(base)
                        // Only the person's own word: a name taken from the
                        // repository is no name anybody gave.
                        .named(
                                spec.commandLine().getParseResult().hasMatchedPositional(0)
                                                || nameGiven
                                        ? task
                                        : null)
                        .shortName(shortName)
                        .allRepositories(allRepositories)
                        .screenGiven(screeningGiven())
                        .result(result)
                        .readOnly(readOnly)
                        .given(givenRead)
                        .effort(effort)
                        .stopOnExit(stopOnExit)
                        .endWithAgent(endWithAgent)
                        .endWhenSettled(endWhenSettled)
                        .sources(chosenSources)
                        .checkout(newCheckout)
                        .conversation(conversation)
                        .online(online)
                        .hostDirectory(
                                hostDirectory == null
                                        ? null
                                        : new LaunchRequest.HostDirectoryAsked(
                                                hostDirectory, acceptReminder || reminded))
                        .build();
        final LaunchOptions.Builder options =
                LaunchOptions.builder(request)
                        // What a refusal would name is offered at a terminal instead; a script or a
                        // pipe is refused as before.
                        .offering(offer(noInput, yes, Offer.atTerminal(), err))
                        // Only where the host is in test mode; --yes answers, a script without it
                        // is refused as before.
                        .startingUncertified(
                                yes,
                                noInput || dryRun || !terminal.getAsBoolean()
                                        ? Offer.Asker.NOBODY
                                        : uncertifiedAsker)
                        .keyedBy(callerKey)
                        .certifiedAhead(certifiedAhead)
                        .at(runPlace)
                        // Its run at a pull request begins in the daemon, which keeps it.
                        .startingRuns(DaemonRunStarts.of(context))
                        .configuringWith(detector)
                        .whenRunBegins(runBegins);
        if (minutesGiven == null) {
            // A task brought back from its inbox keeps the limit its own start recorded.
            options.keepingRecordedLimit();
        }
        final GivenScreen.Filter screening = givenFilter;
        if (screening != null) {
            options.screeningGivenBy(screening);
        }
        if (certifyStdin) {
            options.certifyingOver(
                    new java.io.BufferedReader(
                            new java.io.InputStreamReader(
                                    System.in, java.nio.charset.StandardCharsets.UTF_8)),
                    // Its request is a line the person's machine answers, on standard output
                    // under --json too, where a host start reads it.
                    answer);
        }
        final TaskLaunch launch =
                new TaskLaunch(
                        context,
                        request,
                        new StartSteps(step -> StartSteps.render(out, step), err).within(start),
                        hosts.apply(context),
                        TaskLaunch.agentSocket(context),
                        OrganizationProjects.of(context),
                        context::agents,
                        options.build());

        // A person at a terminal who typed 'start' wants to work in the task, running or not; a
        // script is answered with RUNNING as before, so it never hangs in a session. One who gave
        // --detach asked not to go in: its start is answered as a script's, and a run that ended
        // is run again as for one.
        final boolean goingIn = terminal.getAsBoolean() && !noInput && !detach;
        if (spec.commandLine().getParseResult().hasMatchedOption("--attach")
                && "agent".equals(attach)) {
            final TaskIdentities.Result found =
                    new TaskIdentities(context).lookup(task, read.name());
            if (found instanceof TaskIdentities.Found known) {
                NoAgent.requireAgent(context, known.identity().container());
            }
        }
        final LaunchExisting existing;
        try {
            existing = launch.startExisting(notices, goingIn);
        } finally {
            notices.flush();
        }
        if (existing != null) {
            start.found(existing.container());
            if (existing.code() == 0) {
                start.done();
            }
            if ("RUNNING".equals(existing.action()) && existing.code() == 0) {
                return intoRunning(existing.container(), existing.project(), out, err);
            }
            if (existing.code() != 0) {
                // Its refusal was said as notices before it ended; under --json it is answered.
                if (existing.reason() != null) {
                    lastRefusal = existing.reason();
                    notices.refused(existing.reason(), existing.code());
                }
                return existing.code();
            }
            if (prompt != null) {
                // Brought back with a prompt: run it, continuing the conversation where the agent
                // can.
                return answeredStarted(
                        existing.container(),
                        ranUnderJson(
                                existing.container(),
                                runEnded(
                                        launch.runAgentInExisting(
                                                existing.container(),
                                                (agent, container) ->
                                                        render(agent, container, out, err),
                                                notices))));
            }
            // Found up with its run ended, an unattended task given no prompt runs from its inbox
            // as a detached start does: nobody goes into it.
            if (detach || TaskLaunch.RERUN.equals(existing.action())) {
                if (launch.continuesFromInbox(existing.container())) {
                    // Unattended and started again with no prompt: its session goes on with what
                    // waits in its inbox, not with its first prompt, which would redo the task.
                    return answeredStarted(
                            existing.container(),
                            ranUnderJson(
                                    existing.container(),
                                    runEnded(
                                            launch.runAgentFromInbox(
                                                    existing.container(),
                                                    (agent, container) ->
                                                            render(agent, container, out, err),
                                                    notices))));
                }
                return answeredStarted(existing.container(), existing.code());
            }
            // Without a terminal and without --detach an unattended task is gone into, not run.
            launch.runsNothing();
            // An agent task whose session is gone starts its agent again, continuing where it can.
            final String agent;
            try {
                agent =
                        NoAgent.recorded(context, existing.container())
                                ? null
                                : new TaskSession(context).attachedAgent(existing.container(), out);
            } catch (TaskSession.OnlyShell only) {
                return TaskAttachCommand.onlyShell(
                        context, existing.container(), only, terminal.getAsBoolean(), out, err);
            } catch (AgentBinary.Refusal refusal) {
                return refused(err, StartRefusal.BINARY_REFUSED, refusal.refused().said());
            } catch (TaskSession.EffortRefusal refusal) {
                return refused(err, StartRefusal.EFFORT_GONE, refusal.said());
            }
            if (agent != null) {
                AttendedSessionStart.agentBegins(context, existing.container(), err);
            }
            final String label =
                    existing.project()
                            + "/"
                            + new TaskIdentities(context)
                                    .taskOf(existing.container(), existing.project());
            if (!TaskAttachCommand.sessionStands(
                    context, existing.container(), shell, agent, label)) {
                return TaskAttachCommand.ended(existing.container(), err);
            }
            final int left =
                    TerminalAttach.run(
                            context,
                            TaskRunner.of(context)
                                    .attachCommand(existing.container(), shell, agent, label),
                            terminal.getAsBoolean(),
                            out,
                            err);
            return TaskAttachCommand.leftSession(context, existing.container(), left, out, err);
        }

        final MovedSources pulls = movedSources;
        if (pulls != null && base != null && repository != null && !movedAsked) {
            movedAsked = true;
            if (!new MovedSourcesOffer(
                            pulls,
                            noInput || !terminal.getAsBoolean()
                                    ? Offer.Asker.NOBODY
                                    : TerminalQuestions.asker(),
                            err)
                    .goesOn(context, read, GateSupport.repository(read, repository), base)) {
                return refused(
                        err,
                        StartRefusal.SOURCES_REFUSED,
                        "not every source you asked for was pulled, so nothing was started; what was"
                                + " pulled stays, and a start answered with no goes on without the"
                                + " rest");
            }
        }

        if (!dryRun) {
            tellOfRuntime(read.runtime(), err);
        }
        return retried(
                launch,
                launch.launch(
                        notices,
                        running -> {
                            environmentCache = running.environment();

                            if (prompt != null) {
                                // The run itself belongs to the launch, which the daemon calls too;
                                // what is left here is showing it to a person.
                                final StartResult ran =
                                        launch.runAgent(
                                                running.runner(),
                                                running.selected(),
                                                running.container(),
                                                running.environment(),
                                                notices);
                                final int code = ran.exitCode();
                                if (ran instanceof StartResult.Refused refusal
                                        && (refusal.reason() == StartRefusal.AGENT_MISSING
                                                || refusal.reason() == StartRefusal.STARTS_HELD)) {
                                    // A refusal, not a failed run: there is no log to render and
                                    // nothing to say beyond what was already said.
                                    launch.promptEnded(running.container(), code, notices);
                                    return code;
                                }
                                render(running.selected(), running.container(), out, err);
                                // After it is shown: a task that reads its project is stopped and
                                // kept at its run's end, or removed with its log under --rm.
                                final int ended =
                                        launch.promptEnded(running.container(), code, notices);
                                return answeredStarted(
                                        running.container(),
                                        ranUnderJson(
                                                running.container(),
                                                ended == 0
                                                        ? 0
                                                        : StartRefusal.COMMAND_FAILED.exitCode()));
                            }

                            if (detach) {
                                // Everything below replaces this process, which makes the normal
                                // path impossible to drive from a script or a test. This is the
                                // seam for both.
                                if (json) {
                                    return answeredStarted(running.container(), 0);
                                }
                                out.println("attached  no");
                                out.flush();
                                return 0;
                            }

                            // The same arguments the unattended path passes. An attached run is
                            // still a run inside the box, so an agent that would stop to ask
                            // permission is turned off here too - reported from the test machine,
                            // where an attached agent asked to approve a command the container had
                            // already made safe.
                            final String startWith;
                            try {
                                if ("agent".equals(attach) && running.selected() != null) {
                                    NoAgent.requireAgent(context, running.container());
                                }
                                startWith =
                                        "agent".equals(attach) && running.selected() != null
                                                ? TaskSession.sessionCommand(
                                                        AgentBinary.started(
                                                                context.commands(),
                                                                running.container(),
                                                                running.selected().definition(),
                                                                new TaskGuide(
                                                                                context.paths(),
                                                                                running.container())
                                                                        .instructing(
                                                                                running.selected()
                                                                                        .definition(),
                                                                                running.selected()
                                                                                        .definition()
                                                                                        .efforted(
                                                                                                running.selected()
                                                                                                        .definition()
                                                                                                        .attendedCommand(
                                                                                                                running
                                                                                                                        .model()),
                                                                                                running
                                                                                                        .effort()))),
                                                        endWithAgent)
                                                : null;
                            } catch (NoAgent refusal) {
                                return refused(err, StartRefusal.WRONG_USE, refusal.getMessage());
                            } catch (AgentBinary.Refusal refusal) {
                                notices.ended(
                                        new StartResult.Failed(
                                                StartRefusal.BINARY_REFUSED,
                                                java.util.List.of(
                                                        refusal.refused().said(),
                                                        running.container()
                                                                + " is kept running; nothing was"
                                                                + " started in it")));
                                return StartRefusal.BINARY_REFUSED.exitCode();
                            }
                            out.println(
                                    endWhenSettled
                                            ? "Attaching. porelod "
                                                    + (rm ? "removes" : "stops and keeps")
                                                    + " the task once its agent has ended and"
                                                    + " nothing of it is held or waiting; until"
                                                    + " then it runs on when you leave."
                                            : stopOnExit || endWithAgent
                                                    ? "Attaching. A normal session end stops and keeps the"
                                                            + " task; detaching or interrupting keeps it"
                                                            + " running."
                                                    : rm
                                                            ? "Attaching. Leaving the shell removes the"
                                                                    + " container; Ctrl-C stops it and keeps"
                                                                    + " it, because an interrupted run may"
                                                                    + " hold work."
                                                            : "Attaching. The container is kept when you"
                                                                    + " leave; remove it with 'porelo task"
                                                                    + " remove "
                                                                    + running.container()
                                                                    + "'.");
                            if (startWith != null) {
                                out.println(
                                        "Starting "
                                                + startWith
                                                + (endWithAgent
                                                        ? " first; the session ends when it exits."
                                                        : " first; you get a shell when it"
                                                                + " exits."));
                            }
                            out.flush();

                            // Waits rather than replacing this process, so there is still something
                            // here to remove the container when the shell ends.
                            //
                            // Through a Teardown rather than a plain finally, because the way this
                            // ends most often is not a return: Ctrl-C and a closed terminal end it
                            // by a signal. The task's helpers are in sessions of their own, which
                            // neither reaches: only a stop ends them. The status
                            // starts at "interrupted" so that a signal takes the keep-and-stop
                            // branch - work that never reached the gate is still in there.
                            final java.util.concurrent.atomic.AtomicInteger outcome =
                                    new java.util.concurrent.atomic.AtomicInteger(INTERRUPTED);
                            final java.util.concurrent.atomic.AtomicInteger seen =
                                    new java.util.concurrent.atomic.AtomicInteger(INTERRUPTED);
                            int left;
                            // Leaving the window is not finishing the work, and both end the
                            // command this terminal is attached to. The session's own shell is what
                            // tells them apart: it writes a marker when it returns, and the absence
                            // of one keeps the task.
                            //
                            // Asking tmux alone fails in the wrong direction: a container that
                            // cannot be asked answers "no session", which would read as "finished".
                            // So tmux only vetoes: with the marker there, a session it says lives -
                            // a second window - or cannot answer for keeps the task.
                            //
                            // Absent a marker the task is KEPT. Tearing down under a running agent
                            // would stop the gate, the broker and the clearance watcher, which is
                            // precisely the state the contract warns about: a container that is up
                            // with no helpers.
                            try (Teardown teardown =
                                    Teardown.arm(
                                            () -> {
                                                final boolean stopAtEnd =
                                                        TaskAttachCommand.stopsOnExit(
                                                                context, running.container());
                                                if ((stopAtEnd
                                                                && (outcome.get() == INTERRUPTED
                                                                        || Thread.currentThread()
                                                                                .isInterrupted()))
                                                        || !running.runner()
                                                                .sessionEnded(
                                                                        running.container())) {
                                                    out.println();
                                                    // Only a signal is an interruption; a
                                                    // session with no marker and a clean exit
                                                    // was detached from.
                                                    if (stopAtEnd
                                                            && (outcome.get() == INTERRUPTED
                                                                    || Thread.currentThread()
                                                                            .isInterrupted())) {
                                                        // An agent is named only where one ran
                                                        // in the session, never for a shell.
                                                        TaskAttachCommand.interrupted(
                                                                out,
                                                                startWith == null
                                                                                || running
                                                                                                .selected()
                                                                                        == null
                                                                        ? null
                                                                        : running.selected()
                                                                                .definition()
                                                                                .name(),
                                                                seen.get(),
                                                                running.container());
                                                        out.flush();
                                                        return;
                                                    }
                                                    out.println(
                                                            "detached  "
                                                                    + running.container()
                                                                    + " is still running");
                                                    out.println(
                                                            "          come back with 'porelo task"
                                                                    + " attach "
                                                                    + running.container()
                                                                    + "'");
                                                    out.println(
                                                            "          stop it with 'porelo task"
                                                                    + " stop "
                                                                    + running.container()
                                                                    + "'");
                                                    out.flush();
                                                    return;
                                                }
                                                outcome.set(
                                                        stopAtEnd
                                                                ? TaskAttachCommand.leftSession(
                                                                        context,
                                                                        running.container(),
                                                                        outcome.get(),
                                                                        out,
                                                                        err)
                                                                : running.cleanUp()
                                                                        .applyAsInt(outcome.get()));
                                            })) {
                                if (startWith != null) {
                                    AttendedSessionStart.agentBegins(
                                            context, running.container(), err);
                                }
                                left =
                                        TerminalAttach.run(
                                                context,
                                                running.runner()
                                                        .attachCommand(
                                                                running.container(),
                                                                shell,
                                                                startWith,
                                                                running.project().name()
                                                                        + "/"
                                                                        + task),
                                                terminal.getAsBoolean(),
                                                out,
                                                err);
                                seen.set(left >= 128 ? left : INTERRUPTED);
                                // A shell exits with its last command's status, which is not a
                                // verdict on the task. Reported from a machine where a typo at the
                                // prompt - 'bash: /exit: No such file or directory' - made leaving
                                // the session print "it failed, so nothing was removed" and keep
                                // the container. Somebody who walks out of a shell has ended the
                                // task normally, whatever they last typed; only a signal means they
                                // did not get to finish, and that is what the starting value is
                                // for.
                                outcome.set(
                                        (stopOnExit || endWithAgent) && left >= 128
                                                ? INTERRUPTED
                                                : 0);
                            }
                            return left == 0 ? outcome.get() : left;
                        }));
    }

    /**
     * Starts the git gate as its own process.
     *
     * <p>Detached, like the clearance watcher and for the same reason: this process either returns
     * or replaces itself with a shell, and the gate has to be there for as long as the container
     * is. The first version of this held the server in {@code task run} and it died the moment the
     * command finished - the container could then commit and never push.
     *
     * <p>The token goes through the environment, not the command line: a command line is visible in
     * the host's process list, and this token authenticates pushes.
     */
    /**
     * Starts the credential proxy for this task, detached, and returns how to reach it.
     *
     * <p>Detached for the same reason as the gate and the clearance watcher: this process either
     * replaces itself with a shell or returns when the agent finishes, and the proxy has to outlive
     * both. It writes a pid file that the poststop hook reaps.
     *
     * <p><strong>The proxy mints the token, not this process.</strong> The real credential then
     * only ever exists in the proxy, which is the property that makes the phantom token worth
     * having. This process waits for the token file to appear and injects the value into the
     * container.
     *
     * @param agent The selected agent, or {@code null}.
     * @param container Container name.
     * @param out Where progress is reported.
     * @param err Where problems are reported.
     * @return The plumbing, or {@code null} when this task brokers no credential.
     */
    static @Nullable String upstreamHost(@Nullable String upstream) {
        return TaskRunner.upstreamHost(upstream);
    }

    /**
     * Runs the agent, then renders its output with the agent's own formatter.
     *
     * <p>Both halves come from the agent: Porelo knows neither how to invoke it nor how to read
     * what it produced. That is the whole point of the boundary - a second agent with a different
     * command line and a different output format needs no change here.
     */
    /**
     * Shows what the agent produced, which is the half of an unattended run that needs a person.
     *
     * <p>The agent renders its own log. A second agent with a different format needs no change
     * here, which is the property the reference implementation lost by branching on the agent's
     * name in its log viewer.
     *
     * @param agent The agent that ran, or {@code null} when none did.
     * @param container Container name.
     * @param out Where the output goes.
     * @param err Where a rendering failure is reported.
     */
    private void render(
            org.fuin.porelo.agent.api.@org.jspecify.annotations.Nullable InstalledAgent agent,
            String container,
            PrintWriter out,
            PrintWriter err) {
        render(
                agent == null ? null : agent::formatLog,
                context.paths().tasks().containerState(container).resolve("task.log"),
                raw,
                out,
                err);
    }

    /**
     * Shows a task's log as its agent renders it, or as it came.
     *
     * @param format Hands each entry of a log to its taker as the agent that ran shows it, or
     *     {@code null} when none did.
     * @param log The task's log.
     * @param raw Whether to leave the agent's formatter out.
     * @param out Where the output goes.
     * @param err Where a rendering failure is reported.
     */
    static void render(
            java.util.function.@org.jspecify.annotations.Nullable BiConsumer<
                            java.nio.file.Path, java.util.function.Consumer<String>>
                    format,
            java.nio.file.Path log,
            boolean raw,
            PrintWriter out,
            PrintWriter err) {
        out.println();
        // The agent's text with its terminal controls written out: anything it read can steer it,
        // and an escape sequence printed raw rewrites what the person reads, or their window's
        // title, or their clipboard.
        final java.util.function.Consumer<String> show =
                entry -> out.println(TerminalText.lines(entry));
        try {
            if (raw || format == null) {
                java.nio.file.Files.readAllLines(log).forEach(show);
            } else {
                final int[] shown = {0};
                format.accept(
                        log,
                        line -> {
                            shown[0]++;
                            show.accept(line);
                        });
                if (shown[0] == 0 && java.nio.file.Files.size(log) > 0) {
                    // The formatter suppressed everything - which is right for a run that only
                    // produced setup chatter, and unhelpful when that is all there was. Silence is
                    // the one thing that tells a reader nothing, so fall back to the raw text.
                    out.println("(nothing to render; showing the raw output)");
                    out.println();
                    java.nio.file.Files.readAllLines(log).forEach(show);
                }
            }
        } catch (java.io.IOException | RuntimeException ex) {
            err.println(
                    "porelo: cannot render the agent output at " + log + ": " + ex.getMessage());
            err.flush();
        }
        out.println();
        out.println("output kept at " + log);
        out.flush();
    }

    /**
     * Brings back every task a restart took down, through the same start a person would type for
     * each.
     *
     * <p>One command naming none of them, because after a restart nobody should have to find the
     * names. Each comes back whole - container and helpers - or is said not to have; there is no
     * third state presented as running. A task that needs the vault is not started into a prompt
     * per task: the vault is unlocked once, first.
     *
     * @param out Where each task's outcome is said.
     * @param err Where a refusal is said.
     * @return 0 when every one came back, 1 when some did not, 69 when the vault has to be unlocked
     *     first.
     */
    private int restarted(final PrintWriter out, final PrintWriter err) {
        if (online) {
            // They keep the class they were started with.
            return refused(
                    err,
                    StartRefusal.ONLINE_REFUSED,
                    "--restarted brings back tasks that keep their class, so it takes no --online");
        }
        if (spec.commandLine().getParseResult().hasMatchedPositional(0)) {
            err.println(
                    "porelo: --restarted brings back every task a restart took down, so it takes no task name");
            err.flush();
            // --restarted is this command's own option; the start never sees it.
            return 64;
        }
        final java.util.List<TaskInventory.Task> tasks = new TaskInventory(context).tasks();
        final java.util.List<TaskInventory.Task> down =
                tasks.stream()
                        .filter(each -> TaskInventory.RESTARTED.equals(each.startDetail()))
                        .toList();
        // A run nobody watches is not started on its own: it stays stopped, and its next start
        // continues it.
        final java.util.List<TaskInventory.Task> interrupted =
                tasks.stream()
                        .filter(each -> TaskInventory.INTERRUPTED.equals(each.startDetail()))
                        .toList();
        for (final TaskInventory.Task each : interrupted) {
            out.println(
                    "stays     "
                            + each.name()
                            + ": its run was interrupted by the restart; its session is kept,"
                            + " and 'porelo task start "
                            + (each.project() == null || each.shortName() == null
                                    ? each.name()
                                    : each.shortName() + " --project " + each.project())
                            + " --prompt ...' continues it");
        }
        if (down.isEmpty()) {
            if (interrupted.isEmpty()) {
                out.println("no task is down because the machine restarted");
            }
            out.flush();
            return 0;
        }
        if (down.stream().anyMatch(each -> "NEEDS_VAULT".equals(each.startAction()))) {
            // At a terminal it is opened here, as 'porelo vault unlock' would, and the tasks come
            // back with it.
            context.openIfShut(true, true, err);
        }
        if (down.stream().anyMatch(each -> "NEEDS_VAULT".equals(each.startAction()))
                && context.opener().isEmpty()) {
            err.println(
                    "porelo: the tasks need their tokens from the vault, which is shut; 'porelo vault unlock' once,"
                            + " then this again");
            err.flush();
            // --restarted is this command's own option; the start never sees it.
            return 69;
        }
        int failed = 0;
        for (final TaskInventory.Task each : down) {
            final String project = each.project();
            final String repository = each.repository();
            // By the task its record names, not by cutting its project off the container's name:
            // a task made under the new names carries no such prefix.
            final String task = each.shortName();
            if (project == null || repository == null || task == null) {
                out.println(
                        "not back  "
                                + each.name()
                                + ": nothing recorded which project or repository it was");
                failed++;
                continue;
            }
            final java.io.StringWriter said = new java.io.StringWriter();
            // The whole command tree, as the person's own 'task start' would run, with the check
            // of its parts and place this command was given.
            final picocli.CommandLine start =
                    startThrough(spec.root().commandLine(), context, () -> {});
            start.setOut(new PrintWriter(said));
            start.setErr(new PrintWriter(said));
            final int code =
                    start.execute(
                            "task", "start", task, "-p", project, "-r", repository, "--detach");
            if (code == 0) {
                out.println("back      " + each.name());
            } else {
                failed++;
                out.println(
                        "not back  "
                                + each.name()
                                + ": "
                                + said.toString()
                                        .lines()
                                        .filter(line -> line.startsWith("porelo: "))
                                        .reduce((first, last) -> last)
                                        .map(line -> line.substring("porelo: ".length()))
                                        .orElse("start exited with " + code));
            }
            out.flush();
        }
        return failed == 0 ? 0 : 1;
    }

    /**
     * Asks which of a project's repositories a task without one is for, where a start would refuse
     * and name the option.
     *
     * @param project The project.
     * @param offer Who is asked.
     * @return The one chosen, or {@code null} when nothing was, said with the command.
     */
    public static @Nullable String repositoryChosen(
            final org.fuin.porelo.core.project.Project project, final Offer offer) {
        return offer.choose(
                "say which repository this task is for",
                project.workRepositoryNames(),
                "porelo task start --repository <name>");
    }

    /**
     * Returns who is offered a remedy at this start: the terminal's person, or nobody - a script, a
     * pipe or {@code --no-input} - so that the refusal is word for word today's.
     *
     * @param noInput Whether {@code --no-input} was given.
     * @param yes Whether {@code --yes} was given.
     * @param atTerminal Whether a person is at a terminal.
     * @param err Where an offer is said.
     * @return The offer.
     */
    static Offer offer(
            final boolean noInput,
            final boolean yes,
            final boolean atTerminal,
            final PrintWriter err) {
        return noInput || !atTerminal
                ? Offer.NOBODY
                : new Offer(TerminalQuestions.asker(), false, yes, err);
    }

    /** The entries of a list a {@code --set-file} gives, each a string; another kind is refused. */
    private static java.util.List<String> textEntries(
            final Path file, final String name, final java.util.List<?> entries) {
        final java.util.List<String> texts = new java.util.ArrayList<>();
        for (final Object entry : entries) {
            if (!(entry instanceof String text)) {
                throw new ProjectException(
                        file + ": an entry of '" + name + "' is not a string; quote it as text");
            }
            texts.add(text);
        }
        return texts;
    }

    /**
     * Reads the values handed in: the environment's first, a file next and the command line last,
     * each taking a parameter whole from the one before. A list parameter's values are all of its
     * {@code --set}s, else those of the last file naming it, else its variable split at newlines.
     *
     * @param declared The project's declarations, which name each value's variable and say which
     *     take a list.
     * @return Each value with where it came from.
     * @throws ProjectException When a file cannot be read or a value names no variable that is set.
     */
    java.util.Map<String, org.fuin.porelo.core.project.Parameters.Given> given(
            final org.fuin.porelo.core.project.Parameters declared) {
        final java.util.Map<String, org.fuin.porelo.core.project.Parameters.Given> given =
                new java.util.LinkedHashMap<>();
        if (setEnv) {
            for (final var parameter : declared.declared().values()) {
                final String value =
                        parameter.env() == null
                                ? null
                                : context.environment().apply(parameter.env());
                if (value != null) {
                    given.put(
                            parameter.name(),
                            new org.fuin.porelo.core.project.Parameters.Given(
                                    fromVariable(parameter.list(), value), "environment"));
                }
            }
        }
        for (final Path file : setFiles) {
            final Object loaded;
            try {
                loaded =
                        new org.yaml.snakeyaml.Yaml(
                                        new org.yaml.snakeyaml.constructor.SafeConstructor(
                                                new org.yaml.snakeyaml.LoaderOptions()))
                                .load(java.nio.file.Files.readString(file));
            } catch (final java.io.IOException | RuntimeException ex) {
                throw new ProjectException("Cannot read " + file + ": " + ex.getMessage(), ex);
            }
            if (!(loaded instanceof java.util.Map<?, ?> values)) {
                throw new ProjectException(
                        file + " is not a YAML mapping of NAME: VALUE or NAME: [VALUE, ...]");
            }
            values.forEach(
                    (name, value) ->
                            given.put(
                                    String.valueOf(name),
                                    new org.fuin.porelo.core.project.Parameters.Given(
                                            value instanceof java.util.List<?> listed
                                                    ? textEntries(
                                                            file, String.valueOf(name), listed)
                                                    : java.util.List.of(String.valueOf(value)),
                                            "file " + file)));
        }
        // Each --set on its own, so a list parameter's values are all of them, in the order given.
        final java.util.Map<String, java.util.List<String>> set = new java.util.LinkedHashMap<>();
        // A name is the shell's unless some --set typed a value for it.
        final java.util.Set<String> typed = new java.util.HashSet<>();
        for (final String each : sets) {
            final int equals = each.indexOf('=');
            final String name = equals >= 0 ? each.substring(0, equals) : each;
            final var parameter = declared.declared().get(name);
            final java.util.List<String> added;
            if (equals >= 0) {
                added = java.util.List.of(each.substring(equals + 1));
            } else {
                if (parameter == null || parameter.env() == null) {
                    throw new ProjectException(
                            "--set "
                                    + each
                                    + " reads a variable from this shell, and the project declares"
                                    + " no parameter '"
                                    + each
                                    + "' with one; say --set "
                                    + each
                                    + "=VALUE");
                }
                final String value = context.environment().apply(parameter.env());
                if (value == null) {
                    throw new ProjectException(
                            "--set "
                                    + each
                                    + " reads "
                                    + parameter.env()
                                    + ", which this shell does not set");
                }
                added = fromVariable(parameter.list(), value);
            }
            if (equals >= 0) {
                typed.add(name);
            }
            if (parameter != null && parameter.list()) {
                set.computeIfAbsent(name, ignored -> new java.util.ArrayList<>()).addAll(added);
            } else {
                set.put(name, new java.util.ArrayList<>(added));
            }
        }
        set.forEach(
                (name, values) ->
                        given.put(
                                name,
                                new org.fuin.porelo.core.project.Parameters.Given(
                                        values,
                                        typed.contains(name) ? "command line" : "environment")));
        return given;
    }

    /** A shell variable's text as values: split at newlines for a list parameter. */
    private static java.util.List<String> fromVariable(final boolean list, final String value) {
        return list ? value.lines().toList() : java.util.List.of(value);
    }

    /**
     * What this start names of its task's parts, each named or absent: no {@code --right} takes the
     * default rights, any replaces them.
     *
     * @throws IllegalArgumentException For a right or an account no start names, said for a person.
     */
    private org.fuin.porelo.gate.review.TaskParts.Asked asked() {
        java.util.Set<org.fuin.porelo.gate.review.Right> named = null;
        if (rights != null) {
            named = java.util.EnumSet.noneOf(org.fuin.porelo.gate.review.Right.class);
            for (final String each : rights) {
                named.add(
                        org.fuin.porelo.gate.review.Right.named(each)
                                .orElseThrow(
                                        () ->
                                                new IllegalArgumentException(
                                                        "--right takes "
                                                                + String.join(
                                                                        ", ",
                                                                        org.fuin.porelo.gate.review
                                                                                .Right.words())
                                                                + ", not "
                                                                + TerminalText.line(each))));
            }
        }
        if (noAgent) {
            // Named, and none: a start without an agent holds no right, which --right is refused
            // beside before this.
            named = java.util.EnumSet.noneOf(org.fuin.porelo.gate.review.Right.class);
        }
        return new org.fuin.porelo.gate.review.TaskParts.Asked(
                named,
                readLanded,
                null,
                noGate,
                readOnly,
                allRepositories,
                noAgent,
                grantOptions.grants());
    }

    /**
     * The options that take effect only when a task is created or brought up, so a start on one
     * that is running would drop them without a word. {@code -r} is not among them: a different
     * repository is refused before, and the task's own changes nothing.
     */
    private static final java.util.List<String> AT_START_ONLY =
            java.util.List.of(
                    "--notes",
                    "--agent",
                    "--provider",
                    "--credential",
                    "--set",
                    "--set-file",
                    "--set-env",
                    "--branch",
                    "--from",
                    "--credential-type",
                    "--token-hours",
                    "--shell",
                    "--attach",
                    "--rm",
                    "--stop-on-exit",
                    "--end-with-agent",
                    "--prompt",
                    "--model",
                    "--effort",
                    "--max-turns",
                    "--subagents",
                    "--minutes",
                    "--read-landed",
                    "--right",
                    "--grant-tool",
                    "--grant-pattern",
                    "--grant-access",
                    "--no-agent",
                    "--caller-key",
                    "--conversation",
                    "--upstream",
                    "--no-gate",
                    "--online",
                    "--all-repositories",
                    "--read-only",
                    "--given",
                    "--screen-given",
                    "--no-screen-given",
                    "--clearance",
                    "--raw",
                    "--detach",
                    "--restarted");

    /**
     * Goes into a running task as {@code attach} does, unless an option was given that it would
     * drop; then names each of them and goes in nowhere.
     */
    private int intoRunning(
            final String container,
            final String project,
            final PrintWriter out,
            final PrintWriter err) {
        final picocli.CommandLine.ParseResult parsed = spec.commandLine().getParseResult();
        final java.util.List<String> given =
                AT_START_ONLY.stream().filter(parsed::hasMatchedOption).toList();
        if (!given.isEmpty()) {
            // This command's own refusal of options a running task would drop, after the start
            // found the task running; it says the task is kept as made.
            return refused(
                    err,
                    StartRefusal.TASK_KEPT_AS_MADE,
                    container
                            + " is already running; "
                            + String.join(", ", given)
                            + (given.size() == 1 ? " takes" : " take")
                            + " effect only after 'porelo task stop "
                            + container
                            + "'");
        }
        // Named as its record names it, as a stopped task brought back is: the new short container
        // name holds no task to cut out.
        return TaskAttachCommand.goInto(
                context,
                container,
                project + "/" + new TaskIdentities(context).taskOf(container, project),
                terminal.getAsBoolean(),
                out,
                err);
    }

    /**
     * Tells whether the task exists and was made to read its whole project.
     *
     * @param project The task's project.
     * @return {@code true} for an existing task with the directory of what it reads.
     */
    private boolean reads(final org.fuin.porelo.core.project.Project project) {
        if (!exists(project)) {
            return false;
        }
        final TaskIdentities.Result found =
                new TaskIdentities(context).lookup(task, project.name());
        final String container;
        if (found instanceof TaskIdentities.Found identity) {
            container = identity.identity().container();
        } else {
            try {
                container = TaskRunner.of(context).containerName(project, task);
            } catch (IllegalArgumentException tooLong) {
                return false;
            }
        }
        return new TaskRepositories(context.paths(), container).exists();
    }

    /**
     * Tells whether the task already exists, which keeps the branch it was started on: a caller's
     * checkout, detached or not, chooses nothing for it.
     */
    private boolean exists(final org.fuin.porelo.core.project.Project project) {
        // Under the name it was made with, which a task made before keeps.
        final TaskIdentities.Result found =
                new TaskIdentities(context).lookup(task, project.name());
        if (found instanceof TaskIdentities.Found identity) {
            final String container = identity.identity().container();
            return context.containers().poreloTasks().stream()
                    .anyMatch(summary -> summary.name().equals(container));
        }
        final String container;
        try {
            container = TaskRunner.of(context).containerName(project, task);
        } catch (IllegalArgumentException tooLong) {
            // No new task can have it, so none exists under it.
            return false;
        }
        return context.containers().poreloTasks().stream()
                .anyMatch(summary -> summary.name().equals(container));
    }

    /** A number as the command line wrote it, or the text itself when it is none. */
    private static Object number(final String text) {
        try {
            return new java.math.BigDecimal(text.strip());
        } catch (NumberFormatException ex) {
            return text;
        }
    }

    /** The pull request's address the start names as its place, or {@code null}. */
    private java.net.@Nullable URI pullRequestNamed() {
        if (place == null || !place.contains("://")) {
            return null;
        }
        try {
            return java.net.URI.create(place);
        } catch (final IllegalArgumentException ex) {
            // The place's check refuses it as typed.
            return null;
        }
    }

    /**
     * Refuses a start for its place: its exit is 64 for what was typed and 69 for what is
     * unavailable here; the reason names the same code, and a broken start rule says that nothing
     * was made.
     */
    private int placeRefused(final java.io.PrintWriter err, final StartPlaces.Refused refused) {
        final boolean broken = String.valueOf(refused.getMessage()).startsWith("StartRuleBroken: ");
        return refused(err, placesReason(refused.exit(), broken), refused.getMessage(), broken);
    }

    /** Says where an online task's work goes, and only then makes the entry it works on. */
    private void takeOnline(
            final OnlineStart settled, final org.fuin.porelo.gate.review.TaskParts.Asked asked) {
        final StartNeeds needs = StartNeeds.of(context);
        needs.refuseOnline(settled.address());
        final java.net.URI at = pullRequestNamed();
        if (at != null) {
            needs.refusePullRequest(
                    at,
                    GateSupport.byName(context, DefaultProject.NAME).reviews(),
                    StartNeeds.rights(asked.rights(), null));
            final StartPlaces check = places;
            if (check != null) {
                // One no work may go to, such as a fork's, leaves no entry behind.
                settled.asked(
                        (viewed, name) ->
                                check.taken(
                                        viewed,
                                        new DefaultProject(viewed).file(),
                                        task == null ? name : task,
                                        name,
                                        asked,
                                        !credentials.isEmpty(),
                                        clearance,
                                        place,
                                        () -> null,
                                        () -> null));
            }
        }
        said().println(
                        settled.said(
                                asked.rights() == null
                                        || asked.rights()
                                                .contains(org.fuin.porelo.gate.review.Right.PUSH)));
        said().flush();
        final OnlineStart.Made made = settled.made();
        context = made.context();
        repository = made.repository();
    }
}
