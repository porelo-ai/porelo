package org.fuin.porelo.app.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.kernel.TaskPaths;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.wire.Sidecar;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TaskBuildsTest {

    private static final String TASK = "porelo-demo-shell-1";

    private static final String COMMIT = "c".repeat(40);

    @TempDir Path dir;

    private TaskPaths paths;

    private TaskBuilds builds;

    @BeforeEach
    void aTask() throws IOException {
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        paths = new PoreloPaths(xdg, dir.resolve("bin")).tasks();
        Files.createDirectories(paths.containerState(TASK));
        Sidecar.recordId(paths.containerState(TASK), "0123456789ab");
        builds = new TaskBuilds(paths);
    }

    private static final Map<String, Object> NEED =
            Map.of(
                    "instance",
                    Map.of("adapter", "host-forge", "address", "https://forge.example/"),
                    "service",
                    "build",
                    "function",
                    "read-status",
                    "holder",
                    Map.of("kind", "PERSON"));

    @Test
    void aMissingCredentialIsKeptWithTheNeedItNamesAndItsRemedy() throws IOException {
        // What the task's row shows: what is needed where and by whom, and the command that fixes
        // it.
        Files.writeString(
                paths.containerState(TASK).resolve(TaskBuilds.READER_FILE),
                Json.write(
                        Map.of(
                                "reader",
                                "host-forge",
                                "problem",
                                "missing",
                                "credential",
                                Map.of(
                                        "for",
                                        "builds",
                                        "need",
                                        NEED,
                                        "storeCommand",
                                        List.of("porelo", "host", "forge-token"),
                                        "afterStore",
                                        "restart"))));

        final MissingCredential missing = builds.view(TASK).credential();

        assertThat(missing).isNotNull();
        assertThat(missing.credential()).as("no credential answered").isNull();
        assertThat(missing.need().service()).isEqualTo("build");
        assertThat(missing.need().instance().adapter()).isEqualTo("host-forge");
        assertThat(missing.need().holder().kind()).isEqualTo("PERSON");
        assertThat(missing.forge())
                .as("a record that names no forge reads with none")
                .isEqualTo("");
        assertThat(missing.asMap()).containsEntry("need", NEED).doesNotContainKey("credential");
    }

    @Test
    void aMissingCredentialRecordThatNamesNoNeedIsNotShown() throws IOException {
        // A sentence is never evidence of one: a record without the need offers no remedy.
        Files.writeString(
                paths.containerState(TASK).resolve(TaskBuilds.READER_FILE),
                Json.write(
                        Map.of(
                                "reader",
                                "host-forge",
                                "problem",
                                "missing",
                                "credential",
                                Map.of(
                                        "for",
                                        "builds",
                                        "credential",
                                        "host-builds",
                                        "storeCommand",
                                        List.of("porelo", "host", "forge-token"),
                                        "afterStore",
                                        "restart"))));

        assertThat(builds.view(TASK).credential()).isNull();
    }

    @Test
    void aNewReaderOutcomeClearsAnEarlierMissingCredential() throws IOException {
        // A restarted reader must not keep offering token rotation for an earlier start's problem.
        Files.writeString(
                paths.containerState(TASK).resolve(TaskBuilds.READER_FILE),
                Json.write(
                        Map.of(
                                "reader",
                                "host-forge",
                                "problem",
                                "missing before restart",
                                "credential",
                                Map.of(
                                        "for",
                                        "builds",
                                        "need",
                                        NEED,
                                        "storeCommand",
                                        List.of("porelo", "host", "forge-token"),
                                        "afterStore",
                                        "restart"))));
        builds.pullRequest(TASK, "https://forge.example/pull/1", "");
        assertThat(builds.view(TASK).credential())
                .as("a pull request update keeps the start's reason")
                .isNotNull();

        builds.reader(TASK, "host-forge", "");

        assertThat(builds.view(TASK).credential())
                .as("the next reader outcome replaces the reason")
                .isNull();
    }

    @Test
    void recordsWhatWasDeliveredAndReadsItBackWithTheLogsSizeAndHashButNotItsText()
            throws IOException {
        final TaskBuilds.Seen seen =
                new TaskBuilds.Seen(
                        COMMIT,
                        "failure",
                        List.of(
                                new TaskBuilds.Job(
                                        "Build / unit",
                                        "failure",
                                        new TaskBuilds.Log(
                                                "build-cccccccccccc-1.log", 33, "a".repeat(64))),
                                new TaskBuilds.Job("Build / docs", "success", null)),
                        "2026-10-06T12:00:00Z",
                        "",
                        "0123456789ab");

        builds.write(TASK, seen);

        assertThat(builds.record(TASK)).containsExactly(seen);
        assertThat(
                        Files.readString(
                                dir.resolve("state/porelo/builds/" + TASK + ".jsonl"),
                                StandardCharsets.UTF_8))
                .as("the record outlives the task, in the state directory")
                .contains("\"bytes\":33")
                .contains("build-cccccccccccc-1.log");
    }

    @Test
    void showsTheCurrentRunsBuildsOnlyEachWithItsNewestVerdictTheNewestPushFirst()
            throws IOException {
        builds.write(TASK, seen("1".repeat(40), "success", "ba9876543210"));
        builds.write(TASK, seen("2".repeat(40), "running", "0123456789ab"));
        builds.write(TASK, seen("3".repeat(40), "queued", "0123456789ab"));
        builds.write(TASK, seen("2".repeat(40), "failure", "0123456789ab"));

        assertThat(builds.current(TASK))
                .extracting(TaskBuilds.Seen::commit, TaskBuilds.Seen::verdict)
                .as(
                        "another run of the same name is not this one's; a push keeps its place when its verdict changes")
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("3".repeat(40), "queued"),
                        org.assertj.core.groups.Tuple.tuple("2".repeat(40), "failure"));
    }

    @Test
    void saysWhichReaderFollowsTheBuildsAndWhatKeepsItFromDoingSo() throws IOException {
        assertThat(builds.view(TASK)).as("nothing follows them").isEqualTo(TaskBuilds.View.none());

        builds.reader(TASK, "forge", "");
        assertThat(builds.view(TASK)).isEqualTo(new TaskBuilds.View("forge", "", List.of()));

        builds.reader(TASK, "forge", "no build reader for 'forge' is installed");
        assertThat(builds.view(TASK).problem()).contains("is installed");
    }

    @Test
    void storedBuildFieldsReachTheDaemonAnswerWithTheApiBounds() throws IOException {
        // A stored adapter answer must not lose its trigger or inject lines through failed tests.
        final var line =
                new java.util.LinkedHashMap<String, Object>(
                        seen(COMMIT, "failure", "0123456789ab").asMap());
        line.put("run", "0123456789ab");
        line.put(
                "runs",
                List.of(
                        Map.of(
                                "name",
                                "Build",
                                "result",
                                "failure",
                                "event",
                                "PUSH\nforged",
                                "id",
                                "7".repeat(70))));
        line.put(
                "jobs",
                List.of(
                        Map.of(
                                "name",
                                "unit",
                                "result",
                                "failure",
                                "run",
                                "7".repeat(70),
                                "failedTests",
                                java.util.Collections.nCopies(55, "x".repeat(199) + "\nforged"),
                                "url",
                                "https://forge.example/jobs/7")));
        final Path record = dir.resolve("state/porelo/builds/" + TASK + ".jsonl");
        Files.createDirectories(record.getParent());
        Files.writeString(record, Json.write(line) + "\n");
        final Map<String, Object> answer = builds.current(TASK).getFirst().asMap();
        assertThat(answer.get("runs"))
                .as("bounded trigger and id reach the answer")
                .isEqualTo(
                        List.of(
                                Map.of(
                                        "name",
                                        "Build",
                                        "result",
                                        "failure",
                                        "event",
                                        "push forged",
                                        "id",
                                        "7".repeat(64))));
        final Map<?, ?> job = (Map<?, ?>) ((List<?>) answer.get("jobs")).getFirst();
        assertThat(job.get("run")).as("the bounded run reference").isEqualTo("7".repeat(64));
        assertThat(job.get("failedTests"))
                .as("at most fifty single lines of two hundred code points")
                .isEqualTo(java.util.Collections.nCopies(50, "x".repeat(199) + " "));
        assertThat(job.get("url"))
                .as("the adapter's page")
                .isEqualTo("https://forge.example/jobs/7");
    }

    @Test
    void anOldRecordStillReadsAndRoundTripsWithoutOptionalFields() throws IOException {
        // Upgrading must preserve the builds recorded by readers that knew none of these fields.
        final TaskBuilds.Seen old =
                new TaskBuilds.Seen(
                        COMMIT,
                        "failure",
                        List.of(new TaskBuilds.Job("unit", "failure", null)),
                        "then",
                        "",
                        "0123456789ab",
                        List.of(new TaskBuilds.Run("Build", "failure")));
        builds.write(TASK, old);
        assertThat(builds.current(TASK)).as("the old record still reads").containsExactly(old);
        assertThat(builds.current(TASK).getFirst().asMap())
                .as("no optional fields are invented")
                .containsEntry("runs", List.of(Map.of("name", "Build", "result", "failure")))
                .containsEntry(
                        "jobs", List.of(Map.of("name", "unit", "result", "failure", "log", "")));
    }

    private static TaskBuilds.Seen seen(
            final String commit, final String verdict, final String run) {
        return new TaskBuilds.Seen(commit, verdict, List.of(), "2026-10-06T12:00:00Z", "", run);
    }

    @Test
    void theCheckoutsOwnBuildsAreKeptAsTheyWereWithoutASource() throws IOException {
        builds.write(TASK, seen("success"));
        builds.reader(TASK, "host-forge", "");

        assertThat(Files.readString(dir.resolve("state/porelo/builds/" + TASK + ".jsonl")))
                .isEqualTo(
                        "{\"commit\":\""
                                + COMMIT
                                + "\",\"verdict\":\"success\",\"jobs\":[],\"since\":\"2026-01-01T00:00:00Z\","
                                + "\"detail\":\"\",\"runs\":[],\"run\":\"0123456789ab\"}\n");
        assertThat(Files.readString(paths.containerState(TASK).resolve(TaskBuilds.READER_FILE)))
                .isEqualTo("{\"reader\":\"host-forge\",\"problem\":\"\"}\n");
        assertThat(TaskBuilds.fileName(TaskBuilds.OWN, COMMIT)).isEqualTo("build-cccccccccccc");
    }

    @Test
    void aRecordAnotherHelperMakesMeanwhileIsWrittenToAndNotMadeAgain() throws IOException {
        final Path records = Files.createDirectories(dir.resolve("state/porelo/builds"));
        // A link to a file that is not there: asked for, the record does not exist; made, it does.
        // That is what a helper sees when another makes the record between the two.
        final Path kept = dir.resolve("kept.jsonl");
        final Path record = records.resolve(TASK + ".jsonl");
        Files.createSymbolicLink(record, kept);

        builds.write(TASK, "lib", seen("failure"));

        assertThat(builds.record(TASK, "lib")).hasSize(1);
        assertThat(Files.getPosixFilePermissions(kept))
                .as("made for its owner alone")
                .isEqualTo(java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
    }

    @Test
    void helpersThatWriteAtOnceLoseNothingOfEachOther() throws Exception {
        final List<Thread> writers = new java.util.ArrayList<>();
        final List<Throwable> failed =
                java.util.Collections.synchronizedList(new java.util.ArrayList<>());
        for (int i = 0; i < 8; i++) {
            final String source = "source-" + i;
            writers.add(
                    Thread.ofVirtual()
                            .start(
                                    () -> {
                                        try {
                                            builds.source(
                                                    TASK,
                                                    source,
                                                    new TaskBuilds.SourceView(
                                                            source, "", false, List.of(), null));
                                            builds.write(TASK, source, seen("failure"));
                                            builds.reader(TASK, "host-forge", "");
                                        } catch (IOException | RuntimeException ex) {
                                            failed.add(ex);
                                        }
                                    }));
        }
        for (final Thread writer : writers) {
            writer.join();
        }

        assertThat(failed).isEmpty();
        for (int i = 0; i < 8; i++) {
            final TaskBuilds.SourceView view = builds.source(TASK, "source-" + i);
            assertThat(view.reader()).isEqualTo("source-" + i);
            assertThat(view.builds()).hasSize(1);
        }
        assertThat(builds.view(TASK).reader()).isEqualTo("host-forge");
        assertThat(builds.view(TASK).builds()).as("no source's is the checkout's own").isEmpty();
    }

    @Test
    void aSourcesWriterNeverMakesARemovedTasksStateAgain() throws IOException {
        Files.delete(paths.containerState(TASK).resolve("container.id"));
        Files.delete(paths.containerState(TASK));

        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> builds.source(TASK, "lib", TaskBuilds.SourceView.NONE))
                .isInstanceOf(IOException.class);

        assertThat(paths.containerState(TASK)).doesNotExist();
    }

    private static TaskBuilds.Seen seen(final String verdict) {
        return new TaskBuilds.Seen(
                COMMIT, verdict, List.of(), "2026-01-01T00:00:00Z", "", "0123456789ab");
    }
}
