package org.fuin.porelo.app.base;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.fuin.porelo.app.gate.OwnPullRequests;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.gate.review.CommentReading;
import org.fuin.porelo.gate.review.ForgeCredential;
import org.fuin.porelo.gate.review.ForgeInstance;
import org.fuin.porelo.gate.review.PlaceUnreadable;
import org.fuin.porelo.gate.review.PullRequestRef;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * An author's own pull request is the one open from its branch, asked of the forge's adapter with
 * the forge's read credential lent for that call alone, and never kept.
 */
class OwnPullRequestsTest {

    private static final String UPSTREAM = "https://forge.example.org/uc/web-app.git";

    private static final String URL = "https://forge.example.org/uc/web-app/pull/7";

    private static final String ENTRY = "read-token";

    private static final ForgeInstance FORGE =
            new ForgeInstance(
                    "forge.example.org",
                    "forge-a",
                    CommentReading.EXTENDED,
                    new org.fuin.porelo.core.project.ServiceInstance(
                            "forge-a", "https://" + "forge.example.org" + "/", null));

    private final List<String> lent = new ArrayList<>();

    private final List<String> asked = new ArrayList<>();

    private final List<String> lentAt = new ArrayList<>();

    private Optional<String> open = Optional.of(URL);

    @TempDir Path dir;

    private final OwnPullRequests own =
            new OwnPullRequests(
                    (adapter, api, credential, upstream, branch) -> {
                        asked.add(
                                adapter + " " + credential.token() + " " + upstream + " " + branch);
                        return open;
                    },
                    entry -> {
                        lent.add(ReviewStandIns.id(entry));
                        lentAt.add(entry.need().instance().path());
                        return new ForgeCredential(ReviewStandIns.id(entry), "lent-for-one-call");
                    });

    @Test
    void anOwnLookupSendsTheTokenOnlyToItsResolvedReviewOrigin() throws Exception {
        final String origin = "https://reviews.example:8443/";
        final var instance =
                new ForgeInstance(
                        "reviews.example",
                        "forge-a",
                        CommentReading.EXTENDED,
                        new org.fuin.porelo.core.project.ServiceInstance(
                                "forge-a", origin, "review-token"));
        final List<String> targets = new ArrayList<>();
        final List<String> apis = new ArrayList<>();
        final var lookup =
                new OwnPullRequests(
                        (adapter, api, credential, upstream, branch) -> {
                            targets.add(upstream);
                            apis.add(api);
                            return Optional.of(origin + "uc/web-app/pull/7");
                        },
                        need -> {
                            assertThat(need.need().instance().address())
                                    .as("the selected credential's instance")
                                    .isEqualTo(origin);
                            return new ForgeCredential("review-token", "harmless");
                        });
        lookup.of(instance, UPSTREAM, "porelo/fix");
        assertThat(apis)
                .as("a non-public instance's token reaches the adapter with that instance's API")
                .containsExactly(origin);
        assertThat(targets)
                .as("the selected credential never accompanies the original git origin")
                .containsExactly(origin + "uc/web-app.git");
    }

    @Test
    void theOneOpenFromTheBranchIsThePullRequest() throws Exception {
        final PullRequestRef ref = own.of(FORGE, UPSTREAM, "porelo/fix");

        assertThat(ref.url()).as("its address").isEqualTo(URI.create(URL));
        assertThat(lent)
                .as("the read at the forge's instance, lent")
                .containsExactly(ReviewStandIns.id("read", "https://forge.example.org/"));
        assertThat(asked)
                .as("the adapter asked once, with the lent token, the upstream and the branch")
                .containsExactly("forge-a lent-for-one-call " + UPSTREAM + " porelo/fix");
    }

    @Test
    void noneOpenFromTheBranchIsRefusedNamingIt() {
        open = Optional.empty();

        final OwnPullRequests.NoneOpen none =
                catchThrowableOfType(
                        () -> own.of(FORGE, UPSTREAM, "porelo/fix"),
                        OwnPullRequests.NoneOpen.class);

        assertThat(none).as("refused as none open").isNotNull();
        assertThat(none.branch()).as("the branch").isEqualTo("porelo/fix");
    }

    @Test
    void anAnswerAtAnotherForgeOrOfAnotherShapeIsUnreachable() {
        for (final String answered :
                List.of("https://elsewhere.example.org/uc/web-app/pull/7", "not an address")) {
            open = Optional.of(answered);

            final PlaceUnreadable refused =
                    catchThrowableOfType(
                            () -> own.of(FORGE, UPSTREAM, "porelo/fix"), PlaceUnreadable.class);

            assertThat(refused).as("refused: %s", answered).isNotNull();
            assertThat(refused.reason())
                    .as("an answer that is not this forge's pull request: %s", answered)
                    .isEqualTo(PlaceUnreadable.Reason.UNREACHABLE);
        }
    }

    @Test
    void anAnswerAtASiblingRepositoryOfTheSameInstanceIsRefusedAndNoNeedIsStatedForIt() {
        open = Optional.of("https://forge.example.org/uc/secret/pulls/3");

        final PlaceUnreadable refused =
                catchThrowableOfType(
                        () -> own.of(FORGE, UPSTREAM, "porelo/fix"), PlaceUnreadable.class);

        assertThat(refused).as("refused").isNotNull();
        assertThat(refused.reason())
                .as("an answer at another repository is no answer")
                .isEqualTo(PlaceUnreadable.Reason.UNREACHABLE);
        assertThat(refused.getMessage()).as("says why").contains("another repository");
        assertThat(lentAt)
                .as("no need was stated for the sibling's path, only for the project's own")
                .containsExactly("uc/web-app");
    }

    @Test
    void anAnswerAtASiblingWhoseNameOnlyBeginsLikeTheRepositoryIsRefused() {
        open = Optional.of("https://forge.example.org/uc/web-app-secret/pull/3");

        final PlaceUnreadable refused =
                catchThrowableOfType(
                        () -> own.of(FORGE, UPSTREAM, "porelo/fix"), PlaceUnreadable.class);

        assertThat(refused).as("refused").isNotNull();
        assertThat(refused.reason()).isEqualTo(PlaceUnreadable.Reason.UNREACHABLE);
    }

    @Test
    void aMachineLookupKeepsTheReadersLendingRefusalAsUnreachable() throws Exception {
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                "XDG_RUNTIME_DIR".equals(name)
                                        ? dir.resolve("run").toString()
                                        : null,
                        dir);
        final PoreloPaths paths =
                new PoreloPaths(
                        xdg,
                        dir.resolve("bin"),
                        dir.resolve("hooks"),
                        dir.resolve("packaged"),
                        dir.resolve("host-program"),
                        dir.resolve("host"));
        final PoreloContext context = new PoreloContext(new FakeCommandRunner(), paths, a -> 0);
        final Path answers = java.nio.file.Files.writeString(dir.resolve("answers.json"), "{}");
        org.fuin.porelo.testing.Adapters.install(
                paths.adapterRoots().getFirst(),
                org.fuin.porelo.build.stub.StubReader.FORGE,
                "#!/bin/sh\n"
                        + org.fuin.porelo.build.stub.StubReader.ANSWERS
                        + "='"
                        + answers
                        + "' exec '"
                        + Path.of(System.getProperty("java.home"), "bin", "java")
                        + "' -Xmx256m -cp '"
                        + System.getProperty("java.class.path")
                        + "' '"
                        + org.fuin.porelo.build.stub.StubReader.class.getName()
                        + "' \"$@\"\n");
        final String api = "http://127.0.0.1:32123/";
        final PlaceUnreadable refused =
                catchThrowableOfType(
                        () ->
                                OwnPullRequests.Adapter.of(context)
                                        .pullRequestOf(
                                                org.fuin.porelo.build.stub.StubReader.FORGE,
                                                api,
                                                new ForgeCredential("read-token", "marker"),
                                                api + "o/r",
                                                "branch"),
                        PlaceUnreadable.class);
        assertThat(refused).isNotNull();
        assertThat(refused.reason()).isEqualTo(PlaceUnreadable.Reason.UNREACHABLE);
        assertThat(refused.getMessage())
                .containsAnyOf("no token is lent to", "being taken out", "cannot be checked");
    }

    @Test
    void theMachinesCredentialsLendNothingFromAVaultThatIsNotThere() {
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
        final PoreloContext context =
                new PoreloContext(
                        new FakeCommandRunner(), new PoreloPaths(xdg, dir.resolve("bin")), a -> 0);

        final PlaceUnreadable refused =
                catchThrowableOfType(
                        () ->
                                OwnPullRequests.Credentials.of(context)
                                        .lend(ReviewStandIns.need(ENTRY, URL, "read")),
                        PlaceUnreadable.class);

        assertThat(refused).as("refused").isNotNull();
        assertThat(refused.reason())
                .as("no token to lend")
                .isEqualTo(PlaceUnreadable.Reason.MISSING_FORGE_TOKEN);
        assertThat(refused.getMessage())
                .as("names the complete need")
                .contains("review: read", "forge.example.org", "person");
    }
}
