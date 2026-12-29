package org.fuin.porelo.app;

import java.nio.file.Path;
import java.util.List;
import java.util.stream.Collectors;
import org.fuin.porelo.agent.api.AgentDirectory;
import org.fuin.porelo.app.account.DefaultProject;
import org.fuin.porelo.app.account.ForgeAdapters;
import org.fuin.porelo.app.account.HelperEnvironment;
import org.fuin.porelo.app.base.PastaFloor;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.cli.PoreloVersion;
import org.fuin.porelo.app.cli.TerminalText;
import org.fuin.porelo.app.gate.ForgeListCommand;
import org.fuin.porelo.app.identity.KeePassXcNeeds;
import org.fuin.porelo.app.identity.Probe;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.mailbox.FilterDirectory;
import org.fuin.porelo.app.mailbox.Mailbox;
import org.fuin.porelo.app.mailbox.TransportContracts;
import org.fuin.porelo.app.mailbox.TransportDirectory;
import org.fuin.porelo.app.messaging.Conversations;
import org.fuin.porelo.app.messaging.MessageIntake;
import org.fuin.porelo.app.messaging.TaskChats;
import org.fuin.porelo.app.messaging.TaskConversations;
import org.fuin.porelo.app.messaging.TransportDescription;
import org.fuin.porelo.app.messaging.TransportInput;
import org.fuin.porelo.app.model.ProjectInventory;
import org.fuin.porelo.app.model.ProjectSummary;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.app.project.Prune;
import org.fuin.porelo.app.task.ErrorSaid;
import org.fuin.porelo.app.task.OpenSshFloor;
import org.fuin.porelo.app.taskstate.StateScan.UnrecognizedState;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.SocketClients;
import org.fuin.porelo.wire.SocketContext;
import org.fuin.porelo.wire.adapter.AdapterDirectory;

/** Reads the machine's task prerequisites without constructing a command. */
public final class MachineReadiness {
    /** The two numbers a kernel release begins with. */
    private static final java.util.regex.Pattern KERNEL =
            java.util.regex.Pattern.compile("(\\d{1,6})\\.(\\d{1,6})");

    private static final String PRIVATE_FILES = "private files";

    /** What doctor says it left out on a runtime without a host of its own here. */
    static final String NO_HOST =
            "this machine's container runtime has no host role, so it was not asked about this"
                    + " machine";

    private final PoreloContext context;

    /** Uses the machine to probe. */
    public MachineReadiness(PoreloContext context) {
        this.context = context;
    }

    /** One reading and the readiness decided from exactly those findings. */
    public record Result(java.util.List<Probe> probes, boolean ready) {
        /** Keeps the reported reading immutable. */
        public Result {
            probes = java.util.List.copyOf(probes);
        }
    }

    /** Reads the machine once and decides whether tasks can run. */
    public Result assess() {
        return assess(this::machine);
    }

    static Result assess(java.util.function.Supplier<java.util.List<Probe>> source) {
        final java.util.List<Probe> probes = java.util.List.copyOf(source.get());
        return new Result(probes, ready(probes));
    }

    /**
     * Reports the transports this machine can carry a message with, and whether each one answers.
     *
     * <p>Installed rather than built in, so the honest answer on a machine with none is that
     * messages go nowhere - not an error, and not silence either. An adapter that is there and does
     * not answer {@code describe} is worse than one that is absent, because a peer configured
     * against it looks configured.
     *
     * @return The probe.
     */
    private Probe transports() {
        final String name = "transports";
        final java.util.List<org.fuin.porelo.wire.adapter.AdapterDirectory.Found> listed;
        try {
            listed = TransportDirectory.of(context.paths().messaging()).found();
        } catch (final TransportDirectory.Unreadable ex) {
            return Probe.degraded(
                    name,
                    org.fuin.porelo.wire.AdapterWords.shown(String.valueOf(ex.getMessage())),
                    "make the directory a directory Porelo can read");
        }
        final java.util.Map<String, java.nio.file.Path> found = new java.util.LinkedHashMap<>();
        final java.util.List<String> refusedAtDescribe = new java.util.ArrayList<>();
        for (final org.fuin.porelo.wire.adapter.AdapterDirectory.Found each : listed) {
            if (each.usable()) {
                found.put(each.name(), each.executable());
            } else {
                refusedAtDescribe.add(each.name() + " is refused: " + each.refusal());
            }
        }
        if (found.isEmpty() && refusedAtDescribe.isEmpty()) {
            return Probe.degraded(
                    name,
                    "none installed, so a message reaches no peer",
                    "install a transport package");
        }
        final java.util.List<String> answers = new java.util.ArrayList<>();
        final java.util.List<String> silent = new java.util.ArrayList<>();
        final java.util.List<String> exposing = new java.util.ArrayList<>();
        final java.util.List<String> described = new java.util.ArrayList<>();
        final java.util.List<String> refused = new java.util.ArrayList<>(refusedAtDescribe);
        found.forEach(
                (transport, executable) -> {
                    try {
                        final CommandResult result =
                                context.runner()
                                        .run(
                                                // As the message area asks it: nothing of the
                                                // caller's that steers a helper.
                                                HelperEnvironment.chosen(
                                                        org.fuin.porelo.core.process.Command.of(
                                                                executable.toString(),
                                                                org.fuin.porelo.wire.LimitFactors
                                                                        .OPTION,
                                                                context.limits().line(),
                                                                "describe")));
                        if (result.successful()) {
                            if (exposesSecrets(result.standardOutput())) {
                                exposing.add(transport);
                            }
                            try {
                                final TransportDescription read =
                                        TransportDescription.read(
                                                executable, result.standardOutput());
                                described.add(transport + ": " + services(read));
                            } catch (final org.fuin.porelo.wire.adapter.AdapterRefused ex) {
                                refused.add(
                                        transport
                                                + " is refused: "
                                                + TransportDescription.shown(ex, executable));
                                return;
                            }
                            answers.add(transport);
                        } else {
                            silent.add(transport);
                        }
                    } catch (final RuntimeException ex) {
                        silent.add(transport);
                    }
                });
        // An accepted risk until every published transport takes them on its input, so said, not
        // degraded.
        final String exposed =
                exposing.stream()
                        .map(
                                transport ->
                                        "; "
                                                + transport
                                                + " takes its secrets in its environment, where"
                                                + " another process of the account can read them:"
                                                + " update it")
                        .collect(java.util.stream.Collectors.joining());
        final String services = described.isEmpty() ? "" : "; " + String.join("; ", described);
        if (silent.isEmpty() && refused.isEmpty()) {
            return Probe.ok(name, String.join(", ", answers) + exposed + services);
        }
        final java.util.List<String> said = new java.util.ArrayList<>();
        if (!silent.isEmpty()) {
            said.add(String.join(", ", silent) + " did not answer 'describe'");
            if (!answers.isEmpty()) {
                said.add(String.join(", ", answers) + " did");
            }
        }
        said.addAll(refused);
        return Probe.degraded(
                name,
                String.join("; ", said) + exposed + services,
                "run the adapter by hand to see why");
    }

    /**
     * Says a transport's services as its describe names them: service, contract, version,
     * functions.
     */
    private static String services(final TransportDescription read) {
        final org.fuin.porelo.wire.adapter.AdapterDescription description = read.description();
        if (description == null) {
            return "no service";
        }
        return description.services().stream()
                .map(
                        service ->
                                service.name()
                                        + " "
                                        + service.contract()
                                        + " "
                                        + service.version()
                                        + "."
                                        + service.minor()
                                        + " ("
                                        + String.join(", ", service.functions())
                                        + ")")
                .collect(java.util.stream.Collectors.joining(", "));
    }

    /**
     * Reports whether this machine can carry its projects' messages: the transport each project's
     * conversation names is installed and answers {@code describe}, and a server it runs on this
     * machine, where its setup said the conversation reaches loopback alone, answers there.
     *
     * <p>Beside {@code transports}, which asks every installed adapter: this asks what the projects
     * need. A machine whose projects name no transport needs none, which is fine. A server
     * elsewhere is not asked, so this line never reaches beyond the machine.
     *
     * @param context The machine.
     * @param answers Whether something listens at a {@code host:port} a conversation reaches.
     * @return The probe.
     */
    static Probe messages(
            final PoreloContext context, final java.util.function.Predicate<String> answers) {
        final String name = "messages";
        final java.util.List<ProjectSummary> projects;
        try {
            projects = new ProjectInventory(context).projects();
        } catch (final RuntimeException ex) {
            return Probe.unknown(
                    name, "the projects cannot be listed: " + ex.getMessage(), "porelo projects");
        }
        final TransportDirectory directory = TransportDirectory.of(context.paths().messaging());
        final java.util.Map<String, Boolean> describes = new java.util.HashMap<>();
        final java.util.List<String> carried = new java.util.ArrayList<>();
        final java.util.List<String> problems = new java.util.ArrayList<>();
        final java.util.List<String> unread = new java.util.ArrayList<>();
        String action = null;
        java.util.Set<String> running;
        try {
            running = runningProjects(context);
        } catch (final RuntimeException ex) {
            // Unsure what runs, nothing is taken for orphaned: each project is still asked about.
            running = null;
        }
        for (final ProjectSummary summary : projects) {
            // What nothing owns any more has its own line under projects.
            if (running != null && Prune.orphaned(summary, running)) {
                continue;
            }
            // A file that does not read is named under projects; here only while a task of it runs.
            if (running != null
                    && summary.fileError() != null
                    && !running.contains(summary.name())) {
                continue;
            }
            final String file = summary.file();
            if (file == null) {
                continue;
            }
            final org.fuin.porelo.core.project.Project project;
            try {
                project = context.projectReader().read(java.nio.file.Path.of(file));
            } catch (final RuntimeException ex) {
                unread.add(summary.name());
                continue;
            }
            final java.util.List<String> schemes = TaskChats.schemes(context, project);
            if (schemes.isEmpty()) {
                continue;
            }
            final String scheme = schemes.getFirst();
            final java.nio.file.Path adapter = directory.find(scheme);
            if (adapter == null) {
                problems.add(project.name() + " names " + scheme + ", which is not installed here");
                action = action != null ? action : "install the transport " + scheme;
                continue;
            }
            if (!describes.computeIfAbsent(
                    scheme,
                    any ->
                            TransportDescription.of(context.runner(), adapter, context.limits())
                                    != TransportDescription.UNKNOWN)) {
                problems.add(project.name() + "'s " + scheme + " did not answer 'describe'");
                action =
                        action != null ? action : "run " + adapter + " describe by hand to see why";
                continue;
            }
            final java.util.List<String> reaches =
                    Conversations.rows(context, project).stream()
                            .map(row -> row.get("reaches"))
                            .filter(java.util.List.class::isInstance)
                            .flatMap(listed -> ((java.util.List<?>) listed).stream())
                            .map(String::valueOf)
                            .distinct()
                            .toList();
            // This machine alone is a server of this account's own; one elsewhere is not asked. A
            // socket is not probed here: the transport names a missing one itself.
            final java.util.List<String> silent =
                    !reaches.isEmpty()
                                    && reaches.stream().allMatch(TaskConversations::onThisMachine)
                            ? reaches.stream()
                                    .filter(TaskConversations::loopback)
                                    .filter(reach -> !answers.test(reach))
                                    .toList()
                            : java.util.List.of();
            if (!silent.isEmpty()) {
                problems.add(
                        project.name()
                                + "'s "
                                + scheme
                                + " server on this machine does not answer at "
                                + String.join(", ", silent));
                action =
                        action != null
                                ? action
                                : "start a task of "
                                        + project.name()
                                        + " ('porelo task start --project "
                                        + project.name()
                                        + "'): its start sets the conversation up, which starts"
                                        + " the server";
                continue;
            }
            carried.add(project.name() + " by " + scheme);
        }
        final String cannotTell =
                "cannot tell for " + String.join(", ", unread) + ": its file does not read";
        if (action != null) {
            if (!unread.isEmpty()) {
                problems.add(cannotTell);
            }
            return Probe.degraded(name, String.join("; ", problems), action);
        }
        if (!unread.isEmpty()) {
            return Probe.unknown(name, cannotTell, "porelo projects");
        }
        if (carried.isEmpty()) {
            return Probe.ok(name, "no project names a transport, so this machine needs none");
        }
        return Probe.ok(name, String.join(", ", carried));
    }

    /**
     * Says whether something accepts a connection at a {@code host:port} on this machine, within a
     * second.
     *
     * @param reach Where, as a transport's {@code reaches} names it.
     * @return Whether it answered.
     */
    static boolean answersAt(final String reach) {
        final int colon = reach.lastIndexOf(':');
        final String host = TaskConversations.loopbackHost(reach);
        if (colon < 0 || host == null) {
            return false;
        }
        try (java.net.Socket socket = new java.net.Socket()) {
            socket.connect(
                    new java.net.InetSocketAddress(
                            "localhost".equals(host) ? "127.0.0.1" : host,
                            Integer.parseInt(reach.substring(colon + 1))),
                    1000);
            return true;
        } catch (final java.io.IOException | RuntimeException ex) {
            return false;
        }
    }

    /**
     * Whether a transport's {@code describe} says it keeps a conversation - only such a transport
     * is handed secrets - and does not say it takes them on its input.
     */
    private static boolean exposesSecrets(final String described) {
        try {
            return org.fuin.porelo.contracts.base.Json.parse(described)
                            instanceof java.util.Map<?, ?> said
                    && said.get("lifecycle") instanceof java.util.List<?> verbs
                    && !verbs.isEmpty()
                    && !TransportInput.ON_INPUT.equals(said.get("secrets"));
        } catch (final RuntimeException ex) {
            return false;
        }
    }

    /**
     * Reports whether a message filter is installed.
     *
     * <p>Its own line rather than a footnote to {@code transports}, because the two failures are
     * not the same: with no transport a message reaches no peer, and with no filter <strong>nothing
     * is sent at all</strong> - that is what fail closed means here. A machine with every transport
     * in the world and no filter is silent, and an operator reading a list of green lines should
     * not have to work that out.
     *
     * @return The probe.
     */
    private Probe messageFilter() {
        final String name = "message filter";
        final java.nio.file.Path filter;
        try {
            filter = FilterDirectory.of(context.paths().messaging()).executable();
        } catch (final org.fuin.porelo.app.mailbox.FilterDirectory.Missing ex) {
            return Probe.degraded(
                    name,
                    ex.getMessage() + ", so nothing a task writes ever leaves this machine",
                    "install exactly one adapter that offers the service filter");
        } catch (final java.io.UncheckedIOException ex) {
            return Probe.degraded(
                    name,
                    "the adapter directories cannot be listed ("
                            + org.fuin.porelo.app.identity.AnswerText.printable(
                                    String.valueOf(ex.getMessage()))
                            + "), so nothing a task writes ever leaves this machine",
                    "make the adapters directory listable by this account");
        }
        return Probe.ok(name, filter.toString());
    }

    /**
     * Reports the projects on this machine and how many repositories each has.
     *
     * <p><strong>The count is the point.</strong> A project is a unit of work over one or more
     * repositories, and every report that named a project without saying how many it has would read
     * as though a project were one - which is exactly the assumption this machine no longer makes.
     * A project whose file cannot be read says so rather than being counted as one.
     *
     * @return The probe.
     */
    Probe projects() {
        final String name = "projects";
        final java.util.List<ProjectSummary> projects;
        try {
            projects = new ProjectInventory(context).projects();
        } catch (final RuntimeException ex) {
            return Probe.degraded(name, "cannot be listed: " + ex.getMessage(), "porelo projects");
        }
        // What nothing owns any more is not listed here as a project with an unreadable file: it
        // has its own line.
        final java.util.Set<String> running = runningProjects(context);
        final java.util.List<ProjectSummary> owned =
                projects.stream().filter(project -> !Prune.orphaned(project, running)).toList();
        if (owned.isEmpty()) {
            return Probe.ok(name, "none yet - one appears the first time you follow one");
        }
        final java.util.List<String> said = new java.util.ArrayList<>();
        String unreadable = null;
        for (final ProjectSummary project : owned) {
            if (project.fileError() != null) {
                said.add(
                        project.name()
                                + " does not read: "
                                + String.join("; ", project.fileError().strip().split("\\R+")));
                unreadable = unreadable != null ? unreadable : project.file();
                continue;
            }
            if (DefaultProject.is(project.name()) && project.repositories().isEmpty()) {
                said.add(project.name() + " (no repository yet)");
                continue;
            }
            said.add(project.name() + " " + repositories(project));
        }
        return unreadable == null
                ? Probe.ok(name, String.join(", ", said))
                : Probe.degraded(name, String.join(", ", said), "correct " + unreadable);
    }

    /** The projects a task runs for: one of them is not orphaned, whatever its file says. */
    private static java.util.Set<String> runningProjects(final PoreloContext context) {
        final java.util.Set<String> running = new java.util.HashSet<>();
        new TaskInventory(context)
                .tasks().stream()
                        .filter(TaskInventory.Task::running)
                        .map(TaskInventory.Task::project)
                        .filter(java.util.Objects::nonNull)
                        .forEach(running::add);
        return running;
    }

    /** What a project holds, as this probe says it. */
    static String repositories(final ProjectSummary project) {
        if (project.carried()) {
            return "(on this host, not started here yet)";
        }
        // Not "1". An unreadable file is not a project with one repository, and saying so would
        // be the very thing this line exists to stop.
        return project.repositories().isEmpty()
                ? "(file unreadable)"
                : project.repositories().size()
                        + " repositor"
                        + (project.repositories().size() == 1 ? "y" : "ies");
    }

    /**
     * Reports what anyone but this account can read of what Porelo left behind.
     *
     * <p>Asked of this command alone, as a walk of every mirror is no question for a daemon or a
     * setup to ask each time. It degrades and does not make the machine not ready: one that ran
     * under an older Porelo can still run tasks. The command's exit says it all the same.
     *
     * @param looseFiles Where to look.
     * @return The probe.
     */
    static Probe privateFiles(final LooseFiles looseFiles) {
        final String name = PRIVATE_FILES;
        final java.util.List<java.nio.file.Path> loose;
        try {
            loose = looseFiles.found();
        } catch (final java.io.IOException ex) {
            return Probe.unknown(
                    name, "cannot be looked through: " + ex.getMessage(), "porelo doctor again");
        }
        if (loose.isEmpty()) {
            return Probe.ok(name, "this account's alone");
        }
        return Probe.degraded(
                name,
                loose.size()
                        + " readable by others, or making new files so, at or below: "
                        + String.join(
                                ", ",
                                LooseFiles.topmost(loose).stream()
                                        .map(java.nio.file.Path::toString)
                                        .toList()),
                "porelo tighten");
    }

    /**
     * Probes the hold store: each task whose hold journal cannot be read, by name, since its row is
     * listed without a count while it stays so.
     *
     * @param root The hold store, one directory per task.
     * @return DEGRADED naming those tasks; OK when every journal reads.
     */
    static Probe holds(final java.nio.file.Path root) {
        final String name = "holds";
        final org.fuin.porelo.gate.review.ReviewHolds.Undecided found;
        try {
            found = new org.fuin.porelo.gate.review.HoldJournal(root).everyUndecided();
        } catch (final java.io.UncheckedIOException ex) {
            return Probe.degraded(
                    name,
                    "the hold store cannot be listed: "
                            + TerminalText.line(String.valueOf(ex.getMessage())),
                    "ls -ld " + root);
        }
        final java.util.List<String> unreadable = found.unreadable();
        if (!unreadable.isEmpty()) {
            return Probe.degraded(
                    name,
                    "the hold journal of "
                            + unreadable.stream()
                                    .map(TerminalText::line)
                                    .collect(java.util.stream.Collectors.joining(", "))
                            + " cannot be read; such a task is listed without its held count",
                    "look at "
                            + unreadable.stream()
                                    .map(entry -> TerminalText.line(root.resolve(entry).toString()))
                                    .collect(java.util.stream.Collectors.joining(" ")));
        }
        final int held = found.items().size();
        return Probe.ok(name, held == 0 ? "nothing held" : held + " held");
    }

    static Probe forges(final java.util.List<ForgeAdapters.Described> adapters) {
        final var reviews =
                adapters.stream()
                        .filter(
                                each ->
                                        each.description() != null
                                                && java.util.Objects.requireNonNull(
                                                                each.description())
                                                        .service("review")
                                                        .isPresent())
                        .toList();
        final var refused = adapters.stream().filter(each -> each.refused() != null).toList();
        if (!refused.isEmpty()) {
            return Probe.degraded(
                    "forges",
                    refused.stream()
                            .map(each -> each.name() + ": " + each.refused())
                            .collect(java.util.stream.Collectors.joining(", ")),
                    "porelo forge list");
        }
        return Probe.ok(
                "forges",
                reviews.isEmpty()
                        ? "no installed adapter describes a review service"
                        : reviews.stream()
                                .map(ForgeAdapters.Described::name)
                                .collect(java.util.stream.Collectors.joining(", ")));
    }

    /**
     * Names each path under the transport records whose layout Porelo does not recognize, such as
     * an older layout's file for a whole project, with the command that removes it. While one is
     * there every task start is refused, so the machine is not ready. Nothing is read through,
     * moved or removed.
     *
     * @param paths The account's paths.
     * @return The probe, {@code MISSING} while one is there.
     */
    static Probe unrecognizedState(final PoreloPaths paths) {
        final String name = "unrecognized state";
        final List<UnrecognizedState.Finding> found = UnrecognizedState.transport(paths);
        if (found.isEmpty()) {
            return Probe.ok(name, "none: every transport record has the current layout");
        }
        return Probe.missing(
                name,
                found.stream()
                        .map(MachineReadiness::unrecognized)
                        .collect(Collectors.joining("; ")),
                "remove each path named, with its command where one is shown; a task start is"
                        + " refused while any is there");
    }

    /** One path the walk found, with its kind and how to clear it. */
    private static String unrecognized(final UnrecognizedState.Finding finding) {
        final Path path = finding.path();
        if (finding.kind() == UnrecognizedState.Kind.UNREADABLE) {
            return "unreadable "
                    + UnrecognizedState.shown(path)
                    + ": see that this account can read it";
        }
        if (!UnrecognizedState.showsAsItIs(path)) {
            return "unrecognized "
                    + UnrecognizedState.shown(path)
                    + ": its name holds a character that cannot be shown, so remove it by hand";
        }
        return "unrecognized " + path + ": rm -r " + OldAdapterDirectories.quoted(path);
    }

    Probe leftovers() {
        final String name = "leftovers";
        final Prune.Result found;
        try {
            found = new Prune(context).run(false, false);
        } catch (final RuntimeException ex) {
            return Probe.unknown(name, "cannot be looked for: " + ex.getMessage(), "porelo prune");
        }
        if (!found.found()) {
            return Probe.ok(name, "none: everything here belongs to a project or a task");
        }
        final java.util.List<String> projects =
                java.util.stream.Stream.concat(found.removes().stream(), found.keeps().stream())
                        .filter(item -> "PROJECT".equals(item.kind()))
                        .map(Prune.Item::name)
                        .toList();
        return Probe.degraded(
                name,
                (found.removes().size() + found.keeps().size())
                        + " left over from earlier"
                        + (projects.isEmpty()
                                ? ""
                                : ", among them the projects " + String.join(", ", projects))
                        + (found.keeps().isEmpty()
                                ? ""
                                : "; " + found.keeps().size() + " of them hold work"),
                "porelo prune shows them; --yes removes them");
    }

    /**
     * Reports a binary a task needs and the version it answers with.
     *
     * <p>By name, because each of these fails somewhere else entirely: without {@code nft} a
     * container comes up with no ruleset, and without {@code git} the gate has no mirror to serve.
     *
     * @param name What to report it as.
     * @param program The binary.
     * @param consequence What breaks without it, for the line that says so.
     * @return The probe.
     */
    private Probe binary(String name, String program, String consequence) {
        try {
            final CommandResult result =
                    context.runner()
                            .run(org.fuin.porelo.core.process.Command.of(program, "--version"));
            if (!result.successful()) {
                return Probe.missing(
                        name,
                        program
                                + " is installed but did not run: "
                                + result.standardError().strip(),
                        "check the installation of " + program);
            }
            return Probe.ok(
                    name,
                    result.trimmedOutput()
                            .lines()
                            .findFirst()
                            .orElse("unknown")
                            .replace(program + " ", "")
                            .replace("version ", ""));
        } catch (RuntimeException ex) {
            return Probe.missing(name, "not installed, so " + consequence, "install " + program);
        }
    }

    /**
     * Turns the finding of a program that is there into one of the kernel, where this one is older
     * than what the program is to change.
     *
     * @param least The first kernel release that will do, or {@code null} where any will.
     * @param found The program's own finding, kept where it is no good one.
     * @return The finding.
     */
    private static Probe onKernel(
            final @org.jspecify.annotations.Nullable String least, final Probe found) {
        if (least == null || found.state() != Probe.State.OK) {
            return found;
        }
        final String release = System.getProperty("os.version", "");
        final java.util.regex.Matcher running = KERNEL.matcher(release);
        final java.util.regex.Matcher wanted = KERNEL.matcher(least);
        if (!running.lookingAt() || !wanted.lookingAt()) {
            return Probe.unknown(
                    found.name(),
                    "the kernel's release '" + release + "' could not be read as a version",
                    "check with 'uname -r' that it is " + least + " or later");
        }
        final int major =
                Integer.compare(
                        Integer.parseInt(running.group(1)), Integer.parseInt(wanted.group(1)));
        final int minor =
                Integer.compare(
                        Integer.parseInt(running.group(2)), Integer.parseInt(wanted.group(2)));
        if (major > 0 || major == 0 && minor >= 0) {
            return found;
        }
        return Probe.missing(
                found.name(),
                "the kernel "
                        + release
                        + " is older than "
                        + least
                        + ", the first that lets a task's firewall stand on its network interface,"
                        + " so no task starts",
                "start this machine with kernel " + least + " or later");
    }

    /**
     * Reports how podman connects a rootless container, which decides whether a task may start.
     *
     * <p>Only pasta can map the host's loopback into the container. Under anything else, and where
     * podman does not say, every start is refused, so this is missing.
     *
     * @return The probe.
     */
    private Probe rootlessNetwork() {
        final String name = "rootless network";
        final java.util.Optional<org.fuin.porelo.runtime.container.RuntimeHost> host =
                context.host();
        if (host.isEmpty()) {
            // Not asked and not guessed: such a runtime connects no task on this machine, and a
            // task that needs its gate is refused for the role. Unknown, not ok: nothing was seen.
            return Probe.unknown(
                    name,
                    "left out: " + NO_HOST,
                    "nothing to do on this machine; a task that needs its gate is refused for the"
                            + " missing host role");
        }
        final java.util.Optional<String> backend = host.get().rootlessNetwork();
        if (backend.isEmpty()) {
            return Probe.missing(
                    name,
                    org.fuin.porelo.app.task.HostNetwork.UNSAID,
                    org.fuin.porelo.app.task.HostNetwork.ASK);
        }
        if (org.fuin.porelo.runtime.LoopbackMapping.PASTA.equals(backend.get())) {
            return Probe.ok(name, backend.get());
        }
        return Probe.missing(
                name,
                org.fuin.porelo.app.task.HostNetwork.unmapped(backend.get()),
                org.fuin.porelo.app.task.HostNetwork.INSTALL);
    }

    /**
     * Reports whether a passphrase can be cached for the session.
     *
     * @return The probe.
     */
    private static Probe keyring() {
        final String name = "keyring";
        if (org.fuin.porelo.vault.KernelKeyring.available()) {
            return Probe.ok(name, "available");
        }
        // The library missing has a remedy here; a kernel that refuses it, as a container's seccomp
        // profile does, has none on this side, and naming a package to install would mislead.
        final String why = org.fuin.porelo.vault.KernelKeyring.unavailable();
        return Probe.degraded(
                name,
                why + ", so no passphrase can be cached and every vault command asks again",
                why.startsWith("libkeyutils")
                        ? "install keyutils"
                        : "nothing to install: type the passphrase when asked, or run where the"
                                + " kernel offers the keyring");
    }

    /**
     * Reports whether this account has a vault, as a state of its own.
     *
     * <p>A machine just prepared has none, and an interface asked to infer that from an empty
     * credential list cannot tell it from a vault that is shut or holds nothing yet. Degraded
     * rather than missing: a task that needs no credential runs without one.
     *
     * @return The probe.
     */
    private Probe vault() {
        final String name = "vault";
        return context.vault().exists()
                ? Probe.ok(name, "there")
                : Probe.degraded(
                        name,
                        "there is no vault here yet, so no credential can be stored and no device"
                                + " enrolled",
                        "run 'porelo setup' at a terminal (over ssh: 'ssh -t'), which creates it");
    }

    /**
     * Reports whether podman will actually run Porelo's hooks.
     *
     * <p>The hooks are what load the firewall. Without them a container starts with no egress
     * policy at all and looks entirely normal, so this is the one line here that decides the exit
     * code.
     *
     * @return A line describing the state.
     */
    private Probe hookRegistration() {
        final String name = "hooks registered";
        return switch (context.hooks().registration()) {
            case ACTIVE -> Probe.ok(name, "registered");
            case MISSING ->
                    Probe.missing(
                            name, "a task would run with no firewall at all", "run 'porelo setup'");
            case DANGLING ->
                    Probe.missing(
                            name,
                            "the descriptors name hook binaries that are not installed",
                            "run 'porelo setup' again");
            case SHADOWED ->
                    Probe.missing(
                            name,
                            "another containers.conf.d drop-in sorts after Porelo's and points"
                                    + " hooks_dir at "
                                    + context.hooks().effectiveHooksDirectories(),
                            "remove that drop-in or make it sort before Porelo's");
            // What a package upgrade leaves behind. A start renews them first, and is refused where
            // that fails.
            case STALE ->
                    Probe.degraded(
                            name,
                            "the hook files are of another version of Porelo, and the next start of"
                                    + " a task renews them: "
                                    + context.hooks().outdated(),
                            "nothing to do; 'porelo setup' renews them now");
        };
    }

    /**
     * Reports whether sshd will be able to reach the daemon's socket.
     *
     * <p>Without the policy a socket forward over ssh is reset with nothing said, so the cause is
     * asked about here rather than left to be guessed.
     *
     * @return A line describing the state.
     */
    private Probe socketPolicy() {
        final String name = "selinux policy";
        if (!SocketContext.selinuxPresent()) {
            return Probe.ok(name, "not needed - this machine does not run SELinux");
        }
        if (SocketContext.available()) {
            // Loaded is not enough: a module from before an upgrade stays loaded, and the one
            // before 1.1 let no sshd domain connect, so every socket forward was reset while this
            // line said "installed" (2026-10-18). What the loaded one grants is asked instead.
            final java.util.List<String> refused;
            try {
                refused = SocketContext.refused();
            } catch (java.io.IOException ex) {
                return Probe.ok(
                        name, "installed; what it grants could not be asked: " + ex.getMessage());
            }
            if (refused.isEmpty()) {
                return Probe.ok(name, "installed");
            }
            return Probe.missing(
                    name,
                    "the loaded module is older than this package's: " + String.join("; ", refused),
                    context.paths().selinuxInstaller());
        }
        return Probe.missing(
                name,
                "a socket forward with ssh -L to the daemon's socket is reset",
                context.paths().selinuxInstaller());
    }

    /**
     * Reports whether a task is held to Porelo's own sockets on a machine that runs AppArmor.
     *
     * @return A line describing the state.
     */
    private Probe appArmorProfile() {
        final org.fuin.porelo.wire.AppArmorProfile profile =
                org.fuin.porelo.wire.AppArmorProfile.real();
        return appArmor(profile.state(), profile.label());
    }

    /**
     * Says what an AppArmor state means for a task.
     *
     * <p>Only {@code installed} puts a task into its profile. Everywhere else a task runs as it did
     * before, so no answer here makes the machine unready: the line says where the lock that keeps
     * a stand-in from posing as the broker does not hold, and what would make it hold.
     *
     * @param state What {@code AppArmorProfile} found.
     * @param label The process's complete label, or empty where it could not be read.
     * @return The probe.
     */
    static Probe appArmor(
            final org.fuin.porelo.wire.AppArmorProfile.State state, final String label) {
        final String name = "apparmor profile";
        return switch (state) {
            case NOT_NEEDED -> Probe.ok(name, "not needed - this machine does not run AppArmor");
            case MISSING ->
                    Probe.degraded(
                            name,
                            org.fuin.porelo.wire.AppArmorProfile.TASK
                                    + " is not loaded: a task connects to a socket any process of"
                                    + " this account bound",
                            org.fuin.porelo.wire.AppArmorProfile.INSTALL);
            case ABSENT_ON_KERNEL ->
                    Probe.degraded(
                            name,
                            "absent on this kernel - it does not mediate unix sockets, so no"
                                    + " profile holds a task to Porelo's sockets",
                            "nothing to load: a kernel that mediates unix sockets holds it, as"
                                    + " Ubuntu 26.04's does");
            case OUTSIDE ->
                    Probe.degraded(
                            name,
                            "loaded, but this binary is not in plain porelo ("
                                    + (label.isEmpty()
                                            ? "process label could not be read"
                                            : "unconfined".equals(label)
                                                    ? "no profile: unconfined"
                                                    : "process label: " + label)
                                    + "); the lock is not held here; an account install or"
                                    + " developer's build cannot acquire plain porelo by name"
                                    + " under enforced stacking; tasks run without porelo-task",
                            "use the machine-wide package whose binaries wear plain porelo by"
                                    + " path attachment to hold the lock");
            case INSTALLED ->
                    Probe.ok(
                            name,
                            "installed - this process wears plain porelo; the lock holds here"
                                    + "; machine-wide installs attach this label by path");
        };
    }

    /**
     * Returns the directories agents are scanned in, in order.
     *
     * @return Locations.
     */
    java.util.List<java.nio.file.Path> agentLocations() {
        return new AgentDirectory(context.paths().adapterRoots()).locations();
    }

    /**
     * The adapters refused, each once. Every known kind of service is asked, since a describe that
     * reads and is named right can still name a contract or version of one kind Porelo does not
     * speak.
     */
    private java.util.List<String[]> refusedAdapters(
            final org.fuin.porelo.wire.adapter.AdapterDirectory adapters) {
        final java.util.List<org.fuin.porelo.wire.adapter.AdapterDirectory.Found> all =
                adapters.all(context.limits().machines(java.time.Duration.ofSeconds(10)));
        final java.util.List<java.util.List<org.fuin.porelo.wire.adapter.AdapterDirectory.Found>>
                answers = new java.util.ArrayList<>();
        answers.add(all);
        answers.add(
                org.fuin.porelo.wire.adapter.AdapterDirectory.serving(
                        all,
                        org.fuin.porelo.agent.api.AgentDirectory.SERVICE,
                        org.fuin.porelo.agent.api.AgentContracts.KNOWN));
        answers.add(
                org.fuin.porelo.wire.adapter.AdapterDirectory.serving(
                        all,
                        org.fuin.porelo.ecosystem.api.EcosystemContracts.BUILD_TOOL.service(),
                        org.fuin.porelo.ecosystem.api.EcosystemContracts.KNOWN));
        answers.add(
                org.fuin.porelo.wire.adapter.AdapterDirectory.serving(
                        all, TransportDirectory.SERVICE, TransportContracts.KNOWN));
        answers.add(
                org.fuin.porelo.wire.adapter.AdapterDirectory.serving(
                        all,
                        org.fuin.porelo.build.api.ForgeContracts.REVIEW.service(),
                        java.util.List.of(org.fuin.porelo.build.api.ForgeContracts.REVIEW)));
        answers.add(
                org.fuin.porelo.wire.adapter.AdapterDirectory.serving(
                        all,
                        org.fuin.porelo.build.api.ForgeContracts.BUILD.service(),
                        java.util.List.of(org.fuin.porelo.build.api.ForgeContracts.BUILD)));
        final java.util.Map<String, String[]> byAdapter = new java.util.TreeMap<>();
        for (final java.util.List<org.fuin.porelo.wire.adapter.AdapterDirectory.Found> answer :
                answers) {
            for (final org.fuin.porelo.wire.adapter.AdapterDirectory.Found found : answer) {
                if (found.refusal() != null) {
                    byAdapter.putIfAbsent(
                            found.name(),
                            new String[] {
                                "not taken", found.executable().toString(), found.refusal()
                            });
                }
            }
        }
        return new java.util.ArrayList<>(byAdapter.values());
    }

    /**
     * Returns what is installed and not used: each as its kind ({@code not used}, {@code not
     * taken}), the file, and why. The text and the JSON say the same list.
     *
     * @return The notes, possibly none.
     */
    java.util.List<String[]> shadowed() {

        final java.util.List<java.nio.file.Path[]> hidden = new java.util.ArrayList<>();
        final java.nio.file.Path hooks = context.paths().shadowedHookBinaries();
        if (hooks != null) {
            hidden.add(new java.nio.file.Path[] {hooks, context.paths().binaryDirectory()});
        }
        final AdapterDirectory adapters = new AdapterDirectory(context.paths().adapterRoots());
        final java.util.List<String[]> notes = new java.util.ArrayList<>();
        final java.util.List<String[]> refused = new java.util.ArrayList<>();
        try {
            adapters.shadowed()
                    .forEach(
                            (loser, winner) ->
                                    hidden.add(new java.nio.file.Path[] {loser, winner}));
            refused.addAll(refusedAdapters(adapters));
        } catch (java.io.UncheckedIOException ex) {
            // A directory that cannot be listed hides adapters; it is said, and the rest goes on.
            refused.add(
                    new String[] {
                        "not taken",
                        String.valueOf(
                                ex.getMessage() == null
                                        ? "an adapters directory"
                                        : ex.getMessage().replaceFirst("^Cannot list ", "")),
                        "cannot be listed: "
                                + org.fuin.porelo.wire.AdapterWords.shown(
                                        ex.getCause() == null
                                                ? "" + ex.getMessage()
                                                : String.valueOf(ex.getCause().getMessage()))
                    });
        }
        for (final java.nio.file.Path[] pair : hidden) {
            notes.add(new String[] {"not used", pair[0].toString(), "hidden by " + pair[1]});
        }
        notes.addAll(refused);
        for (final String[] left : OldAdapterDirectories.left(context.paths())) {
            notes.add(left);
        }
        return notes;
    }

    /**
     * Reports the container runtime's version, and whether Porelo will run on it.
     *
     * <p>podman 4 is refused: it has no pasta, so the host's loopback cannot be mapped into a
     * container and a task could not reach its git gate. Reported here as well as at task start,
     * because this is the command an operator runs to find out what their machine can do.
     *
     * @return The version, with what is wrong with it when something is.
     */
    private Probe podmanVersion() {
        final String name = "podman";
        final java.util.Optional<org.fuin.porelo.runtime.container.RuntimeHost> host =
                context.host();
        final java.util.Optional<org.fuin.porelo.runtime.StalePause> stale =
                host.flatMap(org.fuin.porelo.runtime.container.RuntimeHost::stalePause);
        if (stale.isPresent()) {
            return Probe.missing(name, stale.get().problem(), stale.get().action());
        }
        final java.util.Optional<String> tooOld = context.facts().unsupported();
        // The version is the runtime's own fact; only whether a process it needs on this machine
        // is gone is the host's, and is left out without it.
        return tooOld.isPresent()
                ? Probe.missing(
                        name,
                        tooOld.get(),
                        "run 'podman version' as this user and fix what it reports; Porelo needs"
                                + " podman 5 or newer")
                : Probe.ok(
                        name,
                        context.facts().version()
                                + (host.isEmpty()
                                        ? "; whether a process it needs is gone was left out: "
                                                + NO_HOST
                                        : ""));
    }

    /**
     * Reports git, which the gate serves its mirror with.
     *
     * @return The probe.
     */
    private Probe git() {
        return binary("git", "git", "the gate has no mirror to serve and no push can be reviewed");
    }

    /**
     * What a task's protection rests on that this machine can be asked without starting a
     * container, each read by the probe of this report's own line.
     */
    public enum Footing {
        /** podman's version and a pause process gone: the {@code podman} line. */
        PODMAN,
        /**
         * The hook registration, which loads a task's firewall: the {@code hooks registered} line.
         */
        HOOKS,
        /** pasta's host loopback option: the {@code pasta} line. */
        PASTA,
        /** How podman connects a rootless container: the {@code rootless network} line. */
        ROOTLESS_NETWORK,
        /** OpenSSH's version: the {@code openssh} line. */
        OPENSSH,
        /**
         * Every program the network block's enforcement requires, to load it and to change it, each
         * by its own line.
         */
        ENFORCEMENT_PROGRAMS,
        /** git, which the gate serves its mirror with: the {@code git} line. */
        GIT,
        /**
         * A security label that confines a standard task's processes; no start needs it, and this
         * report has no line for it.
         */
        SECURITY_LABEL
    }

    /**
     * Reads one footing of a task's protection, by the same probes this report prints, without
     * repairing anything and without starting a container.
     *
     * @param footing What to read.
     * @return Its probes, in this report's order.
     */
    public java.util.List<Probe> read(final Footing footing) {
        return switch (footing) {
            case PODMAN -> java.util.List.of(podmanVersion());
            case HOOKS -> java.util.List.of(hookRegistration());
            case PASTA ->
                    java.util.List.of(
                            pasta(() -> org.fuin.porelo.wire.SystemProgram.find(PastaFloor.NAME)));
            case OPENSSH -> java.util.List.of(openSsh());
            case ENFORCEMENT_PROGRAMS ->
                    requiredOf(org.fuin.porelo.shield.EgressEnforcement.Requirement.Program.class);
            case GIT -> java.util.List.of(git());
            case ROOTLESS_NETWORK -> java.util.List.of(rootlessNetwork());
            case SECURITY_LABEL -> java.util.List.of(securityLabel());
        };
    }

    private Probe securityLabel() {
        final String name = "security label";
        return org.fuin.porelo.app.taskstate.TaskLacks.labelled(context.facts())
                ? Probe.ok(name, "confines a task's processes")
                : Probe.unknown(name, "neither SELinux nor AppArmor confines a task", "none");
    }

    /**
     * Reports whether git has its subtree command.
     *
     * @return Missing where git does not show that it has it.
     */
    private Probe gitSubtree() {
        return GitSubtree.installed(context.runner())
                ? Probe.ok(GitSubtree.NAME, "installed")
                : Probe.missing(
                        GitSubtree.NAME,
                        "git does not answer 'git subtree', so no repository can be kept as a"
                                + " directory of another",
                        GitSubtree.INSTALL);
    }

    /**
     * Reports the OpenSSH version, and whether Porelo will run on it.
     *
     * <p>Below the floor a task start refuses, so this is missing; one that cannot be read refuses
     * nothing, so this is unknown and says so.
     *
     * @return The version, with what is wrong with it when something is.
     */
    private Probe openSsh() {
        final String name = OpenSshFloor.NAME;
        return switch (OpenSshFloor.ask(context.runner())) {
            case OpenSshFloor.Enough enough -> Probe.ok(name, enough.version());
            case OpenSshFloor.TooOld old ->
                    Probe.missing(
                            name,
                            old.refusal(),
                            "install OpenSSH " + OpenSshFloor.MINIMUM + " or newer");
            case OpenSshFloor.Unread unread ->
                    Probe.unknown(name, unread.sentence(), "run 'ssh -V' to see what it says here");
        };
    }

    /**
     * Reports whether pasta lists the host loopback option every task and transport needs.
     *
     * @param program Supplies the checked distribution program path.
     * @return Missing for an absent program or option, unknown for unreadable help.
     */
    Probe pasta(final java.util.function.Supplier<java.nio.file.Path> program) {
        final String name = PastaFloor.NAME;
        return switch (PastaFloor.ask(context.runner(), program)) {
            case PastaFloor.Enough enough -> Probe.ok(name, enough.detail());
            case PastaFloor.TooOld old -> Probe.missing(name, old.refusal(), PastaFloor.INSTALL);
            case PastaFloor.Absent absent ->
                    Probe.missing(name, absent.detail(), PastaFloor.INSTALL);
            case PastaFloor.Unread unread ->
                    Probe.unknown(
                            name, unread.sentence(), "run 'pasta --help' to see what it says here");
        };
    }

    /**
     * Reports the systemd version, and whether Porelo will run on it.
     *
     * <p>Below the floor every scope a task starts fails, so this is missing; one that cannot be
     * read refuses nothing, so this is unknown and says so.
     *
     * @return The version, with what is wrong with it when something is.
     */
    private Probe systemd() {
        final String name = SystemdFloor.NAME;
        return switch (SystemdFloor.ask(context.runner())) {
            case SystemdFloor.Enough enough -> Probe.ok(name, Integer.toString(enough.version()));
            case SystemdFloor.TooOld old ->
                    Probe.missing(
                            name,
                            old.refusal(),
                            "install systemd " + SystemdFloor.MINIMUM + " or newer");
            case SystemdFloor.Unread unread ->
                    Probe.unknown(
                            name,
                            unread.sentence(),
                            "run 'systemd-run --version' to see what it says here");
        };
    }

    /**
     * Returns what this machine has of everything a task depends on.
     *
     * <p>The doctor, setup and the exit code all go through this, so a machine cannot be reported
     * ready by one and unready by another - which is the drift that makes a diagnostic worth less
     * than no diagnostic.
     *
     * @param context The machine to probe.
     * @return The probes, in the order they are reported.
     */
    public static java.util.List<Probe> probesFor(PoreloContext context) {
        return new MachineReadiness(context).assess().probes();
    }

    /**
     * Says whether this machine can run a task.
     *
     * <p>Anything missing means a task will fail, or run without something it needs and say nothing
     * - hooks that never load a firewall being the worst of them. Degraded and unknown leave a
     * machine ready: it does run tasks, and the report says how well.
     *
     * <p>One rule, used by the exit code. Two summaries of one machine that can disagree are worse
     * than one, because whichever a person saw last is the one they act on.
     *
     * @param probes What was found.
     * @return Whether work can start here.
     */
    public static boolean ready(java.util.List<Probe> probes) {
        return probes.stream().noneMatch(probe -> probe.state() == Probe.State.MISSING);
    }

    /**
     * Reports whether the daemon runs, and whether it is this command's version.
     *
     * <p>An update replaces the binaries and starts nothing, so a daemon that missed its own
     * restart went on as the old version with nothing saying so. Not running is not a failure:
     * nothing on the command line needs it.
     *
     * @param socket Where the daemon listens.
     * @param own This command's version.
     * @param versionOf Asks the daemon at a socket for its version; throws when it cannot.
     * @return The probe.
     */
    static Probe daemon(
            java.nio.file.Path socket,
            String own,
            java.util.function.Function<java.nio.file.Path, String> versionOf) {
        final String name = "daemon";
        if (!java.nio.file.Files.exists(socket)) {
            return Probe.degraded(
                    name,
                    "not running - nothing on the command line needs it; an interface does",
                    "systemctl --user start porelod");
        }
        final String running;
        try {
            running = versionOf.apply(socket);
        } catch (RuntimeException ex) {
            return Probe.unknown(
                    name,
                    "does not answer at " + socket + ": " + ex.getMessage(),
                    "systemctl --user restart porelod");
        }
        if (!running.equals(own)) {
            return Probe.degraded(
                    name,
                    "runs "
                            + running
                            + ", this command is "
                            + own
                            + " - an update was installed and the daemon was not restarted on it",
                    "systemctl --user daemon-reload && systemctl --user restart porelod");
        }
        return Probe.ok(name, "running, " + running);
    }

    /**
     * Asks the daemon at a socket for its version, within a few seconds.
     *
     * @param socket Where it listens.
     * @return Its version.
     */
    static String versionAt(java.nio.file.Path socket) {
        return asked(
                socket,
                java.time.Duration.ofSeconds(5),
                (daemon, limits) ->
                        daemon.info(
                                        new org.fuin.porelo.contracts.daemon.taskcontrol
                                                .InfoRequest(),
                                        limits)
                                .version());
    }

    /**
     * One call of the daemon.
     *
     * @param <T> What it answers.
     */
    @FunctionalInterface
    private interface DaemonCall<T> {
        T ask(
                org.fuin.porelo.contracts.daemon.taskcontrol.TaskControlClient daemon,
                org.fuin.porelo.contracts.http.Limits limits)
                throws org.fuin.porelo.contracts.http.CallFailedException;
    }

    /** Asks the daemon once; the message of what it throws says in a few words why not. */
    private static <T> T asked(
            final java.nio.file.Path socket,
            final java.time.Duration within,
            final DaemonCall<T> call) {
        // The connect bounded too: a daemon whose backlog is full holds it until somebody accepts.
        try (org.fuin.porelo.contracts.http.HttpClient http =
                SocketClients.of(
                        new org.fuin.porelo.contracts.http.HttpClient.Settings(
                                socket, java.time.Duration.ofSeconds(5), null))) {
            return call.ask(
                    new org.fuin.porelo.contracts.daemon.taskcontrol.TaskControlClient(http),
                    org.fuin.porelo.contracts.http.Limits.within(within));
        } catch (final org.fuin.porelo.contracts.http.CallFailedException ex) {
            throw new IllegalStateException(
                    switch (ex.why()) {
                        case ANSWER_DEADLINE, WHOLE_DEADLINE ->
                                "no answer within " + within.toSeconds() + " seconds";
                        default -> String.valueOf(ex.getMessage());
                    },
                    ex);
        } catch (final org.fuin.porelo.contracts.daemon.common.Failed ex) {
            throw new IllegalStateException(ex.message(), ex);
        } catch (final org.fuin.porelo.contracts.http.ContractException ex) {
            // MethodNotFound too: an error like any other, never read as an answer.
            throw new IllegalStateException(ErrorSaid.of(ex), ex);
        }
    }

    /**
     * How long doctor waits for the daemon's answer of what it offers: its probes' 10 s and some.
     */
    static final java.time.Duration DESCRIBE_WAIT = java.time.Duration.ofSeconds(15);

    /**
     * Asks the daemon at a socket what it offers and protects a task with.
     *
     * @param socket Where it listens.
     * @return Its {@code functions} and {@code protections}, each as it answered them.
     * @throws IllegalStateException When no daemon answers there, or it answers no such lists; the
     *     message says why in a few words.
     */
    static Described describedAt(final java.nio.file.Path socket) {
        if (!java.nio.file.Files.exists(socket)) {
            throw new IllegalStateException("not running");
        }
        return asked(
                socket,
                DESCRIBE_WAIT,
                (daemon, limits) -> {
                    final org.fuin.porelo.contracts.daemon.taskcontrol.DescribeAnswer answer =
                            daemon.describe(
                                    new org.fuin.porelo.contracts.daemon.taskcontrol
                                            .DescribeRequest(),
                                    limits);
                    return new Described(answer.functions(), answer.protections());
                });
    }

    /**
     * What the daemon said it offers and protects a task with.
     *
     * @param functions The functions it offers.
     * @param protections The protections it keeps for a task here now.
     */
    record Described(java.util.List<String> functions, java.util.List<String> protections) {
        /** Keeps the answer immutable. */
        Described {
            functions = java.util.List.copyOf(functions);
            protections = java.util.List.copyOf(protections);
        }
    }

    /**
     * Every external thing a task depends on, in the order an operator would work through them.
     *
     * <p>Package-private so the list itself can be checked - that each failure carries an action,
     * and that nothing was dropped - without reading the printed page.
     *
     * @return The probes.
     */
    java.util.List<Probe> probes() {
        return machine();
    }

    /** Joins the findings in the established JSON order, before the private file checks. */
    static java.util.List<Probe> reported(final java.util.List<Probe> quick, final Probe proof) {
        final java.util.List<Probe> all = new java.util.ArrayList<>(quick);
        final Probe privateFiles =
                quick.stream()
                        .filter(probe -> PRIVATE_FILES.equals(probe.name()))
                        .findFirst()
                        .orElseThrow();
        all.add(all.indexOf(privateFiles), proof);
        return java.util.List.copyOf(all);
    }

    /**
     * Reads the findings that do not start a throwaway task, handing each on when it is known.
     *
     * <p>The container runtime is asked each question once: what it answered is remembered for this
     * call alone. Its containers and images are listed before {@code listed} runs, so no check
     * lists while a throwaway task comes or goes.
     *
     * @param finished Receives each completed probe before the next check starts.
     * @param listed Runs once nothing is listed any more, after the container runtime's own
     *     finding.
     */
    void quick(final java.util.function.Consumer<Probe> finished, final Runnable listed) {
        final MachineReadiness once = askingOnce();
        finished.accept(once.podmanVersion());
        once.list();
        // A memory of its own, so that all it is told was asked under the lock a prune takes: an
        // older listing can lack a task just started, whose state then reads as left over.
        final Probe leftovers = askingOnce().leftovers();
        listed.run();
        once.beside(finished, leftovers);
    }

    private MachineReadiness askingOnce() {
        return new MachineReadiness(
                context.withRuntimes(new org.fuin.porelo.runtime.AskedOnce(context.runtimes())));
    }

    /** Asks for what more than one check lists, whose answers are then remembered. */
    private void list() {
        try {
            context.containers().poreloTasks();
            context.images().ifPresent(org.fuin.porelo.runtime.container.TaskImages::list);
        } catch (final RuntimeException ex) {
            // Asked again by the check that needs it, which says why it has no answer.
        }
    }

    private void beside(final java.util.function.Consumer<Probe> finished, final Probe leftovers) {
        machine(finished, () -> leftovers);
        finished.accept(privateFiles(new LooseFiles(context.paths().xdg())));
        finished.accept(
                forges(
                        ForgeAdapters.of(context)
                                .described(
                                        context.limits()
                                                .machines(ForgeListCommand.DESCRIBE_WAIT))));
        finished.accept(holds(context.paths().gate().reviewHolds()));
        within(
                        () -> java.util.List.of(UsageLimitsProbe.of(context)),
                        java.time.Duration.ofSeconds(10))
                .forEach(finished);
        keepassxc().forEach(finished);
    }

    /** Shows whether a task's block holds with what is here. */
    Probe proof() {
        final NetworkBlockProof proof = new NetworkBlockProof(context);
        final Probe standard = proof.probe();
        return standard.state() == Probe.State.OK
                        && org.fuin.porelo.app.task.RuntimeCheck.here().fault().isEmpty()
                ? underGvisorToo(
                        standard, proof.probe(org.fuin.porelo.core.project.TaskRuntime.GVISOR))
                : standard;
    }

    /** One line of two proofs: the one that did not hold, else both. */
    static Probe underGvisorToo(final Probe standard, final Probe gvisor) {
        return gvisor.state() == Probe.State.OK
                ? Probe.ok(standard.name(), standard.detail() + ", and under gVisor")
                : new Probe(
                        gvisor.name(),
                        gvisor.state(),
                        "under gVisor: " + gvisor.detail(),
                        gvisor.action());
    }

    private java.util.List<Probe> keepassxc() {
        return within(
                () ->
                        KeePassXcNeeds.read(context).stream()
                                .map(KeePassXcNeeds.Need::probe)
                                .toList(),
                java.time.Duration.ofSeconds(10));
    }

    /**
     * Asks on a thread of its own, for a while only: an agent can hold a question for ever.
     *
     * @param question What to ask.
     * @param limit How long it may take.
     * @return Its answer, or a line that says none came.
     */
    static java.util.List<Probe> within(
            final java.util.concurrent.Callable<java.util.List<Probe>> question,
            final java.time.Duration limit) {
        final java.util.concurrent.ExecutorService asking =
                java.util.concurrent.Executors.newSingleThreadExecutor(
                        task -> {
                            final Thread thread = new Thread(task, "porelo-doctor-keepassxc");
                            thread.setDaemon(true);
                            return thread;
                        });
        try {
            return asking.submit(question)
                    .get(limit.toMillis(), java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (java.util.concurrent.TimeoutException
                | java.util.concurrent.ExecutionException ex) {
            return java.util.List.of(
                    Probe.unknown(
                            "keepassxc",
                            "KeePassXC or the agent did not answer within 10 seconds",
                            "see that your ssh-agent is not waiting for you"));
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return java.util.List.of();
        } finally {
            asking.shutdownNow();
        }
    }

    private java.util.List<Probe> machine() {
        final java.util.List<Probe> all = new java.util.ArrayList<>();
        machine(all::add);
        return java.util.List.copyOf(all);
    }

    /**
     * Names each stored destination and provider that is refused because its address holds user
     * information: the name, the file and what to do, never the address.
     *
     * <p>A packaged one whose name another file is in force for is left out: declaring one's own is
     * what to do about it.
     *
     * @param context The machine.
     * @return The probe, or {@code null} when there is none.
     */
    static @org.jspecify.annotations.Nullable Probe refusedAddresses(final PoreloContext context) {
        final var destinations =
                org.fuin.porelo.app.base.Destination.found(context.paths().xdg().data());
        final var providers = context.declaredProviders();
        final List<String> found = new java.util.ArrayList<>();
        final List<String> actions = new java.util.ArrayList<>();
        refusedAddresses(
                "destination",
                destinations.refused(),
                destinations.inForce().keySet(),
                found,
                actions);
        refusedAddresses(
                "provider", providers.refused(), providers.providers().keySet(), found, actions);
        return found.isEmpty()
                ? null
                : Probe.degraded(
                        "stored addresses",
                        "refused, since the address holds a user name or password: "
                                + String.join("; ", found),
                        actions.stream().distinct().collect(Collectors.joining("; ")));
    }

    private static void refusedAddresses(
            final String kind,
            final List<org.fuin.porelo.agent.api.RefusedDeclaration> refused,
            final java.util.Set<String> inForce,
            final List<String> found,
            final List<String> actions) {
        for (final var each : refused) {
            if (each.packaged() && inForce.contains(each.name())) {
                continue;
            }
            found.add(
                    kind
                            + " '"
                            + TerminalText.line(each.name())
                            + "' in "
                            + TerminalText.line(each.file().toString()));
            actions.add(
                    each.packaged()
                            ? "for a file a package installed, declare one of the same name in your"
                                    + " own directory, or remove the package"
                            : "remove the user name and password from 'upstream' in that file, and"
                                    + " change the password at the service, since it was kept"
                                    + " unencrypted");
        }
    }

    /**
     * Says that finished messages wait in the mailboxes for the Vault-Passphrase.
     *
     * <p>Only while the vault is shut and a message waits; nothing is opened or asked.
     *
     * @param context The machine.
     * @return The probe, an unknown one when the mailboxes cannot be counted, or {@code null} when
     *     nothing waits for the vault.
     */
    static @org.jspecify.annotations.Nullable Probe messagesWaiting(final PoreloContext context) {
        if (Conversations.vaultWait(context).isEmpty()) {
            return null;
        }
        final java.nio.file.Path root = context.paths().messaging().mailboxes();
        int count = 0;
        if (java.nio.file.Files.isDirectory(root)) {
            try (java.util.stream.Stream<java.nio.file.Path> boxes =
                    java.nio.file.Files.list(root)) {
                for (final java.nio.file.Path box :
                        boxes.filter(java.nio.file.Files::isDirectory).toList()) {
                    count += MessageIntake.waiting(new Mailbox(box));
                }
            } catch (final java.io.IOException | RuntimeException ex) {
                return Probe.unknown(
                        "messages waiting",
                        "cannot be counted: " + ex.getClass().getSimpleName(),
                        "see that the mailboxes under " + root + " can be read");
            }
        }
        return count == 0
                ? null
                : Probe.degraded(
                        "messages waiting",
                        count + " message(s) wait for the Vault-Passphrase",
                        "run 'porelo vault unlock', which sends them");
    }

    /**
     * Reports every requirement of the enforcement of one kind, for either need, in its order.
     *
     * @param kind What kind of requirement.
     * @return The probes, none where the enforcement requires none of that kind.
     */
    private java.util.List<Probe> requiredOf(
            final Class<? extends org.fuin.porelo.shield.EgressEnforcement.Requirement> kind) {
        final java.util.List<Probe> all = new java.util.ArrayList<>();
        for (final org.fuin.porelo.shield.EgressEnforcement.Requirement.Need need :
                org.fuin.porelo.shield.EgressEnforcement.Requirement.Need.values()) {
            required(need, kind, all::add);
        }
        return java.util.List.copyOf(all);
    }

    /**
     * Reports what the enforcement of a task's network block requires at one need, as it names it:
     * this check knows no program of it.
     *
     * @param need For the block to load, or to change a running one.
     * @param finished Receives each probe in the enforcement's order as it completes.
     */
    private void required(
            final org.fuin.porelo.shield.EgressEnforcement.Requirement.Need need,
            final java.util.function.Consumer<Probe> finished) {
        required(need, org.fuin.porelo.shield.EgressEnforcement.Requirement.class, finished);
    }

    private void required(
            final org.fuin.porelo.shield.EgressEnforcement.Requirement.Need need,
            final Class<? extends org.fuin.porelo.shield.EgressEnforcement.Requirement> kind,
            final java.util.function.Consumer<Probe> finished) {
        context.enforcement().requirements().stream()
                .filter(requirement -> requirement.need() == need && kind.isInstance(requirement))
                .map(
                        requirement ->
                                switch (requirement) {
                                    case org.fuin.porelo.shield.EgressEnforcement.Requirement
                                                            .Program
                                                    program ->
                                            onKernel(
                                                    program.kernel(),
                                                    binary(
                                                            program.name(),
                                                            program.program(),
                                                            program.consequence()));
                                })
                .forEach(finished);
    }

    private void machine(final java.util.function.Consumer<Probe> finished) {
        finished.accept(podmanVersion());
        machine(finished, this::leftovers);
    }

    /** Reads the machine's findings after the container runtime's own. */
    private void machine(
            final java.util.function.Consumer<Probe> finished,
            final java.util.function.Supplier<Probe> leftovers) {
        finished.accept(ImageStorage.of(context).probe());
        finished.accept(hookRegistration());
        finished.accept(rootlessNetwork());
        finished.accept(pasta(() -> org.fuin.porelo.wire.SystemProgram.find(PastaFloor.NAME)));
        required(org.fuin.porelo.shield.EgressEnforcement.Requirement.Need.BLOCK, finished);
        finished.accept(git());
        finished.accept(gitSubtree());
        finished.accept(openSsh());
        finished.accept(systemd());
        finished.accept(transports());
        finished.accept(messages(context, MachineReadiness::answersAt));
        finished.accept(messageFilter());
        finished.accept(projects());
        finished.accept(leftovers.get());
        finished.accept(unrecognizedState(context.paths()));
        required(org.fuin.porelo.shield.EgressEnforcement.Requirement.Need.CHANGE, finished);
        finished.accept(keyring());
        finished.accept(vault());
        final Probe waiting = messagesWaiting(context);
        if (waiting != null) {
            finished.accept(waiting);
        }
        final Probe refused = refusedAddresses(context);
        if (refused != null) {
            finished.accept(refused);
        }
        finished.accept(socketPolicy());
        finished.accept(appArmorProfile());
        finished.accept(GvisorReadiness.of(context).probe());
        finished.accept(
                daemon(
                        context.paths().daemonSocket(),
                        PoreloVersion.version(),
                        MachineReadiness::versionAt));
    }
}
