package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import org.fuin.porelo.agent.api.AgentDefinition;
import org.fuin.porelo.agent.api.AgentDefinitionReader;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.mailbox.Mailbox;
import org.fuin.porelo.app.messaging.MailboxGuide;
import org.fuin.porelo.app.messaging.TaskGuideText;
import org.fuin.porelo.app.taskstate.TaskGuide;
import org.fuin.porelo.app.taskstate.TaskReports;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.project.Mail;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Test for {@link TaskGuide} and {@link TaskGuideText}. */
class TaskGuideTest {

    private static final String TASK = "porelo-p-writer";

    private static final AgentDefinition AGENT_A =
            AgentDefinitionReader.read(
                    new StringReader(
                            """
            name: agent-a
            binary: agent-a
            git_identity: { name: C, email: c@example.com }
            headless: { prompt_flag: "-p" }
            instructions: { arguments: ["--append-system-prompt-file", "{file}"] }
            """),
                    "agent-a.yaml");

    @TempDir Path dir;

    private PoreloPaths paths() {
        return new PoreloPaths(
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir),
                dir.resolve("bin"));
    }

    // Harm: an agent is told of a screen or a browser its task has not, or of none it has.
    @Test
    void tellsOnlyATaskWithAScreenOfItAndOnlyOneWithABrowserOfThat() throws IOException {
        final String without = written(null);
        final String screen = written(org.fuin.porelo.wire.ViewKind.SCREEN);
        final String browser = written(org.fuin.porelo.wire.ViewKind.BROWSER);

        assertThat(without).doesNotContain("$DISPLAY").doesNotContain("chromium");
        assertThat(screen)
                .startsWith(without)
                .contains("`$DISPLAY`")
                .contains("stopped and brought back")
                .doesNotContain("chromium");
        assertThat(browser).startsWith(without).contains("chromium http://localhost");
    }

    // Harm: an agent is sent to programs or to a call its task has not.
    @Test
    void namesTheScreensProgramsOnlyBesideAScreenAndShowOnlyWhereTheEndpointCarriesIt()
            throws IOException {
        final org.fuin.porelo.wire.ViewKind screen = org.fuin.porelo.wire.ViewKind.SCREEN;
        final String shows = "call\n`Show` of this task's MCP endpoint";

        assertThat(written(null, List.of("Show")))
                .contains("- `Show`")
                .doesNotContain("xdotool")
                .doesNotContain("import -window")
                .doesNotContain(shows);
        assertThat(written(screen, List.of("Report")))
                .contains("`import -window root /tmp/screen.png`")
                .contains("`xdotool mousemove 200 150 click 1`")
                .contains("`xdotool key Return`")
                .contains("`xdotool type ")
                .doesNotContain(shows);
        assertThat(written(screen, List.of("Report", "Show"))).contains(shows);
    }

    private String written(final org.fuin.porelo.wire.ViewKind view) throws IOException {
        return written(view, null);
    }

    private String written(final org.fuin.porelo.wire.ViewKind view, final List<String> methods)
            throws IOException {
        final TaskGuide guide = new TaskGuide(paths(), TASK);
        TaskGuideText.write(
                guide,
                false,
                java.util.Map.of(),
                null,
                null,
                List.of(),
                methods == null ? null : new TaskGuideText.Endpoint(TASK, methods, 1),
                java.util.Map.of(),
                List.of(),
                view);
        return Files.readString(guide.file());
    }

    @Test
    void tellsEveryAgentOfItsFilesAndTheBuildsOfItsPushes() {

        // An agent pushed and never looked at its red build, since nothing told it of
        // /porelo/files.
        assertThat(TaskGuideText.text(false))
                .contains(org.fuin.porelo.runtime.Containerfile.HAND_IN_FILES)
                .contains("build-<commit>.txt")
                .contains("build-<commit>-<n>.log")
                .contains("verdict")
                .contains("git push porelo")
                .contains("$PORELO_TASK_REF")
                .contains("name no branch")
                .contains("git fetch porelo")
                .contains("failure")
                .contains("whenever you come to rest")
                .contains("When your work is done, commit it and push it with `git push porelo`")
                .doesNotContain(Mailbox.MOUNT);
        assertThat(TaskGuideText.text(true))
                .as("the mailbox's part where there is one")
                .startsWith(TaskGuideText.text(false))
                .contains(MailboxGuide.text());
    }

    @Test
    void namesNoneAsFinalSoAPushWithNothingToBuildIsDone() {

        // An agent waited 30 minutes for a build of work held at the gate, since the guide had it
        // read the file until its verdict was final and never said which verdict says none comes.
        final String text = TaskGuideText.text(false).replaceAll("\\s+", " ");

        assertThat(text)
                .contains("The final verdicts are `success`, `failure`, `cancelled` and `none`.")
                .contains(
                        "With `none` no build comes while this task runs, and your work is done"
                                + " once it is pushed")
                .contains("held at the gate for a person")
                .contains("follows no builds");
    }

    @Test
    void doesNotCallUnknownFinalSinceTheWatchWritesItWhileABuildMayStillCome() {

        // The build watch writes unknown for a rate limit, an unreachable forge or a build not
        // shown yet, and replaces it later: an agent that stopped there never read the failure.
        final String text = TaskGuideText.text(false).replaceAll("\\s+", " ");
        final int start = text.indexOf("The final verdicts are");
        final String finals = text.substring(start, text.indexOf('.', start));

        assertThat(finals).as("the final verdicts").doesNotContain("unknown");
        assertThat(text).contains("`unknown` is not final");
    }

    @Test
    void isTheSameForEveryTaskSoAProvidersCacheOfThePromptHolds() {
        assertThat(TaskGuideText.text(true))
                .isEqualTo(TaskGuideText.text(true))
                .doesNotContain("porelo-");
    }

    @Test
    void aTaskThatReadsItsWholeProjectIsToldItPushesNothing() {
        final String text =
                TaskGuideText.text(true, java.util.Map.of(), List.of("back", "front", "shop"));

        assertThat(text)
                .as("after what every task shares, so a provider's cache of it still holds")
                .startsWith(TaskGuideText.text(true))
                .contains("`/workspace/back/`", "`/workspace/front/`", "`/workspace/shop/`")
                .contains("read only")
                .contains("Nothing in `/workspace` is pushed");
        assertThat(TaskGuideText.text(true, java.util.Map.of(), null))
                .as("a task on one repository is told nothing of it")
                .isEqualTo(TaskGuideText.text(true));
    }

    @Test
    void aReadOnlyTaskWithAResultIsToldTheResultFileIsItsWholeWorkAndNamesNoPush() {
        final String text =
                TaskGuideText.text(
                        true,
                        java.util.Map.of(),
                        new TaskGuideText.Reading(List.of("backend"), true),
                        "analysis.json",
                        List.of(),
                        null);

        final String own = text.substring(TaskGuideText.text(true).length());
        assertThat(text).startsWith(TaskGuideText.text(true));
        assertThat(own)
                .contains("This task reads one repository")
                .doesNotContain("whole project")
                .contains("`/workspace/backend/`")
                .contains("Your whole work is `analysis.json`")
                .contains("nothing in them is committed, pushed or reviewed")
                .contains("Never edit any file of the")
                .doesNotContain("texts/")
                .doesNotContain("git push");
        assertThat(
                        TaskGuideText.text(
                                true,
                                java.util.Map.of(),
                                new TaskGuideText.Reading(List.of("back", "shop"), false),
                                "estimate.json",
                                List.of(),
                                null))
                .as("a task that reads its whole project is told the same of its result")
                .contains("Your whole work is `estimate.json`");
        assertThat(TaskGuideText.text(true, java.util.Map.of(), null, "idea.json"))
                .as("a task that works on its repository hands its file back beside its work")
                .doesNotContain("whole work");
    }

    @Test
    void aTaskHandingAFileBackIsToldToRenameItIntoPlaceAndThatItIsTakenWhileItWorks() {
        // A take on request while the agent writes would read half a file written in place.
        final String text = TaskGuideText.text(true, java.util.Map.of(), null, "idea.json");

        assertThat(text)
                .contains(
                        "Write it whole under another name in `/run/porelo/result/` and rename it to")
                .contains("`idea.json`, so\nit is never taken half written")
                .contains("as UTF-8 text of at most 1 MiB")
                .contains("whenever they ask while you work")
                .contains("the file taken when you declare your work done\nis the last");
    }

    @Test
    void aTaskGivenFilesIsToldEachAndThatTheyAreNewerThanItsWorkspacesCopy() {
        final String text =
                TaskGuideText.text(
                        true,
                        java.util.Map.of(),
                        new TaskGuideText.Reading(List.of("backend"), true),
                        "analysis.json",
                        List.of("the-text.md"),
                        null);

        assertThat(text.substring(TaskGuideText.text(true).length()))
                .contains("`/run/porelo/given/the-text.md`")
                .contains("current text")
                .contains("newer than any copy of the same file under `/workspace/`");
        assertThat(
                        TaskGuideText.text(
                                true,
                                java.util.Map.of(),
                                new TaskGuideText.Reading(List.of("backend"), true),
                                "analysis.json",
                                List.of(),
                                null))
                .as("a task given nothing is told of no files")
                .doesNotContain("/run/porelo/given");
    }

    @Test
    void aTaskWhoseEndpointCarriesReportIsToldHowToReportBackWithinItsBound() {

        // A task asked to report back that is not told the endpoint and its bound writes its
        // report where its caller never reads it.
        final String text =
                TaskGuideText.text(
                        false,
                        java.util.Map.of(),
                        null,
                        null,
                        new TaskGuideText.Endpoint(TASK, List.of("List", "Report"), 1));
        final String flat = text.replaceAll("\\s+", " ");

        assertThat(text)
                .as("after what every task shares, so a provider's cache of it still holds")
                .startsWith(TaskGuideText.text(false))
                .contains("$PORELO_URL_PORELO_MCP")
                .contains("Authorization: Bearer $PORELO_TOKEN_PORELO_MCP")
                .contains("`initialize`", "`tools/list`", "`tools/call`")
                .contains("- `List`\n", "- `Report`\n")
                .contains("`" + TASK + "`")
                .contains("\"name\":\"Report\"")
                .contains("NotItsOwn", "NotAllowed", "InvalidParameter");
        assertThat(flat)
                .as("the bound and the limits of kind and text")
                .contains("exactly as it stands")
                .contains("at most **1** time,")
                .contains("one line of 1 to " + TaskReports.MOST_KIND + " characters")
                .contains("at most " + TaskReports.MOST_TEXT + " characters")
                .contains("Porelo passes it on unread");
        // The worked call is copied into a shell as it stands: its body one single-quoted word
        // holding one JSON-RPC message that names this task.
        final int body = text.lastIndexOf("-d '") + 4;
        final String call = text.substring(body, text.indexOf("'\n```", body));
        assertThat(call).as("one single-quoted word").doesNotContain("'");
        assertThat(org.fuin.porelo.contracts.base.Json.parse(call))
                .as("a call of Report naming this task")
                .asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.MAP)
                .containsEntry("method", "tools/call")
                .extractingByKey("params")
                .asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.MAP)
                .containsEntry("name", "Report")
                .extractingByKey("arguments")
                .asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.MAP)
                .containsEntry("task", TASK)
                .containsOnlyKeys("task", "kind", "text");
        assertThat(
                        TaskGuideText.text(
                                false,
                                java.util.Map.of(),
                                null,
                                null,
                                new TaskGuideText.Endpoint(TASK, List.of("Report"), 3)))
                .as("the bound as the project sets it")
                .contains("at most\n**3** times");
        assertThat(text)
                .as("no token value, only its variable")
                .doesNotContainPattern("[0-9a-f]{32}")
                .doesNotContain("$PORELO_URL_PORELO_MCP/mcp");
    }

    @Test
    void aTaskWhoseEndpointCarriesNoReportIsToldOfTheEndpointButNotHowToReport() {
        final String text =
                TaskGuideText.text(
                        false,
                        java.util.Map.of(),
                        null,
                        null,
                        new TaskGuideText.Endpoint(TASK, List.of("List", "Stop"), 1));

        assertThat(text)
                .as("the endpoint without Report")
                .contains("$PORELO_URL_PORELO_MCP", "$PORELO_TOKEN_PORELO_MCP")
                .contains("- `List`\n", "- `Stop`\n")
                .doesNotContain("Report")
                .doesNotContainPattern("[0-9a-f]{32}");
        assertThat(
                        TaskGuideText.text(
                                false,
                                java.util.Map.of(),
                                null,
                                null,
                                new TaskGuideText.Endpoint(TASK, List.of("List", "Report"), 0)))
                .as("one whose project allows no report is told of none")
                .contains("$PORELO_URL_PORELO_MCP", "- `Report`\n")
                .doesNotContain("\"name\":\"Report\"")
                .doesNotContain("## Reporting back");
    }

    @Test
    void aTaskWithoutAnEndpointIsToldOfNone() {
        final String text = TaskGuideText.text(true, java.util.Map.of(), null, null, null);

        assertThat(text)
                .isEqualTo(TaskGuideText.text(true))
                .doesNotContain("PORELO_URL_PORELO_MCP")
                .doesNotContain("PORELO_TOKEN_PORELO_MCP")
                .doesNotContain("Report")
                .doesNotContain("tools/call");
    }

    @Test
    void theEndpointsPartIsWrittenWithTheGuideAndNoTokenWithIt() throws IOException {
        final TaskGuide guide = new TaskGuide(paths(), TASK);
        final String token = McpWiring.token();
        final TaskGuideText.Endpoint endpoint =
                new TaskGuideText.Endpoint(TASK, List.of("Report"), 1);

        TaskGuideText.write(guide, false, java.util.Map.of(), null, null, endpoint);

        assertThat(guide.file())
                .hasContent(TaskGuideText.text(false, java.util.Map.of(), null, null, endpoint));
        assertThat(Files.readString(guide.file()))
                .contains("$PORELO_TOKEN_PORELO_MCP")
                .doesNotContain(token);
    }

    @Test
    void isWrittenWhereTheTaskReadsItAndGivenToTheAgentFromThere() throws IOException {
        final TaskGuide guide = new TaskGuide(paths(), TASK);
        assertThat(guide.instructing(AGENT_A, List.of("agent-a")))
                .as("neither guide")
                .containsExactly("agent-a");

        TaskGuideText.write(guide, false);

        assertThat(guide.file()).hasContent(TaskGuideText.text(false));
        assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(guide.file())))
                .isEqualTo("rw-r--r--");
        assertThat(guide.directory())
                .as("in the state directory, so a reboot keeps what is mounted")
                .startsWith(dir.resolve("state"));
        assertThat(guide.instructing(AGENT_A, List.of("agent-a")))
                .containsExactly("agent-a", "--append-system-prompt-file", TaskGuide.GUIDE);
    }

    @Test
    void aGuideWrittenAgainNeverPassesThroughADirectoryTheTaskDoesNotSee() throws IOException {
        // Harm: on an SELinux host a guide renamed in from there keeps the host's label, and the
        // agent of a task started again can no longer read it.
        final TaskGuide guide = new TaskGuide(paths(), TASK);
        TaskGuideText.write(guide, false);
        final Path outside = guide.directory().getParent();
        final var rights = Files.getPosixFilePermissions(outside);
        Files.setPosixFilePermissions(outside, PosixFilePermissions.fromString("r-x------"));
        try {
            TaskGuideText.write(guide, true);
        } finally {
            Files.setPosixFilePermissions(outside, rights);
        }

        assertThat(guide.file()).hasContent(TaskGuideText.text(true));
        assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(guide.file())))
                .isEqualTo("rw-r--r--");
        try (var left = Files.list(guide.directory())) {
            assertThat(left).as("nothing staged is left").containsExactly(guide.file());
        }
    }

    @Test
    void aTaskMadeBeforeTheGuideKeepsItsMailboxsGuide() throws IOException {
        final PoreloPaths paths = paths();
        final Mailbox mailbox = new Mailbox(paths.messaging().mailbox(TASK));
        mailbox.create();
        MailboxGuide.write(
                mailbox, Mail.none(), new MailboxGuide.Self("t", List.of(), "porelo-p-t"));

        assertThat(new TaskGuide(paths, TASK).instructing(AGENT_A, List.of("agent-a")))
                .as("its container has no mount for the guide")
                .containsExactly("agent-a", "--append-system-prompt-file", Mailbox.GUIDE);
    }
}
