package org.fuin.porelo.app.task;

import java.io.PrintWriter;
import java.util.List;
import java.util.concurrent.Callable;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import org.fuin.porelo.app.cli.Suggests;
import org.fuin.porelo.app.cli.TerminalText;
import org.fuin.porelo.app.mailbox.Mailbox;
import org.fuin.porelo.app.messaging.InboxPlants;
import org.fuin.porelo.app.model.AgentEnding;
import org.fuin.porelo.app.model.AgentWaiting;
import org.fuin.porelo.app.model.HandIns;
import org.fuin.porelo.app.model.NoAgent;
import org.fuin.porelo.app.model.TaskBuilds;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.app.model.TaskTarget;
import org.fuin.porelo.app.model.UnhandedWork;
import org.fuin.porelo.app.taskstate.HelperEndings;
import org.fuin.porelo.app.taskstate.HostDirectories;
import org.fuin.porelo.app.taskstate.MemoryEnding;
import org.fuin.porelo.app.taskstate.TaskResult;
import org.fuin.porelo.core.process.HelperScope;
import org.fuin.porelo.core.project.TaskRuntime;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.Spec;

/**
 * Says everything this machine knows about one task.
 *
 * <p><strong>Why it had to exist.</strong> {@link TaskInventory} computes sixteen things about a
 * task and {@code task list} renders five of them, so the CLI showed a third of what the daemon
 * hands an interface. Worse, the one somebody asks for most - whether the workspace holds changes
 * nobody has pushed - was reachable only by trying to destroy the task and reading the refusal. A
 * destructive command used as a query is a missing query.
 *
 * <p><strong>What it cannot always answer.</strong> Uncommitted work is a question for the
 * workspace, and the workspace is inside the container: while it runs, this asks it; once it is
 * stopped, the only source is the note {@code task stop} wrote on the way out. A task stopped by
 * something else - a reboot, a kill - has neither, and this says so rather than reporting
 * "nothing", which would read as "nothing to lose".
 */
@Command(
        name = "status",
        mixinStandardHelpOptions = true,
        description = "Says what a task is doing and what its workspace holds.")
public class TaskStatusCommand implements Callable<Integer>, PoreloFactory.ContextAware, Suggests {

    @Parameters(
            index = "0",
            arity = "0..1",
            paramLabel = "TASK",
            description =
                    "Container name, as shown by 'porelo task list'. Default: the task started from the checkout you stand in.")
    private @org.jspecify.annotations.Nullable String container;

    @picocli.CommandLine.Option(
            names = "--json",
            description =
                    "Prints name, state, running, project, repository, parameters, then task, container, model, modelLabel and"
                            + " modelFrom, then afterRestart where a restart of the host took the"
                            + " task, endedAt and resumedAt, as one JSON object, for a"
                            + " program. A task that is not there is state 'absent', exit 0.")
    private boolean json;

    @Spec private CommandSpec spec;

    private PoreloContext context = PoreloContext.UNSET;

    @Override
    public void setContext(PoreloContext context) {
        this.context = context;
    }

    @Override
    public List<String> candidates() {
        // Every task: this reads and changes nothing, so there is no state a task could be in that
        // makes asking about it the wrong thing to do.
        return TaskCandidates.all(context);
    }

    @Override
    public String candidateLabel() {
        return "tasks";
    }

    @Override
    public Integer call() {
        final TaskTarget.Found found =
                TaskTarget.resolveRead(
                        context,
                        container,
                        java.nio.file.Path.of("."),
                        TaskTarget.console(spec.commandLine().getOut()));
        if (found.container() == null) {
            spec.commandLine().getErr().println("porelo: " + found.refusal());
            if ((Object) this instanceof Suggests suggests) {
                Suggests.offer(spec.commandLine().getErr(), suggests);
            }
            spec.commandLine().getErr().flush();
            return found.code();
        }
        container = found.container();

        final PrintWriter out = spec.commandLine().getOut();
        final PrintWriter err = spec.commandLine().getErr();

        if (!org.fuin.porelo.core.project.ContainerName.isTask(container)) {
            err.println("porelo: '" + container + "' is not a task of this machine");
            Suggests.offer(err, this);
            err.flush();
            return 64;
        }

        final TaskInventory.Task task =
                TaskInventory.derivingOnce(context).tasks().stream()
                        .filter(each -> each.name().equals(container))
                        .findFirst()
                        .orElse(null);
        if (task == null
                && new TaskInventory(context)
                        .unrecognized(java.util.List.of())
                        .contains(container)) {
            err.println("porelo: " + TaskInventory.unrecognizedNote(container));
            err.flush();
            return 69;
        }
        if (json) {
            return json(out, container, task);
        }
        if (task == null) {
            final var usage = new TaskUsage(context).read(container);
            if (!usage.state().equals("absent")) {
                line(out, "task", container);
                line(out, "state", "removed");
                usage(out, usage);
                out.flush();
            }
            err.println("porelo: there is no task called " + container);
            Suggests.offer(err, this);
            err.flush();
            return 69;
        }

        line(out, "task", task.commandName());
        line(out, "shown as", task.readable());
        line(out, "label", task.label());
        line(out, "project", task.project());
        line(out, "container", task.name());
        line(out, "class", task.securityClass());
        line(out, "agent", task.agent());
        line(out, "provider", task.provider());
        line(out, "mode", task.mode());
        if (TaskRuntime.GVISOR.word().equals(task.runtime())) {
            // Of the standard runtime nothing is said: that is what a reader expects.
            line(out, "runtime", task.runtime());
            line(out, "lacks", String.join(", ", task.lacks() == null ? List.of() : task.lacks()));
        }
        out.println();
        line(out, "state", task.state());
        // Beside the state: what it runs unsigned or of a project nothing verified, from its own
        // record; no line for a certified task of a verified project.
        line(out, "mark", task.mark());
        line(out, "activity", TaskListing.activity(task.activity()));
        if (task.agentEnded() != null) {
            // Its own line, and coloured when it is an error: the run is over, and only a person
            // can do anything now.
            final String ended = endedLine(task.agentEnded());
            line(
                    out,
                    "ended",
                    task.agentEnded().finished() && task.agentEnded().unpushed() == 0
                            ? ended
                            : alarm(ended));
        }
        line(out, "waiting", task.waitingFor());
        // Read from the agent's own screen by a rule its package declares: a reading, said as one.
        line(out, "screen", screenLine(task.derived()));
        line(
                out,
                "last said",
                task.derived().lastMessage().isEmpty()
                        ? null
                        : saidLines(task.derived().lastMessage()));
        line(
                out,
                "session",
                task.derived().session().isEmpty()
                        ? null
                        : task.derived().session() + " - the next start continues it");
        // Both: the age is what somebody is asking, and the instant is what they would quote in a
        // report or compare against something else.
        final String age = Age.compact(task.since(), java.time.Instant.now());
        line(
                out,
                "since",
                age.isEmpty()
                        ? task.since()
                        : age
                                + " ago"
                                + (task.since().isBlank() ? "" : "  (" + task.since() + ")"));
        // When the latest request the broker carried to the provider began: a fact beside the
        // activity, never a guess at contact - a login the agent keeps inside the task leaves none.
        line(out, "last call", lastCall(new TaskUsage(context).read(task.name()).lastBegan()));
        line(out, "helpers", String.valueOf(task.helpers()));
        // Its porelo-mcp, as the gate is: running and where, or why not. None for a task whose
        // project allows it no endpoint.
        final String mcp = McpWiring.statusLine(context, task.name());
        final java.util.Set<String> missing = new java.util.HashSet<>();
        final HelperEndings endings =
                new HelperEndings(context.paths().tasks().containerState(task.name()));
        final boolean mcpGone = McpWiring.gone(mcp);
        final HelperEndings.Ended mcpEnded =
                task.helpersEnded().stream()
                        .filter(each -> mcpGone && McpWiring.HELPER.equals(each.helper()))
                        .findFirst()
                        .orElse(null);
        // Each on a line of its own but porelo-mcp, whose own line says it while it is gone.
        task.helpersEnded().stream()
                .filter(each -> !each.equals(mcpEnded))
                .forEach(
                        each ->
                                line(
                                        out,
                                        "helper",
                                        warn(each.name() + " ended: " + each.reason())));
        if (mcpGone && !endings.told(McpWiring.HELPER)) {
            missing.add(McpWiring.HELPER);
        }
        if (task.builds().problem().startsWith(TaskInventory.BUILDS_GONE)
                && !endings.told(TaskBuilds.HELPER)) {
            missing.add(TaskBuilds.HELPER);
        }
        // One question for all of them, and none while they run or where porelod has the answer.
        final java.util.Set<String> ended =
                HelperMemory.ended(context.runner(), task.name(), task.since(), missing);
        line(
                out,
                "mcp",
                mcpEnded != null
                        ? mcp + "; " + mcpEnded.reason()
                        : ended.contains(McpWiring.HELPER)
                                ? mcp + HelperMemory.said(HelperScope.bounds(McpWiring.HELPER))
                                : mcp);
        // Each MCP server outside of Porelo whose tools are no longer the ones it first listed.
        toolChanges(CredentialWiring.mcpJournal(context, task.name()))
                .forEach(line -> line(out, "mcp tools", warn(line)));
        // 'off' is the one clearance value that has to be visible wherever a task is: nobody
        // is asked about what is blocked. It is the other thing on this page worth a colour.
        line(
                out,
                "clearance",
                "off".equals(task.clearance())
                        ? warn("off - nobody is asked, what nobody allowed stays blocked")
                        : task.clearance());
        // Whatever wrote into the inbox is running in the task: a person should know.
        line(out, "inbox", plantedLine(task.name()));
        out.println();
        line(out, "branch", task.branch());
        // Beyond the gate: what an online push arrives as, and where an approval goes by default.
        line(out, "forge", task.forgeBranch());
        line(out, "reviewing", task.waiting() > 0 ? task.waiting() + " waiting at the gate" : null);
        line(out, "workspace", workspace(task));
        line(out, "directory", directoryLine(task.hostDirectory()));
        line(out, "prompt", task.prompt());
        // What it was started with, each with where it came from: the shell that gave a value is
        // gone by the time somebody asks why the branch has that name.
        line(
                out,
                "values",
                task.parameters().isEmpty()
                        ? null
                        : task.parameters().entrySet().stream()
                                .map(
                                        given ->
                                                given.getKey()
                                                        + "="
                                                        + String.join(
                                                                ",", given.getValue().values())
                                                        + " ("
                                                        + given.getValue().origin()
                                                        + ")")
                                .collect(java.util.stream.Collectors.joining(", ")));
        // What was handed to it, from the record: name, size, by whom - so a person returning to a
        // task sees what it was given without going in and looking.
        for (final HandIns.HandedFile file : task.handIns().files()) {
            line(
                    out,
                    "file",
                    "/porelo/files/"
                            + file.name()
                            + "  "
                            + file.bytes()
                            + " bytes, by "
                            + file.by()
                            + ", "
                            + file.at()
                            + (file.from() == null
                                    ? ""
                                    : ", fetched from "
                                            + file.from()
                                            + ", as porelo-mcp reported"));
        }
        // Which forge follows its pushes, what keeps it from doing so, and what each push's build
        // did.
        final TaskBuilds.View builds = task.builds();
        if (!builds.reader().isEmpty()) {
            line(
                    out,
                    "builds",
                    builds.problem().isEmpty()
                            ? builds.reader() + (builds.builds().isEmpty() ? ", no push yet" : "")
                            : warn(
                                    builds.reader()
                                            + " - "
                                            + builds.problem()
                                            + (ended.contains(TaskBuilds.HELPER)
                                                    ? HelperMemory.said(
                                                            HelperScope.bounds(TaskBuilds.HELPER))
                                                    : "")));
        }
        if (!builds.pullRequest().isEmpty()) {
            line(out, "pull req", builds.pullRequest());
        } else if (!builds.pullRequestProblem().isEmpty()) {
            line(out, "pull req", warn(builds.pullRequestProblem()));
        }
        for (final TaskBuilds.Seen seen : builds.builds()) {
            final long failed =
                    seen.jobs().stream().filter(job -> "failure".equals(job.result())).count();
            line(
                    out,
                    "build",
                    seen.commit().substring(0, Math.min(12, seen.commit().length()))
                            + "  "
                            + seen.verdict()
                            + (seen.jobs().isEmpty()
                                    ? ""
                                    : ", "
                                            + seen.jobs().size()
                                            + " jobs"
                                            + (failed == 0 ? "" : ", " + failed + " failed"))
                            + " since "
                            + seen.since()
                            + (seen.detail().isEmpty() ? "" : " - " + seen.detail()));
        }
        for (final String source : SourceLines.status(context, task)) {
            line(out, "source", source);
        }
        for (final String build : SourceLines.builds(context, task)) {
            line(out, "src build", build);
        }
        line(
                out,
                "export",
                org.fuin.porelo.app.export.ExportStatus.ofTask(
                        context, task.project(), task.name()));
        usage(out, new TaskUsage(context).read(container));
        out.flush();
        return 0;
    }

    /**
     * Names the tools that changed at each MCP server while the task ran, from the gateway's
     * journal.
     *
     * @param journal The journal, which need not exist.
     * @return One line for each server with a change.
     */
    static java.util.List<String> toolChanges(final java.nio.file.Path journal) {
        final java.util.List<String> lines = new java.util.ArrayList<>();
        org.fuin.porelo.supervisor.McpJournal.changes(journal)
                .forEach(
                        (server, tools) -> {
                            final java.util.List<String> said = new java.util.ArrayList<>();
                            // The names are the server's own words.
                            tools.forEach(
                                    (tool, change) ->
                                            said.add(TerminalText.line(tool) + " " + change));
                            lines.add(TerminalText.line(server) + ": " + String.join(", ", said));
                        });
        return lines;
    }

    /**
     * Describes what the workspace holds, or why that cannot be said.
     *
     * @param task The task.
     * @return One phrase.
     */
    /**
     * Says how a task's agent ended, as one line.
     *
     * <p>A provider's refusal is named as the provider's, with its status: the person looks there -
     * credits, key, limits - and not at Porelo. Work written and never pushed is said with the one
     * command that saves it.
     *
     * @param ended How it ended.
     * @return The line, without its label.
     */
    static String endedLine(AgentEnding.Ended ended) {
        final StringBuilder line = new StringBuilder();
        if (ended.finished()) {
            line.append("finished at ").append(ended.at());
        } else {
            line.append("with an error at ").append(ended.at()).append(": ");
            if (org.fuin.porelo.agent.api.AgentEnd.PROVIDER.equals(ended.source())) {
                line.append(ended.status() == null ? "" : ended.status() + " from ")
                        .append("the provider");
            } else {
                line.append("the agent");
            }
            if (!ended.error().isBlank()) {
                line.append(" - ").append(TerminalText.line(ended.error()));
            }
        }
        // What the person can do about the bound that was reached; at the machine's own there is
        // none of Porelo's to raise.
        if (MemoryEnding.Bound.TASK.word().equals(ended.endedBy())) {
            line.append("; raise limits.memory in the project to give its next task more");
        } else if (MemoryEnding.Bound.PERSON.word().equals(ended.endedBy())) {
            line.append("; stop another task to leave this one more");
        }
        if (ended.unpushed() > 0) {
            line.append("; ")
                    .append(ended.unpushed())
                    .append(ended.unpushed() == 1 ? " change" : " changes")
                    .append(
                            " never pushed to the gate - 'porelo task remove TASK --rescue' pushes it there");
        }
        return line.toString();
    }

    /**
     * Says which directory of this host is mounted into the task, that there is none, or that it
     * cannot be told, which must never read as none.
     */
    private static String directoryLine(final HostDirectories.Known known) {
        return switch (known) {
            case HostDirectories.Known.Mounted(String path, java.time.Instant accepted) ->
                    TerminalText.line(path)
                            + " of this host, at "
                            + HostDirectories.MOUNT
                            + ", accepted "
                            + accepted;
            case HostDirectories.Known.None none -> "none of this host";
            case HostDirectories.Known.Unknown unknown ->
                    warn("cannot say - what was recorded of it cannot be read");
        };
    }

    private String workspace(TaskInventory.Task task) {
        final UnhandedWork.Held held =
                task.running()
                        ? new TaskControl(context).heldBy(task.name())
                        : UnhandedWork.read(context.paths().tasks().containerState(task.name()));
        if (!held.readable()) {
            // Not "nothing": nothing would read as nothing to lose, and what is true is that nobody
            // could look.
            return warn("cannot be read - the task is stopped and left no record");
        }
        final String phrase = held.phrase();
        if (phrase == null) {
            return "everything is on the gate"
                    + (task.running() ? "" : ", as recorded when it stopped");
        }
        // Coloured because of what it means, not because it is interesting: this is work that
        // exists nowhere else, and removing the task destroys it.
        return alarm(
                phrase
                        + " in the container, never pushed to the gate"
                        + (task.running() ? "" : " - as recorded when it stopped"));
    }

    /**
     * Marks something that can be lost.
     *
     * <p><strong>Through picocli's own {@code Ansi.AUTO}</strong>, which paints only when the
     * output is a terminal and honours {@code NO_COLOR}. Writing the escapes directly would put
     * them in a pipe, a log and a test fixture, where they are noise at best - and this output is
     * read by scripts as well as by people.
     *
     * @param text What to mark.
     * @return The text, painted or not.
     */
    private static String alarm(String text) {
        return picocli.CommandLine.Help.Ansi.AUTO.string("@|bold,red " + text + "|@");
    }

    /**
     * Says which files in the task's inbox Porelo did not deliver, as they are there now, or {@code
     * null} when there are none or the inbox cannot be read.
     */
    private @org.jspecify.annotations.Nullable String plantedLine(final String container) {
        final List<String> planted;
        try {
            planted =
                    InboxPlants.present(
                            new Mailbox(context.paths().messaging().mailbox(container)));
        } catch (final java.io.IOException | RuntimeException ex) {
            return null;
        }
        if (planted.isEmpty()) {
            return null;
        }
        final int shown = Math.min(3, planted.size());
        // The names outside the colour's markup: whatever wrote them chose them, markup included.
        return warn(planted.size() + " not delivered by Porelo, left unread:")
                + " "
                + planted.subList(0, shown).stream()
                        .map(TerminalText::line)
                        .collect(java.util.stream.Collectors.joining(", "))
                + (planted.size() > shown ? ", ..." : "");
    }

    /**
     * Marks something that is not wrong but must not be read as fine.
     *
     * @param text What to mark.
     * @return The text, painted or not.
     */
    private static String warn(String text) {
        return picocli.CommandLine.Help.Ansi.AUTO.string("@|yellow " + text + "|@");
    }

    private static void line(
            PrintWriter out, String name, @org.jspecify.annotations.Nullable String value) {
        // Absent fields are left out rather than printed as "-". This is a page somebody reads
        // rather than a table they scan, and a column of dashes is noise where a short page is the
        // point.
        if (value != null && !value.isBlank()) {
            out.printf("%-10s %s%n", name, value);
        }
    }

    /**
     * What the agent said last, with its own line breaks: each further line stands under the first,
     * so none reads as a field of this page.
     *
     * @param message The message.
     * @return The same, safe to print.
     */
    static String saidLines(String message) {
        return TerminalText.lines(message.stripTrailing()).replace("\n", "\n" + " ".repeat(11));
    }

    /**
     * Says what the agent's screen shows, as a reading rather than a fact.
     *
     * @param derived What was derived.
     * @return The line.
     */
    public static String screenLine(AgentWaiting.Derived derived) {
        final String reading =
                switch (derived.screen()) {
                    case WAITING ->
                            "reads as waiting for you"
                                    + (derived.waitingFor().isEmpty()
                                            ? ""
                                            : " - " + TerminalText.line(derived.waitingFor()));
                    case NOT_WAITING -> "reads as not waiting";
                    case UNDECLARED -> "cannot say - the agent declares nothing to read it by";
                    case UNSEEN -> "cannot say - nothing here sees its screen";
                };
        return derived.unproven()
                ? reading + " (its rules have not matched in a day - check the agent's version)"
                : reading;
    }

    /**
     * Says when the latest brokered request began.
     *
     * @param began When, or {@code null} when nothing passed the broker.
     * @return The line's value.
     */
    static String lastCall(java.time.@org.jspecify.annotations.Nullable Instant began) {
        if (began == null) {
            return "not known";
        }
        final String age = Age.compact(began.toString(), java.time.Instant.now());
        return (age.isEmpty() ? "" : age + " ago  ") + "(" + began + ")";
    }

    private static void usage(PrintWriter out, org.fuin.porelo.core.UsageSums.Summary usage) {
        if (usage.state().equals("absent")) return;
        line(out, "usage", usage.state());
        if (!usage.state().equals("available")) return;
        line(out, "tokens", totals(usage.totals()));
        for (final var group : usage.models())
            line(out, "model", group.name() + "  " + totals(group.totals()));
        for (final var group : usage.agents())
            line(out, "by agent", group.name() + "  " + totals(group.totals()));
        for (final var group : usage.days())
            line(out, "day", group.name() + "  " + totals(group.totals()));
        for (final var group : usage.hours())
            line(out, "hour", group.name() + "  " + totals(group.totals()));
    }

    private static String totals(org.fuin.porelo.core.UsageSums.Totals totals) {
        final java.util.List<String> labels =
                java.util.List.of("input", "cache read", "cache write", "output", "reasoning");
        final java.util.List<String> values = new java.util.ArrayList<>();
        for (int i = 0; i < labels.size(); i++) {
            final var count = totals.fields().get(i);
            values.add(
                    labels.get(i)
                            + " "
                            + (count.tokens() == null ? "unknown" : count.tokens())
                            + " ("
                            + count.missing()
                            + " missing)");
        }
        return totals.requests() + " requests; " + String.join(", ", values);
    }

    /**
     * Prints the task for a program, so a playbook starts only what is not running. A task that is
     * not there is an answer, not a failure: "absent" is what a first run of the playbook meets.
     * The names are kept; a rename fails its test, not a play.
     *
     * @param out Where to print.
     * @param name The task asked about.
     * @param task The task, or null when there is none of that name.
     * @return Zero.
     */
    private int json(
            final PrintWriter out,
            final String name,
            final TaskInventory.@org.jspecify.annotations.Nullable Task task) {
        final java.util.Map<String, Object> report = new java.util.LinkedHashMap<>();
        report.put("name", name);
        report.put("state", task == null ? "absent" : task.state());
        report.put("running", task != null && task.running());
        report.put("project", task == null ? null : task.project());
        report.put("repository", task == null ? null : task.repository());
        final java.util.Map<String, Object> parameters = new java.util.LinkedHashMap<>();
        if (task != null) {
            task.parameters().forEach((each, given) -> parameters.put(each, given.asMap()));
        }
        report.put("parameters", parameters);
        // After the names a playbook reads, in their order; an absent task's answer stays as it
        // was.
        if (task != null) {
            report.put("task", task.shortName());
            report.put("container", task.name());
            report.put("model", blankToNull(task.model()));
            report.put("modelLabel", blankToNull(task.modelLabel()));
            report.put("modelFrom", blankToNull(task.modelFrom()));
            // As List says them: no certificate is false, never left out to be read as certified.
            report.put("certified", task.certified());
            report.put("verified", task.verified());
            // As the start recorded it: a task started without an agent can never run one.
            report.put("noAgent", NoAgent.recorded(context, task.name()));
            // As List says it; left out for a task that hands nothing back, or nothing yet.
            final TaskResult.Taken result = task.result();
            if (result != null) report.put("result", result.asMap());
            afterRestart(report, task);
            // What each source got and what its builds did are not the container's: the row's own.
            if (!task.sources().all().isEmpty()) {
                report.put("sources", new TaskInventory(context).row(task).get("sources"));
            }
            // Then every field of the daemon's Task row not named above, under the row's name
            // and with its value, so status and list never say one fact twice or differently. Its
            // 'name' is the container, which 'container' says, and 'short' is 'task' again.
            task.asMap()
                    .forEach(
                            (field, value) -> {
                                if (!ROW_FIELDS_LEFT_OUT.contains(field)) {
                                    report.putIfAbsent(field, value);
                                }
                            });
        }
        // Left out when there is none, so what a program reads of an absent task stays as it was.
        final var usage = new TaskUsage(context).read(name);
        if (!usage.state().equals("absent")) report.put("usage", usage.asMap());
        out.println(org.fuin.porelo.contracts.base.Json.write(report));
        out.flush();
        return 0;
    }

    /**
     * Adds how the task stands after a restart of the host, left out for a task no restart took,
     * and its record's endedAt and resumedAt, so a program reads one task's state after a restart
     * without List.
     */
    private void afterRestart(
            final java.util.Map<String, Object> report, final TaskInventory.Task task) {
        final RestartReturns.Standing standing =
                new RestartReturns(context).standings(List.of(task)).get(task.name());
        if (standing != null) {
            report.put("afterRestart", standing.state().name());
            if (!standing.why().isEmpty()) report.put("afterRestartWhy", standing.why());
        }
        try {
            final java.util.Map<String, Object> record =
                    new TaskRunRecords(context).current(task.name());
            report.put("endedAt", record.get("endedAt"));
            if (record.get("resumedAt") != null) report.put("resumedAt", record.get("resumedAt"));
        } catch (java.io.IOException ex) {
            // A record that does not read says nothing of its end, as one that is not there.
            report.put("endedAt", null);
        }
    }

    /** The Task row's fields status leaves out, since another of its fields says each. */
    private static final java.util.Set<String> ROW_FIELDS_LEFT_OUT =
            java.util.Set.of("name", "short");

    private static @org.jspecify.annotations.Nullable String blankToNull(
            final @org.jspecify.annotations.Nullable String value) {
        return value == null || value.isBlank() ? null : value;
    }
}
