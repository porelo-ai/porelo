package org.fuin.porelo.app.gate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.fuin.porelo.app.account.DefaultProject;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.GoesOnIn;
import org.fuin.porelo.app.model.StartParts;
import org.fuin.porelo.app.model.WorkTarget;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.fuin.porelo.core.project.ServiceInstance;
import org.fuin.porelo.gate.review.CommentReading;
import org.fuin.porelo.gate.review.ForgeCredential;
import org.fuin.porelo.gate.review.ForgeInstance;
import org.fuin.porelo.gate.review.ReviewNeed;
import org.fuin.porelo.gate.review.Right;
import org.fuin.porelo.gate.review.TaskParts;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A start in {@code default} at a pull request, with real checkouts. */
class DefaultPullRequestTest {

    private static final String SHOP = "https://forge.example/uc/shop.git";

    private static final String AT_SHOP = "https://forge.example/uc/shop/pull/7";

    private static final String AT_OTHER = "https://forge.example/uc/other/pull/7";

    @TempDir Path dir;

    private final CommandRunner runner = new ProcessCommandRunner();

    private final List<ReviewNeed> asked = new ArrayList<>();

    private static final WorkTarget.PullRequest FROM =
            new WorkTarget.PullRequest(AT_SHOP, "uc", "fix/login");

    private final List<String> lookedUp = new ArrayList<>();

    private final List<String> sourceRead = new ArrayList<>();

    private GoesOnIn.@Nullable Refused refuses;

    private PoreloContext context;

    @BeforeEach
    void aMachine() {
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
                                args -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
    }

    // Harm: a checkout's pull request is refused, or its unchecked code runs as the task's own.
    @Test
    void aPullRequestOfTheCheckoutsOriginIsTakenAsAnothersWorkThatMayBeChanged() {
        final String repository = added("shop", SHOP);

        final StartParts taken = taken(repository, AT_SHOP, null, Right.REPLY, Right.PUSH);

        assertThat(taken.parts().readsAnothersWork()).isTrue();
        assertThat(taken.parts().rights()).contains(Right.PUSH);
        assertThat(lookedUp).as("whose branch it comes from decides nothing").isEmpty();
    }

    // Harm: the approval cannot say where the person pushes the work to.
    @Test
    void whereThePullRequestComesFromIsReadForANewTaskThatMayChangeCodeAlone() {
        final String repository = added("shop", SHOP);

        final StartParts.Changes changes =
                taken(repository, AT_SHOP, null, Right.REPLY, Right.PUSH).changes();
        assertThat(changes).isNotNull();
        assertThat(changes.pullRequest()).isEqualTo(FROM);

        sourceRead.clear();
        assertThat(taken(repository, AT_SHOP, null, Right.REPLY).changes()).isNull();
        final TaskParts kept = TaskParts.anothersWork(Set.of(Right.REPLY, Right.PUSH));
        assertThat(taken(repository, AT_SHOP, kept, Right.REPLY, Right.PUSH).changes()).isNull();
        assertThat(sourceRead).isEmpty();
    }

    // Harm: an online task pushes to a branch that is nobody's here to push to.
    @Test
    void aBranchNoWorkMayGoToIsRefusedByTheRuleAndOneThatMovedAsUnread() {
        final String repository = added("shop", SHOP);

        refuses = new GoesOnIn.Refused("it comes from a fork", false);
        final RunPlaceCheck.Refused fork =
                catchThrowableOfType(
                        RunPlaceCheck.Refused.class,
                        () -> taken(repository, AT_SHOP, null, Right.REPLY, Right.PUSH));
        assertThat(fork.refusal().error()).isEqualTo("StartRuleBroken");
        assertThat(fork.refusal().fields()).containsEntry("rule", "foreignWorkLeadsOut");
        assertThat(fork.refusal().said()).contains("fork");

        refuses = GoesOnIn.Refused.moved("it moved");
        final RunPlaceCheck.Refused moved =
                catchThrowableOfType(
                        RunPlaceCheck.Refused.class,
                        () -> taken(repository, AT_SHOP, null, Right.REPLY, Right.PUSH));
        assertThat(moved.refusal().error()).isEqualTo("PlaceUnreadable");
    }

    // Harm: a review token is lent for a repository the start has nothing to do with.
    @Test
    void anotherCheckoutsPullRequestIsRefusedBeforeACredentialIsAskedFor() {
        final String repository = added("shop", SHOP);
        added("other", "https://forge.example/uc/other.git");

        final RunPlaceCheck.Refused refused = refused(repository, AT_OTHER);

        assertThat(refused.refusal().fields()).containsEntry("reason", "NotInProject");
        assertThat(refused.refusal().said()).contains(SHOP);
        assertThat(asked).isEmpty();
    }

    @Test
    void aCheckoutWithoutAnOriginHasNoPullRequest() {
        final RunPlaceCheck.Refused refused = refused(added("shop", null), AT_SHOP);

        assertThat(refused.refusal().fields()).containsEntry("reason", "NotInProject");
        assertThat(refused.refusal().said()).contains("has no origin");
        assertThat(asked).isEmpty();
    }

    @Test
    void theCentralAddressTheCheckoutNamesGoesBeforeItsOrigin() throws Exception {
        final String repository = added("shop", "https://mirror.example/uc/shop.git");
        Files.writeString(
                dir.resolve("shop").resolve("porelo.yml"),
                "project:\n  central: \"" + SHOP + "\"\n");

        assertThat(taken(repository, AT_SHOP, null, Right.REPLY).parts().readsAnothersWork())
                .isTrue();
        assertThat(refused(repository, "https://mirror.example/uc/shop/pull/7").refusal().fields())
                .containsEntry("reason", "NotInProject");
    }

    private StartParts taken(
            final String repository,
            final String url,
            final @Nullable TaskParts recorded,
            final Right... rights) {
        return new RunPlaceCheck(
                        context,
                        new Forges(),
                        new OwnPullRequests(
                                (name, api, credential, upstream, branch) -> {
                                    lookedUp.add(branch);
                                    return Optional.of(AT_SHOP);
                                },
                                need -> new ForgeCredential("review", "lent")),
                        RunPlaceCheck.PullRequestStarts.NONE,
                        (project, named, ref, instance) -> {
                            sourceRead.add(ref.url().toString());
                            if (refuses != null) {
                                throw refuses;
                            }
                            return new StartParts.Changes(FROM, null);
                        })
                .taken(
                        new DefaultProject(context).file(),
                        "work",
                        repository,
                        new TaskParts.Asked(Set.of(rights), null, null, false, false, false, false),
                        false,
                        null,
                        new RunPlaceCheck.Place.PullRequest(url),
                        () -> "porelo/work",
                        () -> recorded);
    }

    private RunPlaceCheck.Refused refused(final String repository, final String url) {
        return catchThrowableOfType(
                RunPlaceCheck.Refused.class, () -> taken(repository, url, null, Right.REPLY));
    }

    private String added(final String name, final @Nullable String origin) {
        final Path checkout = dir.resolve(name);
        git("init", "-q", "-b", "main", checkout.toString());
        git(
                "-C",
                checkout.toString(),
                "-c",
                "user.name=T",
                "-c",
                "user.email=t@example.org",
                "-c",
                "commit.gpgsign=false",
                "commit",
                "-q",
                "--allow-empty",
                "-m",
                "first");
        if (origin != null) {
            git("-C", checkout.toString(), "remote", "add", "origin", origin);
        }
        try {
            return new DefaultProject(context)
                    .add(
                            checkout.toString(),
                            null,
                            checkout.toString(),
                            origin == null ? "" : origin)
                    .name();
        } catch (final DefaultProject.Refused ex) {
            throw new AssertionError(ex);
        }
    }

    private void git(final String... args) {
        final List<String> command = new ArrayList<>(List.of("git"));
        command.addAll(List.of(args));
        runner.runOrFail(Command.of(command));
    }

    private final class Forges implements RunPlaceCheck.Forges {

        @Override
        public Optional<ForgeInstance> of(final URI url, final @Nullable ServiceInstance named) {
            return Optional.of(
                    new ForgeInstance(
                            "forge.example",
                            "forge-a",
                            CommentReading.EXTENDED,
                            new ServiceInstance("forge-a", "https://forge.example/", null)));
        }

        @Override
        public boolean installed(final String adapter) {
            return true;
        }

        @Override
        public Optional<Boolean> holds(final ReviewNeed need) {
            asked.add(need);
            return Optional.of(true);
        }
    }
}
