package org.fuin.porelo.app.gate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.fuin.porelo.app.model.GoesOnIn;
import org.fuin.porelo.app.model.StartParts;
import org.fuin.porelo.app.model.UpstreamProbe;
import org.fuin.porelo.app.model.WorkTarget;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.ServiceInstance;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.fuin.porelo.gate.review.CommentReading;
import org.fuin.porelo.gate.review.ForgeInstance;
import org.fuin.porelo.gate.review.PlaceUnreadable;
import org.fuin.porelo.gate.review.PullRequestFacts;
import org.fuin.porelo.gate.review.PullRequestRef;
import org.fuin.porelo.gate.review.PullRequestState;
import org.fuin.porelo.gate.review.ReviewNeed;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Harm: a task pushes to a branch that is not its project's, or to one nobody reviews any more. */
class PullRequestToGoOnInTest {

    private static final String ADDRESS = "https://forge.example.org/uc/backend/pull/7";

    private static final String HEAD = "a".repeat(40);

    @TempDir Path dir;

    private Project project;

    private final List<String> asked = new ArrayList<>();

    private PullRequestState state = PullRequestState.OPEN;

    private @Nullable String branch = "porelo/old";

    private @Nullable String owner = "uc";

    private Optional<String> main = Optional.of("main");

    private @Nullable String at = HEAD;

    private boolean known = true;

    private PlaceUnreadable.@Nullable Reason unread;

    @BeforeEach
    void readProject() throws Exception {
        project =
                ProjectReader.plain()
                        .read(
                                Files.writeString(
                                        dir.resolve("project.yml"),
                                        """
                                        project:
                                          name: "uc"
                                          security_class: "guarded"
                                        image:
                                          from: "ubuntu:24.04"
                                        repositories:
                                          backend:
                                            upstream: "git@forge.example.org:uc/backend.git"
                                          web:
                                            upstream: "https://forge.example.org/uc/web.git"
                                          none: {}
                                        """));
    }

    // Harm: a guarded task at a fork's pull request is refused, or an online one pushes to the
    // fork.
    @Test
    void aForksPullRequestTakesCodeThatWaitsAndNoneThatGoesAtOnce() throws Exception {
        owner = "somebody";
        final PullRequestRef ref =
                PullRequestRef.of(URI.create("https://forge.example.org/uc/web/pull/7"));

        final StartParts.Changes waits =
                reader().changes(project, project.repository("web"), ref, INSTANCE);

        assertThat(waits.onto()).isNull();
        assertThat(waits.pullRequest().owner()).isEqualTo("somebody");
        assertThat(waits.pullRequest().branch()).isEqualTo(branch);

        final Project online =
                WorkTarget.online(
                        project.toBuilder()
                                .repositories(List.of(project.repository("web")))
                                .build(),
                        "https://forge.example.org/uc/web.git");
        assertThatThrownBy(() -> reader().changes(online, online.repository("web"), ref, INSTANCE))
                .isInstanceOf(GoesOnIn.Refused.class)
                .hasMessageContaining("fork");
        owner = "uc";
        assertThat(reader().changes(online, online.repository("web"), ref, INSTANCE).onto())
                .isEqualTo(new GoesOnIn(String.valueOf(branch), at));
    }

    private static final ForgeInstance INSTANCE =
            new ForgeInstance(
                    "forge.example.org",
                    "forge-a",
                    CommentReading.EXTENDED,
                    new ServiceInstance("forge-a", "https://forge.example.org/", null));

    private GoesOnIn read(final String repository, final String address) throws GoesOnIn.Refused {
        return reader().read(project, project.repository(repository), address);
    }

    private PullRequestToGoOnIn reader() {
        return new PullRequestToGoOnIn(
                new RunPlaceCheck.Forges() {
                    @Override
                    public Optional<ForgeInstance> of(
                            final URI url, final @Nullable ServiceInstance named) {
                        return known
                                ? Optional.of(
                                        new ForgeInstance(
                                                "forge.example.org",
                                                "forge-a",
                                                CommentReading.EXTENDED,
                                                new ServiceInstance(
                                                        "forge-a",
                                                        "https://forge.example.org/",
                                                        null)))
                                : Optional.empty();
                    }

                    @Override
                    public boolean installed(final String adapter) {
                        return true;
                    }

                    @Override
                    public Optional<Boolean> holds(final ReviewNeed need) {
                        return Optional.of(true);
                    }
                },
                (instance, ref) -> {
                    asked.add(instance.adapter() + " " + ref.url());
                    if (unread != null) throw new PlaceUnreadable(unread, "said");
                    return new AdapterForgeReview.Sourced(facts(ref), branch, owner);
                },
                (of, named, upstream, beside) ->
                        main.map(each -> new UpstreamProbe.Heads(each, at)));
    }

    private PullRequestFacts facts(final PullRequestRef ref) {
        final boolean merged = state == PullRequestState.MERGED;
        return new PullRequestFacts(
                ref,
                "https://forge.example.org/uc/backend",
                HEAD,
                "b".repeat(40),
                "c".repeat(40),
                state,
                false,
                merged ? "d".repeat(40) : null,
                merged ? "main" : null,
                state == PullRequestState.OPEN ? null : Instant.parse("2026-11-01T09:00:00Z"),
                null);
    }

    private void refused(final String repository, final boolean ended, final String why) {
        assertThatThrownBy(() -> read(repository, ADDRESS))
                .isInstanceOfSatisfying(
                        GoesOnIn.Refused.class,
                        refused -> assertThat(refused.ended()).isEqualTo(ended))
                .hasMessageContaining(ADDRESS)
                .hasMessageContaining(why);
    }

    private void unreadable(final String error) {
        assertThatThrownBy(() -> read("backend", ADDRESS))
                .isInstanceOfSatisfying(
                        RunPlaceCheck.Refused.class,
                        refused -> assertThat(refused.refusal().error()).isEqualTo(error));
    }

    @Test
    void anOpenOneOfTheRepositoryGivesItsBranchAndTheHeadTheForgeAnswered() throws Exception {
        assertThat(read("backend", ADDRESS)).isEqualTo(new GoesOnIn("porelo/old", HEAD));
        assertThat(asked).containsExactly("forge-a " + ADDRESS);
        owner = "UC";
        assertThat(read("backend", ADDRESS).branch())
                .as("an owner's name in another case")
                .isEqualTo("porelo/old");
    }

    @Test
    void oneOfAnotherRepositoryIsRefusedBeforeItsForgeIsAsked() {
        refused("web", false, "is not one of the repository web");
        refused("none", false, "is not one of the repository none");
        assertThat(asked).as("no token lent for it").isEmpty();
    }

    @Test
    void oneMergedOrClosedHasEnded() {
        state = PullRequestState.MERGED;
        refused("backend", true, "is merged");
        state = PullRequestState.CLOSED;
        refused("backend", true, "is closed");
    }

    @Test
    void aBranchTheForgeDoesNotSayOrNotWhoseIsRefused() {
        branch = null;
        refused("backend", false, "does not say");
        branch = "porelo/old";
        owner = null;
        refused("backend", false, "does not say");
    }

    @Test
    void aForksBranchIsRefused() {
        owner = "mallory";
        refused("backend", false, "comes from a fork");
    }

    @Test
    void theDefaultBranchIsRefusedAndOneThatCannotBeReadRefusesTheStart() {
        branch = "main";
        refused("backend", false, "the repository's default branch");
        branch = "porelo/old";
        main = Optional.empty();
        unreadable("PlaceUnreadable");
    }

    @Test
    void aBranchThatIsNotAtTheHeadTheForgeAnsweredHasMoved() {
        for (final String elsewhere : new String[] {"e".repeat(40), null}) {
            at = elsewhere;
            assertThatThrownBy(() -> read("backend", ADDRESS))
                    .isInstanceOfSatisfying(
                            GoesOnIn.Refused.class,
                            refused -> {
                                assertThat(refused.moved()).isTrue();
                                assertThat(refused.ended()).isFalse();
                            })
                    .hasMessageContaining(HEAD)
                    .hasMessageContaining("porelo/old");
        }
    }

    @Test
    void aForgeThatIsNotKnownOrDoesNotAnswerIsTheErrorAPlaceGets() {
        known = false;
        unreadable("UnknownForge");
        known = true;
        unread = PlaceUnreadable.Reason.NO_SUCH_PULL_REQUEST;
        unreadable("NoSuchPullRequest");
        unread = PlaceUnreadable.Reason.MISSING_FORGE_TOKEN;
        unreadable("PlaceUnreadable");
    }
}
