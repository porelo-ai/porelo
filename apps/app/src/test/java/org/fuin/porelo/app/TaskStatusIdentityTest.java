package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.taskstate.TaskResult;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.TaskMode;
import org.fuin.porelo.wire.TaskProfile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Programs need the task's recorded model and both forms of its name. */
class TaskStatusIdentityTest {
    @Test
    void statusJsonNamesTheRecordedModelAndTheShortTaskBesideItsContainer(@TempDir Path dir)
            throws Exception {
        // Missing identity and model fields make a client guess which task and model it is showing.
        final var runner = new FakeCommandRunner();
        runner.answering("ps", "porelo-uc-shell-1\tExited (0)\t\t\tuc\n");
        final var xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    default -> null;
                                },
                        dir);
        final var context =
                new PoreloContext(runner, new PoreloPaths(xdg, dir.resolve("bin")), args -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
        new TaskProfile(
                        TaskProfile.VERSION,
                        "example",
                        TaskMode.UNATTENDED,
                        "fix it",
                        null,
                        "2026-09-07T10:00:00Z",
                        "prompt",
                        null,
                        "provider-a",
                        "model-a",
                        null,
                        0,
                        null,
                        "project",
                        "Model A",
                        "shell")
                .writeTo(
                        Files.createDirectories(
                                context.paths().tasks().containerState("porelo-uc-shell-1")));
        final var output = new StringWriter();
        final var cli = PoreloCli.commandLine(context);
        cli.setOut(new PrintWriter(output));

        assertThat(cli.execute("task", "status", "porelo-uc-shell-1", "--json"))
                .as("status is readable without an installed agent")
                .isZero();
        final var report = (Map<?, ?>) Json.parse(output.toString());
        assertThat(report.get("model")).as("the saved model").isEqualTo("model-a");
        assertThat(report.get("modelLabel")).as("the saved label").isEqualTo("Model A");
        assertThat(report.get("modelFrom")).as("the saved source").isEqualTo("project");
        assertThat(report.get("task"))
                .as("the inventory's short name, including its run")
                .isEqualTo("shell-1");
        assertThat(report.get("container")).as("the container name").isEqualTo("porelo-uc-shell-1");
        assertThat(report.get("name"))
                .as("the compatible existing name")
                .isEqualTo("porelo-uc-shell-1");
    }

    /** What the printed page shows that a program reads, each under the Task row's own name. */
    private static final java.util.List<String> PAGE_FIELDS =
            java.util.List.of(
                    "activity",
                    "screen",
                    "screenWaitingFor",
                    "screenUnproven",
                    "lastMessage",
                    "session",
                    "sessionContinued",
                    "securityClass",
                    "branch",
                    "forgeBranch");

    @Test
    void statusJsonCarriesWhatThePrintedPageSaysAndAgreesWithTheListOnEveryRowField(
            @TempDir Path dir) throws Exception {
        // A program that had to cut these from the printed page breaks on every change of its
        // wording; and two answers about one task that differ leave it to guess which is true.
        final var runner = new FakeCommandRunner();
        runner.answering("ps", "porelo-uc-shell-1\tExited (0)\t\t\tuc\n");
        final var context = context(runner, dir);
        new TaskProfile(
                        TaskProfile.VERSION,
                        "example",
                        TaskMode.UNATTENDED,
                        "fix it",
                        null,
                        "2026-09-07T10:00:00Z",
                        "prompt",
                        null,
                        "provider-a",
                        "model-a",
                        null,
                        0,
                        null,
                        "project",
                        "Model A",
                        "shell")
                .writeTo(
                        Files.createDirectories(
                                context.paths().tasks().containerState("porelo-uc-shell-1")));
        new org.fuin.porelo.app.model.TaskSession(context)
                .recordStarted("porelo-uc-shell-1", "s-1");
        final var cli = PoreloCli.commandLine(context);
        final var status = new StringWriter();
        cli.setOut(new PrintWriter(status));
        assertThat(cli.execute("task", "status", "porelo-uc-shell-1", "--json")).isZero();
        final var report = (Map<?, ?>) Json.parse(status.toString());

        for (final String field : PAGE_FIELDS) {
            assertThat(report.containsKey(field))
                    .as("task status --json carries " + field)
                    .isTrue();
        }
        assertThat(report.get("activity")).as("the enum's name").isEqualTo("DEAD");
        assertThat(report.get("sessionContinued"))
                .as("its last start continued s-1")
                .isEqualTo(true);
        assertThat(report.containsKey("short")).as("the short name is 'task' alone").isFalse();
        assertThat(report.get("container")).isEqualTo("porelo-uc-shell-1");

        final var list = new StringWriter();
        cli.setOut(new PrintWriter(list));
        assertThat(cli.execute("task", "list", "--json")).isZero();
        final var rows = (java.util.List<?>) ((Map<?, ?>) Json.parse(list.toString())).get("tasks");
        final var row =
                rows.stream()
                        .map(each -> (Map<?, ?>) each)
                        .filter(each -> "porelo-uc-shell-1".equals(each.get("name")))
                        .findFirst()
                        .orElseThrow();
        for (final Object field : report.keySet()) {
            if (!row.containsKey(field) || SAID_AS_NULL_IN_STATUS.contains(field)) {
                continue;
            }
            assertThat(report.get(field))
                    .as("status and list agree on " + field)
                    .isEqualTo(row.get(field));
        }
        assertThat(report.keySet().stream().map(String::valueOf).toList())
                .as("the row's fields status carries")
                .containsAll(SHARED_WITH_THE_LIST);
    }

    @Test
    void anEndpointEndedForMemorySaysSoWithOneQuestionAndAListAsksNone(@TempDir Path dir)
            throws Exception {
        // Harm: a person reads only "its process is gone" and starts the task into the same end; a
        // list that asks the journal is slow for everyone.
        final var runner = new FakeCommandRunner();
        runner.answering("ps", "porelo-uc-shell-1\tUp 4 minutes\t1788775200\t0\tuc\n");
        runner.answering(
                "journalctl",
                """
                {"MESSAGE_ID":"39f53479d3a045ac8e11786248231fbf","USER_INVOCATION_ID":"a",\
                "MESSAGE":"Started run-1.scope - porelo porelo-uc-shell-1 mcp."}
                {"MESSAGE_ID":"fe6faa94e7774663a0da52717891d8ef","USER_INVOCATION_ID":"a"}
                """);
        final var context = context(runner, dir);
        Files.writeString(
                Files.createDirectories(context.paths().tasks().containerState("porelo-uc-shell-1"))
                        .resolve("mcp.json"),
                "{\"state\":\"running\",\"socket\":\"/s\",\"code\":0}");
        final var cli = PoreloCli.commandLine(context);
        final var page = new StringWriter();
        cli.setOut(new PrintWriter(page));

        assertThat(cli.execute("task", "list")).isZero();
        assertThat(runner.lines()).noneMatch(line -> line.startsWith("journalctl"));

        assertThat(cli.execute("task", "status", "porelo-uc-shell-1")).isZero();
        assertThat(page.toString())
                .contains(
                        "absent - its process is gone; the kernel ended a process of this helper"
                                + " because memory ran out (it may use 1G)");
        assertThat(runner.lines()).filteredOn(line -> line.startsWith("journalctl")).hasSize(1);
    }

    /**
     * The fields status has said since before the row's were added, null where the row says "" for
     * a task with none: kept as they were for the readers of status.
     */
    private static final java.util.Set<String> SAID_AS_NULL_IN_STATUS =
            java.util.Set.of("model", "modelLabel", "modelFrom", "project", "repository");

    /** The Task row's fields status carries under the same name and value as the list's row. */
    private static final java.util.List<String> SHARED_WITH_THE_LIST =
            java.util.List.of(
                    "securityClass",
                    "state",
                    "running",
                    "activity",
                    "branch",
                    "forgeBranch",
                    "screen",
                    "screenWaitingFor",
                    "screenUnproven",
                    "lastMessage",
                    "session",
                    "sessionContinued",
                    "task",
                    "agent",
                    "mode",
                    "label",
                    "display",
                    "certified",
                    "verified");

    // Harm: a record that does not read is taken for no directory, and the task is made again
    // without the one it has.
    @Test
    void theDirectoryOfTheHostIsNamedAndNoneIsToldApartFromNotKnown(@TempDir final Path dir)
            throws Exception {
        final var runner = new FakeCommandRunner();
        final String id = "0123456789abcdef";
        runner.answering("ps", "porelo-uc-shell-1\tExited (0)\t\t\tuc\t\t\t\t" + id + "\n");
        final var context = context(runner, dir);
        final Path record =
                Files.createDirectories(context.paths().tasks().hostDirectories().resolve("uses"))
                        .resolve(id + ".json");

        assertThat(directoryLine(context)).as("no record").startsWith("directory  none");
        assertThat(directoryField(context)).isEqualTo(Map.of("path", ""));

        Files.writeString(
                record,
                Json.write(
                        Map.of(
                                "path",
                                "/srv/shared",
                                "device",
                                "1",
                                "inode",
                                "2",
                                "agent",
                                "101000",
                                "container",
                                "porelo-uc-shell-1",
                                "accepted",
                                "2026-09-07T10:00:00Z")));
        assertThat(directoryLine(context))
                .as("the directory")
                .contains("/srv/shared", "/porelo/exchange", "2026-09-07T10:00:00Z");
        assertThat(directoryField(context))
                .isEqualTo(
                        Map.of(
                                "path",
                                "/srv/shared",
                                "place",
                                "/porelo/exchange",
                                "accepted",
                                "2026-09-07T10:00:00Z"));

        Files.writeString(record, "{\"path\":");
        assertThat(directoryLine(context))
                .as("a record cut short")
                .contains("cannot say")
                .doesNotContain("none");
        assertThat(directoryField(context)).as("left out, never empty").isNull();
    }

    private static String directoryLine(final PoreloContext context) {
        return status(context)
                .lines()
                .filter(line -> line.startsWith("directory "))
                .findFirst()
                .orElse("no such line");
    }

    private static @org.jspecify.annotations.Nullable Object directoryField(
            final PoreloContext context) {
        return ((Map<?, ?>) Json.parse(status(context, "--json"))).get("hostDirectory");
    }

    private static String status(final PoreloContext context, final String... more) {
        final var said = new StringWriter();
        final var cli = PoreloCli.commandLine(context);
        cli.setOut(new PrintWriter(said));
        final java.util.List<String> args =
                new java.util.ArrayList<>(java.util.List.of("task", "status", "porelo-uc-shell-1"));
        args.addAll(java.util.List.of(more));
        assertThat(cli.execute(args.toArray(String[]::new))).isZero();
        return said.toString();
    }

    private static PoreloContext context(final FakeCommandRunner runner, final Path dir) {
        final var xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    default -> null;
                                },
                        dir);
        return new PoreloContext(runner, new PoreloPaths(xdg, dir.resolve("bin")), args -> 0)
                .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
    }

    @Test
    void statusJsonSaysWhatWasTakenOfTheFileATaskHandsBack(@TempDir Path dir) throws Exception {
        // A program asking a task's status read no result, though List and Result carry it.
        final var runner = new FakeCommandRunner();
        runner.answering("ps", "porelo-uc-shell-1\tExited (0)\t\t\tuc\n");
        final var xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    default -> null;
                                },
                        dir);
        final var context =
                new PoreloContext(runner, new PoreloPaths(xdg, dir.resolve("bin")), args -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
        Files.createDirectories(context.paths().tasks().containerState("porelo-uc-shell-1"));
        final TaskResult result = new TaskResult(context.paths());
        result.prepare("porelo-uc-shell-1", "idea.json");
        Files.writeString(result.box("porelo-uc-shell-1").resolve("idea.json"), "{\"idea\":1}");
        result.take("porelo-uc-shell-1");
        final var output = new StringWriter();
        final var cli = PoreloCli.commandLine(context);
        cli.setOut(new PrintWriter(output));

        assertThat(cli.execute("task", "status", "porelo-uc-shell-1", "--json")).isZero();
        final var report = (Map<?, ?>) Json.parse(output.toString());
        final var taken = (Map<?, ?>) report.get("result");
        assertThat(taken).as("what was taken, as List says it").isNotNull();
        assertThat(taken.get("name")).isEqualTo("idea.json");
        assertThat(taken.get("state")).isEqualTo("handed");
        assertThat(((Number) taken.get("bytes")).longValue()).isEqualTo(10L);
    }
}
