package org.fuin.porelo.gate;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Tests that a task's ref and its rescue take only commits, pushing with real git through the real
 * gate: an annotated tag under either could never be cleared.
 */
class GateCommitsOnlyTest extends GitGateFixture {

    private static final String REF = GitGate.INCOMING + "fix";

    private static final String RESCUE = GitGate.RESCUES + "fix";

    private final TaskToken token = TaskToken.mint();

    private GitGate gate;

    private String commit;

    @BeforeEach
    void aCommitOfTheTaskAnAnnotatedTagATreeAndABlob() throws Exception {
        gate = gate(GateMode.GATEKEEPING, upstreamWithMain().toString());
        git(root, "clone", "--quiet", root.resolve("upstream.git").toString(), work.toString());
        git(work, "config", "http.extraHeader", "Authorization: " + token.basicAuthorization());
        makeCommit("own.txt", "written by the agent");
        git(work, "tag", "-a", "-m", "a tag", "t1");
        commit = git(work, "rev-parse", "HEAD").standardOutput().strip();
    }

    @Test
    void aTagATreeOrABlobIsRejectedOnBothRefsWhereNothingJudges() throws Exception {
        try (GitHttpServer server = server()) {
            server.start();
            for (final String ref : List.of(REF, RESCUE)) {
                rejected(push(server, "refs/tags/t1:" + ref), "tag");
                rejected(push(server, id("HEAD^{tree}") + ":" + ref), "tree");
                rejected(push(server, id("HEAD:project.yml") + ":" + ref), "blob");
            }
        }
        assertThat(incomingRefs()).as("the mirror's waiting refs").isEmpty();
    }

    @Test
    void aTagIsRejectedWhereTheTrailersAreJudged() throws Exception {
        try (GitHttpServer server = server()) {
            server.judging(
                    new RequiredTrailers(
                                    mirror,
                                    Map.of("Customer", List.of("acme-123")),
                                    GitSubprocess.withoutConfig())
                            ::judge);
            server.start();

            rejected(push(server, "refs/tags/t1:" + REF), "tag");
        }
        assertThat(incomingRefs()).as("the mirror's waiting refs").isEmpty();
    }

    @Test
    void theTasksWorkIsClearedAfterATagWasRejectedOverIt() throws Exception {
        // Harm: with the tag under the ref, neither landed nor forget could clear the task's work.
        try (GitHttpServer server = server()) {
            server.start();
            assertThat(push(server, "HEAD:" + REF).successful()).as("a commit").isTrue();
            rejected(push(server, "+refs/tags/t1:" + REF), "tag");
            assertThat(incomingRefs()).containsExactly(Map.entry("fix", commit));

            git(work, "push", "-q", root.resolve("upstream.git").toString(), "HEAD:main");
            assertThat(gate.landed("fix", "main").landed()).as("cleared as landed").isTrue();
            assertThat(incomingRefs()).as("after landed").isEmpty();

            assertThat(push(server, "HEAD:" + REF).successful()).as("pushed again").isTrue();
            rejected(push(server, "+refs/tags/t1:" + REF), "tag");
            gate.forget("fix");
            assertThat(incomingRefs()).as("after forget").isEmpty();
        }
    }

    @Test
    void aDeletionOfARefThatWasNotThereNeverPutsATagThere() throws Exception {
        // Harm: a client of the agent's own names the tag as what the missing ref held.
        git(work, "push", "-q", mirror.toString(), "refs/tags/t1");
        final String tag = id("t1");
        try (GitHttpServer server = server()) {
            server.start();
            for (final List<String> refs : List.of(List.of(REF, RESCUE), List.of(RESCUE, REF))) {
                assertThat(
                                receive(
                                        server,
                                        GitHttpServer.ZERO + " " + tag + " " + refs.getFirst(),
                                        tag + " " + GitHttpServer.ZERO + " " + refs.getLast()))
                        .contains("the push brings a tag, not a commit");
                assertThat(incomingRefs()).as("a tag pushed to %s", refs.getFirst()).isEmpty();
            }
        }
    }

    /** Sends receive-pack two commands as no git client would, with an empty pack. */
    private String receive(final GitHttpServer server, final String first, final String second)
            throws Exception {
        final ByteArrayOutputStream body = new ByteArrayOutputStream();
        body.writeBytes(
                (pkt(first + "\0report-status delete-refs\n") + pkt(second + "\n") + "0000")
                        .getBytes(StandardCharsets.UTF_8));
        final byte[] header = {'P', 'A', 'C', 'K', 0, 0, 0, 2, 0, 0, 0, 0};
        body.writeBytes(header);
        body.writeBytes(MessageDigest.getInstance("SHA-1").digest(header));
        try (HttpClient client = HttpClient.newHttpClient()) {
            return client.send(
                            HttpRequest.newBuilder(URI.create(url(server) + "/git-receive-pack"))
                                    .header("Authorization", token.basicAuthorization())
                                    .header(
                                            "Content-Type",
                                            "application/x-git-receive-pack-request")
                                    .POST(
                                            HttpRequest.BodyPublishers.ofByteArray(
                                                    body.toByteArray()))
                                    .build(),
                            HttpResponse.BodyHandlers.ofString())
                    .body();
        }
    }

    private static void rejected(final CommandResult pushed, final String type) {
        assertThat(pushed.successful()).as("a pushed %s is taken", type).isFalse();
        assertThat(pushed.standardError())
                .contains("[remote rejected]")
                .contains("the push brings a " + type + ", not a commit");
    }

    private CommandResult push(final GitHttpServer server, final String refspec) {
        return runner.run(
                new Command(
                        List.of("git", "push", url(server), refspec),
                        work,
                        Map.of(
                                "GIT_TERMINAL_PROMPT",
                                "0",
                                "GIT_CONFIG_GLOBAL",
                                "/dev/null",
                                "GIT_CONFIG_NOSYSTEM",
                                "1"),
                        null));
    }

    private String id(final String revision) {
        return git(work, "rev-parse", revision).standardOutput().strip();
    }

    private GitHttpServer server() {
        return new GitHttpServer(
                new InetSocketAddress(InetAddress.getLoopbackAddress(), 0),
                (from, here) -> true,
                mirror,
                token,
                new GitSubprocess(),
                REF);
    }
}
