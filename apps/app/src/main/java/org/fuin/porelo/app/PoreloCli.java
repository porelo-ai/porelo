package org.fuin.porelo.app;

import java.io.PrintStream;
import java.util.concurrent.Callable;
import java.util.function.Supplier;
import org.fuin.porelo.app.agents.AgentsCommand;
import org.fuin.porelo.app.agents.ProvidersCommand;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import org.fuin.porelo.app.cli.CliErrors;
import org.fuin.porelo.app.cli.PoreloVersion;
import org.fuin.porelo.app.cli.SettingsCommand;
import org.fuin.porelo.app.egress.ShieldCommand;
import org.fuin.porelo.app.export.TelemetryCommand;
import org.fuin.porelo.app.gate.ApproveCommand;
import org.fuin.porelo.app.gate.CommitCommand;
import org.fuin.porelo.app.gate.ForgeCommand;
import org.fuin.porelo.app.gate.GateCommand;
import org.fuin.porelo.app.gate.ReviewCommand;
import org.fuin.porelo.app.gate.ReviewerStarts;
import org.fuin.porelo.app.gate.ScannerImportWorker;
import org.fuin.porelo.app.gate.TaskReviewReplies;
import org.fuin.porelo.app.identity.IdentityCommand;
import org.fuin.porelo.app.messaging.LentTransports;
import org.fuin.porelo.app.messaging.TalkCommand;
import org.fuin.porelo.app.messaging.TalkPassCommand;
import org.fuin.porelo.app.model.CredentialDeclarations;
import org.fuin.porelo.app.model.OldForgeEntries;
import org.fuin.porelo.app.organization.EcosystemsCommand;
import org.fuin.porelo.app.organization.HostGiveUpCommand;
import org.fuin.porelo.app.organization.OrgCommand;
import org.fuin.porelo.app.organization.ProjectAddressCommand;
import org.fuin.porelo.app.organization.ProjectCopy;
import org.fuin.porelo.app.organization.ProjectCreateRepositoryCommand;
import org.fuin.porelo.app.organization.ProjectInitCommand;
import org.fuin.porelo.app.organization.ProjectListCommand;
import org.fuin.porelo.app.organization.ProjectMemberCommand;
import org.fuin.porelo.app.organization.ProjectOpenCommand;
import org.fuin.porelo.app.organization.ProjectRepositoryCommand;
import org.fuin.porelo.app.organization.ProjectReviewCommand;
import org.fuin.porelo.app.organization.ProjectShowCommand;
import org.fuin.porelo.app.organization.ProjectSignCommand;
import org.fuin.porelo.app.organization.ProjectSignRepositoryFileCommand;
import org.fuin.porelo.app.organization.ProjectVerifyCommand;
import org.fuin.porelo.app.project.ClearCommand;
import org.fuin.porelo.app.project.HostGatherPullCommand;
import org.fuin.porelo.app.project.HostGatherPushCommand;
import org.fuin.porelo.app.project.ProjectsCommand;
import org.fuin.porelo.app.project.PruneCommand;
import org.fuin.porelo.app.project.SubtreeSourceCommand;
import org.fuin.porelo.app.project.SubtreesCommand;
import org.fuin.porelo.app.project.VaultClearCommand;
import org.fuin.porelo.app.task.BuildCommand;
import org.fuin.porelo.app.task.HostStartsCommands;
import org.fuin.porelo.app.task.LiftCommand;
import org.fuin.porelo.app.task.PanicCommand;
import org.fuin.porelo.app.task.ProjectTaking;
import org.fuin.porelo.app.task.ReviewerTaskStart;
import org.fuin.porelo.app.task.StartNeeds;
import org.fuin.porelo.app.task.TaskCommand;
import org.fuin.porelo.app.task.TaskRunCommand;
import org.fuin.porelo.app.vault.CardCommand;
import org.fuin.porelo.app.vault.CredentialsCommand;
import org.fuin.porelo.app.vault.HostCommand;
import org.fuin.porelo.app.vault.VaultCommand;
import org.fuin.porelo.organization.access.OrganizationKeeping;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Spec;

/**
 * Entry point of the {@code porelo} binary.
 *
 * <p>Picocli instantiates the command object, so this is a normal class rather than a utility
 * class.
 */
@Command(
        name = "porelo",
        mixinStandardHelpOptions = true,
        versionProvider = PoreloVersion.class,
        description = "Runs AI agent tasks inside hardened, rootless containers.",
        subcommands = {
            TaskCommand.class,
            BuildCommand.class,
            ShieldCommand.class,
            VaultCommand.class,
            CardCommand.class,
            IdentityCommand.class,
            OrgCommand.class,
            CommitCommand.class,
            HostCommand.class,
            CredentialsCommand.class,
            GateCommand.class,
            ForgeCommand.class,
            ReviewCommand.class,
            AgentsCommand.class,
            EcosystemsCommand.class,
            ProvidersCommand.class,
            TalkCommand.class,
            SetupCommand.class,
            DoctorCommand.class,
            LimitsCommand.class,
            SettingsCommand.class,
            InstallationCommand.class,
            EventsCommand.class,
            TelemetryCommand.class,
            PruneCommand.class,
            TightenCommand.class,
            PanicCommand.class,
            LiftCommand.class,
            KeepCommand.class,
            DaemonCommand.class,
            ServiceCommand.class,
            FeatureCommand.class,
            ProjectsCommand.class,
            ClearCommand.class,
            CompletionCommand.class,
            CompleteCommand.class,
            ApproveCommand.class
        })
public class PoreloCli implements Callable<Integer> {

    @Spec private CommandSpec spec;

    @Override
    public Integer call() {
        // Invoked without a subcommand. Usage on stderr and a non-zero exit, so that a script that
        // forgets the subcommand fails instead of looking successful.
        spec.commandLine().usage(spec.commandLine().getErr());
        return 2;
    }

    /**
     * Returns the command line, wired the way the binary wires it.
     *
     * <p><strong>One place, because a test that builds its own is testing something else.</strong>
     * The parameter exception handler is most of what somebody sees when they get a command wrong,
     * and it used to be installed only here in {@code main} - so every test that constructed a
     * {@code CommandLine} of its own exercised picocli's default messages and nothing could tell
     * that Porelo's own were missing.
     *
     * @param context What the commands run against.
     * @return The command line.
     */
    public static CommandLine commandLine(PoreloContext context) {
        final CommandLine line =
                new CommandLine(new PoreloCli(), new PoreloFactory(context))
                        .setExpandAtFiles(false);
        // Added here: clearing the vault reaches transports and tasks, which the vault's area does
        // not depend on.
        java.util.Objects.requireNonNull(
                        line.getSubcommands().get("vault"), "the vault group is named above")
                .addSubcommand(VaultClearCommand.class);
        // A pass by hand takes a task's reply in a review thread as the daemon's does, through
        // the review's parts, which the messaging area does not depend on.
        final TalkPassCommand pass = new TalkPassCommand(TaskReviewReplies::of);
        pass.setContext(context);
        java.util.Objects.requireNonNull(
                        line.getSubcommands().get("talk"), "the talk group is named above")
                .addSubcommand(pass);
        // A start's role and place are checked against this machine's forges, and a checkout's
        // sources pulled by the project's area; the task's area depends on neither.
        ((TaskRunCommand)
                        java.util.Objects.requireNonNull(
                                        java.util.Objects.requireNonNull(
                                                        line.getSubcommands().get("task"),
                                                        "the task group is named above")
                                                .getSubcommands()
                                                .get("start"),
                                        "task start is named in its group")
                                .getCommand())
                .placedBy(new TaskStartPlaces())
                .pullingBy(new TaskMovedSources());
        // A review is settled by the gate's area and started by the task's, which it does not
        // depend on.
        ((ReviewCommand)
                        java.util.Objects.requireNonNull(
                                        line.getSubcommands().get("review"),
                                        "the review group is named above")
                                .getCommand())
                .startedBy(
                        new ReviewerStarts() {
                            @Override
                            public int run(final Review review) {
                                return ReviewerTaskStart.run(
                                        line,
                                        context,
                                        ReviewerTaskStart.arguments(
                                                review.task(),
                                                review.pullRequest(),
                                                review.rights(),
                                                review.online(),
                                                review.agent(),
                                                review.added()));
                            }

                            @Override
                            public ReviewerStarts.@org.jspecify.annotations.Nullable Refusal
                                    lacking(
                                            final java.nio.file.Path checkout,
                                            final boolean online,
                                            final boolean looksUp) {
                                final StartNeeds.Missing missing =
                                        ReviewerTaskStart.lacking(
                                                context, checkout, online, looksUp);
                                return missing == null
                                        ? null
                                        : new Refusal(
                                                missing.reason().exitCode(),
                                                String.valueOf(missing.getMessage()));
                            }
                        });
        // A checkout's subtrees are read and pulled by the project's area, which the task's area
        // does not depend on.
        java.util.Objects.requireNonNull(
                        line.getSubcommands().get("task"), "the task group is named above")
                .addSubcommand(SubtreesCommand.class)
                .addSubcommand(SubtreeSourceCommand.class);
        // And the account a tunnel reaches asks its daemon as doctor does.
        java.util.Objects.requireNonNull(
                        line.getSubcommands().get("host"), "the host group is named above")
                .addSubcommand(HostWhoamiCommand.class)
                // Giving a host up reaches the central forge, which the vault's area does not.
                .addSubcommand(HostGiveUpCommand.class)
                // And so does a gathered push or pull, which runs Git against it.
                .addSubcommand(HostGatherPushCommand.class)
                .addSubcommand(HostGatherPullCommand.class)
                // The host's program holds and lets go this account's unattended starts, which
                // the vault's area does not reach.
                .addSubcommand(HostStartsCommands.Hold.class)
                .addSubcommand(HostStartsCommands.Release.class);
        // What a project's transports are lent is the messaging area's to say, and taking its file
        // on this machine the task's; the organization's depends on neither.
        final ProjectCopy copy = name -> takenAgain(context, name);
        final ProjectShowCommand show =
                new ProjectShowCommand(read -> LentTransports.lent(read, context), copy);
        show.setContext(context);
        final ProjectSignCommand sign = new ProjectSignCommand(copy);
        sign.setContext(context);
        // Storing a credential reaches the packages and transports, which the organization's area
        // does not depend on either.
        final ProjectInitCommand init =
                new ProjectInitCommand(
                        (record, secret) ->
                                new CredentialDeclarations(context).store(record, secret, false));
        init.setContext(context);
        // A project's new verbs answer from the organization, which the project's area does not
        // read.
        java.util.Objects.requireNonNull(
                        line.getSubcommands().get("project"), "the project group is named above")
                .addSubcommand(ProjectListCommand.class)
                .addSubcommand(show)
                .addSubcommand(ProjectMemberCommand.class)
                .addSubcommand(ProjectAddressCommand.class)
                .addSubcommand(ProjectRepositoryCommand.class)
                .addSubcommand(sign)
                .addSubcommand(ProjectSignRepositoryFileCommand.class)
                .addSubcommand(init)
                .addSubcommand(ProjectVerifyCommand.class)
                .addSubcommand(ProjectReviewCommand.class)
                .addSubcommand(ProjectCreateRepositoryCommand.class)
                .addSubcommand(ProjectOpenCommand.class);
        return line.setParameterExceptionHandler(CliErrors.handler())
                .setExecutionExceptionHandler(CliErrors.failures(context.paths()));
    }

    /**
     * The context a command runs under and the arguments left for the command line.
     *
     * @param context The context.
     * @param arguments The arguments after the limits line.
     */
    record Started(PoreloContext context, String[] arguments) {}

    /** Takes a project's file on this machine again, or says why it was not taken. */
    private static @org.jspecify.annotations.Nullable String takenAgain(
            final PoreloContext context, final String project) {
        try {
            ProjectTaking.takeAgain(context, project);
            return null;
        } catch (final ProjectTaking.Refused ex) {
            return ex.reason() + ": " + ex.getMessage();
        }
    }

    /**
     * Takes the limits line Porelo hands a program it starts, {@code porelo --limits <line> <verb>
     * ...}, before the command line sees the arguments.
     *
     * @param arguments The program's arguments.
     * @param context The account's context.
     * @return The context under the line's factors and the arguments after it; the context as given
     *     and every argument without the option.
     * @throws IllegalArgumentException Saying {@code --limits: <what is wrong>}.
     */
    static Started started(final String[] arguments, final PoreloContext context) {
        final org.fuin.porelo.wire.LimitFactors.Leading leading =
                org.fuin.porelo.wire.LimitFactors.leading(arguments);
        if (leading.next() == 0) {
            return new Started(context, arguments);
        }
        return new Started(
                context.withLimits(leading.factors()),
                java.util.Arrays.copyOfRange(arguments, leading.next(), arguments.length));
    }

    /**
     * Executes a command and records it.
     *
     * @param started The context and the arguments.
     * @param telemetry Opens the telemetry of a command that records itself.
     * @return The exit code.
     */
    static int executed(
            final Started started,
            final java.util.function.Supplier<org.fuin.porelo.telemetry.Telemetry> telemetry) {
        return CommandTelemetry.recording(commandLine(started.context()), telemetry)
                .execute(started.arguments());
    }

    /**
     * Runs the command line.
     *
     * @param args Command line arguments.
     */
    public static void main(String[] args) {
        // Before any thread waits on a socket: the runtime reads it once.
        org.fuin.porelo.core.process.SocketPollers.onOrdinaryThreads();
        // Before all else: where it applies, this process is replaced by itself in the AppArmor
        // profile its sockets must wear, and nothing done before would survive that.
        AppArmorEntry.enter();
        // Before anything is written or started, and only here: a test calling the command line
        // runs in a process it shares with others.
        try {
            if (args.length > 0 && ScannerImportWorker.MODE.equals(args[0])) {
                // The porelo that starts it has seen to the folders, and it writes in none.
                org.fuin.porelo.core.hardening.OwnerOnlyFiles.fromNowOn();
            } else {
                PrivateFolders.fromNowOn(org.fuin.porelo.core.config.XdgPaths.current());
            }
        } catch (final RuntimeException ex) {
            System.err.println("porelo: " + ex.getMessage());
            System.exit(70);
        }
        quietLogging();
        // The hidden scanner import worker, after AppArmorEntry and before any context: it wears
        // the profile 'porelo' (attached by path when packaged, entered by name otherwise), which
        // is flagged unconfined and mediates no file, so /proc/self/limits and the cgroup's
        // memory.max stay readable; the worker checks both before it reads a byte of the report.
        if (args.length > 0 && ScannerImportWorker.MODE.equals(args[0])) {
            System.exit(ScannerImportWorker.run(args, System.in, System.out, System.err));
            return;
        }
        // The organization's adapter this binary was composed with: exactly one, or nothing runs.
        final int refused = refusedStart(args, OrganizationKeeping::found, System.err);
        if (refused != 0) {
            System.exit(refused);
            return;
        }
        final Started started;
        try {
            // The first opening of a vault in this process moves what an older Porelo kept in it.
            started =
                    started(
                            args,
                            PoreloContext.real(
                                    OldForgeEntries.hook(),
                                    Composition.RUNTIMES,
                                    Composition::reader));
        } catch (final IllegalArgumentException ex) {
            System.err.println("porelo: " + ex.getMessage());
            System.exit(64);
            return;
        }
        // Only here, as the telemetry: a test calling the command line writes to no journal.
        org.fuin.porelo.core.process.StepLog.install(
                org.fuin.porelo.core.process.StepLog.of(
                        "porelo", new org.fuin.porelo.core.process.StepJournal()));
        try {
            System.exit(executed(started, CommandTelemetry::opened));
        } catch (final Error ex) {
            // Anything else is rethrown untouched.
            if (!missingWorkingDirectory(ex)) {
                throw ex;
            }
            System.err.println(
                    "porelo: the current directory no longer exists - cd to one that "
                            + "does. Nothing was read or written.");
            System.exit(2);
        }
    }

    /**
     * Checks that this program was composed with exactly one organization adapter, the one the
     * areas reach the organization through. The scanner import worker reads no organization and is
     * not asked.
     *
     * @param args The program's arguments.
     * @param finding Finds the one adapter, or refuses naming those found.
     * @param err Where a refusal is said.
     * @return {@code 0} to go on, or {@code 70} when the adapter is missing or not the only one.
     */
    static int refusedStart(
            final String[] args,
            final Supplier<OrganizationKeeping> finding,
            final PrintStream err) {
        if (args.length > 0 && ScannerImportWorker.MODE.equals(args[0])) {
            return 0;
        }
        try {
            finding.get();
            return 0;
        } catch (final IllegalStateException ex) {
            err.println("porelo: " + ex.getMessage());
            return 70;
        }
    }

    /**
     * Keeps the logging facade a library brings in from warning that nothing is bound to it.
     *
     * <p>The D-Bus client of the clearance watcher logs through SLF4J, and nothing here binds it:
     * nobody reads what it would log. Unsilenced, every {@code clearance.log} began with three
     * warnings about a missing provider, and a log that opens with warnings teaches a person to
     * skip its first lines (found on 2026-10-13). SLF4J's own switch, set before anything logs; a
     * value somebody set is left alone.
     */
    static void quietLogging() {
        if (System.getProperty("slf4j.internal.verbosity") == null) {
            System.setProperty("slf4j.internal.verbosity", "ERROR");
        }
    }

    /**
     * Says whether a failure is the shell sitting in a deleted directory.
     *
     * <p>Caught rather than checked for: the check would itself be the file operation that fails.
     *
     * @param error The error that escaped.
     * @return {@code true} when the working directory is gone.
     */
    static boolean missingWorkingDirectory(Throwable error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            final String message = cause.getMessage();
            if (message != null && message.contains("current working directory")) {
                return true;
            }
        }
        return false;
    }
}
