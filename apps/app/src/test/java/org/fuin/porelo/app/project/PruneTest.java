package org.fuin.porelo.app.project;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import org.fuin.porelo.app.LegacyTaskFixture;
import org.fuin.porelo.app.PlacedFixture;
import org.fuin.porelo.app.StoppingCommandRunner;
import org.fuin.porelo.app.TaskIdentityFixture;
import org.fuin.porelo.app.account.Offer;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.mailbox.Mailbox;
import org.fuin.porelo.app.model.TaskSecrets;
import org.fuin.porelo.app.model.UpstreamRecords;
import org.fuin.porelo.app.taskstate.TaskReservations;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests for {@link Prune}, against real directories: what nothing owns is found, shown, and removed
 * only when asked, and what holds work stays unless that is asked too.
 */
class PruneTest {

    @Test
    void applyPruneRetainsAVaultOnlyScopeWhoseOwnerCannotBeProved() throws Exception {
        // Absence from the runtime is not permission to erase the only remaining task secrets.
        final PoreloContext context = context().asking(shown -> "fixture-passphrase".toCharArray());
        final String entry = TaskSecrets.PREFIX + "porelo-legacy-only/signing-key";
        context.vault()
                .write(
                        java.util.Map.of(entry, org.fuin.porelo.vault.VaultEntry.of("sentinel")),
                        "fixture-passphrase".toCharArray());
        try {
            context.openerAsking(false, new java.io.PrintWriter(java.io.Writer.nullWriter()));
            new Prune(context).run(true, false);
            assertThat(context.vault().read("fixture-passphrase".toCharArray()).keySet())
                    .as("prune retains unidentified legacy scopes")
                    .contains(entry);
        } finally {
            context.forgetTyped();
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {true, false})
    void pruningCannotGiveAnotherOwnerAHistoricalName(boolean known) throws Exception {
        final PoreloContext context = context();
        final String name = "porelo-web-app-x";
        if (known) LegacyTaskFixture.record(context, name, "web", "c0ffeec0ffee");
        else Files.createDirectories(context.paths().tasks().taskRecord(name));
        final Path state = context.paths().tasks().taskRecord(name);
        try (var paths = Files.walk(state)) {
            for (Path path : paths.toList())
                Files.setLastModifiedTime(
                        path, java.nio.file.attribute.FileTime.from(java.time.Instant.EPOCH));
        }
        new Prune(context).run(true, true);
        assertThat(state).doesNotExist();
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> new TaskReservations(context).reserve("web-app", "x", name, "other"))
                .isInstanceOfSatisfying(
                        TaskReservations.ContainerNameTaken.class,
                        taken -> {
                            assertThat(taken.ownerProject).isEqualTo(known ? "web" : null);
                            assertThat(taken.ownerTask).isEqualTo(known ? "app-x" : null);
                        });
    }

    @Test
    void aRuntimeWithoutImagesLeavesThemOutAndSaysSoAndStillTakesTheBuildContexts()
            throws Exception {
        final org.fuin.porelo.runtime.recording.BareRuntime bare =
                new org.fuin.porelo.runtime.recording.BareRuntime();
        final PoreloContext context = context().withRuntimes(settings -> bare);
        final Path build = context.paths().tasks().buildContext("gone");
        Files.createDirectories(build);

        final Prune.Result result = new Prune(context).run(true, false);

        assertThat(result.unchecked()).contains(Prune.NO_IMAGES);
        assertThat(result.removes())
                .as("its build context is this machine's file, no image")
                .extracting(Prune.Item::kind, Prune.Item::name)
                .contains(org.assertj.core.groups.Tuple.tuple("BUILD", build.toString()));
        assertThat(result.removes()).extracting(Prune.Item::kind).doesNotContain("IMAGE");
        assertThat(build).doesNotExist();
    }

    @TempDir Path dir;

    private final FakeCommandRunner runner = new FakeCommandRunner();

    private PoreloContext context() {
        return context(runner);
    }

    private PoreloContext context(final FakeCommandRunner commands) {
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_CONFIG_HOME" -> dir.resolve("config").toString();
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        return new PoreloContext(commands, new PoreloPaths(xdg, dir.resolve("bin")), arguments -> 0)
                .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {true, false})
    void anUnfinishedAttemptKeepsItsStateAndMailPastTheGrace(boolean live) throws Exception {
        final PoreloContext context = context();
        try (var claim =
                new TaskReservations(context).reserve("web", "x", "porelo-web-x", "first")) {
            final Path state = context.paths().tasks().taskRecord("porelo-web-x");
            final Path mailbox = context.paths().messaging().mailbox("porelo-web-x");
            for (Path directory : java.util.List.of(state, mailbox)) {
                Files.createDirectories(directory);
                Files.writeString(directory.resolve("sentinel"), "kept");
                try (var paths = Files.walk(directory)) {
                    for (Path path : paths.toList())
                        Files.setLastModifiedTime(
                                path,
                                java.nio.file.attribute.FileTime.from(java.time.Instant.EPOCH));
                }
            }
            if (!live) claim.close();
            new Prune(context).run(true, true);
            assertThat(state.resolve("sentinel")).exists();
            assertThat(mailbox.resolve("sentinel")).exists();
        }
    }

    /**
     * A project as September left it: a registry entry into a deleted temporary directory, and its
     * mirror.
     */
    private Path leftOver(PoreloContext context, String project) throws IOException {
        final Path registry =
                Files.createDirectories(context.paths().projects().projectRegistry())
                        .resolve(project);
        Files.writeString(registry, dir.resolve("tmp.gone/project.yml") + "\n");
        final Path mirror =
                Files.createDirectories(
                        context.paths().xdg().data().resolve("mirrors").resolve(project + ".git"));
        Files.createDirectories(context.paths().tasks().buildContext(project));
        return mirror;
    }

    @Test
    void theLockOfALiveProjectsUpstreamRecordIsNoLeftover() throws IOException {
        // Unlinked while a writer holds it, a second writer locks a new file and both write.
        final PoreloContext context = context();
        final Path mirror =
                Files.createDirectories(
                        context.paths().xdg().data().resolve("mirrors").resolve("kept.git"));
        new UpstreamRecords(context.paths().projects().upstreamRecords())
                .putCentral(
                        "kept",
                        new org.fuin.porelo.gate.UpstreamDistance.Central(
                                "up-to-date", 0, null, null),
                        mirror);
        final Path lock = context.paths().projects().upstreamRecords().resolve(".kept.lock");
        assertThat(lock).as("the fixture writes the lock the record is merged under").exists();

        final Prune.Result result = new Prune(context).run(true, false);

        assertThat(result.removes())
                .extracting(Prune.Item::name)
                .as("a live project's record lock is not offered for removal")
                .doesNotContain(lock.toString());
        assertThat(lock).as("and stays").exists();
    }

    @Test
    void anOlderLayoutTransportRecordIsNeitherReadNorMovedNorRemoved() throws IOException {
        final PoreloContext context = context();
        final Path old =
                context.paths().xdg().state().resolve("transport/scheme/addresses/gone.json");
        Files.createDirectories(old.getParent());
        Files.writeString(old, "{\"porelo-gone-x\":\"a\"}");

        new Prune(context).run(true, true);

        assertThat(old).hasContent("{\"porelo-gone-x\":\"a\"}");
    }

    @Test
    void aProjectWhoseFileIsGoneIsShownAndRemovedOnlyWithYes() throws IOException {
        final PoreloContext context = context();
        final Path mirror = leftOver(context, "gatedemo");

        final Prune.Result shown = new Prune(context).run(false, false);

        assertThat(shown.removes())
                .extracting(Prune.Item::kind, Prune.Item::name)
                .contains(org.assertj.core.groups.Tuple.tuple("PROJECT", "gatedemo"))
                .as("its build context is the project's, not listed a second time on its own")
                .doesNotContain(
                        org.assertj.core.groups.Tuple.tuple(
                                "BUILD",
                                context.paths().tasks().buildContext("gatedemo").toString()));
        assertThat(mirror).as("nothing removed without --yes").exists();

        final Prune.Result done = new Prune(context).run(true, false);

        assertThat(done.applied()).isTrue();
        assertThat(mirror).doesNotExist();
        assertThat(context.paths().projects().projectRegistry().resolve("gatedemo")).doesNotExist();
        assertThat(context.paths().tasks().buildContext("gatedemo")).doesNotExist();
        assertThat(new Prune(context).run(false, false).found())
                .as("nothing left to find")
                .isFalse();
    }

    @Test
    void aMirrorWithAPushNobodyReviewedIsKeptUntilWorkIsIncluded() throws IOException {
        final PoreloContext context = context();
        final Path mirror = leftOver(context, "gatetask");
        runner.answering("for-each-ref", "refs/porelo/incoming/shell-1\n");

        final Prune.Result kept = new Prune(context).run(true, false);

        assertThat(kept.keeps())
                .singleElement()
                .satisfies(
                        item -> {
                            assertThat(item.name()).isEqualTo("gatetask");
                            assertThat(item.holds())
                                    .contains("pushes nobody reviewed")
                                    .contains("shell-1");
                        });
        assertThat(mirror).exists();

        new Prune(context).run(true, true);

        assertThat(mirror).as("--including-work").doesNotExist();
    }

    @Test
    void theBuildLockOfAProjectThatExistsIsNeverLeftOver() throws IOException {

        // Listed as "build …/default.build.lock - its build context" while a task of 'default' ran:
        // the lock beside the context was read as a project called "default.build.lock".
        final PoreloContext context = context();
        final Path file = Files.createDirectories(dir.resolve("readable")).resolve("project.yml");
        Files.writeString(
                file,
                "project:\n  name: \"kept\"\n  security_class: \"guarded\"\n"
                        + "image:\n  from: \"ubuntu:24.04\"\n");
        Files.createDirectories(context.paths().projects().projectRegistry());
        Files.writeString(
                context.paths().projects().projectRegistry().resolve("kept"), file + "\n");
        final Path build = Files.createDirectories(context.paths().tasks().buildContext("kept"));
        final Path lock = Files.writeString(build.resolveSibling("kept.build.lock"), "");

        final Prune.Result found = new Prune(context).run(true, false);

        assertThat(
                        java.util.stream.Stream.concat(
                                        found.removes().stream(), found.keeps().stream())
                                .map(Prune.Item::name))
                .noneMatch(name -> name.contains("kept"));
        assertThat(lock).exists();
        assertThat(build).exists();
    }

    @Test
    void theBuildLockOfAProjectThatIsGoneGoesWithItsContextUnlessSomebodyHoldsIt()
            throws Exception {
        final PoreloContext context = context();
        leftOver(context, "gone");
        final Path build = context.paths().tasks().buildContext("gone");
        final Path lock = Files.writeString(build.resolveSibling("gone.build.lock"), "");

        // Held, as an image build holds it: neither it nor its context is touched while it is.
        try (java.nio.channels.FileChannel channel =
                java.nio.channels.FileChannel.open(lock, java.nio.file.StandardOpenOption.WRITE)) {
            final java.nio.channels.FileLock held = channel.lock();
            try {
                assertThat(new Prune(context).run(false, false).removes())
                        .extracting(Prune.Item::name)
                        .noneMatch(name -> name.endsWith(".build.lock"));
            } finally {
                held.release();
            }
        }

        new Prune(context).run(true, false);

        assertThat(lock).as("not held any more, it goes with its project").doesNotExist();
    }

    /**
     * A hand-written project folder whose file has no {@code project:}, registered under a name.
     */
    private Path unreadableProject(final PoreloContext context, final String project)
            throws IOException {
        final Path folder = Files.createDirectories(dir.resolve("hand").resolve(project));
        Files.writeString(folder.resolve("project.yml"), "image:\n  from: \"ubuntu:24.04\"\n");
        Files.writeString(
                Files.createDirectories(context.paths().projects().projectRegistry())
                        .resolve(project),
                folder.resolve("project.yml") + "\n");
        return folder;
    }

    @Test
    void aProjectWhoseFileDoesNotReadIsNeitherListedNorRemoved() throws IOException {
        final PoreloContext context = context();
        final Path folder = unreadableProject(context, "handmade");

        final Prune.Result shown = new Prune(context).run(false, false);
        final Prune.Result done = new Prune(context).run(true, false);

        assertThat(
                        java.util.stream.Stream.concat(
                                        shown.removes().stream(), shown.keeps().stream())
                                .map(Prune.Item::name))
                .as("an unreadable file is not an empty project")
                .doesNotContain("handmade");
        assertThat(done.removes()).extracting(Prune.Item::name).doesNotContain("handmade");
        assertThat(folder.resolve("project.yml")).as("--yes leaves it").exists();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {true, false})
    void anUnreadableFileWhereTheStartWritesItSurvivesYes(final boolean registered)
            throws IOException {
        final PoreloContext context = context();
        final Path file = context.paths().projects().defaultProjectFile("handmade");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "image:\n  from: \"ubuntu:24.04\"\n");
        final Path entry =
                Files.createDirectories(context.paths().projects().projectRegistry())
                        .resolve("handmade");
        if (registered) {
            Files.writeString(entry, file + "\n");
        }

        final Prune.Result done = new Prune(context).run(true, false);

        assertThat(done.removes()).extracting(Prune.Item::name).doesNotContain("handmade");
        assertThat(file).as("the file a start wrote is not removed").exists();
        if (registered) {
            assertThat(entry).as("nor its registry entry").exists();
        }
    }

    @Test
    void aRunningContainerTheTaskListDoesNotShowKeepsItsProjectAndIsNeverStopped()
            throws IOException {
        // No record verified it, so it counted as no running task: the project was orphaned, and
        // with --including-work its clear stopped and removed the running container.
        final StoppingCommandRunner stopping = new StoppingCommandRunner();
        final PoreloContext context = context(stopping).recognizingTasks();
        final Path mirror = leftOver(context, "web");
        stopping.answering("ps --all --format {{.Names}}", "porelo-web-x\n");
        stopping.answering(
                "ps",
                "porelo-web-x\tUp 2 minutes\t\t\tweb\tguarded\tr\t\t" + "b".repeat(64) + "\tx\n");

        final Prune.Result result = new Prune(context).run(true, true);

        assertThat(stopping.lines())
                .as("a running container is never stopped")
                .noneMatch(line -> line.startsWith("podman rm") || line.startsWith("podman stop"));
        assertThat(result.removes()).extracting(Prune.Item::name).doesNotContain("web");
        assertThat(mirror).as("its project is not orphaned").exists();
    }

    @Test
    void aProjectWithARunningTaskOrAReadableFileIsNeverOrphaned() throws IOException {
        final PoreloContext context = context();
        leftOver(context, "busy");
        runner.answering("ps --all", "porelo-busy-shell\tUp 2 minutes\t\t\tbusy\tguarded\t\t\n");
        final Path file = Files.createDirectories(dir.resolve("readable")).resolve("project.yml");
        Files.writeString(
                file,
                "project:\n  name: \"kept\"\n  security_class: \"guarded\"\n"
                        + "image:\n  from: \"ubuntu:24.04\"\n");
        Files.writeString(
                context.paths().projects().projectRegistry().resolve("kept"), file + "\n");

        final Prune.Result found = new Prune(context).run(false, false);

        assertThat(
                        java.util.stream.Stream.concat(
                                        found.removes().stream(), found.keeps().stream())
                                .map(Prune.Item::name))
                .doesNotContain("busy", "kept");
    }

    @Test
    void whatIsKeptForATaskWhoseContainerIsGoneGoesUnlessItsMailboxHoldsAMessage()
            throws IOException {
        final PoreloContext context = context();
        Files.createDirectories(context.paths().tasks().taskRecord("porelo-old-shell-1"));
        new Mailbox(context.paths().messaging().mailbox("porelo-old-shell-1")).create();
        // Left there alone, it keeps the name taken.
        final Path handIn =
                Files.createDirectories(
                        context.paths()
                                .xdg()
                                .runtime()
                                .resolve("hand-in")
                                .resolve("porelo-old-shell-1"));
        final Mailbox waiting =
                new Mailbox(context.paths().messaging().mailbox("porelo-old-shell-2"));
        waiting.create();
        Files.writeString(waiting.hold().resolve("m-1.json"), "{\"messageId\":\"m-1\"}");
        age(context.paths().xdg().state());

        final Prune.Result result = new Prune(context).run(true, false);

        assertThat(result.removes())
                .as(result.toString())
                .extracting(Prune.Item::name)
                .contains("porelo-old-shell-1");
        assertThat(context.paths().tasks().taskRecord("porelo-old-shell-1")).doesNotExist();
        assertThat(context.paths().messaging().mailbox("porelo-old-shell-1")).doesNotExist();
        assertThat(handIn).as("its hand-in folder").doesNotExist();
        assertThat(result.keeps())
                .singleElement()
                .satisfies(
                        item -> {
                            assertThat(item.name()).isEqualTo("porelo-old-shell-2");
                            assertThat(item.holds()).contains("held or refused");
                        });
        assertThat(waiting.hold().resolve("m-1.json")).exists();
    }

    @Test
    void whatIsKeptForATaskOfProjectPoreloUnderItsNewNameIsALeftoverOnceItsContainerIsGone()
            throws IOException {
        // Taken for no task by its beginning, porelo_old's records stayed for good.
        final PoreloContext context = context();
        Files.createDirectories(context.paths().tasks().taskRecord("porelo_old"));
        new Mailbox(context.paths().messaging().mailbox("porelo_old")).create();
        age(context.paths().xdg().state());

        final Prune.Result result = new Prune(context).run(true, false);

        assertThat(result.removes())
                .as(result.toString())
                .extracting(Prune.Item::name)
                .contains("porelo_old");
        assertThat(context.paths().tasks().taskRecord("porelo_old")).doesNotExist();
        assertThat(context.paths().messaging().mailbox("porelo_old")).doesNotExist();
    }

    @Test
    void aMailboxItsRemovalCouldNotDeleteIsALeftoverOnceItsNameIsRetired() throws IOException {
        // A removal retires the name though the mailbox stayed: what stayed is offered here.
        final PoreloContext context = context();
        final String container = "porelo-web-x";
        final TaskReservations reservations = new TaskReservations(context);
        try (var claim = reservations.reserve("web", "x", container, "first")) {}
        final Mailbox left = new Mailbox(context.paths().messaging().mailbox(container));
        left.create();
        reservations.retire(container);
        age(context.paths().xdg().state());

        final Prune.Result result = new Prune(context).run(true, false);

        assertThat(result.removes())
                .as(result.toString())
                .extracting(Prune.Item::name)
                .contains(container);
        assertThat(left.root()).as("the leftover went").doesNotExist();
    }

    private static Path served(final PoreloContext context, final String container)
            throws IOException {
        final Path repository =
                Files.createDirectories(context.paths().tasks().pinnedRepository(container));
        Files.writeString(repository.resolve("HEAD"), "ref: refs/heads/main\n");
        return repository;
    }

    @Test
    void aReviewersServedRepositoryLeftWithoutItsTaskIsListedAndRemovedOnlyWithYes()
            throws IOException {
        final PoreloContext context = context();
        final Path repository = served(context, "porelo-web-reviewer");
        age(context.paths().xdg().state());

        final Prune.Result preview = new Prune(context).run(false, false);

        assertThat(preview.removes())
                .as("the preview lists it: %s", preview)
                .singleElement()
                .satisfies(
                        item -> {
                            assertThat(item.name()).as("its task").isEqualTo("porelo-web-reviewer");
                            assertThat(item.what())
                                    .as("what goes")
                                    .containsExactly(
                                            "served repository of a removed reviewer task");
                        });
        assertThat(repository).as("the preview removes nothing").exists();

        final Prune.Result done = new Prune(context).run(true, false);

        assertThat(done.removes()).as("the run lists it too").hasSize(1);
        assertThat(repository).as("the repository went").doesNotExist();
    }

    @Test
    void aServedRepositoryWhoseTaskStillHasATraceIsNotListedOnItsOwn() throws IOException {
        final PoreloContext context = context();
        final Path repository = served(context, "porelo-web-reviewer");
        Files.createDirectories(context.paths().tasks().taskRecord("porelo-web-reviewer"));
        age(context.paths().xdg().state());

        final Prune.Result result = new Prune(context).run(false, false);

        assertThat(result.removes())
                .as("the task is listed once, with its repository inside: %s", result)
                .extracting(Prune.Item::what)
                .noneMatch(what -> what.contains("served repository of a removed reviewer task"));
        assertThat(repository).as("nothing is removed on a preview").exists();
    }

    @Test
    void aServedRepositoryOfATaskWhoseContainerExistsIsUntouched() throws IOException {
        final PoreloContext context = context();
        final Path repository = served(context, "porelo-web-reviewer");
        runner.answering("ps --all", "porelo-web-reviewer\n");
        age(context.paths().xdg().state());

        final Prune.Result result = new Prune(context).run(true, false);

        assertThat(result.found()).as(result.toString()).isFalse();
        assertThat(repository).as("a live task's repository stays").exists();
    }

    @Test
    void aServedRepositoryJustMadeIsNotLeftOverThoughItsTaskIsNotThereYet() throws IOException {
        final PoreloContext context = context();
        final Path repository = served(context, "porelo-web-reviewer");

        assertThat(new Prune(context).run(true, false).found()).as("found").isFalse();
        assertThat(repository).as("a pin being served now stays").exists();
    }

    @Test
    void aLinkInThePinnedDirectoryIsNeverFollowedNorDeletedThrough() throws IOException {
        final PoreloContext context = context();
        final Path outside = Files.createDirectories(dir.resolve("outside"));
        Files.writeString(outside.resolve("keep"), "mine");
        final Path pinned =
                Files.createDirectories(
                        context.paths().tasks().pinnedRepository("porelo-x").getParent());
        Files.createSymbolicLink(pinned.resolve("porelo-web-linked.git"), outside);
        age(context.paths().xdg().state());

        final Prune.Result result = new Prune(context).run(true, false);

        assertThat(result.found()).as("a link is no repository: %s", result).isFalse();
        assertThat(outside.resolve("keep")).as("what the link points at").exists();
        assertThat(Files.isSymbolicLink(pinned.resolve("porelo-web-linked.git")))
                .as("the link itself stays")
                .isTrue();
    }

    @Test
    void aTaskStartingNowIsNotLeftOverThoughItsContainerIsNotThereYet() throws IOException {
        // Its mailbox and state are made before its container: a prune at that moment must not take
        // them.
        final PoreloContext context = context();
        new Mailbox(context.paths().messaging().mailbox("porelo-p-starting")).create();

        assertThat(new Prune(context).run(true, false).found()).isFalse();
        assertThat(context.paths().messaging().mailbox("porelo-p-starting")).exists();
    }

    @Test
    void theLoginImageAndBuildContextAreNeverAProjectsLeftovers() throws IOException {
        final PoreloContext context = context();
        Files.createDirectories(context.paths().tasks().buildContext(Prune.LOGIN));
        Files.createDirectories(context.paths().tasks().buildContext("gone"));
        runner.answering("images", "localhost/porelo/porelo-login\nlocalhost/porelo/gone\n");

        final Prune.Result found = new Prune(context).run(false, false);

        assertThat(found.removes())
                .extracting(Prune.Item::name)
                .contains("porelo/gone", context.paths().tasks().buildContext("gone").toString())
                .doesNotContain(
                        "porelo/porelo-login",
                        context.paths().tasks().buildContext(Prune.LOGIN).toString());
    }

    @Test
    void aRepositorysImageBelongsToItsProject() throws IOException {

        // Taken for a project of its own, a placed project's repository image was a leftover, and
        // its next task built it again from nothing.
        final PoreloContext context = context();
        PlacedFixture.record(context, "kept");
        runner.answering(
                "images", "localhost/porelo/kept_backend\nlocalhost/porelo/gone_backend\n");
        final Path kept =
                Files.createDirectories(context.paths().tasks().buildContext("kept_backend"));
        final Path gone =
                Files.createDirectories(context.paths().tasks().buildContext("gone_backend"));

        final Prune.Result found = new Prune(context).run(false, false);

        assertThat(found.removes())
                .extracting(Prune.Item::name)
                .as("a vanished project's repository image goes, a placed one's stays")
                .contains("porelo/gone_backend", gone.toString())
                .doesNotContain("porelo/kept_backend", kept.toString());
    }

    @Test
    void aCloneLeftBesideNoRecordIsALeftoverAndAPlacedOnesIsNot() throws IOException {
        final PoreloContext context = context();
        Files.createDirectories(context.paths().projects().organizationClone("refused"));
        PlacedFixture.record(context, "kept");
        Files.createDirectories(context.paths().projects().organizationClone("kept"));

        final Prune.Result found = new Prune(context).run(true, false);

        assertThat(context.paths().projects().organizationClone("refused")).doesNotExist();
        assertThat(context.paths().projects().organizationClone("kept")).exists();
        assertThat(found.removes())
                .extracting(Prune.Item::name)
                .contains(context.paths().projects().organizationClone("refused").toString());
    }

    @Test
    void aVaultEntryIsOrphanedOnlyWhenTheTaskOrProjectItIsKeptForIsGone() {
        final Set<String> containers = Set.of("porelo-p-live");
        final Set<String> projects = Set.of("p");

        assertThat(Prune.orphanedEntry("task/porelo-p-gone/route/forge", containers, projects))
                .isTrue();
        assertThat(Prune.orphanedEntry("task/porelo-p-live/gate-token", containers, projects))
                .isFalse();
        assertThat(Prune.orphanedEntry("transport/chat/task/porelo-p-gone", containers, projects))
                .isTrue();
        assertThat(Prune.orphanedEntry("transport/chat/project/gone/plan-1", containers, projects))
                .isTrue();
        assertThat(Prune.orphanedEntry("transport/chat/project/p/plan-1", containers, projects))
                .isFalse();
        assertThat(Prune.orphanedEntry("transport/chat/account", containers, projects))
                .as("the account's, owned by no task or project")
                .isFalse();
        assertThat(Prune.orphanedEntry("grant/forge-app", containers, projects)).isFalse();
    }

    @Test
    void aTaskThatStartsWhileAPruneRunsKeepsTheTokensItKeptInTheVault() throws IOException {
        // Its container appears after the prune listed the containers, and its start keeps its
        // tokens; taken for a gone task's, they were removed, and it could not come back after a
        // reboot.
        final char[] passphrase = "correct horse".toCharArray();
        final java.util.concurrent.atomic.AtomicInteger listed =
                new java.util.concurrent.atomic.AtomicInteger();
        final FakeCommandRunner starting =
                new FakeCommandRunner() {
                    @Override
                    public org.fuin.porelo.core.process.CommandResult run(
                            final org.fuin.porelo.core.process.Command command) {
                        if (command.describe().endsWith("{{.Names}}")) {
                            return new org.fuin.porelo.core.process.CommandResult(
                                    command,
                                    0,
                                    listed.getAndIncrement() == 0 ? "" : "porelo-p-new\n",
                                    "");
                        }
                        return super.run(command);
                    }
                };
        final PoreloContext context =
                new PoreloContext(
                                starting,
                                new PoreloPaths(
                                        XdgPaths.of(
                                                name ->
                                                        switch (name) {
                                                            case "XDG_CONFIG_HOME" ->
                                                                    dir.resolve("config")
                                                                            .toString();
                                                            case "XDG_DATA_HOME" ->
                                                                    dir.resolve("data").toString();
                                                            case "XDG_STATE_HOME" ->
                                                                    dir.resolve("state").toString();
                                                            default -> null;
                                                        },
                                                dir),
                                        dir.resolve("bin")),
                                arguments -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN)
                        .asking(prompt -> passphrase.clone());
        Files.createDirectories(context.vault().path().getParent());
        TaskIdentityFixture.record(context.paths(), "porelo-p-gone", "p", "gone", "a".repeat(64));
        new TaskReservations(context).mutate("porelo-p-gone", () -> Boolean.TRUE);
        new TaskReservations(context).retire("porelo-p-gone");
        context.vault()
                .write(
                        java.util.Map.of(
                                "task/porelo-p-new/gate-token",
                                org.fuin.porelo.vault.VaultEntry.of("kept"),
                                "task/porelo-p-gone/gate-token",
                                org.fuin.porelo.vault.VaultEntry.of("left")),
                        passphrase);
        assertThat(context.openerAsking(false, new java.io.PrintWriter(new java.io.StringWriter())))
                .isPresent();

        new Prune(context).run(true, false);

        assertThat(context.vault().read(context.opener().orElseThrow()).keySet())
                .as("the starting task's tokens stay, the gone one's go")
                .containsExactly("task/porelo-p-new/gate-token");
    }

    /** Makes everything under a directory look untouched for longer than {@link Prune#SETTLED}. */
    private static void age(Path root) throws IOException {
        final java.nio.file.attribute.FileTime then =
                java.nio.file.attribute.FileTime.from(
                        java.time.Instant.now().minus(Prune.SETTLED).minusSeconds(60));
        try (java.util.stream.Stream<Path> tree = Files.walk(root)) {
            for (final Path path : tree.toList()) {
                Files.setLastModifiedTime(path, then);
            }
        }
    }

    private String prune(
            final PoreloContext context, final Offer.Asker asker, final String... arguments) {
        final PruneCommand command = new PruneCommand();
        command.setContext(context);
        command.asker = asker;
        final java.io.StringWriter out = new java.io.StringWriter();
        final picocli.CommandLine cmd = new picocli.CommandLine(command);
        cmd.setOut(new java.io.PrintWriter(out));
        cmd.setErr(new java.io.PrintWriter(out));
        cmd.execute(arguments);
        return out.toString();
    }

    @Test
    void atATerminalWhatIsListedIsOfferedToBeRemovedWithNoAsTheDefault() throws IOException {
        final PoreloContext context = context();
        final Path mirror = leftOver(context, "gatedemo");

        // It said "'porelo prune --yes' removes what would be", a second command with no decision
        // in it the first had not.
        assertThat(prune(context, question -> "")).contains("Nothing was removed");
        assertThat(mirror).as("an answer of nothing is no").exists();

        assertThat(prune(context, question -> "y")).contains("Removed:");
        assertThat(mirror).doesNotExist();
    }

    /** Makes a file named as an agent lookup's socket of a process, aged past {@link #age}. */
    private static Path lookupSocket(PoreloContext context, long pid) throws IOException {
        final Path runtime = Files.createDirectories(context.paths().xdg().runtime());
        final Path socket = runtime.resolve("porelo-agent-pi-" + pid + "-1.sock");
        Files.writeString(socket, "");
        age(runtime);
        return socket;
    }

    /** A pid no process can hold: above the kernel's limit of 2^22. */
    private static final long GONE = 9_999_999L;

    /** Init, which started before any socket a test makes. */
    private static final long BOOT = 1L;

    @Test
    void aSocketADeadLookupLeftIsRemovedAsSuchAndALiveOnesStays() throws IOException {
        // Taken for a task, it was listed, could not be removed, and doctor counted it forever.
        final PoreloContext context = context();
        final Path dead = lookupSocket(context, GONE);
        final Path live = lookupSocket(context, BOOT);

        final Prune.Result shown = new Prune(context).run(false, false);
        assertThat(shown.removes())
                .as(shown.toString())
                .singleElement()
                .satisfies(
                        item -> {
                            assertThat(item.kind()).isEqualTo("SOCKET");
                            assertThat(item.name()).isEqualTo(dead.toString());
                        });
        assertThat(shown.keeps()).as(shown.toString()).isEmpty();

        final Prune.Result done = new Prune(context).run(true, false);
        assertThat(done.keeps()).as(done.toString()).isEmpty();
        assertThat(dead).as("the dead lookup's socket goes").doesNotExist();
        assertThat(live).as("a running lookup's socket stays").exists();
    }

    @Test
    void theAnswerAtATerminalShowsWhatCouldNotBeRemoved() throws IOException {
        // It printed "Removed:" and nothing, while everything listed was still there.
        final PoreloContext context = context();
        final Path dead = lookupSocket(context, GONE);
        final Path runtime = context.paths().xdg().runtime();
        assertThat(runtime.toFile().setWritable(false))
                .as("the fixture makes the socket impossible to remove")
                .isTrue();
        try {
            final String said = prune(context, question -> "y");
            // The preview says "Would be removed"; "Removed:" heads only what an answer removed.
            assertThat(said)
                    .contains("Could not be removed:\n  socket " + dead)
                    .doesNotContain("Removed:");
        } finally {
            runtime.toFile().setWritable(true);
        }
        assertThat(dead).exists();
    }

    @Test
    void aSocketWhosePidIsInUseStaysAndSoDoesAFreshOne() throws IOException {
        // Whether the process holding the pid is the lookup that made the socket cannot be told by
        // the socket's time once the clock was set. One made just now may be a lookup starting.
        final PoreloContext context = context();
        final Path reused = lookupSocket(context, ProcessHandle.current().pid());
        Files.setLastModifiedTime(
                reused, java.nio.file.attribute.FileTime.from(java.time.Instant.EPOCH));
        final Path fresh =
                context.paths().xdg().runtime().resolve("porelo-agent-pi-" + GONE + "-2.sock");
        Files.writeString(fresh, "");

        new Prune(context).run(true, false);

        assertThat(reused).as("a socket whose pid is in use stays").exists();
        assertThat(fresh).as("a socket younger than the grace stays").exists();
    }

    @Test
    void aDanglingLinkNamedAsALookupsSocketIsRemovedNotOnlyReported() throws IOException {
        final PoreloContext context = context();
        final Path runtime = Files.createDirectories(context.paths().xdg().runtime());
        final Path link =
                Files.createSymbolicLink(
                        runtime.resolve("porelo-agent-pi-" + GONE + "-3.sock"),
                        dir.resolve("nowhere"));
        // Aged without following it, which a dangling link would refuse.
        Files.getFileAttributeView(
                        link,
                        java.nio.file.attribute.BasicFileAttributeView.class,
                        java.nio.file.LinkOption.NOFOLLOW_LINKS)
                .setTimes(
                        java.nio.file.attribute.FileTime.from(java.time.Instant.EPOCH), null, null);

        final Prune.Result done = new Prune(context).run(true, false);

        assertThat(done.removes()).extracting(Prune.Item::name).contains(link.toString());
        assertThat(Files.exists(link, java.nio.file.LinkOption.NOFOLLOW_LINKS))
                .as("what is reported removed is gone")
                .isFalse();
    }

    @Test
    void aFileInTheRuntimeDirectoryIsNeverTakenForATask() throws IOException {
        // A task's runtime state is a directory; a file of a task's shape there is someone
        // else's, and removing it as a task retired the name while the file stayed.
        final PoreloContext context = context();
        final Path runtime = Files.createDirectories(context.paths().xdg().runtime());
        final Path file = Files.writeString(runtime.resolve("porelo-web-x"), "");
        age(runtime);

        final Prune.Result shown = new Prune(context).run(false, false);

        assertThat(shown.removes()).as(shown.toString()).isEmpty();
        assertThat(shown.keeps()).as(shown.toString()).isEmpty();
        new Prune(context).run(true, false);
        assertThat(file).exists();
        assertThat(context.paths().xdg().state().resolve("task-identities"))
                .as("no name was retired for it")
                .satisfiesAnyOf(
                        path -> assertThat(path).doesNotExist(),
                        path -> assertThat(path).isEmptyDirectory());
    }

    @Test
    void withoutATerminalOrWithNoInputNothingIsAskedAndTheLineIsTodays() throws IOException {
        final PoreloContext context = context();
        final Path mirror = leftOver(context, "gatedemo");

        assertThat(prune(context, Offer.Asker.NOBODY))
                .contains("'porelo prune --yes' removes what would be");
        assertThat(prune(context, question -> "y", "--no-input"))
                .contains("'porelo prune --yes' removes what would be");
        assertThat(mirror).exists();
    }
}
