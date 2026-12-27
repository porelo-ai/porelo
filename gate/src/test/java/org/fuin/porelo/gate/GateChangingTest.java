package org.fuin.porelo.gate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The gate of a task that may change the pull request it reads: it takes the task's own pushes, and
 * the work reaches the shared mirror only from the host, on top of the pinned state.
 */
class GateChangingTest {

    private static final String OWN = GitGate.INCOMING + "fix";

    private static final String PINNED = GitGate.PINNED + "fix";

    private static final String BASE = GitGate.BASE + "fix";

    private final CommandRunner runner = new ProcessCommandRunner();

    /** What the mirror's git is asked, so a step can be made to fail. */
    private final AtomicReference<@Nullable String> failing = new AtomicReference<>();

    @TempDir Path dir;

    private Path work;

    private Path mirror;

    private Path served;

    private GitHttpServer server;

    private TaskToken token;

    private String url;

    private String main;

    private String head;

    private @Nullable String judged;

    private final List<String> goneOn = new ArrayList<>();

    private @Nullable String answer;

    @BeforeEach
    void aTaskIsPinnedToAPullRequestOfSomebodyElse() throws IOException {
        final Path upstream = dir.resolve("upstream.git");
        work = dir.resolve("work");
        mirror = dir.resolve("mirror.git");
        git(dir, "init", "--bare", "-q", "-b", "main", upstream.toString());
        git(dir, "clone", "-q", upstream.toString(), work.toString());
        git(work, "config", "user.name", "Developer");
        git(work, "config", "user.email", "developer@example.org");
        main = commit("base");
        git(work, "push", "-q", "origin", "main");
        new GitGate(runner, mirror, GateMode.GATEKEEPING, upstream.toString()).initialize();
        head = commit("the pull request");
        git(work, "push", "-q", mirror.toString(), "HEAD:" + PINNED);
        served = dir.resolve("pinned").resolve("fix.git");
        PinnedRepository.replace(runner, mirror, served, "fix", head, main).keep();
        serve(null);
    }

    @AfterEach
    void close() {
        server.close();
    }

    @Test
    void whatTheTaskPushesWaitsInTheMirrorOnTopOfThePullRequest() {
        final String first = commit("the task's first change");
        push(first);
        assertThat(at(OWN)).as("the work that waits").isEqualTo(first);
        assertThat(at(BASE)).as("what it is compared with").isEqualTo(head);

        final String second = commit("the task's second change");
        push(second);
        assertThat(at(OWN)).as("the next push replaces it").isEqualTo(second);
        assertThat(git(work, "ls-remote", url).lines().map(each -> each.split("\t")[1]).toList())
                .as("what the task's clone lists")
                .containsExactlyInAnyOrder(OWN, PINNED);
    }

    @Test
    void nothingButTheTasksOwnRefIsTaken() {
        commit("a change");
        for (final String target :
                List.of(
                        PINNED,
                        "refs/heads/main",
                        GitGate.INCOMING + "other",
                        GitGate.RESCUES + "other")) {
            assertThatThrownBy(() -> git(work, "push", url, "HEAD:" + target))
                    .as("a push to %s", target)
                    .isInstanceOf(RuntimeException.class);
        }
        assertThatThrownBy(() -> git(work, "push", url, ":" + OWN))
                .as("a push that deletes the task's own ref")
                .isInstanceOf(RuntimeException.class);
        assertThat(at(OWN)).as("nothing waits").isEmpty();
        assertThat(at(PINNED)).as("the pin did not move").isEqualTo(head);
    }

    @Test
    void workThatLeavesOutThePullRequestIsRefusedAndTheTaskIsToldWhy() {
        git(work, "checkout", "-q", "--detach", main);
        final String beside = commit("beside the pull request");
        assertThatThrownBy(() -> push(beside))
                .as("work beside the pull request")
                .hasMessageContaining("leaves out commits of the pull request");
        assertThat(at(OWN)).as("nothing waits").isEmpty();
        assertThat(at(BASE)).as("no base is written").isEmpty();
        assertThat(holds(beside)).as("the commit is not in the shared mirror").isFalse();
    }

    // Harm: the task is removed, and its rescued work goes with a repository the next pin replaces.
    @Test
    void whatARemovalRescuesIsKeptInTheMirrorAndGoesNoFurther() throws IOException {
        server.close();
        serve(refusingEverything());
        git(work, "checkout", "-q", "--detach", main);
        final String left = commit("left behind");

        git(work, "push", "-q", url, left + ":" + GitGate.RESCUES + "fix");

        assertThat(at(GitGate.RESCUES + "fix")).as("the rescued work").isEqualTo(left);
        assertThat(at(OWN)).as("nothing waits as the task's own").isEmpty();
        assertThat(at(BASE)).as("no base is written").isEmpty();
    }

    // Harm: the task is told to fetch what moved, and its gate does not have it.
    @Test
    void whatMovedAtThePullRequestIsShownToTheTaskUntilItsWorkGoes() throws IOException {
        server.close();
        final String moved = GitGate.MOVED + "fix";
        final String theirs = commit("somebody else's");
        git(work, "push", "-q", mirror.toString(), theirs + ":" + moved);
        serve(refusingEverything());
        git(work, "checkout", "-q", "--detach", head);
        final String mine = commit("the task's");

        assertThatThrownBy(() -> push(mine)).hasMessageContaining("refused");

        git(work, "fetch", "-q", url, moved);
        assertThat(git(work, "rev-parse", "FETCH_HEAD")).isEqualTo(theirs);
        git(mirror, "update-ref", "-d", moved);
        assertThatThrownBy(() -> push(mine)).hasMessageContaining("refused");
        assertThat(git(work, "ls-remote", url)).doesNotContain(moved);
    }

    private static GitHttpServer.Upstream refusingEverything() {
        return new GitHttpServer.Upstream() {
            @Override
            public void refresh() {
                throw new IllegalStateException("nothing is fetched");
            }

            @Override
            public @Nullable String passOn(final String ref, final String commit) {
                return "refused";
            }
        };
    }

    @Test
    void refusedWorkNeverReachesTheMirror() {
        judged = "commit is not signed by this task";
        final String unsigned = commit("not signed");
        assertThatThrownBy(() -> push(unsigned)).hasMessageContaining("not signed by this task");
        assertThat(holds(unsigned)).as("the commit is not in the shared mirror").isFalse();
        assertThat(at(OWN)).as("nothing waits").isEmpty();
    }

    @Test
    void aStepThatFailsLeavesNeitherTheWorkNorItsBase() {
        for (final String step : List.of("fetch", "update-ref")) {
            failing.set(step);
            final String change = commit("a change while " + step + " fails");
            assertThatThrownBy(() -> push(change))
                    .as("a push while the mirror's %s fails", step)
                    .hasMessageContaining("push again");
            assertThat(at(OWN)).as("no work without its base").isEmpty();
            assertThat(at(BASE)).as("no base without its work").isEmpty();
        }
        failing.set(null);
        final String later = commit("pushed again");
        push(later);
        assertThat(at(OWN)).as("the next push is taken").isEqualTo(later);
    }

    @Test
    void anOnlineTasksWorkGoesOnFromTheMirrorAndARefusalThereIsThePushs() throws IOException {
        server.close();
        serve(
                new GitHttpServer.Upstream() {
                    @Override
                    public void refresh() {
                        throw new IllegalStateException("the pinned task fetches nothing");
                    }

                    @Override
                    public @Nullable String passOn(final String ref, final String commit) {
                        assertThat(holds(commit)).as("the mirror holds it by then").isTrue();
                        goneOn.add(ref + " " + commit);
                        return answer;
                    }
                });
        final String taken = commit("taken");
        push(taken);
        answer = "the branch moved";
        final String refused = commit("refused");
        assertThatThrownBy(() -> push(refused)).hasMessageContaining("the branch moved");
        assertThat(goneOn).containsExactly(OWN + " " + taken, OWN + " " + refused);
        assertThat(at(OWN)).as("what the forge took last").isEqualTo(taken);
    }

    @Test
    void onlyATasksOwnRefCanBeTaken() {
        for (final String ref : List.of("refs/heads/main", PINNED, GitGate.INCOMING, "fix")) {
            assertThatThrownBy(() -> gate(ref, null))
                    .as("a gate that takes %s", ref)
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    private void serve(final GitHttpServer.@Nullable Upstream then) throws IOException {
        token = TaskToken.mint();
        server = gate(OWN, then);
        server.judging((old, commit) -> judged);
        server.start();
        url =
                "http://"
                        + InetAddress.getLoopbackAddress().getHostAddress()
                        + ":"
                        + server.port()
                        + "/mirror.git";
        git(work, "config", "http.extraHeader", "Authorization: " + token.basicAuthorization());
    }

    private GitHttpServer gate(final String ref, final GitHttpServer.@Nullable Upstream then) {
        final CommandRunner host =
                command ->
                        failing.get() != null
                                        && command.arguments().contains(failing.get())
                                        && command.arguments().contains(mirror.toString())
                                ? new CommandResult(command, 1, "", "")
                                : runner.run(command);
        return GitHttpServer.changing(
                new InetSocketAddress(InetAddress.getLoopbackAddress(), 0),
                (from, here) -> true,
                served,
                token == null ? TaskToken.mint() : token,
                new GitSubprocess(),
                PINNED,
                ref,
                new HandedOver(host, served, mirror, "fix", then));
    }

    private String commit(final String subject) {
        try {
            Files.writeString(work.resolve(subject.replaceAll("[^a-z]", "-")), subject);
        } catch (IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        }
        git(work, "add", "--", subject.replaceAll("[^a-z]", "-"));
        git(work, "commit", "-q", "-m", subject);
        return git(work, "rev-parse", "HEAD");
    }

    private void push(final String commit) {
        git(work, "push", "--force", url, commit + ":" + OWN);
    }

    private String at(final String ref) {
        return git(mirror, "for-each-ref", "--format=%(objectname)", ref);
    }

    private boolean holds(final String commit) {
        return runner.run(
                        Command.of(
                                List.of("git", "-C", mirror.toString(), "cat-file", "-e", commit)))
                .successful();
    }

    private String git(final Path in, final String... args) {
        final List<String> all = new ArrayList<>(List.of("git", "-C", in.toString()));
        all.addAll(List.of(args));
        final CommandResult result = runner.run(Command.of(all));
        if (!result.successful()) {
            throw new IllegalStateException(result.standardError());
        }
        return result.standardOutput().strip();
    }
}
