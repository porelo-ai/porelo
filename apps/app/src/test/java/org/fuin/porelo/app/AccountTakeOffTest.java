package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.fuin.porelo.app.account.FileLocks;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.UnhandedWork;
import org.fuin.porelo.app.taskstate.TaskReservations;
import org.fuin.porelo.app.vault.AgentLogin;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.contracts.daemon.setup.TakeOffAnswer;
import org.fuin.porelo.core.config.RealAccount;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.fuin.porelo.gate.GitGate;
import org.fuin.porelo.runtime.ContainerException;
import org.fuin.porelo.runtime.recording.RecordingImages;
import org.fuin.porelo.runtime.recording.RecordingRuntime;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.vault.KernelKeyring;
import org.fuin.porelo.wire.Sidecar;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

/**
 * What {@code porelo setup --uninstall --json} answers and {@code porelo setup --uninstall} takes
 * off, on real mirrors and a runtime in memory, in folders of the test's own.
 */
class AccountTakeOffTest {

    private static final String ME = System.getProperty("user.name");

    private static final String ID = "a1b2c3d4e5f6";

    private static final String NOTHING =
            "{\"v\":1,\"blocks\":[],\"lost\":[],\"goes\":[],\"stays\":[],\"undo\":[]}\n";

    private static final String NOTHING_OPEN =
            "{\"version\":1,\"changedFiles\":0,\"unpushedCommits\":0}";

    @TempDir private Path dir;

    private final StringWriter out = new StringWriter();

    private final StringWriter err = new StringWriter();

    private final FakeCommandRunner programs = new FakeCommandRunner();

    private final RecordingRuntime runtime = new RecordingRuntime();

    private final CommandRunner git = new ProcessCommandRunner(Duration.ofSeconds(60));

    private final CommandRunner runner =
            command ->
                    command.arguments().getFirst().equals("git")
                            ? git.run(command)
                            : programs.run(command);

    private PoreloContext context() {
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                "XDG_RUNTIME_DIR".equals(name)
                                        ? dir.resolve("run").toString()
                                        : null,
                        dir);
        return new PoreloContext(runner, new PoreloPaths(xdg, dir.resolve("bin")), arguments -> 0)
                .withRuntimes(settings -> runtime)
                .recognizingTasks();
    }

    private int ask() {
        return setup("--uninstall", "--json");
    }

    private int takeOff() {
        return setup("--uninstall");
    }

    private int setup(final String... options) {
        out.getBuffer().setLength(0);
        err.getBuffer().setLength(0);
        final CommandLine cmd = PoreloCli.commandLine(context());
        cmd.setOut(new PrintWriter(out));
        cmd.setErr(new PrintWriter(err));
        final List<String> line = new java.util.ArrayList<>(List.of("setup"));
        line.addAll(List.of(options));
        return cmd.execute(line.toArray(String[]::new));
    }

    private String blocks() {
        assertThat(ask()).as(err.toString()).isZero();
        final String said = out.toString();
        return said.substring(said.indexOf("\"blocks\":") + 9, said.indexOf(",\"lost\""));
    }

    private void refuses(final String why) {
        assertThat(ask()).as("a code that is neither an answer nor a block").isEqualTo(69);
        assertThat(out.toString()).as("no answer beside the failure").isEmpty();
        assertThat(err.toString()).contains(why);
    }

    private static String blocking(final String kind, final String rest) {
        return "{\"kind\":\"" + kind + "\",\"account\":\"" + ME + "\"," + rest + "}";
    }

    /** A task as a start leaves it, with its container. */
    private RecordingRuntime.Task task(final boolean running) throws IOException {
        final PoreloContext context = context();
        try (var claim =
                new TaskReservations(context).reserve("shop", "fix-7", "porelo-shop_fix-7", "a")) {
            TaskIdentityFixture.record(context.paths(), "porelo-shop_fix-7", "shop", "fix-7", ID);
            claim.created(ID);
        }
        final RecordingRuntime.Task made = new RecordingRuntime.Task("porelo-shop_fix-7", ID);
        made.running = running;
        made.labels.put(Sidecar.PROJECT_LABEL, "shop");
        made.labels.put(Sidecar.TASK_LABEL, "fix-7");
        runtime.state().tasks.put(made.name, made);
        return made;
    }

    private void note(final String content) throws IOException {
        Files.writeString(noted(), content);
    }

    private Path noted() {
        return context().paths().tasks().taskRecord("porelo-shop_fix-7").resolve(UnhandedWork.FILE);
    }

    private String git(final Path in, final String... arguments) {
        final var all = new java.util.ArrayList<>(List.of("git", "-C", in.toString()));
        all.addAll(List.of(arguments));
        return git.runOrFail(
                        Command.of(all)
                                .withEnvironment(
                                        Map.of(
                                                "GIT_AUTHOR_NAME", "Test",
                                                "GIT_AUTHOR_EMAIL", "test@example.com",
                                                "GIT_COMMITTER_NAME", "Test",
                                                "GIT_COMMITTER_EMAIL", "test@example.com",
                                                "GIT_CONFIG_GLOBAL", "/dev/null",
                                                "GIT_CONFIG_NOSYSTEM", "1")))
                .standardOutput()
                .strip();
    }

    /** A mirror whose main has one commit, with two more under the ref. */
    private Path mirror(final String name, final String ref) throws IOException {
        final Path mirror = context().paths().xdg().data().resolve("mirrors").resolve(name);
        Files.createDirectories(mirror);
        git(mirror, "init", "--quiet", "--bare");
        final String tree = git(mirror, "hash-object", "-w", "-t", "tree", "/dev/null");
        final String main = git(mirror, "commit-tree", tree, "-m", "main");
        final String one = git(mirror, "commit-tree", tree, "-p", main, "-m", "one");
        final String two = git(mirror, "commit-tree", tree, "-p", one, "-m", "two");
        git(mirror, "update-ref", "refs/heads/main", main);
        git(mirror, "update-ref", ref, two);
        return mirror;
    }

    private Map<String, String> files() throws IOException {
        final Map<String, String> found = new TreeMap<>();
        try (var walk = Files.walk(dir)) {
            for (final Path each : walk.toList()) {
                found.put(
                        each.toString(),
                        Files.isRegularFile(each)
                                ? java.util.HexFormat.of().formatHex(Files.readAllBytes(each))
                                : "");
            }
        }
        return found;
    }

    @Test
    void anAccountThatHoldsNothingSaysSoOnOneCompactLine() {
        assertThat(ask()).isZero();
        assertThat(out.toString()).isEqualTo(NOTHING);
        assertThat(TakeOffAnswer.read(Json.parse(out.toString().strip()))).isNotNull();
    }

    @Test
    void aRunningTaskBlocksAndNothingIsChangedOrStarted() throws IOException {
        task(true);
        mirror("shop.git", GitGate.INCOMING + "fix-7");
        final Map<String, String> before = files();
        runtime.state().asked.clear();

        assertThat(blocks())
                .isEqualTo(
                        "["
                                + blocking("task", "\"name\":\"fix-7\"")
                                + ","
                                + blocking(
                                        "commits",
                                        "\"project\":\"shop\",\"task\":\"fix-7\",\"count\":2")
                                + "]");

        assertThat(files()).isEqualTo(before);
        assertThat(runtime.state().asked)
                .as("the containers are only listed")
                .isSubsetOf("poreloTasks", "containerStates", "poreloContainers");
        assertThat(programs.lines()).as("no other program runs, the daemon's among them").isEmpty();
    }

    @Test
    void anUnfinishedStartBlocks() throws IOException {
        new TaskReservations(context()).reserve("shop", "new", "porelo-shop_new", "a").close();
        assertThat(blocks()).isEqualTo("[" + blocking("task", "\"name\":\"new\"") + "]");
    }

    @Test
    void aClaimedTaskWhoseContainerIsNotTheOneItsStartMadeBlocks() throws IOException {
        task(false).recorded = false;
        assertThat(blocks()).isEqualTo("[" + blocking("task", "\"name\":\"fix-7\"") + "]");
    }

    @Test
    void aStoppedTasksCheckoutBlocksWithTheCountItsNoteHas() throws IOException {
        task(false);
        note("{\"version\":1,\"changedFiles\":0,\"unpushedCommits\":3}");
        assertThat(blocks())
                .isEqualTo("[" + blocking("unpushed", "\"project\":\"shop\",\"count\":3") + "]");
    }

    @Test
    void aStoppedTaskWhoseNoteSaysThatNothingIsOpenDoesNotBlock() throws IOException {
        task(false);
        note(NOTHING_OPEN);
        assertThat(blocks()).isEqualTo("[]");
    }

    @Test
    void aMissingBrokenOrUnreadableNoteBlocksWithoutACount() throws IOException {
        task(false);
        final String unknown = "[" + blocking("unpushed", "\"project\":\"shop\"") + "]";

        assertThat(blocks()).as("no note").isEqualTo(unknown);
        for (final String note :
                List.of(
                        "{\"version\":1}",
                        "{\"version\":2,\"changedFiles\":0,\"unpushedCommits\":0}",
                        "{broken")) {
            note(note);
            assertThat(blocks()).as(note).isEqualTo(unknown);
        }
        Files.delete(noted());
        Files.createDirectory(noted());
        assertThat(blocks()).as("no file").isEqualTo(unknown);
    }

    @Test
    void changedFilesAloneBlockWithoutACount() throws IOException {
        task(false);
        note("{\"version\":1,\"changedFiles\":2,\"unpushedCommits\":0}");
        assertThat(blocks()).isEqualTo("[" + blocking("unpushed", "\"project\":\"shop\"") + "]");
    }

    @Test
    void aStoppedTaskThatOnlyReadHoldsNoCommit() throws IOException {
        task(false);
        Files.createDirectories(context().paths().tasks().readOnly("porelo-shop_fix-7"));
        assertThat(blocks()).isEqualTo("[]");
    }

    @Test
    void waitingWorkBlocksWithoutItsTaskInEveryMirrorPackedOrRescued() throws IOException {
        final Path own = mirror("shop.git", GitGate.INCOMING + "gone");
        git(own, "pack-refs", "--all");
        mirror("shop/lib.git", GitGate.RESCUES + "lost");

        assertThat(blocks())
                .isEqualTo(
                        "["
                                + blocking(
                                        "commits",
                                        "\"project\":\"shop\",\"task\":\"gone\",\"count\":2")
                                + ","
                                + blocking(
                                        "commits",
                                        "\"project\":\"shop\",\"task\":\"lost\",\"count\":2")
                                + "]");
    }

    @Test
    void aMirrorThatCannotBeReadIsNoAnswer() throws IOException {
        Files.createDirectories(context().paths().xdg().data().resolve("mirrors/shop.git"));
        refuses("shop.git");
    }

    @Test
    void aRefGitWouldLeaveOutAsBrokenIsNoAnswer() throws IOException {
        final Path mirror = mirror("shop.git", GitGate.INCOMING + "fix-7");
        Files.writeString(mirror.resolve(GitGate.INCOMING + "fix-7"), "not a commit\n");
        refuses("fix-7");
    }

    @Test
    void aFolderThatIsALinkIsNotFollowed() throws IOException {
        final Path data = context().paths().xdg().data();
        Files.createDirectories(data);
        Files.createDirectories(dir.resolve("elsewhere"));
        Files.createSymbolicLink(data.resolve("mirrors"), dir.resolve("elsewhere"));
        refuses("mirrors is a link or no folder");
    }

    @Test
    void aFolderOfAnotherAccountIsNotRead() throws IOException {
        Files.createDirectories(context().paths().xdg().state());
        final AccountTakeOff.Parts mine = AccountTakeOff.Parts.of(context());
        final AccountTakeOff other =
                new AccountTakeOff(
                        new AccountTakeOff.Parts(
                                mine.paths(),
                                mine.vault(),
                                mine.runner(),
                                mine.containers(),
                                mine.reservations(),
                                mine.account(),
                                someoneElse()));
        assertThatThrownBy(other::answer)
                .isInstanceOf(IOException.class)
                .hasMessageContaining("belongs to another account");
    }

    private UserPrincipal someoneElse() throws IOException {
        return dir.getFileSystem()
                .getUserPrincipalLookupService()
                .lookupPrincipalByName("2000054321");
    }

    @Test
    void aRuntimeThatDoesNotAnswerIsNoAnswer() {
        runtime.state()
                .after
                .put(
                        "poreloTasks",
                        () -> {
                            throw new ContainerException("cannot connect");
                        });
        refuses("cannot connect");
    }

    @Test
    void whatIsLostIsNamedOnlyWhereItIsThere() throws IOException {
        final PoreloPaths paths = context().paths();
        Files.createDirectories(paths.xdg().config());
        Files.createDirectories(paths.tasks().taskRecords());
        assertThat(ask()).isZero();
        assertThat(out.toString()).as("empty folders lose nothing").isEqualTo(NOTHING);

        Files.createDirectories(paths.vault().ownVaultFile().getParent());
        Files.writeString(paths.vault().ownVaultFile(), "not read, only found");
        Files.writeString(paths.xdg().config().resolve("config.yml"), "");
        Files.createDirectories(paths.projects().organizationClone("shop"));
        Files.createDirectories(paths.tasks().usageRecords());
        Files.writeString(paths.tasks().usageRecord("porelo-shop_old"), "");

        assertThat(ask()).as("the vault is shut and stays so").isZero();
        assertThat(out.toString())
                .contains(
                        "\"lost\":["
                                + String.join(
                                        ",",
                                        List.of("vault", "settings", "projects", "tasks").stream()
                                                .map(
                                                        kind ->
                                                                "{\"kind\":\""
                                                                        + kind
                                                                        + "\",\"account\":\""
                                                                        + ME
                                                                        + "\"}")
                                                .toList())
                                + "]");
    }

    @Test
    void whatWasTakenOutOfTasksIsNamedAsLost() throws IOException {
        final PoreloPaths paths = context().paths();
        for (final String folder : List.of("taken-files", "take-outs")) {
            final Path kept = Files.createDirectories(paths.xdg().state().resolve(folder));
            Files.writeString(kept.resolve("left"), "");
            out.getBuffer().setLength(0);

            assertThat(ask()).isZero();
            assertThat(out.toString()).as(folder).contains("{\"kind\":\"tasks\"");
            Files.delete(kept.resolve("left"));
        }
    }

    private Path root(final String under) {
        return dir.resolve(under).resolve("porelo");
    }

    /** Everything of Porelo's an account may hold, beside things of the person's own. */
    private void setUp() throws IOException {
        final PoreloContext context = context();
        context.hooks().install();
        task(false).image = "porelo/shop";
        note(NOTHING_OPEN);
        mirror("shop.git", "refs/heads/other");
        final PoreloPaths paths = context.paths();
        Files.writeString(paths.vault().ownVaultFile(), "not read, only removed");
        Files.createDirectories(paths.xdg().config());
        Files.writeString(paths.xdg().config().resolve("config.yml"), "");
        Files.createDirectories(paths.xdg().runtime());
        final Path readOnly = paths.xdg().state().resolve("pinned/tree");
        Files.createDirectories(readOnly);
        Files.writeString(readOnly.resolve("file"), "");
        Files.setPosixFilePermissions(readOnly, PosixFilePermissions.fromString("r-xr-xr-x"));
        Files.createDirectories(dir.resolve("mine"));
        Files.writeString(dir.resolve("mine/kept"), "");
        Files.createSymbolicLink(paths.xdg().data().resolve("link"), dir.resolve("mine"));
        Files.writeString(dir.resolve(".config/containers/registries.conf"), "");
        image("porelo/shop").labels.put(RecordingImages.RECIPE_LABEL, "recipe-1");
        image("porelo/own");
        runtime.state().tasks.put("mine", new RecordingRuntime.Task("mine", "b1b2b3"));
        final RecordingRuntime.Task login = new RecordingRuntime.Task("porelo-login-101", "c1c2c3");
        login.labels.put(AgentLogin.AGENT_LABEL, "agent-a");
        runtime.state().logins.put(login.name, login);
        runtime.state()
                .logins
                .put("porelo-login-102", new RecordingRuntime.Task("porelo-login-102", "d1d2d3"));
    }

    private RecordingRuntime.Image image(final String name) {
        final RecordingRuntime.Image image = new RecordingRuntime.Image(name, "id-of-" + name);
        runtime.state().images.put(name, image);
        return image;
    }

    private void isOff() {
        for (final String under : List.of(".config", ".local/share", ".local/state", "run")) {
            assertThat(root(under)).doesNotExist();
            assertThat(dir.resolve(under).resolve(".porelo-taken-off")).doesNotExist();
        }
        assertThat(runtime.state().tasks).containsOnlyKeys("mine");
    }

    /** Nothing of Porelo's was taken, whatever lock file was made. */
    private void isWhole() {
        assertThat(context().paths().vault().ownVaultFile()).exists();
        assertThat(root(".config").resolve("config.yml")).exists();
        assertThat(root(".local/share").resolve("mirrors/shop.git/HEAD")).exists();
        assertThat(context().hooks().dropInFile()).exists();
        assertThat(runtime.state().tasks).containsKey("porelo-shop_fix-7");
        assertThat(runtime.state().images).containsKey("porelo/shop");
    }

    @Test
    void takesOffWhatIsPorelosAndNothingOfThePersons() throws IOException {
        setUp();

        assertThat(takeOff()).as(err.toString()).isZero();

        isOff();
        assertThat(programs.lines())
                .filteredOn(line -> line.contains("systemctl"))
                .last()
                .asString()
                .contains("systemctl --user disable --now porelod");
        assertThat(context().hooks().dropInFile()).doesNotExist();
        assertThat(dir.resolve(".config/containers/registries.conf")).exists();
        assertThat(dir.resolve("mine/kept")).as("what a link points to").exists();
        assertThat(runtime.state().images)
                .as("an image without the mark of Porelo's builds")
                .containsOnlyKeys("porelo/own");
        assertThat(runtime.state().logins).containsOnlyKeys("porelo-login-102");

        assertThat(takeOff()).as("again, with nothing there").isZero();
        isOff();
    }

    @Test
    void takingOffChangesNothingWhileSomethingBlocksAndStartsGoOn() throws IOException {
        setUp();
        runtime.state().tasks.get("porelo-shop_fix-7").running = true;
        final Map<String, String> before = files();

        assertThat(takeOff()).isEqualTo(7);

        assertThat(err.toString()).contains(blocking("task", "\"name\":\"fix-7\""));
        assertThat(files()).isEqualTo(before);
        assertThat(programs.lines()).isEmpty();
        isWhole();
        // A start reads the vault, and this one's is not a real one.
        Files.delete(context().paths().vault().ownVaultFile());
        new TaskReservations(context()).reserve("shop", "next", "porelo-shop_next", "a").close();
    }

    @Test
    void whatBeginsBeforeTheLocksAreHeldStillBlocks() throws IOException {
        setUp();
        final var asked = new java.util.concurrent.atomic.AtomicInteger();
        runtime.state()
                .after
                .put(
                        "poreloTasks",
                        () -> {
                            // The first look asks twice: what blocks, and what is lost.
                            if (asked.incrementAndGet() == 2) {
                                runtime.state().tasks.get("porelo-shop_fix-7").running = true;
                            }
                        });

        assertThat(takeOff()).isEqualTo(7);
        isWhole();
        assertThat(programs.lines()).noneMatch(line -> line.contains("systemctl"));
    }

    @Test
    void holdsWhatStartsClaimsAndPushesLockWhileItRemoves() throws IOException {
        setUp();
        final Path mirror = root(".local/share").resolve("mirrors/shop.git");
        final Path push = GitGate.hostPushLock(mirror, "porelo/fix-7");
        Files.createDirectories(push.getParent());
        Files.createFile(push);
        final Path starts = context().paths().tasks().startsEmergency();
        final Path host = context().paths().tasks().startsHost();
        final List<Boolean> held = new java.util.ArrayList<>();
        runtime.state()
                .during
                .put(
                        "forceRemove",
                        () -> {
                            held.add(new TaskReservations(context()).holdsLock());
                            held.add(FileLocks.heldHere(push));
                            held.add(
                                    FileLocks.heldHere(
                                            starts.resolveSibling(starts.getFileName() + ".lock")));
                            held.add(
                                    FileLocks.heldHere(
                                            host.resolveSibling(host.getFileName() + ".lock")));
                        });

        assertThat(takeOff()).as(err.toString()).isZero();
        assertThat(held).hasSize(8).containsOnly(true);
    }

    @Test
    void aRunThatBrokeOffGoesOnFromEachPlace() throws IOException {
        setUp();
        runtime.state().refusing.put("forceRemove", "is locked");
        assertThat(takeOff()).as("podman refuses").isEqualTo(69);
        assertThat(err.toString()).contains("is locked").contains("again");
        runtime.state().refusing.clear();

        runtime.state()
                .during
                .put(
                        "forceRemove",
                        () -> {
                            runtime.state().tasks.remove("porelo-shop_fix-7");
                            throw new ContainerException("broke off");
                        });
        assertThat(takeOff()).as("the container is gone, its state is not").isEqualTo(69);
        runtime.state().during.clear();

        // A removal that broke off within a folder left it under its other name.
        final Path aside = dir.resolve(".local/share/.porelo-taken-off/mirrors/shop.git");
        Files.createDirectories(aside);
        assertThat(takeOff()).as(err.toString()).isZero();
        isOff();
    }

    // Harm: the rights of tasks stay in a person's directory with nothing left that knows of them.
    @Test
    void theRightsTasksHadInADirectoryOfTheHostGoAndItsFilesStay() throws IOException {
        setUp();
        runtime.state().layers = dir.resolve("storage/overlay");
        final Path shared = Files.createDirectory(dir.toRealPath().resolve("shared"));
        final Path file = Files.writeString(shared.resolve("notes"), "marker");
        try (var pinned =
                org.fuin.porelo.app.taskstate.HostDirectories.of(context())
                        .open(shared.toString())) {
            pinned.take(231000, "porelo-shop_fix-7", java.time.Instant.EPOCH).made(ID);
        }
        assertThat(listed(shared)).as("while the task is there").isTrue();

        assertThat(takeOff()).as(err.toString()).isZero();

        assertThat(listed(shared)).as("Porelo is off").isFalse();
        assertThat(file).hasContent("marker");
        isOff();
    }

    private static boolean listed(final Path directory) throws IOException {
        try (var open = org.fuin.porelo.core.hardening.LinuxReadDescriptor.open(directory, true)) {
            final var list =
                    org.fuin.porelo.core.hardening.DirectoryAccess.ofSystem()
                            .read(open, org.fuin.porelo.core.hardening.DirectoryAccess.Kind.ACCESS);
            return list != null
                    && list.entry(org.fuin.porelo.core.hardening.AccessList.Tag.USER, 231000)
                            != null;
        }
    }

    @Test
    void aFolderThatIsALinkStopsItBeforeAnythingGoes() throws IOException {
        setUp();
        Files.move(root(".config"), dir.resolve("elsewhere"));
        Files.createSymbolicLink(root(".config"), dir.resolve("elsewhere"));

        assertThat(takeOff()).isEqualTo(69);
        assertThat(err.toString()).contains("is a link or no folder");
        isWhole();
        assertThat(programs.lines()).isEmpty();
    }

    @Test
    void aTestThatNamesNoRuntimeFolderReachesNothingOfTheRealAccount() {
        final XdgPaths real = XdgPaths.of(name -> null, dir);
        final PoreloContext context =
                new PoreloContext(runner, new PoreloPaths(real, dir.resolve("bin")), line -> 0)
                        .withRuntimes(settings -> runtime);
        assertThatThrownBy(
                        () ->
                                new AccountRemoval(
                                                AccountRemoval.Parts.of(context),
                                                new PrintWriter(out))
                                        .run())
                .isInstanceOf(RealAccount.Refused.class);
        assertThat(runtime.state().asked).isEmpty();
    }

    // Harm: a vault goes with the folder its file really lies in, and nobody was told.
    @Test
    void aVaultThatLiesInAFolderThatGoesIsNamedAsLostHoweverItIsReached() throws IOException {
        final PoreloPaths paths = context().paths();
        final Path vault = paths.vault().ownVaultFile();
        final Path renamed = paths.xdg().data().resolve("renamed.bin");
        Files.createDirectories(paths.xdg().data());
        Files.writeString(renamed, "not read, only found");
        Files.createSymbolicLink(vault, renamed);
        assertThat(ask()).as(err.toString()).isZero();
        assertThat(out.toString()).as("the link leads into the folder").contains("\"vault\"");

        Files.delete(vault);
        final Path outside = Files.writeString(dir.resolve("outside.bin"), "");
        final Path linked = Files.createSymbolicLink(dir.resolve("linked.bin"), renamed);
        assertThat(lostWith(renamed)).as("PORELO_VAULT names it there").contains("vault");
        assertThat(lostWith(linked)).as("PORELO_VAULT names a link to it").contains("vault");
        assertThat(lostWith(outside)).isEmpty();
        assertThat(lostWith(dir.resolve("none.bin"))).isEmpty();
    }

    private List<String> lostWith(final Path vault) throws IOException {
        final AccountTakeOff.Parts mine = AccountTakeOff.Parts.of(context());
        return new AccountTakeOff(
                        new AccountTakeOff.Parts(
                                mine.paths(),
                                vault,
                                mine.runner(),
                                mine.containers(),
                                mine.reservations(),
                                mine.account(),
                                mine.owner()))
                .answer().lost().stream().map(each -> each.kind()).toList();
    }

    // Harm: a daemon goes on over folders that are gone, and the account is said to be off.
    @Test
    void aDaemonThatStillAnswersStopsTheRunBeforeAnythingIsRemoved() throws IOException {
        setUp();
        final Path socket = context().paths().daemonSocket();
        Files.createDirectories(socket.getParent());
        for (final String unit : List.of("not-found\n", "loaded\n")) {
            programs.answering("show --property=LoadState", unit);
            try (var daemon =
                    java.nio.channels.ServerSocketChannel.open(
                            java.net.StandardProtocolFamily.UNIX)) {
                daemon.bind(java.net.UnixDomainSocketAddress.of(socket));
                final AccountRemoval.Parts mine = AccountRemoval.Parts.of(context());
                // The one the keyring step asks answers well, as a daemon started by hand does.
                final AccountRemoval removal =
                        new AccountRemoval(
                                new AccountRemoval.Parts(
                                        mine.answer(),
                                        mine.vault(),
                                        mine.socket(),
                                        mine.owner(),
                                        mine.runner(),
                                        mine.hooks(),
                                        mine.containers(),
                                        mine.images(),
                                        mine.reservations(),
                                        mine.holds(),
                                        mine.helpers(),
                                        mine.directories(),
                                        () -> KernelKeyring.Forgotten.CLEARED),
                                new PrintWriter(out));
                assertThatThrownBy(removal::run)
                        .isInstanceOf(IOException.class)
                        .hasMessageContaining("still answers on " + socket);
            }
            isWhole();
            assertThat(Files.exists(socket)).isTrue();
            Files.delete(socket);
        }
    }

    // Harm: the folders go while the images they belong to could not be listed, and stay for good.
    @Test
    void imagesThatCannotBeListedStopTheRunBeforeTheFoldersGo() throws IOException {
        setUp();
        runtime.state().refusing.put("recipes", "cannot open storage");
        assertThat(takeOff()).isEqualTo(69);
        assertThat(err.toString()).contains("cannot open storage");
        assertThat(context().paths().vault().ownVaultFile()).exists();
        assertThat(root(".config").resolve("config.yml")).exists();

        runtime.state().refusing.clear();
        assertThat(takeOff()).as(err.toString()).isZero();
        isOff();
    }

    @Test
    void aFolderOfAnotherAccountIsNotRemoved() throws IOException {
        final Path folder = Files.createDirectories(dir.resolve("folder/inner"));
        final UserPrincipal other = someoneElse();
        assertThatThrownBy(() -> OwnFolder.remove(folder.getParent(), other))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("belongs to another account");
        assertThat(folder).exists();
    }

    @Test
    void aFolderReplacedByALinkIsNotFollowed() throws IOException {
        Files.createDirectories(dir.resolve("elsewhere/inner"));
        final Path link = Files.createSymbolicLink(dir.resolve("link"), dir.resolve("elsewhere"));
        final UserPrincipal me = Files.getOwner(dir);
        assertThatThrownBy(() -> OwnFolder.remove(link, me))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("is a link or no folder");
        assertThat(dir.resolve("elsewhere/inner")).exists();
    }

    @Test
    void aDaemonThatMayStillRunStopsItBeforeAnythingGoes() throws IOException {
        setUp();
        programs.failing("show --property=LoadState", 1, "Failed to connect to bus");
        assertThat(takeOff()).isEqualTo(69);
        assertThat(err.toString()).contains("Failed to connect to bus");
        isWhole();

        programs.answering("show --property=LoadState", "loaded\n")
                .failing("disable --now", 1, "Job failed");
        assertThat(takeOff()).isEqualTo(69);
        assertThat(err.toString()).contains("Job failed");
        isWhole();

        programs.answering("disable --now", "").answering("-o comm=", "porelod porelod\n");
        assertThat(takeOff()).as("one started by hand").isEqualTo(69);
        isWhole();
    }

    @Test
    void anAccountWithoutTheUnitOrSystemctlIsTakenOffToo() throws IOException {
        setUp();
        programs.answering("show --property=LoadState", "not-found\n");
        assertThat(takeOff()).as(err.toString()).isZero();
        assertThat(programs.lines()).noneMatch(line -> line.contains("disable"));
        isOff();

        programs.missing("systemctl");
        assertThat(takeOff()).as(err.toString()).isZero();
    }

    @Test
    void anImageAContainerOfThePersonsUsesStaysWithIt() throws IOException {
        setUp();
        runtime.state().tasks.get("mine").image = "porelo/shop";

        assertThat(takeOff()).as(err.toString()).isZero();
        isOff();
        assertThat(runtime.state().images).containsKey("porelo/shop");
        assertThat(out.toString()).contains("kept      image porelo/shop");
    }

    @Test
    void aVaultThatIsALinkStaysWhereItPoints() throws IOException {
        setUp();
        final Path vault = context().paths().vault().ownVaultFile();
        Files.move(vault, dir.resolve("mine/vault.bin"));
        Files.createSymbolicLink(vault, dir.resolve("mine/vault.bin"));

        assertThat(ask()).isZero();
        assertThat(out.toString()).as("it is not lost").doesNotContain("\"vault\"");
        assertThat(takeOff()).as(err.toString()).isZero();
        isOff();
        assertThat(dir.resolve("mine/vault.bin")).exists();
        assertThat(out.toString()).contains("kept      ").contains("mine/vault.bin");
    }
}
