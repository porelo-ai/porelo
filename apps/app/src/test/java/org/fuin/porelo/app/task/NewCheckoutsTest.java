package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.app.account.DefaultProject;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.app.model.MadeCheckouts;
import org.fuin.porelo.app.model.SubtreeSources;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.fuin.porelo.gate.GitGate;
import org.fuin.porelo.gate.SubtreeCheckout;
import org.fuin.porelo.runtime.recording.RecordingRuntime;
import org.fuin.porelo.wire.Sidecar;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Where a new checkout may lie, which repositories it takes, and that none of it stays behind. */
class NewCheckoutsTest {

    private static final SubtreeCheckout.Progress QUIET = noting(new ArrayList<>());

    @TempDir Path dir;

    private PoreloContext context;

    private NewCheckouts checkouts;

    private Path folder;

    private Path one;

    private Path two;

    private final RecordingRuntime runtime = new RecordingRuntime();

    private final List<String> said = new ArrayList<>();

    @BeforeEach
    void twoRepositories() throws IOException {
        final XdgPaths xdg =
                new XdgPaths(
                        dir.resolve("config"),
                        dir.resolve("data"),
                        dir.resolve("state"),
                        dir.resolve("run"),
                        dir.resolve("home"));
        Files.createDirectories(dir.resolve("home"));
        folder = Files.createDirectories(dir.resolve("work")).toRealPath();
        context =
                new PoreloContext(
                                new ProcessCommandRunner(),
                                new PoreloPaths(xdg, dir.resolve("bin")),
                                arguments -> 0)
                        .withRuntimes(settings -> runtime);
        checkouts = new NewCheckouts(context);
        one = repository("one");
        two = repository("two");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "-a", "a-", "A", "a.b", "a/b", "..", "default", "a b", "a\n"})
    void aNameNoCheckoutTakesIsRefused(final String name) {
        refused(new NewCheckout(folder.toString(), name), NewCheckouts.Reason.NAME_REFUSED);
    }

    @Test
    void aNameMayHaveSixtyThreeCharacters() {
        assertThat(checkouts.place(shop(), new NewCheckout(folder.toString(), "a".repeat(63))))
                .isEqualTo(folder.resolve("a".repeat(63)));
        refused(
                new NewCheckout(folder.toString(), "a".repeat(64)),
                NewCheckouts.Reason.NAME_REFUSED);
    }

    @Test
    void aFolderThatIsNoneIsRefused() throws IOException {
        refused(
                new NewCheckout(dir.resolve("none").toString(), "both"),
                NewCheckouts.Reason.FOLDER_MISSING);
        refused(
                new NewCheckout(Files.createFile(dir.resolve("file")).toString(), "both"),
                NewCheckouts.Reason.FOLDER_MISSING);
        refused(new NewCheckout("work", "both"), NewCheckouts.Reason.FOLDER_MISSING);
        refused(new NewCheckout("/a\0b", "both"), NewCheckouts.Reason.FOLDER_MISSING);
    }

    @Test
    void whatIsThereIsNeverReplacedNotEvenALinkToNothing() throws IOException {
        Files.createDirectory(folder.resolve("both"));
        Files.createSymbolicLink(folder.resolve("gone"), dir.resolve("nothing"));

        refused(new NewCheckout(folder.toString(), "both"), NewCheckouts.Reason.NAME_TAKEN);
        refused(new NewCheckout(folder.toString(), "gone"), NewCheckouts.Reason.NAME_TAKEN);
    }

    @Test
    void aRepositoryOfTheProjectHoldsItsName() {
        refused(new NewCheckout(folder.toString(), "app"), NewCheckouts.Reason.NAME_TAKEN);
    }

    @Test
    void withoutAFolderItGoesToTheAccountsOwnWhichIsNotMadeByAsking() {
        assertThat(checkouts.place(shop(), new NewCheckout(null, "both")))
                .isEqualTo(dir.resolve("home/porelo-checkouts/both"));
        assertThat(dir.resolve("home/porelo-checkouts")).doesNotExist();
    }

    @Test
    void twoWithOneDirectoryAreEachRefused() {
        final List<SourceChecks.Check> checks =
                checkouts.checks(
                        defaults(),
                        "both",
                        List.of(
                                new ChosenSource(one.toString(), null, "lib"),
                                new ChosenSource(two.toString(), null, "LIB")),
                        "porelo/t",
                        CheckParts.UNWRITTEN);

        assertThat(checks)
                .extracting(SourceChecks.Check::outcome)
                .containsExactly(
                        SourceChecks.Outcome.DIRECTORY_TAKEN, SourceChecks.Outcome.DIRECTORY_TAKEN);
    }

    @Test
    void theChecksStandInTheOrderTheSourcesWereChosenIn() {
        assertThat(checked(defaults(), chosen(two, "zoo"), chosen(one, "app")))
                .as("each can take part")
                .containsExactly("zoo READY", "app READY");
        assertThat(checked(defaults(), chosen(two, "zoo"), chosen(one, "-")))
                .as("one is refused")
                .containsExactly("zoo READY", "- NOT_ALLOWED");
    }

    @Test
    void twoWithOneDirectoryStandWhereTheyWereChosen() {
        assertThat(
                        checked(
                                defaults(),
                                chosen(one, "zoo"),
                                chosen(one, "lib"),
                                chosen(two, "app"),
                                chosen(two, "LIB")))
                .containsExactly(
                        "zoo READY", "lib DIRECTORY_TAKEN", "app READY", "LIB DIRECTORY_TAKEN");
    }

    @Test
    void aRepositoryTheProjectDoesNotNameLeavesTheOthersTheirEntries() {
        final ChosenSource named = new ChosenSource("app", null, "zoo");

        assertThat(checked(shop(), named, chosen(one, "one"), new ChosenSource("app", null, null)))
                .containsExactly("zoo READY", "one NOT_ALLOWED", "app READY");
    }

    @Test
    void theSourcesAreAddedInTheOrderTheyWereChosenIn() {
        final Path place = checkouts.place(defaults(), new NewCheckout(folder.toString(), "both"));
        final List<String> told = new ArrayList<>();

        checkouts.make(
                defaults(),
                place,
                checkouts.checks(
                        defaults(),
                        "both",
                        List.of(chosen(two, "zoo"), chosen(one, "app")),
                        "porelo/t",
                        CheckParts.UNWRITTEN),
                noting(told));

        assertThat(told).containsExactly("zoo", "zoo.", "app", "app.");
    }

    @Test
    void aStartStillWithoutItsAgentIsToldOfItsRepositories() {
        assertThat(asked(chosen(one, "app"), chosen(two, "-")))
                .as("one cannot take part")
                .satisfies(
                        found -> {
                            assertThat(found.outcome())
                                    .isEqualTo(StartCheck.Outcome.SOURCES_REFUSED);
                            assertThat(found.sources())
                                    .extracting(SourceChecks.Check::outcome)
                                    .containsExactly(
                                            SourceChecks.Outcome.READY,
                                            SourceChecks.Outcome.NOT_ALLOWED);
                        });
        assertThat(asked(chosen(one, "app"), chosen(two, "zoo")))
                .as("each can take part, and the agent is still missing")
                .satisfies(
                        found -> {
                            assertThat(found.outcome()).isEqualTo(StartCheck.Outcome.NO_AGENT);
                            assertThat(found.sources())
                                    .extracting(SourceChecks.Check::outcome)
                                    .containsOnly(SourceChecks.Outcome.READY)
                                    .hasSize(2);
                        });
    }

    @Test
    void aShutVaultLeavesTheRepositoriesUnasked() throws IOException {
        // The credential that reads one may lie in it: asked without, it would be refused as one
        // that cannot take part, where all it takes is to open the vault.
        Files.createDirectories(context.vault().path().getParent());
        context.vault()
                .write(
                        java.util.Map.of(
                                "marker", new org.fuin.porelo.vault.VaultEntry("fixture", "key")),
                        "test passphrase".toCharArray());

        final StartCheck.Result found = asked(chosen(one, "app"), chosen(two, "-"));

        assertThat(found.outcome()).isEqualTo(StartCheck.Outcome.NO_AGENT);
        assertThat(found.sources()).isEmpty();
    }

    /** What a start in a new checkout of these is told where no agent is installed. */
    private StartCheck.Result asked(final ChosenSource... sources) {
        return StartCheck.check(
                context.withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN),
                StartCheckRequest.builder()
                        .projectFile(new DefaultProject(context).file())
                        .taskName("t1")
                        .agentName(null)
                        .providerName(null)
                        .credentialType(null)
                        .needsRepository(true)
                        .sources(List.of(sources))
                        .checkout(new NewCheckout(folder.toString(), "both"))
                        .build());
    }

    private static ChosenSource chosen(final Path repository, final String directory) {
        return new ChosenSource(repository.toString(), null, directory);
    }

    private List<String> checked(final Project project, final ChosenSource... sources) {
        return checkouts
                .checks(project, "both", List.of(sources), "porelo/t", CheckParts.UNWRITTEN)
                .stream()
                .map(check -> check.directory() + " " + check.outcome())
                .toList();
    }

    @Test
    void aSourceIsNamedAfterItsAddressAndTakenAtItsDefaultBranch() {
        final List<SourceChecks.Check> checks = ready(defaults());

        assertThat(checks)
                .extracting(SourceChecks.Check::directory, SourceChecks.Check::branch)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("one", "main"),
                        org.assertj.core.groups.Tuple.tuple("two", "main"));
    }

    // Harm: the folder made for a source is named after a part of its address: the password.
    @ParameterizedTest
    @ValueSource(
            strings = {
                "https://user:pa/marker-secret@host.example",
                "https://user:marker-secret@host.example"
            })
    void aSourceIsNeverNamedAfterAPasswordInItsAddress(final String address) {
        final List<SourceChecks.Check> checks =
                checkouts.checks(
                        defaults(),
                        "both",
                        List.of(new ChosenSource(address, null, null)),
                        "porelo/t",
                        CheckParts.UNWRITTEN);

        assertThat(checks).hasSize(1);
        assertThat(checks.getFirst().outcome()).isEqualTo(SourceChecks.Outcome.NOT_ALLOWED);
        assertThat(everything(checks)).doesNotContain("marker-secret");
    }

    // Harm: a refused answer gives the password back beside its reason, to the window and the log.
    @ParameterizedTest
    @ValueSource(
            strings = {
                "https://user:pa/marker-secret@host.example/r.git",
                "https://user:marker-secret@host.example/r.git",
                "https://marker-secret@host.example/r.git"
            })
    void noAnswerRepeatsAPasswordWhereverItsAddressIsRefused(final String address) {
        final ChosenSource source = new ChosenSource(address, null, null);
        final ChosenSource named = new ChosenSource(address, null, "lib");

        assertThat(List.of(answers(shop(), source), answers(shop(), named)))
                .as("a project that names no such repository")
                .noneMatch(each -> each.contains("marker-secret"))
                .allMatch(each -> each.contains("names no repository"));
        assertThat(
                        List.of(
                                answers(defaults(), named),
                                answers(defaults(), named, chosen(one, "-")),
                                answers(defaults(), named, chosen(one, "app"), chosen(two, "APP"))))
                .as("alone, and unasked beside another that is refused")
                .noneMatch(each -> each.contains("marker-secret"));
    }

    private String answers(final Project project, final ChosenSource... sources) {
        return everything(
                checkouts.checks(
                        project, "both", List.of(sources), "porelo/t", CheckParts.UNWRITTEN));
    }

    /** Each field of each check, which is what a program is answered. */
    private static String everything(final List<SourceChecks.Check> checks) {
        return checks.stream()
                .map(
                        each ->
                                String.join(
                                        " ",
                                        each.directory(),
                                        each.address(),
                                        each.branch(),
                                        each.outcome().toString(),
                                        each.detail(),
                                        each.host(),
                                        String.valueOf(each.missing())))
                .toList()
                .toString();
    }

    @Test
    void aProjectsStartTakesOnlyItsOwnRepositories() {
        final List<SourceChecks.Check> checks =
                checkouts.checks(
                        shop(),
                        "both",
                        List.of(new ChosenSource(one.toString(), null, "one")),
                        "porelo/t",
                        CheckParts.UNWRITTEN);

        assertThat(checks).hasSize(1);
        assertThat(checks.getFirst().outcome()).isEqualTo(SourceChecks.Outcome.NOT_ALLOWED);
        assertThat(checks.getFirst().detail()).contains("names no repository");
    }

    @Test
    void whatIsMadeIsKeptAndWhatIsTakenBackLeavesNothing() {
        final Path place = checkouts.place(defaults(), new NewCheckout(folder.toString(), "both"));
        final List<String> told = new ArrayList<>();

        final MadeCheckouts.Made made =
                checkouts.make(defaults(), place, ready(defaults()), noting(told));

        assertThat(place.resolve("one/file")).hasContent("one");
        assertThat(place.resolve("two/file")).hasContent("two");
        assertThat(told).containsExactly("one", "one.", "two", "two.");
        assertThat(new MadeCheckouts(context).all()).containsExactly(made);
        assertThat(new SubtreeSources(context).all(place))
                .extracting(SubtreeSources.Kept::directory, SubtreeSources.Kept::made)
                .containsExactlyInAnyOrder(
                        org.assertj.core.groups.Tuple.tuple("one", true),
                        org.assertj.core.groups.Tuple.tuple("two", true));
        assertThat(new DefaultProject(context).withUpstream(place.toString())).isNotNull();

        checkouts.takeBack(made, said::add);

        assertThat(place).doesNotExist();
        assertThat(folder).isDirectory();
        assertThat(new MadeCheckouts(context).all()).isEmpty();
        assertThat(new SubtreeSources(context).all(place)).isEmpty();
        assertThat(new DefaultProject(context).withUpstream(place.toString())).isNull();
    }

    @Test
    void aPlaceWhoseCheckoutThePersonRemovedTakesANewOneAtOnce() {
        final Path place = folder.resolve("both");
        new MadeCheckouts(context).keep(new MadeCheckouts.Made(place.toString(), "shop", "both"));
        new SubtreeSources(context)
                .keep(place, new SubtreeSources.Kept("old", one.toString(), "main", true, null));

        final MadeCheckouts.Made made =
                checkouts.make(defaults(), place, ready(defaults()), noting(new ArrayList<>()));

        assertThat(new MadeCheckouts(context).all()).containsExactly(made);
        assertThat(new SubtreeSources(context).all(place))
                .extracting(SubtreeSources.Kept::directory)
                .containsExactlyInAnyOrder("one", "two");
    }

    @Test
    void theDefaultProjectsOwnEntryOfThatPlaceIsRefusedAndKept() throws Exception {
        final Path place = folder.resolve("both");
        new DefaultProject(context).add(place.toString(), "mine", place.toString(), "");

        assertThatThrownBy(
                        () ->
                                checkouts.place(
                                        defaults(), new NewCheckout(folder.toString(), "both")))
                .isInstanceOfSatisfying(
                        NewCheckouts.Refused.class,
                        refused ->
                                assertThat(refused.reason())
                                        .isEqualTo(NewCheckouts.Reason.NAME_TAKEN));
        checkouts.takeBack(
                new MadeCheckouts.Made(place.toString(), DefaultProject.NAME, "both"), said::add);
        assertThat(new DefaultProject(context).withUpstream(place.toString())).isNotNull();
    }

    @Test
    void aNameWhoseGateIsKeptIsRefusedSinceWorkMayWaitThere() throws IOException {
        Files.createDirectories(GateSupport.mirror(context, "shop", "both"));

        refused(new NewCheckout(folder.toString(), "both"), NewCheckouts.Reason.NAME_TAKEN);
    }

    // Harm: the person who starts again after a failure has to think up another name.
    @Test
    void aStartThatMadeNoTaskLeavesItsNameFree() {
        final MadeCheckouts.Made made = madeWithItsGate();

        checkouts.takeBack(made, said::add);

        assertThat(gateOf(made)).as("the gate repository the start made").doesNotExist();
        assertThat(said).as("nothing stays").isEmpty();
        assertThat(checkouts.place(defaults(), new NewCheckout(folder.toString(), "both")))
                .as("the same name again")
                .isEqualTo(folder.resolve("both"));
        assertThat(checkouts.make(defaults(), folder.resolve("both"), ready(defaults()), QUIET))
                .as("the same start again")
                .isEqualTo(made);
    }

    // Harm: a second task's work is only there, and the person's edits only in the checkout.
    @Test
    void aGateWithAWaitingPushStaysWithItsCheckout() {
        final MadeCheckouts.Made made = madeWithItsGate();
        git(gateOf(made), "update-ref", GitGate.INCOMING + "other", "refs/heads/main");

        checkouts.takeBack(made, said::add);

        assertThat(gateOf(made).resolve("objects")).as("the gate repository").isDirectory();
        stays("work nobody reviewed waits at its gate: other");
    }

    // Harm: what a link names is somebody else's.
    @Test
    void aLinkInTheGatesPlaceIsNotFollowedAndNothingGoes() throws IOException {
        final MadeCheckouts.Made made = madeWithItsGate();
        final Path elsewhere = Files.move(gateOf(made), dir.resolve("elsewhere"));
        Files.createSymbolicLink(gateOf(made), elsewhere);

        checkouts.takeBack(made, said::add);

        assertThat(elsewhere.resolve("objects")).as("what the link names").isDirectory();
        assertThat(gateOf(made)).as("no start makes a link").isSymbolicLink();
        stays("its gate is no folder");
    }

    // Harm: another start's task loses the repository it pushes to, and the person their edits.
    @Test
    void aCheckoutAnotherTaskWorksOnStaysWithItsGate() {
        final MadeCheckouts.Made made = madeWithItsGate();
        final RecordingRuntime.Task task = new RecordingRuntime.Task("porelo-default-t", "0a1b");
        task.labels.put(Sidecar.PROJECT_LABEL, made.project());
        task.labels.put(Sidecar.REPOSITORY_LABEL, made.repository());
        runtime.state().tasks.put(task.name, task);

        checkouts.takeBack(made, said::add);

        assertThat(gateOf(made).resolve("objects")).as("the gate repository").isDirectory();
        stays("a task may work on it: porelo-default-t");
    }

    // Harm: what waits in a repository git cannot read is deleted unseen.
    @Test
    void aGateThatDoesNotReadStaysWithItsCheckout() throws IOException {
        final MadeCheckouts.Made made = madeWithItsGate();
        Files.delete(gateOf(made).resolve("HEAD"));

        checkouts.takeBack(made, said::add);

        assertThat(gateOf(made).resolve("objects")).as("the gate repository").isDirectory();
        stays("it could not be read: ");
    }

    // Harm: of two starts of one name, the one that comes second deletes the other's gate.
    @Test
    void aCheckoutThatCouldNotBeKeptLeavesTheGateOfTheOneThatHasTheName() throws IOException {
        final MadeCheckouts.Made first = madeWithItsGate();
        final Path second = Files.createDirectory(dir.resolve("second")).resolve("both");

        assertThatThrownBy(() -> checkouts.make(defaults(), second, ready(defaults()), QUIET))
                .hasMessageContaining("already");

        assertThat(second).as("the second's files").doesNotExist();
        assertThat(gateOf(first).resolve("objects")).as("the first's gate").isDirectory();
    }

    // Harm: with the runtime out of reach, a task's repository is taken for nobody's.
    @Test
    void aRuntimeThatDoesNotListItsTasksKeepsEverything() {
        final MadeCheckouts.Made made = madeWithItsGate();
        runtime.state().refusing.put("taskCandidates", "podman is down");

        checkouts.takeBack(made, said::add);

        assertThat(gateOf(made).resolve("objects")).as("the gate repository").isDirectory();
        stays("it could not be read: podman is down");
    }

    // Harm: a second task on a checkout whose gate is not there yet loses the files under it.
    @Test
    void aCheckoutATaskWorksOnStaysBeforeItHasAGate() throws IOException {
        final Path place = checkouts.place(defaults(), new NewCheckout(folder.toString(), "both"));
        final MadeCheckouts.Made made = checkouts.make(defaults(), place, ready(defaults()), QUIET);
        final RecordingRuntime.Task task = new RecordingRuntime.Task("porelo-default-t", "0a1b");
        task.labels.put(Sidecar.PROJECT_LABEL, made.project());
        task.labels.put(Sidecar.REPOSITORY_LABEL, made.repository());
        runtime.state().tasks.put(task.name, task);

        checkouts.takeBack(made, said::add);

        stays("a task may work on it: porelo-default-t");
    }

    // Harm: what the person did in the checkout while its start ran is gone.
    @ParameterizedTest
    @ValueSource(strings = {"new", "changed", "ignored", "committed", "stashed", "reset"})
    void aCheckoutAPersonWorkedInStays(final String what) throws IOException {
        final MadeCheckouts.Made made = madeWithItsGate();
        final Path place = Path.of(made.path());
        git(place, "config", "user.name", "Pat");
        git(place, "config", "user.email", "pat@example.org");
        git(place, "config", "commit.gpgsign", "false");
        Files.writeString(place.resolve(what.equals("changed") ? "two/file" : "mine"), "work");
        switch (what) {
            case "ignored" ->
                    Files.writeString(
                            Files.createDirectories(place.resolve(".git/info")).resolve("exclude"),
                            "mine\n");
            case "committed", "reset" -> {
                git(place, "add", "mine");
                git(place, "commit", "-q", "-m", "work");
                if (what.equals("reset")) {
                    git(place, "reset", "-q", "--hard", "HEAD~1");
                }
            }
            case "stashed" -> git(place, "stash", "push", "-q", "--include-untracked");
            default -> {}
        }

        checkouts.takeBack(made, said::add);

        assertThat(gateOf(made).resolve("objects")).as("the gate repository").isDirectory();
        stays(
                List.of("committed", "stashed", "reset").contains(what)
                        ? "it holds commits the start did not make"
                        : "it holds files the start did not make");
    }

    // Harm: work in a checkout git cannot read is taken for none.
    @Test
    void aCheckoutGitDoesNotReadStays() throws IOException {
        final MadeCheckouts.Made made = madeWithItsGate();
        Files.delete(Path.of(made.path()).resolve(".git/HEAD"));

        checkouts.takeBack(made, said::add);

        stays("it could not be read: ");
    }

    /** All of it stays, in one line that says why. */
    private void stays(final String why) {
        final Path place = folder.resolve("both");
        assertThat(place.resolve("one/file")).as("the checkout").hasContent("one");
        assertThat(new MadeCheckouts(context).of(DefaultProject.NAME, "both"))
                .as("its record")
                .isNotNull();
        assertThat(new SubtreeSources(context).all(place)).as("its sources").hasSize(2);
        assertThat(new DefaultProject(context).withUpstream(place.toString()))
                .as("its entry in 'default'")
                .isNotNull();
        assertThat(said)
                .singleElement()
                .asString()
                .contains("checkout       " + place + " stays, ")
                .contains(why);
        assertThat(said.getFirst().lines()).as("one line").hasSize(1);
    }

    /** A checkout in 'default' whose gate repository was made as a start's workspace makes it. */
    private MadeCheckouts.Made madeWithItsGate() {
        final Path place = checkouts.place(defaults(), new NewCheckout(folder.toString(), "both"));
        final MadeCheckouts.Made made = checkouts.make(defaults(), place, ready(defaults()), QUIET);
        final Project project = defaults();
        GateSupport.gate(context, project, project.repository("both"), null, null).initialize();
        assertThat(gateOf(made).resolve("objects")).as("made").isDirectory();
        return made;
    }

    private Path gateOf(final MadeCheckouts.Made made) {
        return GateSupport.mirror(context, made.project(), made.repository());
    }

    private List<SourceChecks.Check> ready(final Project project) {
        final List<SourceChecks.Check> checks =
                checkouts.checks(
                        project,
                        "both",
                        List.of(
                                new ChosenSource(one.toString(), null, null),
                                new ChosenSource(two.toString(), null, null)),
                        "porelo/t",
                        CheckParts.UNWRITTEN);
        assertThat(checks)
                .extracting(SourceChecks.Check::outcome)
                .containsOnly(SourceChecks.Outcome.READY);
        return checks;
    }

    private void refused(final NewCheckout asked, final NewCheckouts.Reason reason) {
        assertThatThrownBy(() -> checkouts.place(shop(), asked))
                .isInstanceOfSatisfying(
                        NewCheckouts.Refused.class,
                        refused -> assertThat(refused.reason()).isEqualTo(reason));
    }

    private static SubtreeCheckout.Progress noting(final List<String> told) {
        return new SubtreeCheckout.Progress() {
            @Override
            public void started(final String directory) {
                told.add(directory);
            }

            @Override
            public void done(final String directory) {
                told.add(directory + ".");
            }
        };
    }

    private Project defaults() {
        return context.projectReader().read(new DefaultProject(context).file());
    }

    private static Project shop() {
        return ProjectReader.read(
                new java.io.StringReader(
                        """
                        project:
                          name: shop
                          security_class: guarded
                        image:
                          from: ubuntu:24.04
                        repositories:
                          app:
                            upstream: https://forge.example/you/app.git
                        """),
                "project.yml");
    }

    private Path repository(final String name) throws IOException {
        final Path made = Files.createDirectories(dir.resolve(name));
        git(made, "init", "-q", "-b", "main");
        Files.writeString(made.resolve("file"), name);
        git(made, "add", "file");
        git(
                made,
                "-c",
                "user.name=t",
                "-c",
                "user.email=t@example.org",
                "-c",
                "commit.gpgsign=false",
                "commit",
                "-q",
                "-m",
                "first");
        return made;
    }

    private static void git(final Path in, final String... arguments) {
        final List<String> line = new ArrayList<>(List.of("git", "-C", in.toString()));
        line.addAll(List.of(arguments));
        new ProcessCommandRunner().runOrFail(Command.of(line.toArray(String[]::new)));
    }
}
