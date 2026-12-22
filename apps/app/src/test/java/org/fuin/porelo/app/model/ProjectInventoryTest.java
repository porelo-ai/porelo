package org.fuin.porelo.app.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.fuin.porelo.app.DoctorCommand;
import org.fuin.porelo.app.PlacedFixture;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.mailbox.Mailbox;
import org.fuin.porelo.app.messaging.MessageRecord;
import org.fuin.porelo.app.project.Prune;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.Sidecar;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Tests for {@link ProjectInventory}, which answers the question an interface cannot answer for
 * itself: what projects are there, and where is each one's file.
 */
class ProjectInventoryTest {

    private final FakeCommandRunner runner = new FakeCommandRunner();

    private Path root;

    private PoreloContext context(Path dir) {
        root = dir;
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        return new PoreloContext(runner, new PoreloPaths(xdg, dir.resolve("bin")), arguments -> 0)
                .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
    }

    private ProjectInventory.Parts parts(PoreloContext context) {
        final ProjectInventory.Parts real = ProjectInventory.Parts.of(context);
        return new ProjectInventory.Parts(
                real.paths(),
                real.runner(),
                real.tasks(),
                real.writtenNames(),
                real.projectFile(),
                real.images(),
                real.recipe(),
                real.limits(),
                real.mirror(),
                real.hostFiles(),
                root.resolve("host/central"),
                path -> Map.of("uid", 0, "mode", Files.isDirectory(path) ? 0040755 : 0100640),
                real.followProcesses(),
                real.projectReader());
    }

    private static ProjectInventory.Parts following(
            ProjectInventory.Parts parts, org.fuin.porelo.core.process.LinuxProcesses processes) {
        return new ProjectInventory.Parts(
                parts.paths(),
                parts.runner(),
                parts.tasks(),
                parts.writtenNames(),
                parts.projectFile(),
                parts.images(),
                parts.recipe(),
                parts.limits(),
                parts.mirror(),
                parts.hostFiles(),
                parts.centralFiles(),
                parts.centralAttributes(),
                processes,
                parts.projectReader());
    }

    @Test
    void theFixtureKeepsTheContextsProjectPlacement(@TempDir Path dir) throws IOException {
        final PoreloContext context =
                context(dir)
                        .withProjectReader(
                                ProjectReader.placing(
                                        project -> project.toBuilder().name("placed").build()));
        final Path file =
                Files.writeString(
                        dir.resolve("project.yml"),
                        """
                project:
                  name: demo
                  security_class: guarded
                image:
                  from: base
                """);

        assertThat(parts(context).projectReader().get().read(file).name()).isEqualTo("placed");
    }

    private void mirror(String name) throws IOException {
        Files.createDirectories(root.resolve("data/porelo/mirrors").resolve(name + ".git"));
    }

    /** The mirror of a repository the project names, which sits one directory down. */
    private void mirror(String project, String repository) throws IOException {
        Files.createDirectories(
                root.resolve("data/porelo/mirrors").resolve(project).resolve(repository + ".git"));
    }

    private void task(String container, String project) throws IOException {
        final Path state = root.resolve("run/porelo").resolve(container);
        Files.createDirectories(state);
        new Sidecar(
                        Sidecar.VERSION,
                        project,
                        "guarded",
                        state.resolve("r.nft").toString(),
                        state.resolve("dns.conf").toString(),
                        "/usr/bin/porelo",
                        state.toString())
                .writeTo(state.resolve("sidecar.json"));
    }

    /** One file per project, which is how the registry a task start writes is shaped. */
    private void registry(Path dir, String name, Path projectFile) throws IOException {
        final Path entry = dir.resolve("data/porelo/projects").resolve(name);
        Files.createDirectories(entry.getParent());
        Files.writeString(entry, projectFile + "\n", StandardCharsets.UTF_8);
    }

    @Test
    void aProjectSaysWhenItsLastTaskStarted(@TempDir Path dir) throws IOException {
        // False recency can make an interface offer to discard a project still in use.
        final PoreloContext context = context(dir);
        mirror("uc");
        mirror("unused");
        final String first = "2026-10-01T10:00:00Z";
        final String second = "2026-10-02T10:00:00Z";
        final String message = "2026-10-03T10:00:00Z";
        recordedTask(context, "porelo-first", "uc", first);
        recordedTask(context, "porelo-second", "uc", second);
        recordedTask(context, "porelo-other", "other", "2026-10-04T10:00:00Z");

        assertThat(lastUsed(context, "uc"))
                .as("the later durable task start survives without a running container")
                .isEqualTo(second);
        final Path record =
                new Mailbox(context.paths().messaging().mailbox("porelo-first")).record();
        Files.createDirectories(record);
        Files.writeString(
                record.resolve(MessageRecord.FILE),
                "{\"at\":\"" + message + "\",\"event\":\"delivered\"}\n");
        final Path other =
                new Mailbox(context.paths().messaging().mailbox("porelo-other")).record();
        Files.createDirectories(other);
        Files.writeString(
                other.resolve(MessageRecord.FILE),
                "{\"at\":\"2026-10-05T10:00:00Z\",\"event\":\"sent\"}\n");

        assertThat(lastUsed(context, "uc"))
                .as("a later message event wins, while another project's events do not")
                .isEqualTo(message);
        Files.writeString(
                record.resolve(MessageRecord.FILE),
                "not-json\n{\"at\":\"bad-time\"}\n" + "{\"at\":\"" + message + "\"}\n");
        assertThat(lastUsed(context, "uc"))
                .as("malformed events do not hide valid events")
                .isEqualTo(message);
        Files.delete(record.resolve(MessageRecord.FILE));
        Files.createDirectory(record.resolve(MessageRecord.FILE));
        assertThat(lastUsed(context, "uc"))
                .as("an unreadable event file leaves the durable task start visible")
                .isEqualTo(second);
        Files.writeString(
                context.paths().tasks().taskRecord("porelo-second").resolve("task.json"), "broken");
        assertThat(lastUsed(context, "uc"))
                .as("a broken task profile does not erase another task's start")
                .isEqualTo(first);
        assertThat(lastUsed(context, "unused"))
                .as("a project with no recorded use has no invented timestamp")
                .isEqualTo("");
    }

    @Test
    void theInventorysAnswerCarriesTheRecordedUse(@TempDir Path dir) throws IOException {
        // An interface must see the same use as the daemon before offering to remove a project.
        final PoreloContext context = context(dir);
        mirror("uc");
        recordedTask(context, "porelo-first", "uc", "2026-10-01T10:00:00Z");

        assertThat(
                        projectsOf(context).stream()
                                .map(project -> project.asMap(ProjectReader.plain())))
                .filteredOn(project -> "uc".equals(project.get("name")))
                .singleElement()
                .satisfies(
                        project ->
                                assertThat(project.get("lastUsed"))
                                        .as("the same instant as the inventory")
                                        .isEqualTo(lastUsed(context, "uc")));
    }

    private static Object lastUsed(PoreloContext context, String project) {
        return projectsOf(context).stream()
                .filter(one -> one.name().equals(project))
                .findFirst()
                .orElseThrow()
                .asMap(ProjectReader.plain())
                .get("lastUsed");
    }

    private static void recordedTask(
            PoreloContext context, String container, String project, String startedAt)
            throws IOException {
        final Path state = context.paths().tasks().taskRecord(container);
        Files.createDirectories(state);
        new Sidecar(
                        Sidecar.VERSION,
                        project,
                        "guarded",
                        state.resolve("r.nft").toString(),
                        state.resolve("dns.conf").toString(),
                        "/usr/bin/porelo",
                        state.toString())
                .writeTo(state.resolve("sidecar.json"));
        new org.fuin.porelo.wire.TaskProfile(
                        org.fuin.porelo.wire.TaskProfile.VERSION,
                        null,
                        org.fuin.porelo.wire.TaskMode.SHELL,
                        null,
                        null,
                        startedAt,
                        null)
                .writeTo(state);
    }

    @Test
    void saysAProjectWithAnImageCanStartWorkWithoutBuildingOne(@TempDir Path dir)
            throws IOException {

        final PoreloContext context = context(dir);
        mirror("uc");
        runner.answering("images", "porelo/uc\nporelo/other\nubuntu\n");

        assertThat(projectsOf(context))
                .singleElement()
                .satisfies(project -> assertThat(project.prepared()).isTrue());
    }

    @Test
    void saysAProjectWithNoImageWillHaveToBuildOneFirst(@TempDir Path dir) throws IOException {

        // A normal state, not a fault: it means the first task here spends minutes building before
        // anything happens, which is worth showing before somebody presses start.
        final PoreloContext context = context(dir);
        mirror("uc");
        runner.answering("images", "porelo/somethingelse\nubuntu\n");

        assertThat(projectsOf(context))
                .singleElement()
                .satisfies(project -> assertThat(project.prepared()).isFalse());
    }

    @Test
    void aRuntimeWithoutImagesLeavesThemOutAndSaysTheImageIsUnknownNotAbsent(@TempDir Path dir)
            throws IOException {

        // No image is asked about, and none is said to be missing: an interface told "absent"
        // would tell somebody to build one over a runtime that builds none.
        final PoreloContext context =
                context(dir)
                        .withRuntimes(
                                settings -> new org.fuin.porelo.runtime.recording.BareRuntime());
        mirror("uc");

        assertThat(projectsOf(context))
                .singleElement()
                .satisfies(
                        project -> {
                            assertThat(project.prepared()).isFalse();
                            assertThat(project.readiness()).isEqualTo(Readiness.UNKNOWN);
                        });
        assertThat(runner.lines())
                .as("nothing asked of podman")
                .noneMatch(line -> line.startsWith("podman"));
    }

    @Test
    void doesNotMistakeAnImageWhoseNameMerelyStartsTheSame(@TempDir Path dir) throws IOException {

        // 'porelo/uc-staging' is a different project. Matching on a prefix would mark a project
        // ready that has never been built, and the first task would then spend minutes doing what
        // an interface said was already done.
        final PoreloContext context = context(dir);
        mirror("uc");
        runner.answering("images", "porelo/uc-staging\n");

        assertThat(projectsOf(context))
                .singleElement()
                .satisfies(project -> assertThat(project.prepared()).isFalse());
    }

    @Test
    void asksPodmanForImagesOnceHoweverManyProjectsThereAre(@TempDir Path dir) throws IOException {

        // The cost the interface cannot see. It re-reads this list after every task start and every
        // approval, so a subprocess per project would turn ordinary use into a stall nothing on
        // screen explains.
        final PoreloContext context = context(dir);
        for (final String name : java.util.List.of("one", "two", "three", "four")) {
            mirror(name);
        }
        runner.answering("images", "porelo/one\n");

        assertThat(projectsOf(context)).hasSize(4);
        assertThat(runner.lines().stream().filter(line -> line.contains("image"))).hasSize(1);
    }

    @Test
    void reportsAProjectNothingHasMeasuredAsNeverCheckedRatherThanUpToDate(@TempDir Path dir)
            throws IOException {

        final PoreloContext context = context(dir);
        mirror("uc");

        assertThat(projectsOf(context))
                .singleElement()
                .satisfies(
                        project -> {
                            assertThat(project.asMap(ProjectReader.plain()))
                                    .containsEntry("behindReason", "NEVER_CHECKED");
                            assertThat(project.asMap(ProjectReader.plain()))
                                    .containsEntry("behindMeasured", "");
                        });
    }

    @Test
    void reportsWhatWasMeasuredWithTheMomentItWasTaken(@TempDir Path dir) throws IOException {

        // The age is not decoration. Without it a number has to be presented as though it were
        // current, and a stale answer that looks fresh is worse than a stale one.
        final PoreloContext context = context(dir);
        mirror("uc");
        new UpstreamRecords(context.paths().projects().upstreamRecords())
                .put(
                        "uc",
                        new org.fuin.porelo.gate.UpstreamDistance.Distance(
                                3,
                                java.time.Instant.parse("2026-09-07T17:44:30Z"),
                                org.fuin.porelo.gate.UpstreamDistance.Reason.MEASURED,
                                null));

        assertThat(projectsOf(context))
                .singleElement()
                .satisfies(
                        project ->
                                assertThat(project.asMap(ProjectReader.plain()))
                                        .containsEntry("behind", 3)
                                        .containsEntry("behindMeasured", "2026-09-07T17:44:30Z")
                                        .containsEntry("behindReason", "MEASURED"));
    }

    @Test
    void findsAProjectByItsMirrorAlone(@TempDir Path dir) throws IOException {

        // The mirror outlives every task, so it is the only durable list of names there is.
        final PoreloContext context = context(dir);
        mirror("uc");

        assertThat(projectsOf(context))
                .singleElement()
                .satisfies(
                        project -> {
                            assertThat(project.name()).isEqualTo("uc");
                            assertThat(project.mirror()).endsWith("uc.git");
                            assertThat(project.file()).isNull();
                        });
    }

    @Test
    void findsAProjectThatHasOnlyATask(@TempDir Path dir) throws IOException {

        // A task that ran without a gate leaves no mirror, and its project still exists.
        final PoreloContext context = context(dir);
        runner.answering("ps", "porelo-nogate-shell-1\tUp 4 minutes\n");
        task("porelo-nogate-shell-1", "nogate");

        assertThat(projectsOf(context))
                .singleElement()
                .satisfies(
                        project -> {
                            assertThat(project.name()).isEqualTo("nogate");
                            assertThat(project.securityClass()).isEqualTo("guarded");
                            assertThat(project.tasks()).isEqualTo(1);
                            assertThat(project.mirror()).isNull();
                        });
    }

    @Test
    void namesWhereEachProjectFileIs(@TempDir Path dir) throws IOException {

        // The one thing a client on another machine cannot work out, and what every gate method
        // takes.
        final PoreloContext context = context(dir);
        mirror("uc");
        final Path projectFile = Files.writeString(dir.resolve("project.yml"), "project:\n");
        registry(dir, "uc", projectFile);

        assertThat(projectsOf(context))
                .singleElement()
                .satisfies(project -> assertThat(project.file()).isEqualTo(projectFile.toString()));
    }

    @Test
    void reportsAFileThatHasMovedAsAbsent(@TempDir Path dir) throws IOException {

        // Handing back a path nothing can read makes the next gate call fail for a reason that
        // looks like a fault in the daemon.
        final PoreloContext context = context(dir);
        mirror("uc");
        registry(dir, "uc", dir.resolve("moved-away.yml"));

        assertThat(projectsOf(context))
                .singleElement()
                .satisfies(project -> assertThat(project.file()).isNull());
    }

    @Test
    void aProjectWhoseRecordedFileIsGoneListsNoRepository(@TempDir Path dir) throws IOException {
        // The contract's rule for a row whose file is "": startable only with repositories, which
        // such a project never lists.
        final PoreloContext context = context(dir);
        mirror("uc");
        final Path file = dir.resolve("project.yml");
        Files.writeString(file, "name: uc\n");
        registry(dir, "uc", file);
        Files.delete(file);

        assertThat(projectsOf(context))
                .singleElement()
                .satisfies(
                        project -> {
                            assertThat(project.file()).isNull();
                            assertThat(project.carried()).isFalse();
                            assertThat(project.repositories()).isEmpty();
                        });
    }

    @Test
    void countsWhatIsWaitingForReview(@TempDir Path dir) throws IOException {

        // Asked of git, not counted as files: a packed mirror keeps its refs in one file, and a
        // loose-file count would report a full queue as empty.
        final PoreloContext context = context(dir);
        mirror("uc");
        runner.answering(
                "for-each-ref", "refs/porelo/incoming/shell\nrefs/porelo/incoming/build\n");

        assertThat(projectsOf(context))
                .singleElement()
                .satisfies(project -> assertThat(project.pending()).isEqualTo(2));
    }

    @Test
    void countsWhatIsWaitingInEveryRepositoryOfTheProject(@TempDir Path dir) throws IOException {

        // A project is a unit of work over one or more repositories, and each keeps its own mirror.
        // Counting only the project's own would report a number that silently excludes repositories
        // - worse than reporting none, because a number that is there is read as the answer. The
        // fake answers the same two refs for every mirror it is asked about, so three mirrors is
        // six: what this measures is that all three were asked.
        final PoreloContext context = context(dir);
        mirror("uc");
        mirror("uc", "backend");
        mirror("uc", "web");
        runner.answering(
                "for-each-ref", "refs/porelo/incoming/shell\nrefs/porelo/incoming/build\n");

        assertThat(projectsOf(context))
                .singleElement()
                .satisfies(project -> assertThat(project.pending()).isEqualTo(6));
    }

    @Test
    void countsWhatWaitsInAProjectWithNoMirrorOfItsOwn(@TempDir Path dir) throws IOException {

        // Every repository of 'default' keeps its mirror below the project's name, and 'default'
        // has none of its own: its row said nothing waited while a task's work did.
        final PoreloContext context = context(dir);
        mirror(DefaultProject.NAME, "app");
        runner.answering("for-each-ref", "refs/porelo/incoming/app\n");

        assertThat(new ProjectInventory(parts(context)).projects())
                .filteredOn(summary -> DefaultProject.is(summary.name()))
                .singleElement()
                .satisfies(
                        project ->
                                assertThat(project.pending())
                                        .as("the push waiting in its repository's mirror")
                                        .isEqualTo(1));
    }

    @Test
    void keepsAProjectWhoseTaskAndMirrorAreBothGone(@TempDir Path dir) throws IOException {

        // It ran once and everything was removed. The file is still what an interface acts on.
        final PoreloContext context = context(dir);
        final Path projectFile = Files.writeString(dir.resolve("project.yml"), "project:\n");
        registry(dir, "ghost", projectFile);

        assertThat(projectsOf(context))
                .singleElement()
                .satisfies(
                        project -> {
                            assertThat(project.name()).isEqualTo("ghost");
                            assertThat(project.tasks()).isZero();
                            assertThat(project.file()).isEqualTo(projectFile.toString());
                        });
    }

    @Test
    void countsEveryTaskOfAProjectAndSaysHowManyAreUp(@TempDir Path dir) throws IOException {

        // Both numbers: a stopped task keeps its workspace and can be resumed, so it is not the
        // same as no task at all, and an interface showing only running ones would hide it.
        final PoreloContext context = context(dir);
        runner.answering(
                "ps",
                "porelo-uc-shell-1\tUp 4 minutes\nporelo-uc-build-2\tExited (0) 1 hour ago\n");
        task("porelo-uc-shell-1", "uc");
        task("porelo-uc-build-2", "uc");
        mirror("uc");

        assertThat(projectsOf(context))
                .singleElement()
                .satisfies(
                        project -> {
                            assertThat(project.tasks()).isEqualTo(2);
                            assertThat(project.running()).isEqualTo(1);
                            assertThat(project.mirror()).endsWith("uc.git");
                        });
    }

    @Test
    void listsAProjectWithNothingRunning(@TempDir Path dir) throws IOException {

        // The ordinary case. A list of only active projects would be empty on a machine with a
        // dozen projects on it.
        final PoreloContext context = context(dir);
        runner.answering("ps", "porelo-uc-shell-1\tExited (0) 1 hour ago\n");
        task("porelo-uc-shell-1", "uc");
        mirror("idle");

        assertThat(projectsOf(context)).hasSize(2);
        assertThat(projectsOf(context))
                .allSatisfy(project -> assertThat(project.running()).isZero());
    }

    @Test
    void sayingWhatEachRepositoryReachesAndMayUse(@TempDir Path dir) throws IOException {

        final PoreloContext context = context(dir);
        mirror("uc");
        final Path file = dir.resolve("project.yml");
        Files.writeString(
                file,
                """
                project:
                  name: "uc"
                  security_class: "guarded"
                image:
                  from: "ubuntu:24.04"
                limits:
                  memory: "16g"
                  pids: 4096
                egress:
                  sets: [maven]
                  domains: ["pub.dev"]
                repositories:
                  web:
                """);
        registry(dir, "uc", file);

        final var repositories = projectsOf(context).get(0).repositories();
        final var web =
                repositories.stream()
                        .filter(one -> one.name().equals("web"))
                        .findFirst()
                        .orElseThrow();

        // Egress and limits are the project's alone, so every repository shows the project's
        // grants and limits, each saying where it came from.
        assertThat(web.egress())
                .extracting(ProjectGrant::value, ProjectGrant::from)
                .containsExactly(
                        org.assertj.core.api.Assertions.tuple("maven", "project"),
                        org.assertj.core.api.Assertions.tuple("pub.dev", "project"));
        // The project raised both away from 8g and 2048 so that a fallback would fail this.
        assertThat(web.limits().memory()).isEqualTo("16g");
        assertThat(web.limits().memoryFrom()).isEqualTo("project");
        assertThat(web.limits().pids()).isEqualTo(4096);
        assertThat(web.limits().pidsFrom()).isEqualTo("project");

        final var own =
                repositories.stream()
                        .filter(ProjectRepositorySummary::own)
                        .findFirst()
                        .orElseThrow();
        assertThat(own.egress()).extracting(ProjectGrant::from).containsOnly("project");
        assertThat(own.limits().memory()).isEqualTo("16g");
    }

    @Test
    void eachRepositoryCarriesItsAgentAndTheNameItGoesBy(@TempDir Path dir) throws IOException {

        // An interface shows and addresses each repository's agent by this name and starts it
        // with this agent; one that built the name itself would say another than the commits do.
        final PoreloContext context = context(dir);
        mirror("uc");
        final Path file = dir.resolve("project.yml");
        Files.writeString(
                file,
                """
                project:
                  name: "uc"
                  security_class: "guarded"
                image:
                  from: "ubuntu:24.04"
                repositories:
                  backend:
                    agent: "helper"
                    nickname: "Ledger"
                  site:
                    agent: "worker"
                """);
        registry(dir, "uc", file);

        final Map<String, Map<String, Object>> byName = new java.util.HashMap<>();
        for (final ProjectRepositorySummary each : projectsOf(context).get(0).repositories()) {
            byName.put(each.name(), each.asMap());
        }

        assertThat(byName.get("backend"))
                .containsEntry("agent", "helper")
                .containsEntry("nickname", "Ledger")
                .containsEntry("goesBy", "Agent Ledger");
        assertThat(byName.get("site"))
                .as("without a nickname, the repository's name, capitalized")
                .containsEntry("agent", "worker")
                .containsEntry("nickname", "")
                .containsEntry("goesBy", "Agent Site");
        assertThat(byName.get("uc"))
                .as("the project's own repository names no agent and goes by the project's name")
                .containsEntry("agent", "")
                .containsEntry("goesBy", "Agent Uc");
    }

    /** A project this machine follows, with the file its verified clone holds. */
    private void placed(final PoreloContext context, final String name, final String content)
            throws IOException {
        PlacedFixture.record(context, name);
        final Path clone = context.paths().projects().organizationClone(name);
        Files.createDirectories(clone);
        Files.writeString(clone.resolve("project.yml"), content);
    }

    @Test
    void listsAProjectItFollowsBeforeAnythingHasRun(@TempDir Path dir) throws IOException {

        // Measured on a rented machine: an interface's dialog followed a project, the follow
        // applied, and 'Projects()' answered nothing - so the only way into a project ended at the
        // dialog that took it. The listing was assembled from mirrors, tasks and the registry, and
        // a project that has done none of those three is in none of them. A project exists here by
        // being followed, so this is the case, not an edge of it.
        final PoreloContext context = context(dir);
        placed(
                context,
                "e2e-follow",
                """
                project:
                  name: "e2e-follow"
                  security_class: "guarded"
                image:
                  from: "ubuntu:24.04"
                repositories:
                  backend:
                    upstream: "git@nowhere.invalid:acme/backend.git"
                """);

        final var projects = projectsOf(context);

        assertThat(projects).extracting(ProjectSummary::name).containsExactly("e2e-follow");
        // With the file its clone holds, which is what every gate call over the socket takes.
        assertThat(projects.get(0).file())
                .isEqualTo(
                        context.paths()
                                .projects()
                                .organizationClone("e2e-follow")
                                .resolve("project.yml")
                                .toString());
        // And with the repositories that file names, so the interface can offer the choice a task
        // start demands.
        assertThat(projects.get(0).repositories())
                .extracting(ProjectRepositorySummary::name)
                .containsExactly("e2e-follow", "backend");
    }

    @Test
    void showsTheClassOfTheFileInForceNotOfATaskStartedUnderAnEarlierOne(@TempDir Path dir)
            throws IOException {

        // A placed project made online kept saying guarded, the class its old tasks had been
        // started with, and a person asked whether the new file had been refused.
        final PoreloContext context = context(dir);
        runner.answering("ps", "porelo-uc-writer\tExited (0) 1 hour ago\n");
        task("porelo-uc-writer", "uc");
        placed(
                context,
                "uc",
                """
                project:
                  name: "uc"
                  security_class: "online"
                  upstream: "git@example.com:x/uc.git"
                image:
                  from: "ubuntu:24.04"
                """);

        assertThat(projectsOf(context))
                .singleElement()
                .satisfies(
                        project -> {
                            assertThat(project.securityClass())
                                    .as("the file's, which a new task starts with")
                                    .isEqualTo("online");
                            assertThat(project.tasks()).isEqualTo(1);
                        });
    }

    @Test
    void namesTheVerifiedCloneRatherThanWhereATaskLastRanFromIt(@TempDir Path dir)
            throws IOException {

        // The two can differ, and only one of them was checked against a pinned key.
        final PoreloContext context = context(dir);
        final Path local = dir.resolve("somewhere-else.yml");
        final String file =
                """
                project:
                  name: "uc"
                  security_class: "guarded"
                image:
                  from: "ubuntu:24.04"
                """;
        Files.writeString(local, file);
        registry(dir, "uc", local);
        placed(context, "uc", file);

        assertThat(projectsOf(context))
                .singleElement()
                .satisfies(
                        project ->
                                assertThat(project.file())
                                        .isEqualTo(
                                                context.paths()
                                                        .projects()
                                                        .organizationClone("uc")
                                                        .resolve("project.yml")
                                                        .toString()));
    }

    /**
     * Returns the projects the test made: 'default', which every machine has, is listed first
     * everywhere and has a test of its own.
     */
    private static java.util.List<ProjectSummary> projectsOf(PoreloContext context) {
        return new ProjectInventory(ProjectInventory.Parts.of(context))
                .projects().stream().filter(summary -> !DefaultProject.is(summary.name())).toList();
    }

    @Test
    void defaultIsAlwaysListedFirstGuardedAndWithoutARepositoryOfItsOwn(@TempDir final Path dir) {
        final PoreloContext context = context(dir);

        assertThat(new ProjectInventory(parts(context)).projects())
                .first()
                .satisfies(
                        summary -> {
                            assertThat(summary.name()).isEqualTo(DefaultProject.NAME);
                            assertThat(summary.securityClass()).isEqualTo("guarded");
                            assertThat(summary.repositories()).isEmpty();
                        });
    }

    /** A host's files, as root writes them: a person's list, and a project's own file. */
    private Path hostFiles(Path dir, String project) throws IOException {
        final Path files = dir.resolve("host/projects");
        Files.createDirectories(files);
        final Path persons = files.resolveSibling("persons");
        Files.createDirectories(persons);
        Files.writeString(
                persons.resolve(System.getProperty("user.name") + ".json"),
                "{\"projects\": [\"" + project + "\"]}");
        Files.writeString(
                files.resolve(project + ".json"),
                """
                {"project": "%s", "revision": "56420b3", "address": "git@forge.example:acme/%s.git",
                 "fetch_from": null,
                 "signing_keys": [{"login": "alice", "role": "admin", "key": "ssh-ed25519 AAAA",
                                   "valid_from": "2026-11-02", "valid_until": "2028-11-02",
                                   "revoked_since": null}],
                 "homeserver": null, "room": null}
                """
                        .formatted(project, project));
        final Path central = Files.createDirectories(files.resolveSibling("central"));
        Files.writeString(
                central.resolve(project + ".json"),
                """
                {"project":"%s","read_at":"2026-11-09T10:00:00Z","repositories":[]}
                """
                        .formatted(project));
        return files;
    }

    @Test
    void aProjectTheHostCarriesIsListedBeforeItsFirstStart(@TempDir Path dir) throws IOException {
        ProjectInventory.Parts parts = parts(context(dir)).withHostFiles(hostFiles(dir, "carried"));

        final ProjectSummary row =
                new ProjectInventory(parts)
                        .projects().stream()
                                .filter(each -> each.name().equals("carried"))
                                .findFirst()
                                .orElseThrow();

        assertThat(row.carried()).isTrue();
        assertThat(row.file()).isNull();
        assertThat(row.asMap(ProjectReader.plain()))
                .containsEntry("carried", true)
                .containsEntry("file", "");
        // A list never takes: taking fetches, and on a host replaces the person's forge token.
        assertThat(runner.lines())
                .noneMatch(line -> line.contains("git ") || line.contains("sudo"));
    }

    private ProjectSummary row(final ProjectInventory.Parts parts, final String name) {
        return new ProjectInventory(parts)
                .projects().stream()
                        .filter(each -> each.name().equals(name))
                        .findFirst()
                        .orElseThrow();
    }

    @Test
    void aProjectTakenHereIsNoLongerCarried(@TempDir Path dir) throws IOException {
        final PoreloContext context = context(dir);
        ProjectInventory.Parts parts = parts(context).withHostFiles(hostFiles(dir, "taken"));
        PlacedFixture.record(context, "taken");
        final Path clone = context.paths().projects().organizationClone("taken");
        Files.createDirectories(clone);
        Files.writeString(clone.resolve("project.yml"), "project:\n");

        final ProjectSummary row = row(parts, "taken");

        assertThat(row.carried()).isFalse();
        assertThat(row.file()).isEqualTo(clone.resolve("project.yml").toString());
    }

    @Test
    void aFileOfTheSameNameWrittenHereIsNotTheCarriedProjects(@TempDir Path dir)
            throws IOException {
        ProjectInventory.Parts parts =
                parts(context(dir)).withHostFiles(hostFiles(dir, "shadowed"));
        registry(dir, "shadowed", Files.writeString(dir.resolve("project.yml"), "project:\n"));

        final ProjectSummary row = row(parts, "shadowed");

        assertThat(row.carried()).isTrue();
        assertThat(row.file()).isNull();
    }

    @Test
    void measuringItsDistanceKeepsWhatARowHolds() {
        final ProjectSummary carried =
                ProjectSummary.builder()
                        .name("foo")
                        .securityClass(null)
                        .file(null)
                        .mirror(null)
                        .pending(0)
                        .tasks(0)
                        .running(0)
                        .build()
                        .asCarried()
                        .lastUsed("2026-11-04T00:00:00Z");

        final ProjectSummary measured =
                carried.behind(org.fuin.porelo.gate.UpstreamDistance.Distance.neverChecked());

        assertThat(measured.carried()).isTrue();
        assertThat(measured.lastUsed()).isEqualTo("2026-11-04T00:00:00Z");
    }

    @Test
    void aCarriedProjectIsNotSaidToHaveAnUnreadableFile() {
        final ProjectSummary project =
                ProjectSummary.builder()
                        .name("foo")
                        .securityClass(null)
                        .file(null)
                        .mirror(null)
                        .pending(0)
                        .tasks(0)
                        .running(0)
                        .build();

        assertThat(DoctorCommand.repositories(project)).isEqualTo("(file unreadable)");
        assertThat(DoctorCommand.repositories(project.asCarried()))
                .as("it has no file here yet, which is what carrying means")
                .isEqualTo("(on this host, not started here yet)");
    }

    @Test
    void aCarriedProjectIsNoLeftover() {
        final ProjectSummary carried =
                ProjectSummary.builder()
                        .name("foo")
                        .securityClass(null)
                        .file(null)
                        .mirror(null)
                        .pending(0)
                        .tasks(0)
                        .running(0)
                        .build()
                        .asCarried();

        assertThat(Prune.orphaned(carried, java.util.Set.of())).isFalse();
    }

    @Test
    void aCarriedProjectIsTheOrganizationsToRemove(@TempDir Path dir) throws IOException {
        final PoreloContext context = context(dir);
        final OrganizationProjects projects =
                new OrganizationProjects(
                        context.paths().projects().organizationProjects(), hostFiles(dir, "foo"));

        assertThat(projects.organizations("foo")).isTrue();
        assertThat(projects.organizations("other")).isFalse();
    }

    @Test
    void aMachineThatIsNoHostCarriesNothing(@TempDir Path dir) throws IOException {
        ProjectInventory.Parts parts =
                parts(context(dir)).withHostFiles(dir.resolve("no-such-host/projects"));

        assertThat(new ProjectInventory(parts).projects())
                .extracting(ProjectSummary::name)
                .containsExactly(DefaultProject.NAME);
        assertThat(new ProjectInventory(parts).projects()).noneMatch(ProjectSummary::carried);
    }

    /** A project of four repositories, each but one with a copy the host's forge can keep. */
    private static final String FOUR =
            """
            project:
              name: "quad"
              security_class: "guarded"
            image:
              from: "ubuntu:24.04"
            repositories:
              backend:
                upstream: "git@forge.example:acme/backend.git"
                central: "git@forge.example:acme/backend.git"
              web:
                upstream: "git@forge.example:acme/web.git"
                central: "git@forge.example:acme/web.git"
              docs:
                upstream: "git@forge.example:acme/docs.git"
                central: "git@forge.example:acme/docs.git"
              site:
                upstream: "git@forge.example:acme/site.git"
            """;

    /** A host's files carrying some repositories of a project, as root writes them. */
    private Path hostFiles(Path dir, String project, String... repositories) throws IOException {
        final Path files = hostFiles(dir, project);
        final String named =
                java.util.Arrays.stream(repositories)
                        .map(each -> "\"" + each + "\"")
                        .collect(java.util.stream.Collectors.joining(", "));
        final Path file = files.resolve(project + ".json");
        final String written = Files.readString(file);
        Files.writeString(
                file,
                written.replace(
                        "\"homeserver\": null",
                        "\"repositories\": [" + named + "], \"homeserver\": null"));
        return files;
    }

    private static Map<String, Map<String, Object>> byName(ProjectSummary row) {
        final Map<String, Map<String, Object>> found = new java.util.HashMap<>();
        for (final ProjectRepositorySummary each : row.repositories()) {
            found.put(each.name(), each.asMap());
        }
        return found;
    }

    private void central(ProjectInventory.Parts parts, String state, String extra)
            throws IOException {
        Files.createDirectories(parts.centralFiles());
        Files.writeString(
                parts.centralFiles().resolve("quad.json"),
                """
                {"project":"quad","read_at":"2026-11-09T10:00:00Z","state":"%s",
                 "why":"backend: waits for a central token","repositories":[]%s}
                """
                        .formatted(state, extra));
    }

    // A daemon row must carry progress without offering work against unfinished copies.
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void takingRowsCarryCountsOnlyWhileTheFollowIsLive(boolean counted, @TempDir Path dir)
            throws Exception {
        ProjectInventory.Parts parts =
                parts(context(dir)).withHostFiles(hostFiles(dir, "quad", "backend"));
        central(
                parts,
                "taking",
                (counted ? ",\"taking_done\":1,\"taking_total\":3" : "")
                        + ",\"taking_since\":\"2026-11-09T10:01:00Z\",\"taking_pid\":123,\"taking_pid_start\":456,\"taking_boot\":\"12345678-1234-1234-1234-123456789abc\"");
        final var live = new java.util.concurrent.atomic.AtomicBoolean(true);
        parts =
                following(
                        parts,
                        new org.fuin.porelo.core.process.LinuxProcesses(
                                path -> {
                                    if (path.toString().endsWith("boot_id"))
                                        return "12345678-1234-1234-1234-123456789abc";
                                    if (!live.get())
                                        throw new java.nio.file.NoSuchFileException(
                                                path.toString());
                                    return "123 (host (follow)) S " + "0 ".repeat(18) + "456 0";
                                }));
        {
            final var project = row(parts, "quad");
            assertThat(project.asMap(ProjectReader.plain()))
                    .as("the serialized project carries live progress")
                    .containsEntry("hostState", "taking")
                    .containsEntry("hostTakingSince", "2026-11-09T10:01:00Z")
                    .containsEntry("carried", false)
                    .doesNotContainKeys(
                            "taking_pid",
                            "taking_pid_start",
                            "taking_boot",
                            "hostTakingPid",
                            "hostTakingPidStart",
                            "hostTakingBoot");
            if (counted)
                assertThat(project.asMap(ProjectReader.plain()))
                        .containsEntry("hostTakingDone", 1)
                        .containsEntry("hostTakingTotal", 3);
            else
                assertThat(project.asMap(ProjectReader.plain()))
                        .doesNotContainKeys("hostTakingDone", "hostTakingTotal");
            assertThat(project.repositories())
                    .allSatisfy(
                            repository ->
                                    assertThat(repository.asMap())
                                            .containsEntry("hostState", "taking")
                                            .containsEntry("carriedHere", false));
        }
        live.set(false);
        assertThat(row(parts, "quad").asMap(ProjectReader.plain()))
                .containsEntry("hostState", "cannot-say")
                .doesNotContainKeys("hostTakingDone", "hostTakingTotal", "hostTakingSince");
        central(parts, "carried", "");
        assertThat(row(parts, "quad").asMap(ProjectReader.plain()))
                .containsEntry("hostState", "carried")
                .doesNotContainKeys("hostTakingDone", "hostTakingTotal", "hostTakingSince");
    }

    // A waiting host must not offer a task against a repository it has not copied.
    @Test
    void aPlacedWaitingProjectAndItsRepositoriesAreNotCarried(@TempDir Path dir)
            throws IOException {
        final PoreloContext context = context(dir);
        ProjectInventory.Parts parts =
                parts(context).withHostFiles(hostFiles(dir, "quad", "backend", "web"));
        placed(context, "quad", FOUR);
        central(parts, "waiting-for-token", "");

        final var project = row(parts, "quad");
        assertThat(project.asMap(ProjectReader.plain()))
                .containsEntry("hostState", "waiting-for-token")
                .containsEntry("hostWhy", "backend: waits for a central token");
        assertThat(project.repositories())
                .isNotEmpty()
                .allSatisfy(
                        repository ->
                                assertThat(repository.asMap())
                                        .containsEntry("hostState", "waiting-for-token")
                                        .containsEntry(
                                                "hostWhy", "backend: waits for a central token")
                                        .containsEntry("carriedHere", false)
                                        .doesNotContainKeys("ahead", "central"));
    }

    // Withholding carrying must not erase waiting rows or make a hosted project disposable.
    @Test
    void anUntakenWaitingProjectKeepsItsRows(@TempDir Path dir) throws IOException {
        ProjectInventory.Parts parts =
                parts(context(dir)).withHostFiles(hostFiles(dir, "quad", "backend", "web"));
        central(parts, "waiting-for-token", "");
        final var project = row(parts, "quad");
        assertThat(project.carried()).isFalse();
        assertThat(project.repositories())
                .hasSize(2)
                .allSatisfy(
                        repository ->
                                assertThat(repository.asMap())
                                        .containsEntry("carriedHere", false)
                                        .containsEntry("hostState", "waiting-for-token"));
        assertThat(Prune.orphaned(project, java.util.Set.of())).isFalse();
    }

    // A new host state must not silently restore placement's optimistic carrying claim.
    @Test
    void anUnknownHostStateWithholdsCarrying(@TempDir Path dir) throws IOException {
        final PoreloContext context = context(dir);
        ProjectInventory.Parts parts =
                parts(context).withHostFiles(hostFiles(dir, "quad", "backend"));
        placed(context, "quad", FOUR);
        central(parts, "future-state", "");
        final var project = row(parts, "quad");
        assertThat(project.asMap(ProjectReader.plain())).containsEntry("hostState", "cannot-say");
        assertThat(project.asMap(ProjectReader.plain()).get("hostWhy"))
                .asString()
                .contains("state", "future-state");
        assertThat(project.repositories())
                .allSatisfy(
                        repository ->
                                assertThat(repository.asMap()).containsEntry("carriedHere", false));
    }

    // A carried project must not vouch for a repository whose own migration failed.
    @Test
    void repositoryStatusCanOnlyWithholdPlacement(@TempDir Path dir) throws IOException {
        final PoreloContext context = context(dir);
        ProjectInventory.Parts parts =
                parts(context).withHostFiles(hostFiles(dir, "quad", "backend"));
        placed(context, "quad", FOUR);
        central(
                parts,
                "carried",
                """
                ,"host_repositories":[{"repository":"backend","state":"waiting","why":"migration failed"},
                 {"repository":"docs","state":"taken"}]
                """);
        final var rows = byName(row(parts, "quad"));
        assertThat(rows.get("backend"))
                .containsEntry("carriedHere", false)
                .containsEntry("hostState", "waiting")
                .containsEntry("hostWhy", "migration failed");
        assertThat(rows.get("docs")).containsEntry("carriedHere", false);
    }

    @Test
    void aRepositoryTheHostsFileDoesNotCarryIsNotCarriedHere(@TempDir Path dir) throws IOException {
        // A client offering a start on a repository this host does not carry sends work past the
        // host's push judge, or to nowhere.
        final PoreloContext context = context(dir);
        ProjectInventory.Parts parts =
                parts(context).withHostFiles(hostFiles(dir, "quad", "backend", "web", "site"));
        placed(context, "quad", FOUR);

        final Map<String, Map<String, Object>> rows = byName(row(parts, "quad"));

        assertThat(rows.get("backend"))
                .as("named by the host's file, with a copy on its forge")
                .containsEntry("carriedHere", true);
        assertThat(rows.get("web"))
                .as("named by the host's file, with a copy on its forge")
                .containsEntry("carriedHere", true);
        assertThat(rows.get("docs"))
                .as("the host's file does not name it")
                .containsEntry("carriedHere", false);
        assertThat(rows.get("site"))
                .as("named, but with no central the host's forge keeps no copy of it")
                .containsEntry("carriedHere", false);
        assertThat(rows.get("quad"))
                .as("the project's own repository goes with the project the host carries")
                .containsEntry("carriedHere", true);
    }

    @Test
    void centralIsSaidOnlyOfARepositoryThisHostCarries(@TempDir Path dir) throws IOException {
        // Recorded while it was carried, an answer shown after the host dropped it, or off a host,
        // tells a person their work is at central through a copy nobody keeps.
        final PoreloContext context = context(dir);
        ProjectInventory.Parts parts =
                parts(context).withHostFiles(hostFiles(dir, "quad", "backend"));
        placed(context, "quad", FOUR);
        final UpstreamRecords records =
                new UpstreamRecords(context.paths().projects().upstreamRecords());
        for (final String each : java.util.List.of("quad.backend", "quad.docs")) {
            records.putCentral(
                    each,
                    new org.fuin.porelo.gate.UpstreamDistance.Central(
                            "ahead", 2, java.time.Instant.parse("2026-11-09T10:00:00Z"), null),
                    dir);
        }

        final Map<String, Map<String, Object>> rows = byName(row(parts, "quad"));

        assertThat(rows.get("backend"))
                .as("carried here: what the host said of it")
                .containsEntry("central", "ahead")
                .containsEntry("ahead", 2);
        assertThat(rows.get("docs"))
                .as("no longer carried: nothing of central")
                .doesNotContainKeys("central", "ahead", "aheadMeasured", "centralWhy");

        parts = parts.withHostFiles(dir.resolve("no-such-host/projects"));
        assertThat(row(parts, "quad").repositories())
                .as("off a host: nothing of central")
                .allSatisfy(
                        each ->
                                assertThat(each.asMap())
                                        .doesNotContainKeys(
                                                "central", "ahead", "aheadMeasured", "centralWhy"));
    }

    @Test
    void aProjectCarriedWholeCarriesEveryRepositoryWithACopy(@TempDir Path dir) throws IOException {
        final PoreloContext context = context(dir);
        ProjectInventory.Parts parts = parts(context).withHostFiles(hostFiles(dir, "quad"));
        placed(context, "quad", FOUR);

        final Map<String, Map<String, Object>> rows = byName(row(parts, "quad"));

        assertThat(rows.get("docs"))
                .as("a host file naming no repository carries the whole project")
                .containsEntry("carriedHere", true);
        assertThat(rows.get("site"))
                .as("no central, so no copy on the host's forge")
                .containsEntry("carriedHere", false);
    }

    @Test
    void offAHostNoRepositoryIsSaidToBeCarriedOrNot(@TempDir Path dir) throws IOException {
        final PoreloContext context = context(dir);
        ProjectInventory.Parts parts =
                parts(context).withHostFiles(dir.resolve("no-such-host/projects"));
        placed(context, "quad", FOUR);

        assertThat(row(parts, "quad").repositories())
                .as("a machine that is no host of the project has nothing to say of carrying")
                .isNotEmpty()
                .allSatisfy(each -> assertThat(each.asMap()).doesNotContainKey("carriedHere"));
    }

    @Test
    void aHostFileThatDoesNotReadSaysNothingOfCarrying(@TempDir Path dir) throws IOException {
        final PoreloContext context = context(dir);
        ProjectInventory.Parts parts = parts(context).withHostFiles(hostFiles(dir, "quad"));
        Files.writeString(parts.hostFiles().resolve("quad.json"), "{not json");
        placed(context, "quad", FOUR);

        assertThat(row(parts, "quad").repositories())
                .as("a file that does not read is no answer, neither carried nor not")
                .isNotEmpty()
                .allSatisfy(each -> assertThat(each.asMap()).doesNotContainKey("carriedHere"));
    }

    @Test
    void aProjectWhoseHostFileIsHereIsHostedHereAndNowhereElse(@TempDir Path dir)
            throws IOException {
        final PoreloContext context = context(dir);
        ProjectInventory.Parts parts = parts(context).withHostFiles(hostFiles(dir, "quad"));
        placed(context, "quad", FOUR);

        assertThat(row(parts, "quad").asMap(ProjectReader.plain()))
                .as("the host's file for the project is here and reads")
                .containsEntry("hostedHere", true);

        parts = parts.withHostFiles(dir.resolve("no-such-host/projects"));
        assertThat(row(parts, "quad").asMap(ProjectReader.plain()))
                .as("no host file here: this machine is no host of the project")
                .containsEntry("hostedHere", false);
    }

    @Test
    void aHostFileThatDoesNotReadIsStillHostedHere(@TempDir Path dir) throws IOException {
        final PoreloContext context = context(dir);
        ProjectInventory.Parts parts = parts(context).withHostFiles(hostFiles(dir, "quad"));
        Files.writeString(parts.hostFiles().resolve("quad.json"), "{not json");
        placed(context, "quad", FOUR);

        assertThat(row(parts, "quad").asMap(ProjectReader.plain()))
                .as("the file is here though it does not read, and says why beside it")
                .containsEntry("hostedHere", true)
                .containsKey("hostFileError");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void oneBadHostFileKeepsItsErrorAndEveryOtherProject(boolean invalidUtf8, @TempDir Path dir)
            throws IOException {
        // An interface must keep the healthy project and say why the broken one cannot answer.
        ProjectInventory.Parts parts = parts(context(dir)).withHostFiles(hostFiles(dir, "demo"));
        hostFiles(dir, "other");
        Files.writeString(
                parts.hostFiles()
                        .resolveSibling("persons")
                        .resolve(System.getProperty("user.name") + ".json"),
                "{\"projects\": [\"demo\", \"other\"]}");
        final Path broken = parts.hostFiles().resolve("demo.json");
        if (invalidUtf8) {
            Files.write(broken, new byte[] {(byte) 0xc3, 0x28});
        } else {
            Files.writeString(broken, "{not json");
        }

        final var projects = new ProjectInventory(parts).projects();

        assertThat(projects)
                .as("all known projects remain listed")
                .extracting(ProjectSummary::name)
                .containsExactly("default", "demo", "other");
        final var bad = projects.get(1);
        assertThat(bad.asMap(ProjectReader.plain()).get("hostFileError"))
                .as("the wire row identifies the file and failure")
                .asString()
                .contains(broken.toString(), "does not read");
        assertThat(bad.carried()).as("a failed read cannot authorize carrying").isFalse();
        final var good = projects.get(2);
        assertThat(good.carried()).as("the healthy project is carried as usual").isTrue();
        assertThat(good.asMap(ProjectReader.plain()))
                .as("a healthy host file has no error")
                .doesNotContainKey("hostFileError");
        assertThat(projects.getFirst().asMap(ProjectReader.plain()))
                .as("off a host the error is absent")
                .doesNotContainKey("hostFileError");
    }

    @Test
    void aPersonsUnreadableProjectListHidesNoProjectOfThisMachine(@TempDir Path dir)
            throws IOException {
        // The window's whole list must not fail over the person's own file; the command says it.
        ProjectInventory.Parts parts = parts(context(dir)).withHostFiles(hostFiles(dir, "other"));
        Files.writeString(
                parts.hostFiles()
                        .resolveSibling("persons")
                        .resolve(System.getProperty("user.name") + ".json"),
                "{\"projects\": false}");

        assertThat(new ProjectInventory(parts).projects())
                .as("this machine's projects are listed; no host row is claimed")
                .extracting(ProjectSummary::name)
                .containsExactly("default");
    }

    @Test
    void eachRepositoryCountsItsOwnTasks(@TempDir Path dir) throws IOException {
        // Counted against the wrong repository, a client tells a person a repository is idle while
        // its task still holds work.
        final PoreloContext context = context(dir);
        placed(context, "quad", FOUR);
        runner.answering(
                "ps",
                String.join(
                                "\n",
                                "porelo-quad-one-1\tUp 4 minutes\t\t\tquad\tguarded\tbackend\t",
                                "porelo-quad-two-2\tExited (0) 1 hour ago\t\t\tquad\tguarded"
                                        + "\tbackend\t",
                                "porelo-quad-three-3\tUp 2 minutes\t\t\tquad\tguarded\t\t",
                                "porelo-quad-four-4\tUp 1 minute\t\t\tquad\tguarded\tgone\t")
                        + "\n");
        for (final String each :
                java.util.List.of(
                        "porelo-quad-one-1",
                        "porelo-quad-two-2",
                        "porelo-quad-three-3",
                        "porelo-quad-four-4")) {
            task(each, "quad");
        }
        ProjectInventory.Parts parts =
                parts(context).withHostFiles(dir.resolve("no-such-host/projects"));

        final ProjectSummary project = row(parts, "quad");
        final Map<String, Map<String, Object>> rows = byName(project);

        assertThat(rows.get("backend"))
                .as("two tasks on it, one of them up")
                .containsEntry("tasks", 2)
                .containsEntry("running", 1);
        assertThat(rows.get("quad"))
                .as("a task naming no repository works on the project's own")
                .containsEntry("tasks", 1)
                .containsEntry("running", 1);
        assertThat(rows.get("web"))
                .as("no task on it")
                .containsEntry("tasks", 0)
                .containsEntry("running", 0);
        assertThat(project.tasks())
                .as("a task of a repository the file no longer names stays on the project")
                .isEqualTo(4);
    }

    @Test
    void aCarriedProjectShowsTheRepositoriesItsHostCarriesBeforeItIsTaken(@TempDir Path dir)
            throws IOException {
        // Before a take there is no file, so without the host's own list a host's page shows a
        // project of no repositories at all.
        ProjectInventory.Parts parts =
                parts(context(dir)).withHostFiles(hostFiles(dir, "carried", "backend", "web"));

        final ProjectSummary row = row(parts, "carried");

        assertThat(row.carried()).as("not taken here yet").isTrue();
        assertThat(row.repositories())
                .extracting(ProjectRepositorySummary::name)
                .as("what the host's file names")
                .containsExactlyInAnyOrder("backend", "web");
        assertThat(row.repositories())
                .as("carried here, and nothing measured or mirrored before a take")
                .allSatisfy(
                        each ->
                                assertThat(each.asMap())
                                        .containsEntry("carriedHere", true)
                                        .containsEntry("mirror", "")
                                        .containsEntry("behindReason", "NEVER_CHECKED")
                                        .doesNotContainKey("ahead"));
        assertThat(runner.lines())
                .as("a listing fetches nothing")
                .noneMatch(line -> line.contains("git ") || line.contains("sudo"));
    }

    @Test
    void aTakenProjectWhoseFileIsGoneListsNoRepository(@TempDir Path dir) throws IOException {
        // Empty says the file could not be read; the host's list in its place hides that.
        final PoreloContext context = context(dir);
        ProjectInventory.Parts parts =
                parts(context).withHostFiles(hostFiles(dir, "quad", "backend"));
        placed(context, "quad", FOUR);
        Files.delete(context.paths().projects().organizationClone("quad").resolve("project.yml"));

        final ProjectSummary row = row(parts, "quad");

        assertThat(row.carried()).as("taken here").isFalse();
        assertThat(row.repositories()).as("its file does not read").isEmpty();
    }

    @Test
    void aCarriedProjectNotTakenYetShowsNothingMeasuredWhateverIsRecorded(@TempDir Path dir)
            throws IOException {
        // A record left by an earlier take is of a mirror and an answer that are gone.
        final PoreloContext context = context(dir);
        ProjectInventory.Parts parts =
                parts(context).withHostFiles(hostFiles(dir, "carried", "backend"));
        final Path records = context.paths().projects().upstreamRecords();
        Files.createDirectories(records);
        Files.writeString(
                records.resolve(UpstreamRecords.key("carried", "backend")),
                "MEASURED\t2\t2026-11-09T10:00:00Z\t\t\t1\t2026-11-09T10:05:00Z\tahead\t\n");

        assertThat(row(parts, "carried").repositories())
                .as("nothing measured before a take")
                .singleElement()
                .satisfies(
                        each ->
                                assertThat(each.asMap())
                                        .containsEntry("behindReason", "NEVER_CHECKED")
                                        .doesNotContainKeys("ahead", "central"));
    }

    @Test
    void aRepositoryReadsHowFarAheadItWasLastMeasured(@TempDir Path dir) throws IOException {
        // Ahead absent and ahead 0 are different sentences: 0 says nothing waits to reach central.
        final PoreloContext context = context(dir);
        placed(context, "quad", FOUR);
        final Path records = context.paths().projects().upstreamRecords();
        Files.createDirectories(records);
        Files.writeString(
                records.resolve(UpstreamRecords.key("quad", "backend")),
                "MEASURED\t2\t2026-11-09T10:00:00Z\t\t\t1\t2026-11-09T10:05:00Z\tahead\t\n");
        Files.writeString(
                records.resolve(UpstreamRecords.key("quad", "web")),
                "MEASURED\t0\t2026-11-09T10:00:00Z\t\t\n");
        ProjectInventory.Parts parts = parts(context);
        // A host carrying the whole project; off one nothing of central is said.
        parts = parts.withHostFiles(hostFiles(dir, "quad"));

        final Map<String, Map<String, Object>> rows = byName(row(parts, "quad"));

        assertThat(rows.get("backend"))
                .as("the record's sixth column, with the moment it was measured")
                .containsEntry("ahead", 1)
                .containsEntry("aheadMeasured", "2026-11-09T10:05:00Z")
                .containsEntry("central", "ahead")
                .containsEntry("behind", 2);
        assertThat(rows.get("web"))
                .as("a record of five columns measured no ahead, which is not 0")
                .doesNotContainKeys("ahead", "aheadMeasured", "central", "centralWhy");
        assertThat(rows.get("docs"))
                .as("nothing measured")
                .doesNotContainKeys("ahead", "aheadMeasured");
    }
}
