package org.fuin.porelo.gate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandRunner;
import org.junit.jupiter.api.Test;

/** Passing work on, approving it and rejecting it. */
class ForwarderTest extends GitGateFixture {

    @Test
    void anOnlineTasksPushArrivesAtTheUpstreamBeforeItReturnsWithForceOnItsOwnBranch()
            throws IOException {
        // An online task held the real key through an ssh-agent socket and could push anywhere it
        // reached; now its gate passes its own branch on, and the container holds nothing.
        final Path upstream = upstreamWithMain();
        final GitGate gate = gate(GateMode.ONLINE, upstream.toString());
        final TaskToken token = TaskToken.mint();
        try (GitHttpServer server =
                passingOn(
                        gate,
                        token,
                        "task-1",
                        new java.util.concurrent.atomic.AtomicInteger(),
                        Duration.ZERO)) {
            git(
                    root,
                    "clone",
                    "--quiet",
                    "-c",
                    "http.extraHeader=Authorization: " + token.basicAuthorization(),
                    url(server),
                    work.toString());
            makeCommit("agent.txt", "written by the agent");
            git(work, "push", url(server), "HEAD:" + GitGate.INCOMING + "task-1");
            assertThat(git(upstream, "log", "--format=%s", "-1", "porelo/task-1").standardOutput())
                    .contains("add agent.txt");

            git(work, "commit", "--amend", "-m", "rewritten by the agent");
            git(work, "push", "--force", url(server), "HEAD:" + GitGate.INCOMING + "task-1");
            assertThat(git(upstream, "log", "--format=%s", "-1", "porelo/task-1").standardOutput())
                    .as("a rebase of its own branch")
                    .contains("rewritten by the agent");
            assertThat(git(upstream, "log", "--format=%s", "-1", "main").standardOutput())
                    .contains("the project");
        }
    }

    @Test
    void aPushTheUpstreamRefusesFailsTheAgentsPushAndLeavesNothingInTheMirror() throws IOException {
        final Path upstream = upstreamWithMain();
        Files.writeString(
                upstream.resolve("hooks/pre-receive"),
                "#!/bin/sh\necho 'protected: no porelo branches here'" + " >&2\nexit 1\n");
        upstream.resolve("hooks/pre-receive").toFile().setExecutable(true);
        final GitGate gate = gate(GateMode.ONLINE, upstream.toString());
        final TaskToken token = TaskToken.mint();
        try (GitHttpServer server =
                passingOn(
                        gate,
                        token,
                        "task-1",
                        new java.util.concurrent.atomic.AtomicInteger(),
                        Duration.ZERO)) {
            git(
                    root,
                    "clone",
                    "--quiet",
                    "-c",
                    "http.extraHeader=Authorization: " + token.basicAuthorization(),
                    url(server),
                    work.toString());
            makeCommit("agent.txt", "written by the agent");

            assertThatThrownBy(
                            () ->
                                    git(
                                            work,
                                            "push",
                                            url(server),
                                            "HEAD:" + GitGate.INCOMING + "task-1"))
                    .hasMessageContaining("remote rejected")
                    .hasMessageContaining("the forge refused it");
        }
        assertThat(gate.resolves(GitGate.INCOMING + "task-1"))
                .as("what the forge did not take")
                .isFalse();
    }

    @Test
    @org.junit.jupiter.api.Timeout(60)
    void aPushToAForgeThatNeverAnswersEndsWithinTheLimitAndSaysTheForgeWasSilent()
            throws Exception {
        // A forge that takes the connection and then says nothing: the agent's push waited the
        // runner's whole limit, holding one of the gate's slots, and was then told the forge had
        // refused it.
        final List<java.net.Socket> held =
                java.util.Collections.synchronizedList(new ArrayList<>());
        try (java.net.ServerSocket silent =
                new java.net.ServerSocket(0, 50, InetAddress.getLoopbackAddress())) {
            Thread.ofVirtual()
                    .start(
                            () -> {
                                try {
                                    while (true) {
                                        held.add(silent.accept());
                                    }
                                } catch (IOException ex) {
                                    // Closed at the test's end.
                                }
                            });
            final Path seed = upstreamWithMain();
            final String upstream = "http://127.0.0.1:" + silent.getLocalPort() + "/shop.git";
            final GitGate gate =
                    new GitGate(runner, mirror, GateMode.ONLINE, upstream, seed.toString())
                            .passingOnWithin(Duration.ofSeconds(2));
            gate.initialize();
            final TaskToken token = TaskToken.mint();
            final java.time.Instant started;
            try (GitHttpServer server =
                    passingOn(
                            gate,
                            token,
                            "task-1",
                            new java.util.concurrent.atomic.AtomicInteger(),
                            Duration.ZERO)) {
                git(
                        root,
                        "clone",
                        "--quiet",
                        "-c",
                        "http.extraHeader=Authorization: " + token.basicAuthorization(),
                        url(server),
                        work.toString());
                makeCommit("agent.txt", "written by the agent");
                started = java.time.Instant.now();

                assertThatThrownBy(
                                () ->
                                        git(
                                                work,
                                                "push",
                                                url(server),
                                                "HEAD:" + GitGate.INCOMING + "task-1"))
                        .hasMessageContaining("remote rejected")
                        .hasMessageContaining(
                                "the forge did not say within 2 s what porelo/task-1 holds")
                        .hasMessageContaining("nothing was pushed - push again")
                        .hasMessageNotContaining("refused it");
            }
            assertThat(Duration.between(started, java.time.Instant.now()))
                    .as("within the gate's limit, with time for git on both ends")
                    .isLessThan(Duration.ofSeconds(20));
            assertThat(gate.resolves(GitGate.INCOMING + "task-1"))
                    .as("what the forge did not take is not kept; the agent pushes again")
                    .isFalse();
        } finally {
            for (final java.net.Socket socket : held) {
                socket.close();
            }
        }
    }

    @Test
    void aPushTheForgeRefusesDoesNotSetBackOneThatWasTakenWhileItWaited() throws IOException {
        // The refused push put the ref back to where it found it, over the push that came after
        // and was taken: the mirror then held neither.
        final GitGate gate = gate(GateMode.ONLINE, upstreamWithMain().toString());
        final String later =
                git(root, "--git-dir", mirror.toString(), "rev-parse", "refs/heads/main")
                        .standardOutput()
                        .strip();
        final TaskToken token = TaskToken.mint();
        final GitHttpServer server =
                new GitHttpServer(
                        new InetSocketAddress(InetAddress.getLoopbackAddress(), 0),
                        (from, here) -> true,
                        mirror,
                        token,
                        new GitSubprocess(),
                        GitGate.INCOMING + "task-1",
                        new GitHttpServer.Upstream() {
                            @Override
                            public void refresh() {
                                gate.refresh();
                            }

                            @Override
                            public @org.jspecify.annotations.Nullable String passOn(
                                    String ref, String commit) {
                                // Another push of the task, taken while this one waited.
                                git(root, "--git-dir", mirror.toString(), "update-ref", ref, later);
                                return "the forge is busy";
                            }
                        },
                        Duration.ZERO);
        server.start();
        try (server) {
            git(
                    root,
                    "clone",
                    "--quiet",
                    "-c",
                    "http.extraHeader=Authorization: " + token.basicAuthorization(),
                    url(server),
                    work.toString());
            makeCommit("agent.txt", "written by the agent");

            assertThatThrownBy(
                            () ->
                                    git(
                                            work,
                                            "push",
                                            url(server),
                                            "HEAD:" + GitGate.INCOMING + "task-1"))
                    .hasMessageContaining("the forge is busy");
        }
        assertThat(
                        git(
                                        root,
                                        "--git-dir",
                                        mirror.toString(),
                                        "rev-parse",
                                        GitGate.INCOMING + "task-1")
                                .standardOutput()
                                .strip())
                .isEqualTo(later);
    }

    @Test
    @org.junit.jupiter.api.Timeout(60)
    void aPushThatLandedBeforeTheForgeStalledIsPassedOn() throws IOException {
        // The forge set the branch and then hung: ended at the limit is not "nothing was passed
        // on", and saying so would have the agent believe its work is not there.
        final Path upstream = upstreamWithMain();
        Files.writeString(upstream.resolve("hooks/post-receive"), "#!/bin/sh\nexec sleep 30\n");
        upstream.resolve("hooks/post-receive").toFile().setExecutable(true);
        final GitGate gate =
                gate(GateMode.ONLINE, upstream.toString()).passingOnWithin(Duration.ofSeconds(2));
        final String commit =
                git(root, "--git-dir", mirror.toString(), "rev-parse", "refs/heads/main")
                        .standardOutput()
                        .strip();

        assertThat(gate.passOn("porelo/task-1", commit)).isNull();
        assertThat(git(upstream, "rev-parse", "refs/heads/porelo/task-1").standardOutput().strip())
                .isEqualTo(commit);
    }

    @Test
    @org.junit.jupiter.api.Timeout(60)
    void aPushTheStalledForgeDoesNotHoldSaysSo() throws IOException {
        final Path upstream = upstreamWithMain();
        Files.writeString(upstream.resolve("hooks/pre-receive"), "#!/bin/sh\nexec sleep 30\n");
        upstream.resolve("hooks/pre-receive").toFile().setExecutable(true);
        final GitGate gate =
                gate(GateMode.ONLINE, upstream.toString()).passingOnWithin(Duration.ofSeconds(2));
        final String commit =
                git(root, "--git-dir", mirror.toString(), "rev-parse", "refs/heads/main")
                        .standardOutput()
                        .strip();

        assertThat(gate.passOn("porelo/task-1", commit))
                .isEqualTo(
                        "the forge did not answer within 2 s and did not hold the push when"
                                + " asked after - push again");
    }

    @Test
    void workBoundForOtherRepositoriesGoesEvenWhereTheTaskPushesMeanwhile() throws IOException {
        final Path upstream = upstreamWithMain();
        final GitGate gate = gate(GateMode.GATEKEEPING, upstream.toString());
        git(root, "clone", "--quiet", upstream.toString(), work.toString());
        makeCommit("agent.txt", "reviewed");
        git(work, "push", mirror.toString(), "HEAD:" + GitGate.INCOMING + "task-1");
        final String reviewed = gate.pendingWork("task-1").commit();
        gate.refuseUnforwardable("task-1", "porelo/task-1", reviewed);
        makeCommit("later.txt", "not reviewed");
        git(work, "push", mirror.toString(), "HEAD:" + GitGate.INCOMING + "task-1");
        final String later = gate.pendingWork("task-1").commit();

        gate.approve("task-1", "porelo/task-1", reviewed);

        assertThat(git(upstream, "rev-parse", "porelo/task-1").standardOutput().strip())
                .isEqualTo(reviewed);
        assertThat(gate.pendingWork("task-1").commit()).isEqualTo(later).isNotEqualTo(reviewed);
        assertThat(gate.resolves("refs/porelo/approving/task-1")).isFalse();
        assertThatThrownBy(() -> gate.approve("task-1", "porelo/task-1", reviewed))
                .as("bound once, for the approval that checked it")
                .isInstanceOf(GateException.MovedSinceReview.class);
    }

    @Test
    void workForOtherRepositoriesAloneIsClearedAndLeavesTheUpstreamAsItWas() throws IOException {
        final Path upstream = upstreamWithMain();
        final String before = git(upstream, "for-each-ref").standardOutput();
        final GitGate gate = gate(GateMode.GATEKEEPING, upstream.toString());
        git(root, "clone", "--quiet", upstream.toString(), work.toString());
        makeCommit("agent.txt", "reviewed");
        git(work, "push", mirror.toString(), "HEAD:" + GitGate.INCOMING + "task-1");
        final String reviewed = gate.pendingWork("task-1").commit();
        gate.bindReviewed("task-1", reviewed);
        makeCommit("later.txt", "not reviewed");
        git(work, "push", mirror.toString(), "HEAD:" + GitGate.INCOMING + "task-1");
        final String later = gate.pendingWork("task-1").commit();

        gate.releasedElsewhere("task-1", "porelo/task-1", reviewed);

        assertThat(git(upstream, "for-each-ref").standardOutput()).isEqualTo(before);
        assertThat(gate.pendingWork("task-1").commit()).isEqualTo(later).isNotEqualTo(reviewed);
        assertThat(gate.landed("task-1"))
                .extracting(GitGate.Landed::commit)
                .containsExactly(reviewed);
        assertThat(gate.accepted(reviewed)).as("a person reviewed it").isTrue();
        assertThat(gate.accepted(later)).as("nobody reviewed this one").isFalse();
        assertThat(gate.resolves("refs/porelo/approving/task-1")).isFalse();
        assertThatThrownBy(() -> gate.bindReviewed("task-1", reviewed))
                .isInstanceOf(GateException.MovedSinceReview.class);
    }

    @Test
    void approvingForwardsToTheUpstreamAndClearsThePending() throws IOException {

        final Path upstream = root.resolve("upstream.git");
        git(root, "init", "--bare", "--initial-branch=main", upstream.toString());

        final GitGate gate = gate(GateMode.GATEKEEPING, upstream.toString());
        final TaskToken token = TaskToken.mint();

        try (GitHttpServer server = serve(token)) {
            git(root, "init", "--initial-branch=main", work.toString());
            git(work, "config", "http.extraHeader", "Authorization: " + token.basicAuthorization());
            makeCommit("agent.txt", "written by the agent");
            git(work, "push", url(server), "HEAD:" + GitGate.INCOMING + "task-1");
        }

        // Nothing has reached the upstream yet.
        assertThat(
                        runner.runOrFail(
                                        Command.of(
                                                "git",
                                                "--git-dir",
                                                upstream.toString(),
                                                "for-each-ref"))
                                .standardOutput())
                .isEmpty();

        gate.approve("task-1", "main", gate.pendingWork("task-1").commit());

        assertThat(
                        runner.runOrFail(
                                        Command.of(
                                                "git",
                                                "--git-dir",
                                                upstream.toString(),
                                                "log",
                                                "--oneline",
                                                "main"))
                                .standardOutput())
                .contains("add agent.txt");
        assertThat(gate.pending()).isEmpty();
    }

    @Test
    void aGateRefusingToForwardPassesNothingOnAndApprovesNothing() throws IOException {
        // A host that does not carry the repository has no copy of it on its forge for the work.
        final Path upstream = upstreamWithMain();
        final String main = git(upstream, "rev-parse", "main").standardOutput().strip();
        final GitGate online = gate(GateMode.ONLINE, upstream.toString());
        online.refusingForward("not carried here");

        assertThat(online.passOn("porelo/task-1", main)).as("passed on refused").isNotNull();
        assertThat(git(upstream, "branch", "--list", "porelo/task-1").standardOutput())
                .as("nothing reached the upstream")
                .isBlank();

        // With a key to sign with, so only the refusal stops a signed approval.
        final Path key = root.resolve("signing");
        runner.runOrFail(
                Command.of(
                        "ssh-keygen",
                        "-q",
                        "-t",
                        "ed25519",
                        "-N",
                        "",
                        "-C",
                        "person",
                        "-f",
                        key.toString()));
        final Path config =
                Files.writeString(
                        root.resolve("gitconfig"),
                        "[user]\n\tname = Person\n"
                                + "\temail = person@example.org\n\tsigningkey = "
                                + key
                                + ".pub\n[gpg]\n\tformat = ssh\n");
        final GitGate gatekeeping =
                new GitGate(
                        withGitConfig(config), mirror, GateMode.GATEKEEPING, upstream.toString());
        gatekeeping.refusingForward("not carried here");
        pendingEnrolment(gatekeeping);

        final String reviewed = gatekeeping.pendingWork("enroll-second").commit();
        assertThatThrownBy(() -> gatekeeping.approve("enroll-second", "main", reviewed))
                .as("approval refused")
                .isInstanceOf(GateException.class);
        assertThatThrownBy(
                        () ->
                                gatekeeping.approveSigned(
                                        "enroll-second",
                                        "porelo/signed",
                                        root.resolve("merge"),
                                        reviewed))
                .as("signed approval refused")
                .isInstanceOf(GateException.class);
        assertThat(git(upstream, "rev-parse", "main").standardOutput().strip())
                .as("the upstream's main is where it was")
                .isEqualTo(main);
        assertThat(git(upstream, "branch", "--list", "porelo/signed").standardOutput())
                .as("no signed merge reached the upstream")
                .isBlank();
        assertThat(gatekeeping.pending()).as("the work still waits").contains("enroll-second");
    }

    @Test
    void approvingSignedMergesTheWorkAsACommitSignedByThePersonsOwnKey() throws IOException {

        // What a machine's enrolment needs: every machine accepts a configuration only signed, and
        // the key is a person's. Git signs with the key the person's own git names; the gate never
        // holds it.
        final Path upstream = upstreamWithMain();
        final Path key = root.resolve("signing");
        runner.runOrFail(
                Command.of(
                        "ssh-keygen",
                        "-q",
                        "-t",
                        "ed25519",
                        "-N",
                        "",
                        "-C",
                        "person",
                        "-f",
                        key.toString()));
        final Path config =
                Files.writeString(
                        root.resolve("gitconfig"),
                        "[user]\n\tname = Person\n"
                                + "\temail = person@example.org\n\tsigningkey = "
                                + key
                                + ".pub\n[gpg]\n\tformat = ssh\n");
        final GitGate gate =
                new GitGate(
                        withGitConfig(config), mirror, GateMode.GATEKEEPING, upstream.toString());
        gate.initialize();
        pendingEnrolment(gate);

        gate.approveSigned(
                "enroll-second",
                "main",
                root.resolve("merge"),
                gate.pendingWork("enroll-second").commit());

        final String log =
                runner.runOrFail(
                                Command.of(
                                        "git",
                                        "--git-dir",
                                        upstream.toString(),
                                        "log",
                                        "-1",
                                        "--format=%s %P",
                                        "main"))
                        .standardOutput();
        assertThat(log)
                .startsWith("Merge enroll-second, reviewed and signed")
                .as("a merge: two parents")
                .matches("(?s).* \\S+ \\S+\\s*");
        assertThat(
                        runner.runOrFail(
                                        Command.of(
                                                "git",
                                                "--git-dir",
                                                upstream.toString(),
                                                "cat-file",
                                                "-p",
                                                "main"))
                                .standardOutput())
                .contains("-----BEGIN SSH SIGNATURE-----");
        assertThat(gate.pending()).isEmpty();
        final String merge = git(upstream, "rev-parse", "main").standardOutput().strip();
        assertThat(gate.resolves("refs/porelo/accepted/" + merge))
                .as("the merge the approval landed is accepted")
                .isTrue();
    }

    // The merge goes through git's own configuration, so a person who keeps one identity per folder
    // signs as the one for where the merge is made, never as nobody or as the other.
    @Test
    void approvingSignedTakesTheNameAndTheKeyAnIncludedConfigurationGives() throws IOException {
        final Path upstream = upstreamWithMain();
        for (final String each : List.of("work-key", "other-key")) {
            runner.runOrFail(
                    Command.of(
                            "ssh-keygen",
                            "-q",
                            "-t",
                            "ed25519",
                            "-N",
                            "",
                            "-f",
                            root.resolve(each).toString()));
        }
        final Path included =
                Files.writeString(
                        root.resolve("included"),
                        "[user]\n\tname = Person At Work\n\temail = work@example.org\n\tsigningkey = "
                                + root.resolve("work-key.pub")
                                + "\n");
        final Path config =
                Files.writeString(
                        root.resolve("gitconfig"),
                        "[user]\n\tname = Person\n\temail = person@example.org\n\tsigningkey = "
                                + root.resolve("other-key.pub")
                                + "\n[gpg]\n\tformat = ssh\n[includeIf \"gitdir:"
                                + root.toRealPath()
                                + "/merge/\"]\n\tpath = "
                                + included
                                + "\n");
        final GitGate gate =
                new GitGate(
                        withGitConfig(config), mirror, GateMode.GATEKEEPING, upstream.toString());
        gate.initialize();
        pendingEnrolment(gate);

        gate.approveSigned(
                "enroll-second",
                "main",
                root.resolve("merge"),
                gate.pendingWork("enroll-second").commit());

        final Path signers =
                Files.writeString(
                        root.resolve("signers"),
                        "work@example.org " + Files.readString(root.resolve("work-key.pub")));
        assertThat(
                        runner.runOrFail(
                                        Command.of(
                                                "git",
                                                "-c",
                                                "gpg.ssh.allowedSignersFile=" + signers,
                                                "--git-dir",
                                                upstream.toString(),
                                                "log",
                                                "-1",
                                                "--format=%an <%ae> %G? %GS",
                                                "main"))
                                .trimmedOutput())
                .isEqualTo("Person At Work <work@example.org> G work@example.org");
    }

    @Test
    void approvingSignedWithNoSigningKeyPushesNothing() throws IOException {
        final Path upstream = upstreamWithMain();
        final Path config =
                Files.writeString(
                        root.resolve("gitconfig"),
                        "[user]\n\tname = Person\n\temail = person@example.org\n");
        final GitGate gate =
                new GitGate(
                        withGitConfig(config), mirror, GateMode.GATEKEEPING, upstream.toString());
        gate.initialize();
        pendingEnrolment(gate);
        final String before =
                runner.runOrFail(
                                Command.of(
                                        "git",
                                        "--git-dir",
                                        upstream.toString(),
                                        "rev-parse",
                                        "main"))
                        .standardOutput();

        final String reviewed = gate.pendingWork("enroll-second").commit();
        assertThatThrownBy(
                        () ->
                                gate.approveSigned(
                                        "enroll-second", "main", root.resolve("merge"), reviewed))
                .isInstanceOf(GateException.class)
                .hasMessageContaining("user.signingkey");
        assertThat(
                        runner.runOrFail(
                                        Command.of(
                                                "git",
                                                "--git-dir",
                                                upstream.toString(),
                                                "rev-parse",
                                                "main"))
                                .standardOutput())
                .as("nothing reached the upstream")
                .isEqualTo(before);
        assertThat(gate.pending())
                .as("still waiting for a person")
                .containsExactly("enroll-second");
    }

    @Test
    void workMergedElsewhereIsBundledOutAndClearedOnlyOnceTheUpstreamHasIt() throws IOException {

        // The interface's way: the reviewed work leaves as a bundle, a person merges and signs it
        // on their own computer and pushes it, and the gate clears it once - and only once - the
        // upstream's branch holds it.
        final Path upstream = upstreamWithMain();
        final GitGate gate = gate(GateMode.GATEKEEPING, upstream.toString());
        pendingEnrolment(gate);

        final Path bundle = root.resolve("pending.bundle");
        assertThat(gate.bundle("enroll-second", bundle))
                .isPositive()
                .isLessThan(GitGate.BUNDLE_LIMIT);
        final Path person = root.resolve("person");
        git(root, "clone", "--quiet", upstream.toString(), person.toString());
        git(person, "fetch", "--quiet", bundle.toString(), GitGate.INCOMING + "enroll-second");

        final GitGate.Landing before = gate.landed("enroll-second", "main");
        assertThat(before.landed()).isFalse();
        assertThat(before.detail()).contains("not on the upstream's main yet");
        assertThat(gate.pending()).containsExactly("enroll-second");

        git(
                person,
                "merge",
                "--quiet",
                "--no-ff",
                "-m",
                "merged on the person's computer",
                "FETCH_HEAD");
        git(person, "push", "--quiet", "origin", "HEAD:main");

        final GitGate.Landing after = gate.landed("enroll-second", "main");
        assertThat(after.landed()).isTrue();
        assertThat(after.detail()).isEmpty();
        assertThat(gate.pending()).as("cleared, never rejected").isEmpty();
    }

    @Test
    void aPushDuringALandedChecksFetchStaysWaitingAndNothingIsCleared() throws IOException {

        // Deleted with no expected value, the newer push was gone before anybody saw it.
        landedRaceKeepsTheNewerWork("enroll-second", GitGate.INCOMING + "enroll-second");
    }

    @Test
    void aRescueThatGrewDuringALandedChecksFetchStaysWaitingAndNothingIsCleared()
            throws IOException {

        landedRaceKeepsTheNewerWork(
                "enroll-second" + GitGate.RESCUED, GitGate.RESCUES + "enroll-second");
    }

    @Test
    void aPushClearedElsewhereDuringALandedChecksFetchAnswersThatItLanded() throws IOException {

        // What was checked is gone, and nothing newer waits: there is nothing left to clear.
        final Path upstream = landedUpstream();
        final String checked =
                gate(GateMode.GATEKEEPING, upstream.toString())
                        .pendingWork("enroll-second")
                        .commit();
        final boolean[] gone = {false};
        final CommandRunner racing =
                command -> {
                    if (!gone[0]
                            && command.arguments().contains("fetch")
                            && command.arguments().contains(upstream.toString())) {
                        git(
                                root,
                                "--git-dir",
                                mirror.toString(),
                                "update-ref",
                                "-d",
                                GitGate.INCOMING + "enroll-second");
                        gone[0] = true;
                    }
                    return runner.run(command);
                };
        final GitGate gate = new GitGate(racing, mirror, GateMode.GATEKEEPING, upstream.toString());

        final GitGate.Landing landing = gate.landed("enroll-second", "main");

        assertThat(gone[0]).as("the ref really went during the check").isTrue();
        assertThat(landing.landed()).isTrue();
        assertThat(landing.commit()).isEqualTo(checked);
        assertThat(landing.detail()).isEmpty();
        assertThat(gate.pending()).isEmpty();
    }

    @Test
    void aLandedDeleteThatFailsWhileTheRefStaysAtTheCheckedCommitFailsLoud() throws IOException {

        // Not a move: the delete itself failed, and saying "not landed" would hide it.
        final Path upstream = landedUpstream();
        final CommandRunner failing =
                command ->
                        command.arguments().contains("update-ref")
                                        && command.arguments().contains("-d")
                                ? new org.fuin.porelo.core.process.CommandResult(
                                        command, 128, "", "fatal: the disk said no")
                                : runner.run(command);
        final GitGate gate =
                new GitGate(failing, mirror, GateMode.GATEKEEPING, upstream.toString());
        final String checked = gate.pendingWork("enroll-second").commit();

        assertThatThrownBy(() -> gate.landed("enroll-second", "main"))
                .isInstanceOf(GateException.class)
                .hasMessageContaining("the disk said no");
        assertThat(gate.pendingWork("enroll-second").commit()).isEqualTo(checked);
    }

    @Test
    void aLandedReadAgainThatFailsKeepsTheFailedDeleteBesideIt() throws IOException {

        final Path upstream = landedUpstream();
        final boolean[] deleteFailed = {false};
        final CommandRunner failing =
                command -> {
                    if (command.arguments().contains("update-ref")
                            && command.arguments().contains("-d")) {
                        deleteFailed[0] = true;
                        return new org.fuin.porelo.core.process.CommandResult(
                                command, 128, "", "fatal: the disk said no");
                    }
                    if (deleteFailed[0] && command.arguments().contains("rev-parse")) {
                        return new org.fuin.porelo.core.process.CommandResult(
                                command, 128, "", "fatal: nor could it be read");
                    }
                    return runner.run(command);
                };
        final GitGate gate =
                new GitGate(failing, mirror, GateMode.GATEKEEPING, upstream.toString());

        assertThatThrownBy(() -> gate.landed("enroll-second", "main"))
                .isInstanceOf(GateException.class)
                .hasMessageContaining("nor could it be read")
                .satisfies(
                        thrown ->
                                assertThat(thrown.getSuppressed())
                                        .singleElement()
                                        .isInstanceOf(GateException.class)
                                        .extracting(Throwable::getMessage)
                                        .asString()
                                        .contains("the disk said no"));
    }

    /** The waiting enrolment, already on the upstream's main as a person pushed it. */
    private Path landedUpstream() throws IOException {
        final Path upstream = upstreamWithMain();
        pendingEnrolment(gate(GateMode.GATEKEEPING, upstream.toString()));
        git(work, "push", "--quiet", upstream.toString(), "HEAD:refs/heads/main");
        return upstream;
    }

    /**
     * Lands the waiting work under a name upstream, then checks it with a gate whose upstream fetch
     * meets newer work written to the same ref.
     */
    private void landedRaceKeepsTheNewerWork(final String name, final String ref)
            throws IOException {
        final Path upstream = upstreamWithMain();
        final GitGate plain = gate(GateMode.GATEKEEPING, upstream.toString());
        pendingEnrolment(plain);
        if (!ref.equals(GitGate.INCOMING + "enroll-second")) {
            git(work, "push", "--quiet", mirror.toString(), "HEAD:" + ref);
            git(
                    root,
                    "--git-dir",
                    mirror.toString(),
                    "update-ref",
                    "-d",
                    GitGate.INCOMING + "enroll-second");
        }
        final String checked = plain.pendingWork(name).commit();
        git(work, "push", "--quiet", upstream.toString(), "HEAD:refs/heads/main");
        final String[] newer = {null};
        final CommandRunner racing =
                command -> {
                    if (newer[0] == null
                            && command.arguments().contains("fetch")
                            && command.arguments().contains(upstream.toString())) {
                        try {
                            makeCommit("newer.txt", "pushed while the landing was checked");
                        } catch (IOException ex) {
                            throw new java.io.UncheckedIOException(ex);
                        }
                        git(work, "push", "--quiet", mirror.toString(), "HEAD:" + ref);
                        newer[0] = git(work, "rev-parse", "HEAD").standardOutput().strip();
                    }
                    return runner.run(command);
                };
        final GitGate gate = new GitGate(racing, mirror, GateMode.GATEKEEPING, upstream.toString());

        final GitGate.Landing landing = gate.landed(name, "main");

        assertThat(newer[0]).as("the newer work really arrived during the check").isNotNull();
        assertThat(landing.landed()).as("nothing was cleared").isFalse();
        assertThat(landing.commit()).isEqualTo(checked);
        assertThat(landing.detail())
                .contains("newer push or rescue arrived")
                .contains("nothing was cleared");
        assertThat(plain.pending()).containsExactly(name);
        assertThat(plain.pendingWork(name).commit())
                .as("the newer work waits for its own review")
                .isEqualTo(newer[0]);
    }

    @Test
    void anOfflineProjectCannotForwardAtAll() throws IOException {

        final Path upstream = root.resolve("upstream.git");
        git(root, "init", "--bare", upstream.toString());

        final GitGate gate = gate(GateMode.OFFLINE, upstream.toString());

        assertThatThrownBy(() -> gate.approve("task-1", "main", "a".repeat(40)))
                .isInstanceOf(GateException.class)
                .hasMessageContaining("nothing is forwarded upstream");
        assertThat(gate.forwardRefusal())
                .as("what a review says in place of an approval command")
                .contains("nothing is forwarded upstream");
    }

    @Test
    void approvingSomethingThatWasNotPushedIsRefused() {

        final Path upstream = root.resolve("upstream.git");
        git(root, "init", "--bare", upstream.toString());
        final GitGate gate = gate(GateMode.GATEKEEPING, upstream.toString());

        // Otherwise a typo would push whatever ref happened to match.
        assertThatThrownBy(() -> gate.approve("never-pushed", "main", "a".repeat(40)))
                .isInstanceOf(GateException.class)
                .hasMessageContaining("no pending push");
    }

    @Test
    void rejectingRemovesThePendingPush() throws IOException {

        final GitGate gate = gate(GateMode.GATEKEEPING, null);
        final TaskToken token = TaskToken.mint();

        try (GitHttpServer server = serve(token)) {
            git(root, "init", work.toString());
            git(work, "config", "http.extraHeader", "Authorization: " + token.basicAuthorization());
            makeCommit("agent.txt", "x");
            git(work, "push", url(server), "HEAD:" + GitGate.INCOMING + "task-1");
        }

        gate.reject("task-1", gate.pendingWork("task-1").commit(), false, false);

        assertThat(gate.pending()).isEmpty();
    }

    @Test
    void aTasksRejectDeletesTheWaitingRefStandingAtItsCommitAndNoOtherRef() {
        final GitGate gate = gate(GateMode.GATEKEEPING, null);
        final String judged = commitInMirror("the judged work");
        final String other = commitInMirror("another task's work");
        incoming("task-1", judged);
        incoming("task-1" + GitGate.RESCUED, judged);
        incoming("task-2", other);

        gate.rejectAt("task-1", judged);

        assertThat(incomingRefs())
                .as("the judged push gone, the rescue and the other task's push untouched")
                .doesNotContainKey("task-1")
                .containsEntry("task-1" + GitGate.RESCUED, judged)
                .containsEntry("task-2", other);
    }

    @Test
    void aTasksRejectLeavesARefThatMovedToAnotherCommitAndSaysSo() {
        final GitGate gate = gate(GateMode.GATEKEEPING, null);
        final String judged = commitInMirror("the judged work");
        final String pushedSince = commitInMirror("pushed after the judging");
        incoming("task-1", pushedSince);

        assertThatThrownBy(() -> gate.rejectAt("task-1", judged))
                .as("a commit nobody judged is not discarded")
                .isInstanceOf(GateException.class);
        assertThat(incomingRefs())
                .as("the push still waits at the commit pushed since")
                .containsEntry("task-1", pushedSince);
    }

    @Test
    void aTasksRejectOfAPushThatIsGoneSaysSo() {
        final GitGate gate = gate(GateMode.GATEKEEPING, null);
        final String judged = commitInMirror("the judged work");

        assertThatThrownBy(() -> gate.rejectAt("task-1", judged))
                .as("nothing waits under the name")
                .isInstanceOf(GateException.class);
    }

    @Test
    void aTasksRejectRefusesARescuedPushANameOutsideTheIncomingRefsAndAShortCommit() {
        final GitGate gate = gate(GateMode.GATEKEEPING, null);
        final String judged = commitInMirror("the judged work");
        incoming("task-1", judged);
        incoming("task-1" + GitGate.RESCUED, judged);
        git(root, "--git-dir", mirror.toString(), "update-ref", "refs/heads/main", judged);

        assertThatThrownBy(() -> gate.rejectAt("task-1" + GitGate.RESCUED, judged))
                .as("rescued work is a person's to decide")
                .isInstanceOf(GateException.class)
                .hasMessageContaining("rescued");
        for (final String name : List.of("../../heads/main", "a/../../heads/main", "-d", "")) {
            assertThatThrownBy(() -> gate.rejectAt(name, judged))
                    .as("a name that could leave the incoming refs: '%s'", name)
                    .isInstanceOf(GateException.class);
        }
        assertThatThrownBy(() -> gate.rejectAt("task-1", judged.substring(0, 12)))
                .as("a commit id that is not full")
                .isInstanceOf(GateException.class);

        assertThat(incomingRefs())
                .as("nothing incoming deleted")
                .containsEntry("task-1", judged)
                .containsEntry("task-1" + GitGate.RESCUED, judged);
        assertThat(
                        git(root, "--git-dir", mirror.toString(), "rev-parse", "refs/heads/main")
                                .standardOutput()
                                .strip())
                .as("the branch outside the incoming refs untouched")
                .isEqualTo(judged);
    }

    @Test
    void aPushArrivingWhileItsNameIsRejectedStaysAndTheRejectSaysSo() throws IOException {

        // Deleted with no expected value, the newer push was gone before anybody saw it.
        final Path upstream = upstreamWithMain();
        final GitGate plain = gate(GateMode.GATEKEEPING, upstream.toString());
        pendingEnrolment(plain);
        final String rejected = plain.pendingWork("enroll-second").commit();
        final String[] newer = {null};
        final CommandRunner racing =
                command -> {
                    if (newer[0] == null
                            && command.arguments().contains("update-ref")
                            && command.arguments().contains("-d")) {
                        try {
                            makeCommit("newer.txt", "pushed while the reject was decided");
                        } catch (IOException ex) {
                            throw new java.io.UncheckedIOException(ex);
                        }
                        git(
                                work,
                                "push",
                                "--quiet",
                                mirror.toString(),
                                "HEAD:" + GitGate.INCOMING + "enroll-second");
                        newer[0] = git(work, "rev-parse", "HEAD").standardOutput().strip();
                    }
                    return runner.run(command);
                };
        final GitGate gate = new GitGate(racing, mirror, GateMode.GATEKEEPING, upstream.toString());

        assertThatThrownBy(
                        () ->
                                gate.reject(
                                        "enroll-second",
                                        gate.pendingWork("enroll-second").commit(),
                                        false,
                                        false))
                .isInstanceOf(GateException.NewerPushWaits.class)
                .hasMessageContaining(rejected)
                .hasMessageContaining("waits for its own review")
                .hasMessageContaining("Nothing was discarded");

        assertThat(newer[0]).as("the newer push really arrived").isNotNull();
        assertThat(plain.pending()).containsExactly("enroll-second");
        assertThat(plain.pendingWork("enroll-second").commit())
                .as("the newer push waits")
                .isEqualTo(newer[0]);
    }

    @Test
    void aRejectOfAPushThatWentMeanwhileIsRefusedAsNothingWaits() throws IOException {

        final Path upstream = upstreamWithMain();
        final GitGate plain = gate(GateMode.GATEKEEPING, upstream.toString());
        pendingEnrolment(plain);
        final boolean[] gone = {false};
        final CommandRunner racing =
                command -> {
                    if (!gone[0]
                            && command.arguments().contains("update-ref")
                            && command.arguments().contains("-d")) {
                        git(
                                root,
                                "--git-dir",
                                mirror.toString(),
                                "update-ref",
                                "-d",
                                GitGate.INCOMING + "enroll-second");
                        gone[0] = true;
                    }
                    return runner.run(command);
                };
        final GitGate gate = new GitGate(racing, mirror, GateMode.GATEKEEPING, upstream.toString());

        // Nothing was discarded here, so nothing may be recorded or told as discarded.
        assertThatThrownBy(
                        () ->
                                gate.reject(
                                        "enroll-second",
                                        gate.pendingWork("enroll-second").commit(),
                                        false,
                                        false))
                .isInstanceOf(GateException.NewerPushWaits.class)
                .hasMessageContaining("nothing waits under it now")
                .satisfies(
                        thrown ->
                                assertThat(((GateException.NewerPushWaits) thrown).now()).isNull());

        assertThat(gone[0]).as("the ref really went before the delete").isTrue();
        assertThat(plain.pending()).isEmpty();
    }

    @Test
    void aRejectWhoseDeleteFailsWhileTheRefStaysFailsLoud() throws IOException {

        // Not a move: the delete itself failed.
        final Path upstream = upstreamWithMain();
        final GitGate plain = gate(GateMode.GATEKEEPING, upstream.toString());
        pendingEnrolment(plain);
        final String rejected = plain.pendingWork("enroll-second").commit();
        final CommandRunner failing =
                command ->
                        command.arguments().contains("update-ref")
                                        && command.arguments().contains("-d")
                                ? new org.fuin.porelo.core.process.CommandResult(
                                        command, 128, "", "fatal: the disk said no")
                                : runner.run(command);
        final GitGate gate =
                new GitGate(failing, mirror, GateMode.GATEKEEPING, upstream.toString());

        assertThatThrownBy(
                        () ->
                                gate.reject(
                                        "enroll-second",
                                        gate.pendingWork("enroll-second").commit(),
                                        false,
                                        false))
                .isInstanceOf(GateException.class)
                .isNotInstanceOf(GateException.NewerPushWaits.class)
                .hasMessageContaining("the disk said no");
        assertThat(plain.pendingWork("enroll-second").commit()).isEqualTo(rejected);
    }

    @Test
    void aRejectWhoseReadAgainFailsKeepsTheFailedDeleteBesideIt() throws IOException {

        final Path upstream = upstreamWithMain();
        pendingEnrolment(gate(GateMode.GATEKEEPING, upstream.toString()));
        final boolean[] deleteFailed = {false};
        final CommandRunner failing =
                command -> {
                    if (command.arguments().contains("update-ref")
                            && command.arguments().contains("-d")) {
                        deleteFailed[0] = true;
                        return new org.fuin.porelo.core.process.CommandResult(
                                command, 128, "", "fatal: the disk said no");
                    }
                    if (deleteFailed[0] && command.arguments().contains("rev-parse")) {
                        return new org.fuin.porelo.core.process.CommandResult(
                                command, 128, "", "fatal: nor could it be read");
                    }
                    return runner.run(command);
                };
        final GitGate gate =
                new GitGate(failing, mirror, GateMode.GATEKEEPING, upstream.toString());

        assertThatThrownBy(
                        () ->
                                gate.reject(
                                        "enroll-second",
                                        gate.pendingWork("enroll-second").commit(),
                                        false,
                                        false))
                .hasMessageContaining("nor could it be read")
                .satisfies(
                        thrown ->
                                assertThat(thrown.getSuppressed())
                                        .singleElement()
                                        .isInstanceOf(GateException.class)
                                        .extracting(Throwable::getMessage)
                                        .asString()
                                        .contains("the disk said no"));
    }

    @Test
    void aRejectWhoseReviewedCommitIsOlderThanWhatWaitsRefusesAndLeavesThePush() throws Exception {

        // What waits now is a push nobody reviewed.
        final GitGate gate = gate(GateMode.GATEKEEPING, null);
        pushWork("shell", "one.txt");
        final String reviewed = gate.pendingWork("shell").commit();
        makeCommit("two.txt", "pushed after the review");
        git(work, "push", "--quiet", mirror.toString(), "HEAD:" + GitGate.refOf("shell"));
        final String now = gate.pendingWork("shell").commit();

        assertThatThrownBy(() -> gate.reject("shell", reviewed, false, false))
                .isInstanceOf(GateException.NewerPushWaits.class)
                .hasMessageContaining(reviewed)
                .hasMessageContaining(now + " waits for its own review")
                .satisfies(
                        thrown -> {
                            final GateException.NewerPushWaits waits =
                                    (GateException.NewerPushWaits) thrown;
                            assertThat(waits.reviewed()).isEqualTo(reviewed);
                            assertThat(waits.now()).isEqualTo(now);
                        });
        assertThat(gate.pendingWork("shell").commit()).isEqualTo(now);
    }

    @Test
    void aRejectWhenNothingWaitsDeletesNothing() throws Exception {

        final GitGate gate = gate(GateMode.GATEKEEPING, null);
        pushWork("other", "one.txt");
        final String reviewed = gate.pendingWork("other").commit();

        assertThatThrownBy(() -> gate.reject("shell", reviewed, false, false))
                .isInstanceOf(GateException.NewerPushWaits.class)
                .hasMessageContaining("nothing waits under it now");

        assertThat(gate.pending()).as("another push's ref").containsExactly("other");
        assertThat(gate.pendingWork("other").commit()).isEqualTo(reviewed);
    }

    @Test
    void aRejectNamingAShortCommitIsRefusedAndDeletesNothing() throws Exception {

        // git would resolve a short id to whatever it matches.
        final GitGate gate = gate(GateMode.GATEKEEPING, null);
        pushWork("shell", "one.txt");
        final String pushed = gate.pendingWork("shell").commit();

        assertThatThrownBy(() -> gate.reject("shell", pushed.substring(0, 7), false, false))
                .isInstanceOf(GateException.class)
                .hasMessageContaining("in full");
        assertThat(gate.pendingWork("shell").commit()).isEqualTo(pushed);
    }

    @Test
    void aRejectOfARefHoldingNoCommitRefusesAndLeavesTheRef() {

        // Answered as discarded, the record and the task were told so while the ref stayed.
        final GitGate gate = gate(GateMode.GATEKEEPING, null);
        final String blob = object("blob", "echo marker\n");
        git(root, "--git-dir", mirror.toString(), "update-ref", GitGate.INCOMING + "shell", blob);

        assertThatThrownBy(() -> gate.reject("shell", "a".repeat(40), false, false))
                .isInstanceOf(GateException.class)
                .isNotInstanceOf(GateException.NewerPushWaits.class)
                .hasMessageContaining("holds no commit");
        assertThat(
                        git(
                                        root,
                                        "--git-dir",
                                        mirror.toString(),
                                        "rev-parse",
                                        GitGate.INCOMING + "shell")
                                .standardOutput()
                                .strip())
                .isEqualTo(blob);
    }

    @Test
    void aRejectOfARefNamingNoTargetRefusesAndLeavesTheRef() {

        final GitGate gate = gate(GateMode.GATEKEEPING, null);
        git(
                root,
                "--git-dir",
                mirror.toString(),
                "symbolic-ref",
                GitGate.INCOMING + "shell",
                "refs/heads/nowhere");

        assertThatThrownBy(() -> gate.reject("shell", "a".repeat(40), false, false))
                .isInstanceOf(GateException.class)
                .hasMessageContaining("holds no commit");
        assertThat(
                        git(
                                        root,
                                        "--git-dir",
                                        mirror.toString(),
                                        "symbolic-ref",
                                        GitGate.INCOMING + "shell")
                                .standardOutput()
                                .strip())
                .isEqualTo("refs/heads/nowhere");
    }

    @Test
    void refusesToDiscardWorkTheUpstreamAlreadyHas() throws Exception {

        // The dangerous one of the three things a hand push breaks. approve pushes AND deletes the
        // ref; a hand push does the first only, so the ref stays - and somebody tidying up then
        // writes down "discarded" about code that is live.
        final GitGate gate = gate(GateMode.GATEKEEPING, null);
        pushWork("shell", "one.txt");

        assertThatThrownBy(
                        () -> gate.reject("shell", gate.pendingWork("shell").commit(), true, false))
                .isInstanceOf(GateException.class)
                .hasMessageContaining("already on the upstream")
                .hasMessageContaining("force");

        assertThat(gate.pending()).as("and it is still there").containsExactly("shell");
    }

    @Test
    void discardsItAnywayWhenSomebodySaysForce() throws Exception {

        // A person who means it can still do it - the same property the whole requirement rests on.
        // What must not happen is doing it without being told.
        final GitGate gate = gate(GateMode.GATEKEEPING, null);
        pushWork("shell", "one.txt");

        gate.reject("shell", gate.pendingWork("shell").commit(), true, true);

        assertThat(gate.pending()).isEmpty();
    }

    @Test
    void discardsWorkNobodyPushedUpstreamWithoutBeingAskedTwice() throws Exception {

        // The ordinary case has to stay ordinary. A refusal that fired on everything would be
        // trained past within a day.
        final GitGate gate = gate(GateMode.GATEKEEPING, null);
        pushWork("shell", "one.txt");

        gate.reject("shell", gate.pendingWork("shell").commit(), false, false);

        assertThat(gate.pending()).isEmpty();
    }

    @Test
    void whatIsApprovedIsTheCommitThatWasReviewedNeverOneThatCameAfter() throws Exception {

        // The task's gate stays up while a person reads: a push after the review reached the
        // upstream unseen, and one landing between the forward and the clean-up was deleted.
        final Path upstream = root.resolve("upstream.git");
        git(root, "init", "--bare", "--initial-branch=main", upstream.toString());
        final GitGate gate = gate(GateMode.GATEKEEPING, upstream.toString());
        pushWork("task-1", "reviewed.txt");
        final String reviewed =
                git(mirror, "rev-parse", GitGate.INCOMING + "task-1").standardOutput().strip();
        makeCommit("after.txt", "pushed after the review");
        git(work, "push", mirror.toString(), "HEAD:" + GitGate.INCOMING + "task-1");

        assertThatThrownBy(() -> gate.approve("task-1", "main", reviewed))
                .isInstanceOf(GateException.MovedSinceReview.class)
                .hasMessageContaining("moved");
        assertThatThrownBy(
                        () ->
                                gate.approveSigned(
                                        "task-1", "main", root.resolve("merge-moved"), reviewed))
                .as("signing cannot reuse a review of another commit")
                .isInstanceOf(GateException.MovedSinceReview.class);
        assertThat(
                        runner.runOrFail(
                                        Command.of(
                                                "git",
                                                "--git-dir",
                                                upstream.toString(),
                                                "for-each-ref"))
                                .standardOutput())
                .as("nothing went")
                .isEmpty();

        final String now =
                git(mirror, "rev-parse", GitGate.INCOMING + "task-1").standardOutput().strip();
        gate.approve("task-1", "main", now);

        assertThat(
                        runner.runOrFail(
                                        Command.of(
                                                "git",
                                                "--git-dir",
                                                upstream.toString(),
                                                "rev-parse",
                                                "main"))
                                .standardOutput()
                                .strip())
                .isEqualTo(now);
        assertThat(gate.pending()).isEmpty();
    }

    @Test
    void approvingOntoABranchThatHoldsEarlierWorkIsRefusedByNameAndNothingIsPushed()
            throws Exception {

        // A task's name came back after a restart: the upstream still holds porelo/task-1 from the
        // earlier task. The approve was git's "! [rejected] (non-fast-forward)" as Failed; now it
        // is named, with what the branch holds.
        final Path upstream = root.resolve("upstream.git");
        git(root, "init", "--bare", "--initial-branch=main", upstream.toString());
        final Path earlier = root.resolve("earlier");
        git(root, "init", "--initial-branch=main", earlier.toString());
        Files.writeString(earlier.resolve("earlier.txt"), "the earlier task's reviewed work");
        git(earlier, "add", "earlier.txt");
        git(earlier, "commit", "-m", "earlier work");
        git(earlier, "push", upstream.toString(), "HEAD:refs/heads/porelo/task-1");
        final String held = git(earlier, "rev-parse", "HEAD").standardOutput().strip();
        final GitGate gate = gate(GateMode.GATEKEEPING, upstream.toString());
        pushWork("task-1", "new.txt");

        final String reviewed = gate.pendingWork("task-1").commit();
        assertThatThrownBy(() -> gate.approve("task-1", "porelo/task-1", reviewed))
                .isInstanceOfSatisfying(
                        GateException.BranchExists.class,
                        refused -> {
                            assertThat(refused.branch()).isEqualTo("porelo/task-1");
                            assertThat(refused.at()).isEqualTo(held);
                        });
        assertThat(
                        runner.runOrFail(
                                        Command.of(
                                                "git",
                                                "--git-dir",
                                                upstream.toString(),
                                                "rev-parse",
                                                "porelo/task-1"))
                                .standardOutput()
                                .strip())
                .as("the earlier work is untouched")
                .isEqualTo(held);
        assertThat(gate.pending()).as("still waiting for another branch").containsExactly("task-1");

        assertThat(gate.nextFreeBranch("porelo/task-1")).isEqualTo("porelo/task-1-2");
        gate.approve("task-1", "porelo/task-1-2", reviewed);
        assertThat(gate.pending()).isEmpty();
        assertThat(gate.nextFreeBranch("porelo/task-1"))
                .as("the next one, once -2 is taken")
                .isEqualTo("porelo/task-1-3");
    }

    @Test
    void approvingOntoABranchTheWorkGrewFromStillForwards() throws Exception {
        final Path upstream = root.resolve("upstream.git");
        git(root, "init", "--bare", "--initial-branch=main", upstream.toString());
        final GitGate gate = gate(GateMode.GATEKEEPING, upstream.toString());
        pushWork("task-1", "first.txt");
        gate.approve("task-1", "porelo/task-1", gate.pendingWork("task-1").commit());
        makeCommit("second.txt", "the same task, later");
        git(work, "push", mirror.toString(), "HEAD:" + GitGate.INCOMING + "task-1");

        gate.approve("task-1", "porelo/task-1", gate.pendingWork("task-1").commit());

        assertThat(
                        runner.runOrFail(
                                        Command.of(
                                                "git",
                                                "--git-dir",
                                                upstream.toString(),
                                                "rev-parse",
                                                "porelo/task-1"))
                                .standardOutput()
                                .strip())
                .isEqualTo(git(work, "rev-parse", "HEAD").standardOutput().strip());
    }

    @Test
    void theReviewedCommitIsNamedInFullBecauseAShortOneCanBeMatchedByAnother() throws Exception {

        // Compared as a prefix, the seven characters a listing shows could be met by another commit
        // the agent ground out - about 2^28 tries - and pushed while the person read.
        final Path upstream = root.resolve("upstream.git");
        git(root, "init", "--bare", "--initial-branch=main", upstream.toString());
        final GitGate gate = gate(GateMode.GATEKEEPING, upstream.toString());
        pushWork("task-1", "reviewed.txt");
        final String full =
                git(mirror, "rev-parse", GitGate.INCOMING + "task-1").standardOutput().strip();

        assertThatThrownBy(() -> gate.approve("task-1", "main", full.substring(0, 7)))
                .isInstanceOf(GateException.class)
                .hasMessageContaining("full");
        gate.approve("task-1", "main", full);
        assertThat(gate.pending()).isEmpty();
    }

    @Test
    void noPathApprovesWithoutTheReviewedCommit() throws Exception {

        // Taken as "whatever the ref holds now", an approval without a commit forwarded a push the
        // person never saw.
        final Path upstream = root.resolve("upstream.git");
        git(root, "init", "--bare", "--initial-branch=main", upstream.toString());
        final GitGate gate = gate(GateMode.GATEKEEPING, upstream.toString());
        pushWork("task-1", "unseen.txt");

        for (final String blank : new String[] {"", "  "}) {
            assertThatThrownBy(() -> gate.approve("task-1", "main", blank))
                    .as("an ordinary approval without a commit")
                    .isInstanceOf(GateException.class)
                    .hasMessageContaining("--commit");
            assertThatThrownBy(
                            () ->
                                    gate.approveSigned(
                                            "task-1", "main", root.resolve("merge"), blank))
                    .as("a signed approval without a commit")
                    .isInstanceOf(GateException.class)
                    .hasMessageContaining("--commit");
        }
        assertThat(git(upstream, "for-each-ref").standardOutput()).as("nothing went").isEmpty();
        assertThat(gate.pending()).containsExactly("task-1");
    }

    @Test
    void aPushDuringASignedApprovalsFetchIsMovedSinceReviewNamingBothCommits() throws Exception {

        // Checked once more after the upstream was fetched: a plain failure lost both commits, and
        // a client could not say what moved.
        final Path upstream = upstreamWithMain();
        final String[] moved = {null};
        final CommandRunner racing =
                command -> {
                    if (moved[0] == null && command.arguments().contains("ls-remote")) {
                        try {
                            makeCommit("unseen.txt", "pushed while the upstream was asked");
                        } catch (IOException ex) {
                            throw new java.io.UncheckedIOException(ex);
                        }
                        git(
                                work,
                                "push",
                                mirror.toString(),
                                "HEAD:" + GitGate.INCOMING + "enroll-second");
                        moved[0] = git(work, "rev-parse", "HEAD").standardOutput().strip();
                    }
                    return runner.run(command);
                };
        final GitGate plain = gate(GateMode.GATEKEEPING, upstream.toString());
        pendingEnrolment(plain);
        final String reviewed = plain.pendingWork("enroll-second").commit();
        final GitGate gate = new GitGate(racing, mirror, GateMode.GATEKEEPING, upstream.toString());

        assertThatThrownBy(
                        () ->
                                gate.approveSigned(
                                        "enroll-second", "main", root.resolve("merge"), reviewed))
                .isInstanceOfSatisfying(
                        GateException.MovedSinceReview.class,
                        refused -> {
                            assertThat(refused.reviewed()).isEqualTo(reviewed);
                            assertThat(refused.now()).isEqualTo(moved[0]);
                        });
        assertThat(moved[0]).as("the push really arrived during the approval").isNotNull();
        assertThat(git(upstream, "log", "--format=%s", "main").standardOutput())
                .as("nothing went")
                .doesNotContain("unseen.txt", "allowed_signers");
        assertThat(plain.pendingWork("enroll-second").commit()).isEqualTo(moved[0]);
    }

    private List<String> refsOfTheMirror() {
        return git(root, "--git-dir", mirror.toString(), "for-each-ref", "--format=%(refname)")
                .standardOutput()
                .lines()
                .toList();
    }

    @Test
    void anOpenerThatSeesTheRefsAtItsCallFindsTheForwardAndTheLandingWrittenAndThePushStillWaiting()
            throws IOException {
        final Path upstream = upstreamWithMain();
        final GitGate gate = gate(GateMode.GATEKEEPING, upstream.toString());
        pushAs("task-1");
        final List<List<String>> seen = new ArrayList<>();
        gate.pullRequests(
                (task, branch, subject) -> {
                    seen.add(refsOfTheMirror());
                    return "https://forge.invalid/pull/1";
                });

        final String url =
                gate.approve("task-1", "porelo/task-1", gate.pendingWork("task-1").commit());

        assertThat(url).isEqualTo("https://forge.invalid/pull/1");
        assertThat(seen).hasSize(1);
        assertThat(seen.getFirst())
                .anyMatch(ref -> ref.startsWith(GitGate.FORWARDED + "task-1/"))
                .contains(GitGate.LANDED + "task-1/porelo/task-1", GitGate.INCOMING + "task-1");
        assertThat(refsOfTheMirror())
                .as("cleared only after the opener returned")
                .doesNotContain(GitGate.INCOMING + "task-1");
    }

    @Test
    void anOpenerThatThrowsLeavesTheForwardAndTheLandingWrittenAndThePushWaiting()
            throws IOException {
        final Path upstream = upstreamWithMain();
        final GitGate gate = gate(GateMode.GATEKEEPING, upstream.toString());
        pushAs("task-1");
        gate.pullRequests(
                (task, branch, subject) -> {
                    throw new GateException("the forge refused the pull request");
                });
        final String reviewed = gate.pendingWork("task-1").commit();

        assertThatThrownBy(() -> gate.approve("task-1", "porelo/task-1", reviewed))
                .isInstanceOf(GateException.class)
                .hasMessage("the forge refused the pull request");

        assertThat(refsOfTheMirror())
                .anyMatch(ref -> ref.startsWith(GitGate.FORWARDED + "task-1/"))
                .contains(GitGate.LANDED + "task-1/porelo/task-1", GitGate.INCOMING + "task-1");
    }

    @Test
    void anOpenerSetAfterAFirstApprovalIsAskedByTheNextOne() throws IOException {
        final Path upstream = upstreamWithMain();
        final GitGate gate = gate(GateMode.GATEKEEPING, upstream.toString());
        pushAs("task-1");
        final String first =
                gate.approve("task-1", "porelo/task-1", gate.pendingWork("task-1").commit());
        pushAs("task-2");
        gate.pullRequests((task, branch, subject) -> "https://forge.invalid/" + task);

        final String second =
                gate.approve("task-2", "porelo/task-2", gate.pendingWork("task-2").commit());

        assertThat(first).as("no opener yet").isNull();
        assertThat(second).as("the opener set since").isEqualTo("https://forge.invalid/task-2");
    }
}
