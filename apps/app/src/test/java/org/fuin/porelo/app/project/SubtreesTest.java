package org.fuin.porelo.app.project;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.fuin.porelo.app.PoreloCli;
import org.fuin.porelo.app.account.DefaultProject;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.app.model.SubtreeSources;
import org.fuin.porelo.app.model.SubtreeSources.SubtreeRow;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.fuin.porelo.gate.GitCredentials;
import org.fuin.porelo.gate.SourceRemote;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import picocli.CommandLine;

/**
 * The subtrees of a checkout with real git: an address counts as confirmed only once it holds the
 * subtree's commit, and only a confirmed one is pulled from.
 */
class SubtreesTest {

    private static final Map<String, String> ALONE =
            Map.of("GIT_CONFIG_GLOBAL", "/dev/null", "GIT_CONFIG_NOSYSTEM", "1");

    @TempDir Path dir;

    private final List<Command> ran = new CopyOnWriteArrayList<>();

    private final CommandRunner runner =
            command -> {
                ran.add(command);
                return new ProcessCommandRunner().run(command.withEnvironment(ALONE));
            };

    private PoreloContext context;

    private Path one;

    private Path two;

    private Path checkout;

    private Subtrees subtrees;

    @BeforeEach
    void aCheckoutOfTwoSources() throws IOException {
        context =
                new PoreloContext(
                        runner,
                        new PoreloPaths(
                                new XdgPaths(
                                        dir.resolve("config"),
                                        dir.resolve("data"),
                                        dir.resolve("state"),
                                        dir.resolve("run"),
                                        dir),
                                dir.resolve("bin")),
                        arguments -> 0);
        one = repository("one");
        two = repository("two");
        checkout = repository("app").toRealPath();
        for (final String each : List.of("one", "two")) {
            git(
                    checkout,
                    "subtree",
                    "add",
                    "-q",
                    "--squash",
                    "--prefix=" + each,
                    dir.resolve(each).toString(),
                    "main");
        }
        subtrees = new Subtrees(context);
    }

    @Test
    void anAddressIsUnknownThenSuggestedByARemoteThenKeptThenForgotten() throws Exception {
        assertThat(listed("one").address()).isNull();
        assertThat(listed("one").movedWhy()).contains("no address");

        git(checkout, "remote", "add", "up", one.toString());
        git(checkout, "fetch", "-q", "up");
        assertThat(listed("one").addressFrom()).isEqualTo("remote");
        assertThat(listed("one").remote()).isEqualTo("up");
        ran.clear();
        assertThat(listed("one").moved()).isNull();
        assertThat(listed("one").movedWhy()).contains("not confirmed");
        assertThat(ran)
                .as("no address is asked that nobody confirmed")
                .noneMatch(command -> command.arguments().contains("ls-remote"));

        final SubtreeRow kept = keep("one", one.toString(), "main");
        assertThat(kept.addressFrom()).isEqualTo("kept");
        assertThat(kept.remote()).isNull();
        assertThat(listed("one")).isEqualTo(kept);

        commit(one, "FILE", "next\n");
        assertThat(listed("one").moved()).isTrue();

        assertThat(subtrees.forget(here(), "one")).isTrue();
        assertThat(subtrees.forget(here(), "one")).isFalse();
        assertThat(listed("one").addressFrom()).isEqualTo("remote");
    }

    @Test
    void remotesThatDisagreeSuggestNoAddress() throws Exception {
        git(dir, "clone", "-q", "--bare", one.toString(), dir.resolve("copy.git").toString());
        for (final String each : List.of("one", "copy.git")) {
            git(checkout, "remote", "add", each, dir.resolve(each).toString());
            git(checkout, "fetch", "-q", each);
        }

        assertThat(listed("one").address()).isNull();
    }

    // Harm: adding a repository with its checkout answers the checkout's address, password and all.
    @Test
    void anAdditionWithACheckoutWhoseOriginMayHoldAPasswordAddsNothing() throws Exception {
        git(checkout, "remote", "add", "origin", "https://me:pa/marker-secret@forge.example/a.git");

        assertThatThrownBy(
                        () ->
                                new DefaultAddition(DefaultAddition.Parts.of(context))
                                        .add("https://forge.example/a.git", null, checkout))
                .isInstanceOf(DefaultProject.Refused.class)
                .hasMessageContaining("git remote set-url origin ADDRESS")
                .hasMessageNotContaining("marker-secret");
        assertThat(new DefaultProject(context).entries()).isEmpty();
        assertThat(subtrees.list(here()).origin()).as("the listing leaves it out").isEmpty();
    }

    @Test
    void theListingWritesNothingAndNamesTheCheckoutsOwnAddress() throws Exception {
        git(checkout, "remote", "add", "origin", "https://me:word@forge.example/you/app.git");

        final Subtrees.Listed listed =
                subtrees.list(SubtreePlace.checkout(checkout.resolve("one")));

        assertThat(listed.origin()).isEqualTo("https://forge.example/you/app.git");
        assertThat(listed.branch()).isEqualTo("main");
        assertThat(listed.subtrees()).hasSize(2);
        assertThat(dir.resolve("state")).doesNotExist();
    }

    @Test
    void anAddressWithoutTheSubtreesCommitIsNotKept() {
        assertThatThrownBy(() -> keep("one", two.toString(), "main"))
                .isInstanceOf(Subtrees.NotThatSource.class)
                .hasMessageContaining("does not hold the commit");
        assertNothingKept();
    }

    @Test
    void anAddressThatCannotBeAskedIsNotKept() {
        final Subtrees.NotThatSource refused =
                catchThrowableOfType(
                        Subtrees.NotThatSource.class,
                        () -> keep("one", dir.resolve("none").toString(), "main"));

        assertThat(refused)
                .hasMessageContaining("could not be asked")
                .hasMessageNotContaining("fatal");
        assertThat(refused.address()).isEqualTo(dir.resolve("none").toString());
        assertThatThrownBy(() -> keep("one", dir.resolve("none").toString(), null))
                .isInstanceOf(Subtrees.NotThatSource.class)
                .hasMessageContaining("could not be asked");
        assertNothingKept();
    }

    @Test
    void withoutABranchTheAddressesDefaultOneIsKept() throws Exception {
        assertThat(keep("one", one.toString(), null).branch()).isEqualTo("main");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "ext::sh -c 'echo marker'",
                "--upload-pack=echo marker",
                "https://me:word@forge.example/one.git",
                "../one",
                "http://forge.example/one.git"
            })
    void anAddressGitIsNotToldIsRefusedBeforeAnythingRuns(final String address) {
        ran.clear();

        assertThatThrownBy(() -> keep("one", address, "main"))
                .isInstanceOf(Subtrees.NotTaken.class)
                .hasMessageNotContaining("word");
        assertThat(ran).isEmpty();
        assertNothingKept();
    }

    @Test
    void whatIsNotThereIsSaidByItsOwnRefusal() {
        assertThatThrownBy(() -> keep("three", one.toString(), "main"))
                .isInstanceOf(Subtrees.NoSuchSubtree.class);
        assertThatThrownBy(() -> subtrees.list(SubtreePlace.checkout(dir)))
                .isInstanceOf(Subtrees.NoSuchCheckout.class);
        assertThatThrownBy(() -> subtrees.list(new SubtreePlace(null, "none", "none")))
                .isInstanceOf(Subtrees.NoSuchProject.class);
    }

    @Test
    void aBuildSourceThatIsNoneIsRefusedAndNothingIsKept() {
        for (final SubtreeSources.Build build :
                List.of(
                        build("http://ci.example/", null),
                        build("https://me:word@ci.example/", null),
                        build("https://ci.example/", "https://me:word@ci.example/api"),
                        build("https://ci.example/", "http://ci.example/api"),
                        build("https://ci.example/", null))) {
            assertThatThrownBy(() -> subtrees.keep(here(), "one", one.toString(), "main", build))
                    .isInstanceOf(Subtrees.NotTaken.class)
                    .hasMessageNotContaining("word");
        }
        assertNothingKept();
    }

    private static SubtreeSources.Build build(final String address, final String api) {
        return new SubtreeSources.Build("none-installed", address, api, "entry", null);
    }

    @Test
    void onlyAKeptSourceIsPulledAndTheRestGoOnPastAFailure() throws Exception {
        git(checkout, "remote", "add", "up", one.toString());
        git(checkout, "fetch", "-q", "up");
        commit(one, "FILE", "next\n");
        keep("two", two.toString(), "main");
        commit(two, "FILE", "next\n");
        final List<String> told = new ArrayList<>();

        final List<Subtrees.Progress> ended =
                subtrees.pull(
                        here(),
                        List.of("one", "two", "two"),
                        each -> told.add(each.directory() + " " + each.state()));

        assertThat(told).containsExactly("one PULLING", "one FAILED", "two PULLING", "two PULLED");
        assertThat(ended.getFirst().detail())
                .as("a remote alone confirms nothing")
                .contains("no address is confirmed");
        assertThat(ended.getLast().commit()).isEqualTo(head(checkout));
        assertThat(checkout.resolve("one/FILE")).hasContent("one\n");
        assertThat(checkout.resolve("two/FILE")).hasContent("next\n");
        assertThat(listed("two").moved()).isFalse();
    }

    @Test
    void ofTwoTheOneThatDidNotMoveIsUnchangedWithoutAFetch() throws Exception {
        keep("one", one.toString(), "main");
        keep("two", two.toString(), "main");
        commit(two, "FILE", "next\n");
        ran.clear();

        assertThat(subtrees.pull(here(), List.of("one", "two"), each -> {}))
                .extracting(Subtrees.Progress::state)
                .containsExactly(Subtrees.State.UNCHANGED, Subtrees.State.PULLED);

        assertThat(ran.stream().filter(command -> command.arguments().contains("fetch")))
                .as("a fetch from the source that moved and one into the checkout")
                .hasSize(2)
                .noneMatch(command -> command.arguments().contains(one.toString()));
    }

    @Test
    void workThatIsNotCommittedRefusesThePullByItsFiles() throws Exception {
        keep("one", one.toString(), "main");
        commit(one, "FILE", "next\n");
        Files.writeString(checkout.resolve("FILE"), "changed\n");
        final String before = head(checkout);
        final List<Subtrees.Progress> told = new ArrayList<>();

        final Subtrees.NotClean refused =
                catchThrowableOfType(
                        Subtrees.NotClean.class,
                        () -> subtrees.pull(here(), List.of("one"), told::add));

        assertThat(refused.files()).containsExactly("FILE");
        assertThat(told).isEmpty();
        assertThat(head(checkout)).isEqualTo(before);
        assertThat(checkout.resolve("FILE")).hasContent("changed\n");
    }

    @Test
    void aRepositoryWithAMirrorAloneIsListedFromItAndNeverPulled() throws Exception {
        final DefaultProject project = new DefaultProject(context);
        project.add("https://forge.example/you/app.git", "app", "");
        final Path mirror = GateSupport.mirror(context, "default", "app");
        Files.createDirectories(mirror.getParent());
        final SubtreePlace place = new SubtreePlace(null, "default", "app");
        assertThatThrownBy(() -> subtrees.list(place)).isInstanceOf(Subtrees.NoSuchCheckout.class);
        git(dir, "clone", "-q", "--bare", checkout.toString(), mirror.toString());

        assertThat(subtrees.list(place).subtrees())
                .extracting(SubtreeRow::directory)
                .containsExactly("one", "two");
        assertThat(subtrees.list(place).origin()).isEqualTo("https://forge.example/you/app.git");
        assertThat(subtrees.keep(place, "one", one.toString(), "main", null).addressFrom())
                .isEqualTo("kept");
        assertThat(listed("one").address()).as("the checkout is another place").isNull();

        final String before = head(mirror);
        assertThatThrownBy(() -> subtrees.pull(place, List.of("one"), each -> {}))
                .isInstanceOf(Subtrees.NoSuchCheckout.class)
                .hasMessageContaining("never a mirror");
        assertThat(head(mirror)).isEqualTo(before);
    }

    @Test
    void theAddressesAreAskedAtOnceAndOneThatIsLateIsSaidSo() throws Exception {
        keep("one", one.toString(), "main");
        keep("two", two.toString(), "main");
        final CountDownLatch both = new CountDownLatch(2);
        final CommandRunner meeting =
                command -> {
                    if (command.arguments().contains("ls-remote")) {
                        both.countDown();
                        try {
                            // Passes only when the other address is asked meanwhile.
                            if (!both.await(20, TimeUnit.SECONDS)) {
                                throw new AssertionError("the addresses are asked in turn");
                            }
                        } catch (final InterruptedException ex) {
                            throw new AssertionError(ex);
                        }
                        if (command.arguments().contains(two.toString())) {
                            throw CommandException.timedOut(command, Duration.ofSeconds(1), "");
                        }
                    }
                    return runner.run(command);
                };
        final Subtrees.Parts real = Subtrees.Parts.of(context);
        final SourceRemote asking =
                new SourceRemote(
                        meeting,
                        url -> GitCredentials.Lease.EMPTY,
                        java.util.function.UnaryOperator.identity(),
                        Duration.ofSeconds(1));

        final List<SubtreeRow> listed =
                new Subtrees(
                                new Subtrees.Parts(
                                        real.sources(),
                                        asking,
                                        real.holding(),
                                        real.pulling(),
                                        real.topLevel(),
                                        real.history(),
                                        real.project(),
                                        real.place(),
                                        real.said(),
                                        real.build()))
                        .list(here())
                        .subtrees();

        assertThat(listed.getFirst().moved()).isFalse();
        assertThat(listed.getLast().moved()).isNull();
        assertThat(listed.getLast().movedWhy()).contains("in time");
    }

    @Test
    void aCallNamesOnePlace() {
        assertThat(named(Map.of("checkout", "/a")).checkout()).isEqualTo(Path.of("/a"));
        assertThat(named(Map.of("project", "p", "repository", "r")).project()).isEqualTo("p");
        for (final Map.Entry<String, Map<String, String>> wrong :
                List.of(
                        Map.entry("checkout", Map.<String, String>of()),
                        Map.entry("checkout", Map.of("checkout", "a")),
                        Map.entry("checkout", Map.of("checkout", "/a", "project", "p")),
                        Map.entry("repository", Map.of("project", "p")),
                        Map.entry("project", Map.of("repository", "r")))) {
            assertThat(
                            catchThrowableOfType(BadRequest.class, () -> named(wrong.getValue()))
                                    .field())
                    .isEqualTo(wrong.getKey());
        }
    }

    private static SubtreePlace named(final Map<String, String> members) {
        return SubtreePlace.named(
                members.get("checkout"), members.get("project"), members.get("repository"));
    }

    @Test
    void theCommandsKeepShowPullAndForget() throws Exception {
        final String at = checkout.toString();
        assertThat(run(0, "task", "subtrees", "-C", at)).contains("none is known");
        assertThat(
                        run(
                                65,
                                "task",
                                "subtree-source",
                                "keep",
                                "one",
                                "--address",
                                two.toString(),
                                "-C",
                                at))
                .contains("was not kept", "does not hold the commit");
        assertThat(
                        run(
                                0,
                                "task",
                                "subtree-source",
                                "keep",
                                "one",
                                "--address",
                                one.toString(),
                                "-C",
                                at))
                .contains(one.toString(), "confirmed by you", "up to date");
        commit(one, "FILE", "next\n");
        assertThat(run(0, "task", "subtrees", "-C", at)).contains("its branch moved");
        assertThat(run(0, "task", "subtrees", "--json", "-C", at)).contains("\"moved\":true");
        assertThat(run(70, "task", "subtrees", "pull", "one", "two", "-C", at))
                .contains("pulled     one in " + head(checkout), "failed     two: no address");
        assertThat(run(65, "task", "subtrees", "pull", "three", "-C", at)).contains("three");
        assertThat(run(0, "task", "subtree-source", "forget", "one", "-C", at))
                .contains("forgotten  one");
        assertThat(run(65, "task", "subtrees", "-C", dir.toString())).contains("no git checkout");
    }

    private String run(final int exit, final String... arguments) {
        final StringWriter said = new StringWriter();
        final CommandLine line = PoreloCli.commandLine(context);
        line.setOut(new PrintWriter(said, true)).setErr(new PrintWriter(said, true));
        assertThat(line.execute(arguments)).as(said.toString()).isEqualTo(exit);
        return said.toString();
    }

    private void assertNothingKept() {
        assertThat(new SubtreeSources(context).all(checkout)).isEmpty();
    }

    private SubtreePlace here() {
        return SubtreePlace.checkout(checkout);
    }

    private SubtreeRow listed(final String directory) throws Subtrees.Refused {
        return subtrees.list(here()).subtrees().stream()
                .filter(each -> each.directory().equals(directory))
                .findFirst()
                .orElseThrow();
    }

    private SubtreeRow keep(
            final String directory,
            final String address,
            final @org.jspecify.annotations.Nullable String branch)
            throws Subtrees.Refused {
        return subtrees.keep(here(), directory, address, branch, null);
    }

    private Path repository(final String name) throws IOException {
        final Path made = dir.resolve(name);
        git(dir, "init", "-q", "-b", "main", made.toString());
        git(made, "config", "user.name", name);
        git(made, "config", "user.email", name + "@example.org");
        commit(made, "FILE", name + "\n");
        return made;
    }

    private void commit(final Path repository, final String file, final String content)
            throws IOException {
        Files.writeString(repository.resolve(file), content);
        git(repository, "add", "--", file);
        git(repository, "commit", "-q", "-m", "change");
    }

    private String head(final Path repository) {
        return git(repository, "rev-parse", "HEAD").strip();
    }

    private static String git(final Path in, final String... arguments) {
        final List<String> all = new ArrayList<>(List.of("git", "-C", in.toString()));
        all.addAll(List.of(arguments));
        return new ProcessCommandRunner()
                .runOrFail(Command.of(all).withEnvironment(ALONE))
                .standardOutput();
    }
}
