package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.DefaultProject;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.app.model.MadeCheckouts;
import org.fuin.porelo.app.model.SubtreeSources;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.fuin.porelo.gate.SubtreeCheckout;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Where a new checkout may lie, which repositories it takes, and that none of it stays behind. */
class NewCheckoutsTest {

    @TempDir Path dir;

    private PoreloContext context;

    private NewCheckouts checkouts;

    private Path folder;

    private Path one;

    private Path two;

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
                        arguments -> 0);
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
                        "porelo/t");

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
                        "porelo/t"),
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
        return checkouts.checks(project, "both", List.of(sources), "porelo/t").stream()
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

    @Test
    void aProjectsStartTakesOnlyItsOwnRepositories() {
        final List<SourceChecks.Check> checks =
                checkouts.checks(
                        shop(),
                        "both",
                        List.of(new ChosenSource(one.toString(), null, "one")),
                        "porelo/t");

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

        checkouts.takeBack(made);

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
        checkouts.takeBack(new MadeCheckouts.Made(place.toString(), DefaultProject.NAME, "both"));
        assertThat(new DefaultProject(context).withUpstream(place.toString())).isNotNull();
    }

    @Test
    void aNameWhoseGateIsKeptIsRefusedSinceWorkMayWaitThere() throws IOException {
        Files.createDirectories(GateSupport.mirror(context, "shop", "both"));

        refused(new NewCheckout(folder.toString(), "both"), NewCheckouts.Reason.NAME_TAKEN);
    }

    private List<SourceChecks.Check> ready(final Project project) {
        final List<SourceChecks.Check> checks =
                checkouts.checks(
                        project,
                        "both",
                        List.of(
                                new ChosenSource(one.toString(), null, null),
                                new ChosenSource(two.toString(), null, null)),
                        "porelo/t");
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
