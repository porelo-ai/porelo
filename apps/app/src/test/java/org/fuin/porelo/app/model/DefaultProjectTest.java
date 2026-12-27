package org.fuin.porelo.app.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import org.fuin.porelo.app.NoTasks;
import org.fuin.porelo.app.PoreloCli;
import org.fuin.porelo.app.TransportFixture;
import org.fuin.porelo.app.account.DefaultProject;
import org.fuin.porelo.app.account.ProjectSource;
import org.fuin.porelo.app.account.RepositoryAddress;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.messaging.TaskConversations;
import org.fuin.porelo.app.project.ProjectDeletion;
import org.fuin.porelo.app.project.ProjectFileCheck;
import org.fuin.porelo.app.project.Prune;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.ProjectException;
import org.fuin.porelo.core.project.SecurityClass;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Tests for the project {@code default}: work on a repository no followed project names, with
 * Porelo's settings.
 */
class DefaultProjectTest {

    @TempDir Path dir;

    private final CommandRunner runner = NoTasks.over(new ProcessCommandRunner());

    private PoreloContext context() {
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
        return new PoreloContext(runner, new PoreloPaths(xdg, dir.resolve("bin")), arguments -> 0)
                .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
    }

    @Test
    void aChosenRepositoryNameKeepsItsDots() {
        final DefaultProject project = new DefaultProject(context());

        assertThatCode(
                        () ->
                                project.add(
                                        "git@forge.example:you/site.git",
                                        "porelo-ai.github.io",
                                        ""))
                .as("a chosen name can be the repository's real name")
                .doesNotThrowAnyException();
        assertThat(ProjectReader.plain().read(project.file()).repositoryNames())
                .as("the chosen name remains usable through the generated project file")
                .contains("porelo-ai.github.io");
    }

    @ParameterizedTest
    @ValueSource(strings = {"..x", ".x", "x.", "a.-b", "a-.b", "abc-"})
    void anInvalidChosenRepositoryNameIsRefused(String name) {
        final DefaultProject project = new DefaultProject(context());

        assertThatThrownBy(() -> project.add("git@forge.example:you/site.git", name, ""))
                .as("'%s' must be refused before it becomes a directory or image name", name)
                .isInstanceOf(DefaultProject.Refused.class);
    }

    @ParameterizedTest
    @CsvSource({
        "porelo-ai.github.io, porelo-ai.github.io",
        "a..b, a-b",
        "a.-b, a-b",
        "a-.b, a-b",
        ".x, x",
        "abc-, abc",
        "x., x",
        "---..., repository"
    })
    void aNameDerivedFromAnAddressKeepsValidDotsAndCollapsesInvalidPunctuation(
            String checkout, String expected) {
        final String name = RepositoryAddress.nameOf("git@forge.example:you/" + checkout + ".git");

        assertThat(name)
                .as("the checkout's name is preserved where valid and otherwise made usable")
                .isEqualTo(expected);
        assertThatCode(() -> new org.fuin.porelo.core.project.Repository(name, null))
                .as("a derived name can always be used to create a repository")
                .doesNotThrowAnyException();
    }

    /** Harm: a checkout on Windows is proposed under its whole path. */
    @ParameterizedTest
    @CsvSource({
        "C:\\work\\shop, shop",
        "C:\\work\\Shop.git\\, shop",
        "\\\\server\\work\\shop, shop",
        "/work/odd\\shop, odd-shop"
    })
    void aFolderOfWindowsGivesItsOwnNameAndABackslashElsewhereSplitsNothing(
            String checkout, String expected) {
        assertThat(RepositoryAddress.nameOf(checkout)).isEqualTo(expected);
    }

    @ParameterizedTest
    @ValueSource(strings = {".", "-"})
    void truncatingADerivedNameStillEndsWithALetterOrDigit(String punctuation) {
        final String label = "a".repeat(62);

        assertThat(RepositoryAddress.nameOf("/checkout/" + label + punctuation + "b.git"))
                .as("truncating to 63 characters must not leave punctuation at the end")
                .isEqualTo(label);
    }

    @Test
    void aRepositoryIsAddedOnceNamedAfterItsAddressAndTheSameRepositoryAgainIsTheSameEntry()
            throws Exception {
        final DefaultProject project = new DefaultProject(context());

        final DefaultProject.Entry added =
                project.add("git@forge.example:you/Web-App.git", null, "");

        assertThat(added.name()).isEqualTo("web-app");
        assertThat(project.add("https://forge.example/you/Web-App", null, ""))
                .as("the same repository, spelt" + " differently")
                .isEqualTo(added);
        assertThat(project.add("git@other.example:other/web-app.git", null, "").name())
                .as("a name already taken")
                .isEqualTo("web-app-2");
        assertThat(project.entries()).hasSize(2);
        assertThat(
                        project.add(
                                        "https://forge.example/you/Web-App",
                                        null,
                                        "/home/you/web-app",
                                        "")
                                .name())
                .as("a checkout's online tasks have an entry of their own at that address")
                .isEqualTo("web-app-3");
        assertThat(project.add("https://forge.example/you/Web-App", null, "")).isEqualTo(added);
    }

    @Test
    void aNameThatIsTakenOrIsTheProjectsOwnIsRefused() throws Exception {
        final DefaultProject project = new DefaultProject(context());
        project.add("git@forge.example:you/app.git", "app", "");

        assertThatThrownBy(() -> project.add("git@forge.example:you/other.git", "app", ""))
                .isInstanceOf(DefaultProject.Refused.class)
                .hasMessageContaining("already");
        assertThatThrownBy(() -> project.add("git@forge.example:you/other.git", "default", ""))
                .isInstanceOf(DefaultProject.Refused.class)
                .hasMessageContaining("not a repository name");
    }

    // Harm: a check before a start takes a new time of the project's file for a change of the
    // access and asks every repository again.
    @Test
    void itsFileKeepsItsTimeUntilARepositoryChanges() throws Exception {
        final DefaultProject project = new DefaultProject(context());
        project.add("git@forge.example:you/app.git", null, "");
        final java.nio.file.attribute.FileTime before =
                java.nio.file.attribute.FileTime.fromMillis(1_000_000);
        java.nio.file.Files.setLastModifiedTime(project.file(), before);

        assertThat(java.nio.file.Files.getLastModifiedTime(project.file())).isEqualTo(before);

        project.add("git@forge.example:you/other.git", null, "");
        assertThat(java.nio.file.Files.getLastModifiedTime(project.file())).isNotEqualTo(before);
    }

    @Test
    void itsFileIsPorelosSettingsWithItsRepositoriesAndAnEditToItDoesNotLast() throws Exception {
        final DefaultProject project = new DefaultProject(context());
        project.add("git@forge.example:you/app.git", null, "");
        final Path file = project.file();
        Files.writeString(file, Files.readString(file).replace("guarded", "online"));

        final Project read = ProjectReader.plain().read(project.file());

        assertThat(read.name()).isEqualTo(DefaultProject.NAME);
        assertThat(read.securityClass()).isEqualTo(SecurityClass.GUARDED);
        assertThat(read.egress().sets()).isEmpty();
        assertThat(read.egress().domains()).isEmpty();
        assertThat(read.repositories())
                .singleElement()
                .satisfies(
                        repository ->
                                assertThat(repository.upstream())
                                        .isEqualTo("git@forge.example:you/app.git"));
    }

    @Test
    void theNameIsReservedAndTheProjectIsNeverRemovedNorALeftOver() throws Exception {
        final PoreloContext context = context();

        assertThat(ProjectSource.resolve(context, DefaultProject.NAME).outcome())
                .isEqualTo(ProjectSource.Outcome.BUILT_IN);
        assertThat(new ProjectDeletion(context).delete(DefaultProject.NAME, false, true).outcome())
                .isEqualTo(ProjectDeletion.Outcome.BUILT_IN);
        assertThat(
                        ProjectFileCheck.check(
                                        context,
                                        "project:\n  name: \"default\"\n  security_class: \"guarded\"\n"
                                                + "image:\n  from: \"ubuntu:24.04\"\n")
                                .refused())
                .singleElement()
                .asString()
                .contains("no other project");
        assertThat(new ProjectInventory(ProjectInventory.Parts.of(context)).projects())
                .anySatisfy(
                        summary -> {
                            assertThat(summary.name()).isEqualTo(DefaultProject.NAME);
                            assertThat(summary.repositories())
                                    .as("no phantom repository of its own")
                                    .isEmpty();
                            assertThat(Prune.orphaned(summary, java.util.Set.of())).isFalse();
                        });
    }

    @Test
    void aCheckoutClonedWithATokenGoesIntoDefaultWithoutIt() throws Exception {

        // Cloning with a token leaves it in the origin. Kept as it was, it was written into what
        // 'default' lists and printed in what the start said: a secret in a file and in scrollback.
        final PoreloContext context = context();
        final Path checkout = Files.createDirectories(dir.resolve("app"));
        initWithACommit(checkout);
        git(
                checkout,
                "remote",
                "add",
                "origin",
                "https://dev:ghp_secret123@forge.example/you/app.git");

        final WorkOrigin.Choice choice = WorkOrigin.fromCheckout(context, checkout);

        assertThat(new DefaultProject(context).entries())
                .singleElement()
                .satisfies(
                        entry ->
                                assertThat(entry.remote())
                                        .isEqualTo("https://forge.example/you/app.git"));
        assertThat(choice.said())
                .doesNotContain("ghp_secret123")
                .doesNotContain("dev:")
                .contains("carried a credential");
        // Everything Porelo wrote; the checkout's own git configuration is the developer's and
        // holds it still.
        try (var files = Files.walk(dir)) {
            for (final Path file :
                    files.filter(Files::isRegularFile)
                            .filter(file -> !file.startsWith(checkout))
                            .toList()) {
                assertThat(Files.readString(file))
                        .as(file.toString())
                        .doesNotContain("ghp_secret123");
            }
        }
        // The user of an ssh address is not a secret, and stays.
        assertThat(RepositoryAddress.withoutCredential("git@forge.example:you/app.git"))
                .isEqualTo("git@forge.example:you/app.git");
    }

    private static final String MARK = "marker-not-a-secret";

    /** Everything below the test's folder that names or holds the mark, but the checkout. */
    private java.util.List<String> holdingTheMark(final Path but) throws Exception {
        final java.util.List<String> holding = new java.util.ArrayList<>();
        try (var files = Files.walk(dir)) {
            for (final Path file : files.filter(each -> !each.startsWith(but)).toList()) {
                if (file.toString().contains(MARK)
                        || Files.isRegularFile(file) && Files.readString(file).contains(MARK)) {
                    holding.add(dir.relativize(file).toString());
                }
            }
        }
        return holding;
    }

    // Harm: a password in the origin's address is written into the state folder and printed.
    @ParameterizedTest
    @ValueSource(
            strings = {
                "user:" + MARK + "@host.example",
                "https://user:pa/" + MARK + "@host.example/x.git",
                "https://user:" + MARK + "#x@host.example/x.git",
                "https://user:" + MARK + "%40host.example/x.git",
                "hg::https://user:" + MARK + "@host.example/x",
                "bob:pa/" + MARK + "@host.example:acme/x.git",
                "//user:" + MARK + "@host.example/x.git"
            })
    void aStartWhoseOriginMayHoldAPasswordIsRefusedBeforeAnythingIsWritten(final String origin)
            throws Exception {
        final PoreloContext context = context();
        final Path checkout = Files.createDirectories(dir.resolve("app"));
        initWithACommit(checkout);
        git(checkout, "remote", "add", "origin", origin);

        assertThatThrownBy(() -> WorkOrigin.fromCheckout(context, checkout))
                .as(origin)
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining("git remote set-url origin ADDRESS")
                .hasMessageNotContainingAny(MARK, "host.example", "user", "bob");
        assertThat(dir.resolve("state/default")).as("nothing is written").doesNotExist();
        assertThat(holdingTheMark(checkout)).isEmpty();
    }

    // Harm: git's insteadOf turns a password into a path's part, which reads as an address.
    @ParameterizedTest
    @CsvSource({
        "https://user:pa/marker-not-a-secret@host.example/x.git, https://, true",
        "https://user:pa/marker-not-a-secret@host.example/x.git, https://user:, true",
        "https://user:marker-not-a-secret@host.example/x.git, https://, false",
        "https://user:marker-not-a-secret@host.example/x.git, https://user:, false"
    })
    void aPasswordGitsOwnRewritingHidesIsNotKept(
            final String origin, final String rewritten, final boolean refused) throws Exception {
        final PoreloContext context = context();
        final Path checkout = Files.createDirectories(dir.resolve("app"));
        initWithACommit(checkout);
        git(checkout, "config", "url./srv/git/.insteadOf", rewritten);
        git(checkout, "remote", "add", "origin", origin);

        if (refused) {
            assertThatThrownBy(() -> WorkOrigin.fromCheckout(context, checkout))
                    .isInstanceOf(ProjectException.class)
                    .hasMessageNotContaining(MARK);
        } else {
            assertThat(WorkOrigin.fromCheckout(context, checkout).said()).doesNotContain(MARK);
            assertThat(new DefaultProject(context).entries())
                    .extracting(DefaultProject.Entry::remote)
                    .containsExactly("https://host.example/x.git");
        }
        assertThat(holdingTheMark(checkout)).isEmpty();
    }

    // Harm: an address given to 'default' names the repository, its mirror and its file entry.
    @ParameterizedTest
    @ValueSource(
            strings = {
                "user:" + MARK + "@host.example",
                "https://user:pa/" + MARK + "@host.example/x.git",
                "hg::https://user:" + MARK + "@host.example"
            })
    void anAdditionWhoseAddressMayHoldAPasswordIsRefusedBeforeAnythingIsWritten(
            final String address) throws Exception {
        final DefaultProject project = new DefaultProject(context());

        assertThatThrownBy(() -> project.add(address, null, ""))
                .as(address)
                .isInstanceOf(DefaultProject.Refused.class)
                .hasMessageContaining("git remote")
                .hasMessageNotContainingAny(MARK, "host.example", "user");
        assertThat(dir.resolve("state/default")).as("nothing is written").doesNotExist();
    }

    // Harm: a password an earlier start kept goes on into the project's file, the mirror and what
    // is said, or the refusal stops the removal it recommends.
    @Test
    void anEntryKeptWithSuchAnAddressIsRefusedByNameAndCanBeTakenOut() throws Exception {
        final PoreloContext context = context();
        final Path checkout = Files.createDirectories(dir.resolve("app")).toRealPath();
        initWithACommit(checkout);
        git(checkout, "remote", "add", "origin", "git@forge.example:you/app.git");
        Files.writeString(
                record(),
                org.fuin.porelo.contracts.base.Json.write(
                        java.util.List.of(
                                java.util.Map.of(
                                        "name",
                                        "app",
                                        "upstream",
                                        checkout.toString(),
                                        "checkout",
                                        checkout.toString(),
                                        "remote",
                                        "https://user:pa/" + MARK + "@host.example/x"),
                                java.util.Map.of(
                                        "name", "good",
                                        "upstream", "https://example.org/g.git"))));
        final DefaultProject project = new DefaultProject(context);

        assertThatThrownBy(() -> WorkOrigin.fromCheckout(context, checkout))
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining("'porelo project default remove app'")
                .hasMessageNotContaining(MARK);
        assertThat(ProjectReader.plain().read(project.file()).repositoryNames())
                .as("the others stay usable")
                .containsExactly(DefaultProject.NAME, "good");

        assertThat(DefaultNamed.forget(context, "app")).as("it can be taken out").isNotNull();
        assertThat(holdingTheMark(checkout)).isEmpty();
        assertThat(WorkOrigin.fromCheckout(context, checkout).repository()).isEqualTo("app");
    }

    /**
     * What a checkout's origin is kept and printed as holds no part of a user part git or ssh reads
     * as a credential: not a token holding an at sign, an ssh password or a user spelt with {@code
     * %}; every address that holds none is kept as given, so what is fetched from it stays the
     * same.
     */
    @ParameterizedTest
    @CsvSource({
        "https://bob:tok@4711@example.org/you/app.git, https://example.org/you/app.git",
        "ssh://git:tok-4711@example.org/you/app.git, ssh://git@example.org/you/app.git",
        "bob%3Atok-4711@example.org:you/app.git, example.org:you/app.git",
        "git@forge.example:you/app.git, git@forge.example:you/app.git",
        "git@[2001:db8::1]:you/app.git, git@[2001:db8::1]:you/app.git",
        "ssh://git@forge.example:2222/you/app.git, ssh://git@forge.example:2222/you/app.git",
        "https://forge.example/you/app.git, https://forge.example/you/app.git",
        "file:///srv/git/app.git, file:///srv/git/app.git",
        "/srv/git/app@2.git, /srv/git/app@2.git"
    })
    void anOriginIsKeptWithoutAnySpellingOfACredential(final String origin, final String kept) {
        assertThat(RepositoryAddress.withoutCredential(origin)).as(origin).isEqualTo(kept);
    }

    @Test
    void aCheckoutWithNoCommitIsRefusedAndNothingIsAdded() throws Exception {
        final PoreloContext context = context();
        final Path checkout = Files.createDirectories(dir.resolve("fresh"));
        git(checkout, "init", "-q");
        git(checkout, "remote", "add", "origin", "git@forge.example:you/fresh.git");

        assertThatThrownBy(() -> WorkOrigin.fromCheckout(context, checkout))
                .as("a start in a fresh repository says what to do first")
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining("holds no commit yet")
                .hasMessageContaining("git commit");
        assertThat(new DefaultProject(context).entries())
                .as("the checkout is not added to 'default'")
                .isEmpty();
        assertThat(context.paths().xdg().data().resolve("mirrors"))
                .as("no mirror is made")
                .doesNotExist();
    }

    @Test
    void aCheckoutNoProjectNamesGoesIntoDefault() throws Exception {
        final PoreloContext context = context();
        final Path checkout = Files.createDirectories(dir.resolve("app"));
        initWithACommit(checkout);
        git(checkout, "remote", "add", "origin", "git@forge.example:you/app.git");

        final WorkOrigin.Choice choice = WorkOrigin.fromCheckout(context, checkout);

        assertThat(choice.project()).isEqualTo(DefaultProject.NAME);
        assertThat(choice.repository()).isEqualTo("app");
        // The checkout is the source both ways: its history goes in, its work comes back to it; its
        // remote is the person's own to pull and push, and is kept only to be shown.
        assertThat(new DefaultProject(context).entries())
                .singleElement()
                .satisfies(
                        entry -> {
                            assertThat(entry.checkout())
                                    .isEqualTo(checkout.toRealPath().toString());
                            assertThat(entry.upstream())
                                    .isEqualTo(checkout.toRealPath().toString());
                            assertThat(entry.source()).isEqualTo(DefaultProject.Source.CHECKOUT);
                            assertThat(entry.remote()).isEqualTo("git@forge.example:you/app.git");
                        });
        assertThat(choice.said())
                .contains(checkout.toRealPath().toString())
                .contains("porelo/<task>");
    }

    @Test
    void aCheckoutJoinsDefaultUnderItsDirectorysNameNotItsOrigins() throws Exception {
        final PoreloContext context = context();
        final Path checkout = Files.createDirectories(dir.resolve("work"));
        initWithACommit(checkout);
        git(checkout, "remote", "add", "origin", "git@forge.example:you/elsewhere.git");

        final WorkOrigin.Choice choice = WorkOrigin.fromCheckout(context, checkout);

        // Harm: -r, 'project default remove' and 'task list' would want a name the person never
        // sees.
        assertThat(choice.repository())
                .as("the start works on the repository under the checkout's directory name")
                .isEqualTo("work");
        assertThat(choice.said())
                .as("the start's line names the directory's name")
                .contains("added to 'default' as 'work'");
        assertThat(new DefaultProject(context).entries())
                .as("'default' lists it under the directory's name, its origin kept to be shown")
                .singleElement()
                .satisfies(
                        entry -> {
                            assertThat(entry.name()).as("name").isEqualTo("work");
                            assertThat(entry.remote())
                                    .as("remote")
                                    .isEqualTo("git@forge.example:you/elsewhere.git");
                        });
    }

    @Test
    void aDirectoryNameIsSpelledAsARepositoryNameAndTakesTheNextFreeOne() throws Exception {
        final PoreloContext context = context();
        final Path first = Files.createDirectories(dir.resolve("My_Work"));
        final Path second = Files.createDirectories(dir.resolve("other/My_Work"));
        for (final Path checkout : java.util.List.of(first, second)) {
            initWithACommit(checkout);
            git(checkout, "remote", "add", "origin", "git@forge.example:you/elsewhere.git");
        }

        assertThat(WorkOrigin.fromCheckout(context, first).repository())
                .as("a directory name is spelled as a repository name is")
                .isEqualTo("my-work");
        assertThat(WorkOrigin.fromCheckout(context, second).repository())
                .as("a name another checkout has takes the next free one")
                .isEqualTo("my-work-2");
    }

    @Test
    void twoCheckoutsWhoseDirectoryNameSpellsSixtyThreeCharactersBothJoinDefault()
            throws Exception {
        final PoreloContext context = context();
        // The cut that leaves room for "-2" ends at the hyphen, which a name cannot end in.
        final String name = "a".repeat(60) + "-bc";
        final Path first = Files.createDirectories(dir.resolve(name));
        final Path second = Files.createDirectories(dir.resolve("other").resolve(name));
        for (final Path checkout : java.util.List.of(first, second)) {
            initWithACommit(checkout);
        }

        assertThat(WorkOrigin.fromCheckout(context, first).repository())
                .as("the first keeps its whole name")
                .isEqualTo(name);
        assertThat(WorkOrigin.fromCheckout(context, second).repository())
                .as("the second is cut so its number fits in 63 characters")
                .isEqualTo("a".repeat(60) + "-2")
                .matches(org.fuin.porelo.core.project.Repository.NAME_PATTERN);
    }

    @Test
    void aCheckoutAlreadyInDefaultKeepsTheNameItHas() throws Exception {
        final PoreloContext context = context();
        final Path checkout = Files.createDirectories(dir.resolve("work"));
        initWithACommit(checkout);
        git(checkout, "remote", "add", "origin", "git@forge.example:you/elsewhere.git");
        final String path = checkout.toRealPath().toString();
        // As a start before the directory's name was taken recorded it: after its origin.
        new DefaultProject(context)
                .add(path, "elsewhere", path, "git@forge.example:you/elsewhere.git");

        final WorkOrigin.Choice choice = WorkOrigin.fromCheckout(context, checkout);

        assertThat(choice.repository())
                .as("a recorded entry keeps its name, so its tasks and mirror are found")
                .isEqualTo("elsewhere");
        assertThat(new DefaultProject(context).entries())
                .as("no second entry is added for the same checkout")
                .extracting(DefaultProject.Entry::name)
                .containsExactly("elsewhere");
    }

    @Test
    void twoCheckoutsOfOneRemoteAreTwoRepositoriesEachItsOwnSource() throws Exception {
        final PoreloContext context = context();
        final Path first = Files.createDirectories(dir.resolve("app"));
        final Path second = Files.createDirectories(dir.resolve("other/app"));
        for (final Path checkout : java.util.List.of(first, second)) {
            initWithACommit(checkout);
            git(checkout, "remote", "add", "origin", "git@forge.example:you/app.git");
        }

        assertThat(WorkOrigin.fromCheckout(context, first).repository()).isEqualTo("app");
        assertThat(WorkOrigin.fromCheckout(context, second).repository()).isEqualTo("app-2");
        assertThat(WorkOrigin.fromCheckout(context, first).repository())
                .as("the same checkout again")
                .isEqualTo("app");
        assertThat(new DefaultProject(context).entries())
                .extracting(DefaultProject.Entry::upstream)
                .containsExactly(first.toRealPath().toString(), second.toRealPath().toString());
    }

    @Test
    void aCloneBesideTheLocalRepositoryAddedByItsAddressIsItsOwnSourceAndItsWorkGoesBackToIt()
            throws Exception {
        // Harm: the start told the person approved work goes back to the clone, while the gate
        // forwarded it into the repository added by address, whose path differs only by ".git".
        final PoreloContext context = context();
        final Path seed = Files.createDirectories(dir.resolve("seed"));
        initWithACommit(seed);
        final Path bare = dir.resolve("app.git");
        git(dir, "clone", "-q", "--bare", seed.toString(), bare.toString());
        final Path clone = dir.resolve("app");
        git(dir, "clone", "-q", bare.toString(), clone.toString());
        final DefaultProject project = new DefaultProject(context);
        project.add(bare.toRealPath().toString(), null, "");

        final WorkOrigin.Choice choice = WorkOrigin.fromCheckout(context, clone);

        final String checkout = clone.toRealPath().toString();
        assertThat(choice.said())
                .as("the start names the clone as where approved work goes back")
                .contains(checkout + ", and approved work goes back there");
        assertThat(
                        java.util.Objects.requireNonNull(
                                        ProjectReader.plain()
                                                .read(project.file())
                                                .repository(choice.repository()),
                                        "the repository the start chose")
                                .upstream())
                .as("the gate of the repository the start chose forwards where the start said")
                .isEqualTo(checkout);
        assertThat(project.withUpstream(bare.toRealPath().toString()))
                .as("the repository added by its address stays its own")
                .isNotNull()
                .satisfies(entry -> assertThat(entry.name()).isNotEqualTo(choice.repository()));
    }

    @Test
    void twoLocalPathsAreOneRepositoryOnlyWhenTheyNameTheDirectoryGitOpens() throws Exception {
        final Path bare = Files.createDirectories(dir.resolve("app.git"));
        final Path beside = dir.resolve("app");

        assertThat(RepositoryAddress.same(bare.toString(), beside.toString()))
                .as("git opens app.git for app while no app stands beside it")
                .isTrue();
        Files.createDirectories(beside);
        assertThat(RepositoryAddress.same(bare.toString(), beside.toString()))
                .as("a directory app beside app.git is another repository")
                .isFalse();
        assertThat(RepositoryAddress.sameUpstream(bare.toString(), beside.toString()))
                .as("and an approval for one never holds for the other")
                .isFalse();
        assertThat(RepositoryAddress.same("file://" + beside + "/", beside.toString()))
                .as("one directory in two spellings")
                .isTrue();
    }

    @Test
    void aCheckoutAndItsGitDirectoryAreOneRepository() throws Exception {
        final Path clone = Files.createDirectories(dir.resolve("clone"));
        Files.createDirectories(clone.resolve(".git"));
        assertThat(RepositoryAddress.same(clone.toString(), clone.resolve(".git").toString()))
                .as("git opens clone/.git for both")
                .isTrue();
    }

    // A relative path belongs to a checkout or a file, never to where the daemon was started.
    @Test
    void aRelativePathIsNeverResolvedAgainstTheDaemonsDirectory() throws Exception {
        final Path here =
                Files.createTempDirectory(
                        Files.createDirectories(Path.of("target").toAbsolutePath()), "relative");
        try {
            final String relative = Path.of("").toAbsolutePath().relativize(here).toString();
            assertThat(RepositoryAddress.sameUpstream(relative, here.toString()))
                    .as("an approval for the directory never holds for a relative spelling of it")
                    .isFalse();
            assertThat(RepositoryAddress.same(relative, relative))
                    .as("the same spelling stays the same")
                    .isTrue();
        } finally {
            Files.deleteIfExists(here);
        }
    }

    @Test
    void anEntryAddedByAddressIsItsRemotesAsEveryEntryFromBeforeIs() throws Exception {
        final DefaultProject added = new DefaultProject(context());
        added.add("git@forge.example:you/lib.git", null, "");

        assertThat(added.entries())
                .singleElement()
                .satisfies(
                        entry -> {
                            assertThat(entry.source()).isEqualTo(DefaultProject.Source.REMOTE);
                            assertThat(entry.remote()).isEqualTo("git@forge.example:you/lib.git");
                        });
    }

    @Test
    void aCheckoutWithNoOriginIsItsOwnSourceAndNoCheckoutAtAllIsRefused() throws Exception {
        final PoreloContext context = context();
        final Path checkout = Files.createDirectories(dir.resolve("loose"));
        initWithACommit(checkout);

        // Its work comes back to it, so it needs no remote at all.
        assertThat(WorkOrigin.fromCheckout(context, checkout).repository()).isEqualTo("loose");
        assertThat(new DefaultProject(context).entries())
                .singleElement()
                .satisfies(entry -> assertThat(entry.remote()).isEmpty());
        assertThatThrownBy(
                        () ->
                                WorkOrigin.fromCheckout(
                                        context, Files.createDirectories(dir.resolve("plain"))))
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining("in no git checkout");
    }

    @Test
    void aRepositoryTakenOutForgetsThisMachinesDeployKeyForItAndSaysWhichToRemoveAtTheForge()
            throws Exception {
        // Removing a repository must not leave a key that silently restores its access.
        final char[] passphrase = "test passphrase".toCharArray();
        final PoreloContext context = context().asking(prompt -> passphrase.clone());
        context.vault().write(java.util.Map.of(), passphrase);
        context.openerAsking(false, new java.io.PrintWriter(new java.io.StringWriter()));
        final DefaultProject project = new DefaultProject(context);
        project.add("git@forge.example:you/app.git", null, "");
        final LeftDeployKeys.Key made =
                LeftDeployKeysTest.earlierKey(
                        context, "default", "app", "git@forge.example:you/app.git", false);

        assertThat(DefaultNamed.forget(context, "app"))
                .as("the person is told which earlier key to remove at the forge")
                .containsExactly(made);
        assertThat(context.vault().read(passphrase))
                .as("removing the repository forgets its private half")
                .doesNotContainKey(made.entry());
        assertThat(DefaultNamed.forget(context, "app")).as("no longer there").isNull();
    }

    // Harm: an address confirmed for a checkout stayed, and counted as confirmed for whatever lies
    // at its path next.
    @Test
    void aRemovedCheckoutsConfirmedSourcesAreForgottenAndAnothersStay() throws Exception {
        final PoreloContext context = context();
        final Path app = Files.createDirectory(dir.resolve("app")).toRealPath();
        final Path other = Files.createDirectory(dir.resolve("other")).toRealPath();
        final DefaultProject project = new DefaultProject(context);
        project.add(app.toString(), "app", app.toString(), "");
        final SubtreeSources sources = new SubtreeSources(context);
        final SubtreeSources.Kept lib =
                new SubtreeSources.Kept("lib", "/srv/lib.git", "main", false, null);
        sources.keep(app, lib);
        sources.keep(other, lib);

        assertThat(DefaultNamed.forget(context, "app")).isNotNull();

        assertThat(sources.kept(app, "lib")).isNull();
        assertThat(sources.kept(other, "lib")).isEqualTo(lib);
    }

    @Test
    void aRepositorysSourcesLieAtItsLocalUpstreamElseAtItsMirrorAndGoWithIt() throws Exception {
        final PoreloContext context = context();
        final DefaultProject project = new DefaultProject(context);
        final Path app = Files.createDirectory(dir.resolve("app")).toRealPath();
        project.add(app.toString(), "app", app.toString(), "");
        project.add("file://" + dir.resolve("bare.git"), "bare", "");
        project.add("git@forge.example:you/web.git", "web", "");
        final Project read = ProjectReader.plain().read(project.file());
        final java.util.function.Function<String, Path> place =
                name ->
                        read.allRepositories().stream()
                                .filter(repository -> repository.name().equals(name))
                                .map(repository -> SubtreeSources.place(context, read, repository))
                                .findFirst()
                                .orElseThrow();

        assertThat(place.apply("app")).isEqualTo(app);
        assertThat(place.apply("bare")).isEqualTo(dir.resolve("bare.git"));
        assertThat(place.apply("web")).isEqualTo(GateSupport.mirror(context, "default", "web"));

        final SubtreeSources sources = new SubtreeSources(context);
        final SubtreeSources.Kept lib =
                new SubtreeSources.Kept("lib", "/srv/lib.git", "main", false, null);
        sources.keep(place.apply("web"), lib);
        assertThat(DefaultNamed.forget(context, "web")).isNotNull();
        assertThat(sources.kept(place.apply("web"), "lib")).isNull();
    }

    @Test
    void aRepositoryStaysWhereItsCheckoutsSourcesCannotBeForgotten() throws Exception {
        final PoreloContext context = context();
        final Path app = Files.createDirectory(dir.resolve("app")).toRealPath();
        final DefaultProject project = new DefaultProject(context);
        project.add(app.toString(), "app", app.toString(), "");
        final Path record = context.paths().projects().subtreeSources();
        Files.createDirectories(record.getParent());
        Files.writeString(record, "broken");

        assertThatThrownBy(() -> DefaultNamed.forget(context, "app"))
                .isInstanceOf(SubtreeSources.Unusable.class);

        assertThat(project.entries()).hasSize(1);
    }

    @Test
    void oneRepositoryIsRecognisedWhicheverOfGitsSpellingsNamesIt() {
        assertThat(
                        RepositoryAddress.same(
                                "git@forge.example:you/app.git", "ssh://git@forge.example/you/app"))
                .isTrue();
        assertThat(
                        RepositoryAddress.same(
                                "https://Forge.Example/you/app/", "git@forge.example:you/app.git"))
                .isTrue();
        assertThat(
                        RepositoryAddress.same(
                                "git@forge.example:you/app.git", "git@forge.example:you/other.git"))
                .isFalse();
        assertThat(
                        RepositoryAddress.same(
                                "git@[2001:db8::1]:you/app.git", "ssh://git@[2001:db8::1]/you/app"))
                .as("an IPv6 host in either spelling")
                .isTrue();
        assertThat(
                        RepositoryAddress.same(
                                "https://[2001:db8::1]/you/app", "https://[2001:db8::2]/you/app"))
                .as("two IPv6 hosts")
                .isFalse();
        assertThat(RepositoryAddress.same("/srv/git/app.git", "/srv/git/app")).isTrue();
        assertThat(RepositoryAddress.same(null, "git@forge.example:you/app.git")).isFalse();
    }

    /** A checkout a start can take: its history holds a commit. */
    private void initWithACommit(final Path checkout) {
        git(checkout, "init", "-q");
        git(
                checkout,
                "-c",
                "user.name=T",
                "-c",
                "user.email=t@example.com",
                "-c",
                "commit.gpgsign=false",
                "commit",
                "-q",
                "--allow-empty",
                "-m",
                "initial");
    }

    private void git(Path where, String... arguments) {
        final java.util.List<String> all =
                new java.util.ArrayList<>(java.util.List.of("git", "-C", where.toString()));
        all.addAll(java.util.List.of(arguments));
        assertThat(runner.run(Command.of(all)).successful()).as(String.join(" ", all)).isTrue();
    }

    @Test
    void twoWritersAtOnceLoseNoRepositoryAndNeitherFails() throws Exception {

        // Measured on the VM: two processes wrote default's project file through one staged name,
        // and the second found it gone - "the project file of 'default' cannot be written:
        // .project.yml.new -> project.yml".
        final java.util.concurrent.ExecutorService pool =
                java.util.concurrent.Executors.newFixedThreadPool(4);
        try {
            final java.util.List<java.util.concurrent.Future<?>> done = new java.util.ArrayList<>();
            for (int i = 0; i < 16; i++) {
                final int n = i;
                done.add(
                        pool.submit(
                                () -> {
                                    // A machine of its own each, as two processes have.
                                    final DefaultProject own = new DefaultProject(context());
                                    own.add("git@forge.example:you/repo-" + n + ".git", null, "");
                                    return own.file();
                                }));
            }
            for (final java.util.concurrent.Future<?> each : done) {
                each.get();
            }
        } finally {
            pool.shutdownNow();
        }

        assertThat(new DefaultProject(context()).entries()).hasSize(16);
    }

    private Path record() throws Exception {
        final Path record = dir.resolve("state/porelo/default/repositories.json");
        Files.createDirectories(record.getParent());
        return record;
    }

    @Test
    void itsFileNamesNoTransportAndNobodyToReach() {
        final Project project = ProjectReader.plain().read(new DefaultProject(context()).file());

        assertThat(project.mail().conversations())
                .as("no transport of its own, whatever this machine has")
                .isEmpty();
        assertThat(project.mail().peers()).isEmpty();
    }

    private static String sectionWriting() {
        return "x:\n    upstream: \"a\"\nmail:\n  peers:\n    room:\n      address: \"chat:\"\n    z";
    }

    private void recorded(final String name) throws Exception {
        Files.writeString(
                record(),
                org.fuin.porelo.contracts.base.Json.write(
                        java.util.List.of(
                                java.util.Map.of(
                                        "name", name, "upstream", "https://example.org/r.git"))));
    }

    @Test
    void aNameInTheRecordThatWouldWriteASectionNeverReachesTheFile() throws Exception {
        // A name goes into the written file as it stands, so a line end in it wrote a 'mail'
        // section with a room peer, and the reader read it.
        recorded(sectionWriting());

        final Path file = new DefaultProject(context()).file();
        final Project project = ProjectReader.plain().read(file);

        assertThat(project.mail().conversations()).isEmpty();
        assertThat(project.mail().peers()).isEmpty();
        assertThat(Files.readString(file)).doesNotContain("mail:").doesNotContain("repositories:");
    }

    @Test
    void oneBadNameStopsNoListingAndCanStillBeRemoved() throws Exception {
        // Read for every project a machine lists, so a refusal here stopped the daemon's watches.
        recorded(sectionWriting());
        final PoreloContext context = context();

        assertThat(new ProjectInventory(ProjectInventory.Parts.of(context)).projects())
                .as("the machine's projects are still listed")
                .anySatisfy(project -> assertThat(project.name()).isEqualTo(DefaultProject.NAME));
        assertThat(new DefaultProject(context).entries()).hasSize(1);

        DefaultNamed.forget(context, sectionWriting());

        assertThat(new DefaultProject(context).entries()).isEmpty();
    }

    @Test
    void theListingMarksABadNameOnOneLineAndKeepsTheGoodOnes() throws Exception {
        Files.writeString(
                record(),
                org.fuin.porelo.contracts.base.Json.write(
                        java.util.List.of(
                                java.util.Map.of(
                                        "name", "\u001b]0;x\u0007\nbad",
                                        "upstream", "https://example.org/b.git"),
                                java.util.Map.of(
                                        "name", "good",
                                        "upstream", "https://example.org/g.git"))));
        final java.io.StringWriter out = new java.io.StringWriter();
        final picocli.CommandLine cli = PoreloCli.commandLine(context());
        cli.setOut(new java.io.PrintWriter(out));

        assertThat(cli.execute("project", "default", "list")).isZero();

        assertThat(out.toString())
                .as("a name from the file is no terminal's control sequence and no second line")
                .doesNotContain("\u001b")
                .contains("no task can use it")
                .contains("https://example.org/g.git");
        assertThat(out.toString().lines()).hasSize(2);
    }

    @Test
    void anOlderNameEndingInAHyphenIsLeftOutAndNamedNotFailed() throws Exception {
        // Taken before names had to end in a letter or digit.
        recorded("repo-");

        assertThat(Files.readString(new DefaultProject(context()).file())).doesNotContain("repo-");
    }

    private void recordedTwo(final String firstName, final String firstUpstream) throws Exception {
        Files.writeString(
                record(),
                org.fuin.porelo.contracts.base.Json.write(
                        java.util.List.of(
                                java.util.Map.of("name", firstName, "upstream", firstUpstream),
                                java.util.Map.of(
                                        "name", "good",
                                        "upstream", "https://example.org/g.git"))));
    }

    @Test
    void anUpstreamTheReaderRefusesIsLeftOutAndTheOthersStay() throws Exception {
        // It stayed one value, but the reader refused it, and so the whole file: every repository
        // of the project was gone, and it could not be removed either.
        recordedTwo("app", "https://example.org/r.git\"\nmail:\n  peers: {}");
        final PoreloContext context = context();

        final Project project = ProjectReader.plain().read(new DefaultProject(context).file());

        assertThat(project.repositoryNames()).containsExactly(DefaultProject.NAME, "good");
        assertThat(project.mail().conversations()).isEmpty();

        DefaultNamed.forget(context, "app");

        assertThat(new DefaultProject(context).entries())
                .extracting(DefaultProject.Entry::name)
                .containsExactly("good");
    }

    @Test
    void theListingPrintsNoUpstreamThatHoldsAControlSequence() throws Exception {
        recordedTwo("app", "https://example.org/\u001b]0;x\u0007\nsecond");
        final java.io.StringWriter out = new java.io.StringWriter();
        final picocli.CommandLine cli = PoreloCli.commandLine(context());
        cli.setOut(new java.io.PrintWriter(out));

        assertThat(cli.execute("project", "default", "list")).isZero();

        assertThat(out.toString()).doesNotContain("\u001b").contains("no task can use it");
        assertThat(out.toString().lines()).hasSize(2);
    }

    @Test
    void anUpstreamReadAsAnOptionIsLeftOutToo() throws Exception {
        recordedTwo("app", "--upload-pack=x");

        assertThat(
                        ProjectReader.plain()
                                .read(new DefaultProject(context()).file())
                                .repositoryNames())
                .containsExactly(DefaultProject.NAME, "good");
    }

    @Test
    void aNameTwiceIsWrittenOnceSoTheFileStaysReadable() throws Exception {
        Files.writeString(
                record(),
                org.fuin.porelo.contracts.base.Json.write(
                        java.util.List.of(
                                java.util.Map.of(
                                        "name", "app", "upstream", "https://a.example/a.git"),
                                java.util.Map.of(
                                        "name", "app", "upstream", "https://b.example/b.git"))));
        final DefaultProject project = new DefaultProject(context());

        assertThat(ProjectReader.plain().read(project.file()).repositoryNames())
                .containsExactly(DefaultProject.NAME, "app");
        assertThat(project.withUpstream("https://b.example/b.git"))
                .as("the one left out is not found, or its name would stand for the other's work")
                .isNull();
    }

    @Test
    void aRepositoryUnderABadOldNameCanBeAddedUnderAGoodOne() throws Exception {
        // Found by its upstream, the old entry was answered, and a task then asked the file for a
        // repository that is not in it.
        recordedTwo("repo-", "https://example.org/repo.git");
        final DefaultProject project = new DefaultProject(context());

        assertThat(project.withUpstream("https://example.org/repo.git")).isNull();

        final DefaultProject.Entry added = project.add("https://example.org/repo.git", "repo", "");

        assertThat(added.name()).isEqualTo("repo");
        assertThat(ProjectReader.plain().read(project.file()).repositoryNames())
                .containsExactlyInAnyOrder(DefaultProject.NAME, "repo", "good");
        assertThat(project.withUpstream("https://example.org/repo.git")).isEqualTo(added);
    }

    @Test
    void aTaskWhoseStartNamedNoConversationIsEnrolledNowhereWhateverTheFileSays() throws Exception {
        final Path file = dir.resolve("project.yml");
        Files.writeString(
                file,
                """
                project:
                  name: "default"
                  security_class: "guarded"
                image:
                  from: "ubuntu:24.04"
                mail:
                  peers:
                    room:
                      address: "chat:"
                """);
        final Project named = ProjectReader.plain().read(file);
        assertThat(named.mail().conversations()).as("the file does name a room").isNotEmpty();
        final Path mark = dir.resolve("asked");
        final Path adapter =
                org.fuin.porelo.testing.Adapters.file(dir.resolve("data/porelo/adapters"), "chat");
        Files.writeString(adapter, TransportFixture.standIn(adapter) + "touch " + mark + "\n");
        assertThat(adapter.toFile().setExecutable(true)).as("the transport runs").isTrue();

        assertThat(new TaskConversations(context()).enroll(named, "porelo-default-fix")).isNull();
        assertThat(mark).as("the transport was not run at all").doesNotExist();
    }
}
