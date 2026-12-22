package org.fuin.porelo.app.base;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.fuin.porelo.app.gate.OwnPullRequests;
import org.fuin.porelo.app.gate.RunPlaceCheck;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.RunPlace;
import org.fuin.porelo.app.model.StartParts;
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
 * The account a task writes under at a pull request: the forge instance's, whoever opened the pull
 * request.
 *
 * <p>Guards against a start asking the vault for an entry of the account that opened the pull
 * request, and against a task brought back being refused for an account its record once held.
 */
class ColleaguesPullRequestAccountTest {

    private static final String PULL_REQUEST = "https://forge.example.org/uc/web-app/pull/7";

    private static final String FORGE_ENTRY = "read-token";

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

    private final List<String> instancesAsked = new ArrayList<>();
    private org.fuin.porelo.gate.review.@Nullable PlaceUnreadable lookupFailure;

    @Test
    void aProjectEditDuringBranchLookupCannotChangeTheStartsReviewInstance() throws Exception {
        final String first =
                Files.readString(projectFile)
                        + "reviews:\n  adapter: first\n  address: https://forge.example.org/\n";
        Files.writeString(projectFile, first);
        check().taken(
                        projectFile,
                        "fix",
                        "web",
                        asked(Set.of(Right.REPLY)),
                        false,
                        null,
                        new RunPlaceCheck.Place.PullRequest(PULL_REQUEST),
                        () -> {
                            try {
                                Files.writeString(
                                        projectFile,
                                        first.replace("adapter: first", "adapter: second"));
                            } catch (java.io.IOException ex) {
                                throw new java.io.UncheckedIOException(ex);
                            }
                            return BRANCH;
                        },
                        () -> null);
        assertThat(instancesAsked)
                .as("one project snapshot governs every credential lookup")
                .isNotEmpty()
                .containsOnly("first");
    }

    @Test
    void aLiveUnknownInstanceKeepsTheTopLevelContractRefusal() {
        lookupFailure =
                new org.fuin.porelo.gate.review.PlaceUnreadable(
                        org.fuin.porelo.gate.review.PlaceUnreadable.Reason.UNKNOWN_FORGE,
                        "no installed adapter describes a review service");
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () ->
                                check().taken(
                                                projectFile,
                                                "fix",
                                                "web",
                                                asked(Set.of(Right.REPLY)),
                                                false,
                                                null,
                                                new RunPlaceCheck.Place.PullRequest(PULL_REQUEST),
                                                () -> BRANCH,
                                                () -> null))
                .as("the resolver's exception has the same contract as absence")
                .isInstanceOfSatisfying(
                        RunPlaceCheck.Refused.class,
                        ex ->
                                assertThat(ex.refusal().error())
                                        .as("the public refusal")
                                        .isEqualTo("UnknownForge"));
    }

    @Test
    void aStartAtAColleaguesPullRequestRecordsNoAccountAndAsksForNoAuthorsEntry() {
        final StartParts taken =
                check().taken(
                                projectFile,
                                "fix",
                                "web",
                                asked(Set.of(Right.REPLY)),
                                false,
                                null,
                                new RunPlaceCheck.Place.PullRequest(PULL_REQUEST),
                                () -> BRANCH,
                                () -> null);

        assertThat(taken.parts().document())
                .as("the record keeps no account for the task")
                .doesNotContainKey("writeAs");
        assertThat(asked)
                .as("the forge's own entry, and never an author's")
                .contains(FORGE_ENTRY)
                .doesNotContain(AUTHOR_ENTRY);
        assertThat(started).as("the start goes on").hasSize(1);
    }

    @Test
    void atTheTasksOwnPullRequestTheStartGoesOnWithoutTheVaultHoldingAnAuthorsEntry() {
        openFromBranch = Optional.of(PULL_REQUEST);

        final StartParts taken =
                check().taken(
                                projectFile,
                                "fix",
                                "web",
                                asked(null),
                                false,
                                null,
                                new RunPlaceCheck.Place.PullRequest(PULL_REQUEST),
                                () -> BRANCH,
                                () -> null);

        assertThat(taken.parts().worksOnItsOwn()).as("its own work").isTrue();
        assertThat(asked)
                .as("no author's entry is asked for, held or not")
                .doesNotContain(AUTHOR_ENTRY);
        assertThat(started).as("the start goes on").hasSize(1);
    }

    @Test
    void aTaskBroughtBackThatRecordedAnotherTasksWorkIsNotRefusedForAnAccount() {
        final java.util.Map<String, Object> older =
                new java.util.LinkedHashMap<>(
                        asked(Set.of(Right.REPLY)).atAnothersWork().document());
        older.put("writeAs", "author");
        final TaskParts recorded = TaskParts.of(older);

        final StartParts taken =
                check().taken(
                                projectFile,
                                "fix",
                                "web",
                                asked(null),
                                false,
                                null,
                                new RunPlaceCheck.Place.PullRequest(PULL_REQUEST),
                                () -> BRANCH,
                                () -> recorded);

        assertThat(taken.parts()).as("the recorded parts are kept").isEqualTo(recorded);
        assertThat(started).as("the start goes on").hasSize(1);
    }

    private static TaskParts.Asked asked(final @Nullable Set<Right> rights) {
        return new TaskParts.Asked(rights, null, null, false, false, false, false);
    }

    private RunPlaceCheck check() {
        return new RunPlaceCheck(
                context,
                new RunPlaceCheck.Forges() {
                    @Override
                    public Optional<ForgeInstance> of(
                            final URI url, final org.fuin.porelo.core.project.ServiceInstance named)
                            throws org.fuin.porelo.gate.review.PlaceUnreadable {
                        if (lookupFailure != null) throw lookupFailure;
                        if (named != null) instancesAsked.add(named.adapter());
                        return Optional.of(
                                new ForgeInstance(
                                        "forge.example.org",
                                        "forge-a",
                                        CommentReading.EXTENDED,
                                        new org.fuin.porelo.core.project.ServiceInstance(
                                                "forge-a",
                                                "https://" + "forge.example.org" + "/",
                                                null)));
                    }

                    @Override
                    public boolean installed(final String adapter) {
                        return true;
                    }

                    @Override
                    public Optional<Boolean> holds(
                            final org.fuin.porelo.gate.review.ReviewNeed need) {
                        asked.add(need.credential() == null ? "read-token" : need.credential());
                        return Optional.of(!AUTHOR_ENTRY.equals(need.credential()));
                    }
                },
                new OwnPullRequests(
                        (name, api, credential, upstream, branch) -> {
                            lookedUp.add(branch);
                            return openFromBranch;
                        },
                        entry -> new ForgeCredential(ReviewStandIns.id(entry), "lent")),
                (project, task, place, ref, instance) -> started.add(place));
    }
}
