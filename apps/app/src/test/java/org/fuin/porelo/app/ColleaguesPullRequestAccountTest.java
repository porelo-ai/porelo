package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.gate.review.CommentReading;
import org.fuin.porelo.gate.review.ForgeCredential;
import org.fuin.porelo.gate.review.ForgeInstance;
import org.fuin.porelo.gate.review.Right;
import org.fuin.porelo.gate.review.TaskParts;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The account a task writes under at a pull request that is not open from its own branch: the
 * starting person's own, never the pull request's author's.
 *
 * <p>Guards against a task writing its comments and replies under an account the starting person
 * does not hold, and against a start that names that account getting as far as a run, a lent token
 * or anything made.
 */
class ColleaguesPullRequestAccountTest {

    private static final String PULL_REQUEST = "https://forge.example.org/uc/web-app/pull/7";

    private static final String FORGE_ENTRY = "git.token.forge.example.org";

    private static final String AUTHOR_ENTRY = "git.author.forge.example.org";

    private static final String BRANCH = "porelo/fix";

    @TempDir Path dir;

    private PoreloContext context;

    private Path projectFile;

    /** The entries the vault was asked whether it holds. */
    private final List<String> asked = new ArrayList<>();

    /** The pull requests the adapter was asked about, by the branch they are open from. */
    private final List<String> lookedUp = new ArrayList<>();

    /** What reached the run's start. */
    private final List<RunPlace> started = new ArrayList<>();

    /** The pull request open from the task's branch, as the forge answers. */
    private Optional<String> openFromBranch = Optional.empty();

    @BeforeEach
    void machine() throws IOException {
        context =
                new PoreloContext(
                        new FakeCommandRunner(),
                        new PoreloPaths(
                                new XdgPaths(
                                        dir.resolve("config"),
                                        dir.resolve("data"),
                                        dir.resolve("state"),
                                        dir.resolve("run"),
                                        dir),
                                dir.resolve("bin")),
                        args -> 0);
        projectFile = context.paths().projects().defaultProjectFile("demo");
        Files.createDirectories(projectFile.getParent());
        Files.writeString(
                projectFile,
                """
                project:
                  name: "demo"
                  security_class: "guarded"
                image:
                  from: "ubuntu:24.04"
                repositories:
                  web:
                    upstream: "https://forge.example.org/uc/web-app.git"
                """);
    }

    @Test
    void aStartAtAColleaguesPullRequestNamingNoAccountWritesAsTheStartingPerson() {
        final StartParts taken =
                check().taken(
                                projectFile,
                                "fix",
                                "web",
                                asked(Set.of(Right.REPLY), null),
                                false,
                                null,
                                new RunPlaceCheck.Place.PullRequest(PULL_REQUEST),
                                () -> BRANCH,
                                () -> null);

        assertThat(taken.parts().document())
                .as("the account recorded for the task")
                .containsEntry("writeAs", "review");
        assertThat(asked)
                .as("the forge's own entry, the starting person's, and never the author's")
                .contains(FORGE_ENTRY)
                .doesNotContain(AUTHOR_ENTRY);
        assertThat(started).as("the start goes on").hasSize(1);
    }

    @Test
    void aStartAtAColleaguesPullRequestNamingTheAuthorIsRefusedBeforeAnythingIsMade() {
        for (final boolean authorHeld : List.of(true, false)) {
            asked.clear();
            final RunPlaceCheck.Refusal refusal =
                    refused(asked(Set.of(Right.REPLY), "author"), () -> null, authorHeld);

            assertThat(refusal.error())
                    .as(
                            "the author named at a colleague's pull request, entry held: %s",
                            authorHeld)
                    .isEqualTo("org.varlink.service.InvalidParameter");
            assertThat(refusal.fields())
                    .as("the parameter it names")
                    .isEqualTo(java.util.Map.of("parameter", "writeAs"));
            assertThat(asked)
                    .as("the author's entry is not asked for")
                    .doesNotContain(AUTHOR_ENTRY);
        }
        assertThat(started).as("nothing reached the run's start").isEmpty();
    }

    @Test
    void aStartNamingTheAuthorAtAPullRequestOpenedByHandFromAnotherBranchIsRefused() {
        openFromBranch = Optional.of("https://forge.example.org/uc/web-app/pull/8");

        final RunPlaceCheck.Refusal refusal =
                refused(asked(Set.of(Right.REPLY), "author"), () -> null, true);

        assertThat(lookedUp)
                .as("the forge was asked which pull request is the task's")
                .isNotEmpty();
        assertThat(refusal.fields())
                .as("a pull request not open from the task's branch, whoever opened it")
                .isEqualTo(java.util.Map.of("parameter", "writeAs"));
        assertThat(started).as("nothing reached the run's start").isEmpty();
    }

    @Test
    void aTaskBroughtBackThatRecordedTheAuthorAtAColleaguesPullRequestIsRefused() {
        final TaskParts recorded = asked(Set.of(Right.REPLY), "author").atAnothersWork();

        final RunPlaceCheck.Refusal refusal = refused(asked(null, null), () -> recorded, true);

        assertThat(refusal.fields())
                .as("the recorded account is refused as a named one is")
                .isEqualTo(java.util.Map.of("parameter", "writeAs"));
        assertThat(asked).as("the author's entry is not asked for").doesNotContain(AUTHOR_ENTRY);
        assertThat(started).as("nothing reached the run's start").isEmpty();
    }

    @Test
    void atTheTasksOwnPullRequestNoAccountOrTheAuthorStillWritesAsTheAuthor() {
        openFromBranch = Optional.of(PULL_REQUEST);

        for (final String named : new String[] {null, "author"}) {
            final StartParts taken =
                    check().taken(
                                    projectFile,
                                    "fix",
                                    "web",
                                    asked(null, named),
                                    false,
                                    null,
                                    new RunPlaceCheck.Place.PullRequest(PULL_REQUEST),
                                    () -> BRANCH,
                                    () -> null);

            assertThat(taken.parts().writesAsOpener())
                    .as("its own pull request, account named: %s", named)
                    .isTrue();
        }
        assertThat(asked).as("the author's entry is asked for").contains(AUTHOR_ENTRY);
    }

    private static TaskParts.Asked asked(
            final @Nullable Set<Right> rights, final @Nullable String writeAs) {
        return new TaskParts.Asked(rights, null, writeAs, null, false, false, false, false);
    }

    private RunPlaceCheck.Refusal refused(
            final TaskParts.Asked start,
            final java.util.function.Supplier<@Nullable TaskParts> recorded,
            final boolean authorHeld) {
        final RunPlaceCheck.Refused refused =
                catchThrowableOfType(
                        RunPlaceCheck.Refused.class,
                        () ->
                                check(authorHeld)
                                        .taken(
                                                projectFile,
                                                "fix",
                                                "web",
                                                start,
                                                false,
                                                null,
                                                new RunPlaceCheck.Place.PullRequest(PULL_REQUEST),
                                                () -> BRANCH,
                                                recorded));
        assertThat(refused).as("the start is refused").isNotNull();
        return refused.refusal();
    }

    private RunPlaceCheck check() {
        return check(true);
    }

    private RunPlaceCheck check(final boolean authorHeld) {
        return new RunPlaceCheck(
                context,
                new RunPlaceCheck.Forges() {
                    @Override
                    public Optional<ForgeInstance> of(final URI url) {
                        return Optional.of(
                                new ForgeInstance(
                                        "forge.example.org",
                                        "forgejo",
                                        CommentReading.EXTENDED,
                                        null));
                    }

                    @Override
                    public boolean installed(final String adapter) {
                        return true;
                    }

                    @Override
                    public Optional<Boolean> holds(final String entry) {
                        asked.add(entry);
                        return Optional.of(!AUTHOR_ENTRY.equals(entry) || authorHeld);
                    }
                },
                new OwnPullRequests(
                        (name, credential, upstream, branch) -> {
                            lookedUp.add(branch);
                            return openFromBranch;
                        },
                        entry -> new ForgeCredential(entry, "lent")),
                (task, place, ref) -> started.add(place));
    }
}
