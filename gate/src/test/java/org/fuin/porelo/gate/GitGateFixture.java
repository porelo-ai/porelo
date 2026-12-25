package org.fuin.porelo.gate;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.io.TempDir;

/**
 * What the gate's tests share: a runner, a mirror and a work directory, and the ways to fill and
 * serve them.
 */
abstract class GitGateFixture {

    final CommandRunner runner = new ProcessCommandRunner(Duration.ofSeconds(60));

    @TempDir Path root;

    Path mirror;

    Path work;

    @BeforeEach
    void setUp() {
        mirror = root.resolve("mirror.git");
        work = root.resolve("work");
    }

    /** What lies in a directory, by name: empty when it is not there. */
    static List<String> entries(final Path directory) throws IOException {
        if (!Files.isDirectory(directory)) {
            return List.of();
        }
        try (var listed = Files.list(directory)) {
            return listed.map(path -> path.getFileName().toString()).sorted().toList();
        }
    }

    CommandResult git(Path directory, String... arguments) {
        final List<String> all = new ArrayList<>(List.of("git"));
        all.addAll(List.of(arguments));
        return runner.runOrFail(
                new Command(
                        all,
                        directory,
                        Map.of(
                                "GIT_AUTHOR_NAME",
                                "Test",
                                "GIT_AUTHOR_EMAIL",
                                "test@example.com",
                                "GIT_COMMITTER_NAME",
                                "Test",
                                "GIT_COMMITTER_EMAIL",
                                "test@example.com",
                                "GIT_TERMINAL_PROMPT",
                                "0",
                                "GIT_CONFIG_GLOBAL",
                                "/dev/null",
                                "GIT_CONFIG_NOSYSTEM",
                                "1"),
                        null));
    }

    GitGate gate(GateMode mode, String upstream) {
        final GitGate gate = new GitGate(runner, mirror, mode, upstream).lockingHostPushes(LOCK);
        gate.initialize();
        return gate;
    }

    /** Stands in for the host's pass-on lock: one holder at a time in this process. */
    static final GitGate.HostPushLock LOCK =
            (lock, locked) -> {
                synchronized (GitGateFixture.class) {
                    locked.run();
                }
            };

    GitHttpServer serve(TaskToken token) {
        final GitHttpServer server =
                new GitHttpServer(
                        new InetSocketAddress(InetAddress.getLoopbackAddress(), 0),
                        (from, here) -> true,
                        mirror,
                        token,
                        new GitSubprocess());
        server.start();
        return server;
    }

    void makeCommit(String file, String content) throws IOException {
        Files.createDirectories(work);
        Files.writeString(work.resolve(file), content);
        git(work, "add", file);
        git(work, "commit", "-m", "add " + file);
    }

    /** Writes an object into the mirror byte for byte, as an agent can, and returns its id. */
    String object(String type, String content) {
        return runner.runOrFail(
                        Command.of(
                                        "git",
                                        "--git-dir",
                                        mirror.toString(),
                                        "hash-object",
                                        "-w",
                                        "-t",
                                        type,
                                        "--stdin")
                                .withInput(content))
                .standardOutput()
                .strip();
    }

    /** Points an incoming ref of the mirror at an object, as a push of it would. */
    void incoming(String name, String object) {
        git(root, "--git-dir", mirror.toString(), "update-ref", GitGate.refOf(name), object);
    }

    /**
     * An online task's gate: passes its incoming ref on to the upstream as {@code porelo/<task>},
     * as the task's gate does.
     */
    GitHttpServer passingOn(
            final GitGate gate,
            final TaskToken token,
            final String task,
            final java.util.concurrent.atomic.AtomicInteger refreshes,
            final Duration pace) {
        final GitHttpServer server =
                new GitHttpServer(
                        new InetSocketAddress(InetAddress.getLoopbackAddress(), 0),
                        (from, here) -> true,
                        mirror,
                        token,
                        new GitSubprocess(),
                        GitGate.INCOMING + task,
                        new GitHttpServer.Upstream() {
                            @Override
                            public void refresh() {
                                refreshes.incrementAndGet();
                                gate.refresh();
                            }

                            @Override
                            public @org.jspecify.annotations.Nullable String passOn(
                                    String ref, String commit) {
                                return gate.passOn(task, "porelo/" + task, commit);
                            }
                        },
                        pace);
        server.start();
        return server;
    }

    /** A key file a lending hands ssh, as Porelo's own leases do. */
    static final String KEY = "/keys/porelo/id_test";

    /** The push a gate runs, with the key in its environment as a lease puts it there. */
    Command pushOf(final String upstream) {
        return Command.of(
                        "git",
                        "--git-dir",
                        mirror.toString(),
                        "push",
                        "--force",
                        "--end-of-options",
                        upstream,
                        "abc:refs/heads/porelo/task-1")
                .withEnvironment(
                        Map.of("GIT_SSH_COMMAND", "ssh -i " + KEY + " -o IdentitiesOnly=yes"));
    }

    /**
     * Lends nothing but answers a refused push with words of its own, as a credential's help does.
     */
    static GitCredentials answering(final @org.jspecify.annotations.Nullable String said) {
        return url ->
                new GitCredentials.Lease() {
                    @Override
                    public Map<String, String> environment() {
                        return Map.of("GIT_SSH_COMMAND", "ssh -i " + KEY);
                    }

                    @Override
                    public List<String> arguments() {
                        return List.of();
                    }

                    @Override
                    public GateException failure(
                            final org.fuin.porelo.core.process.CommandException failure) {
                        return new GateException("help", failure) {
                            private static final long serialVersionUID = 1L;

                            @Override
                            public @org.jspecify.annotations.Nullable String getMessage() {
                                return said;
                            }
                        };
                    }

                    @Override
                    public void close() {}
                };
    }

    String refusedThrough(final GitCredentials lending) throws IOException {
        final Path upstream = upstreamWithMain();
        Files.writeString(
                upstream.resolve("hooks/pre-receive"),
                "#!/bin/sh\necho 'protected: no porelo branches here' >&2\nexit 1\n");
        upstream.resolve("hooks/pre-receive").toFile().setExecutable(true);
        final GitGate gate = gate(GateMode.ONLINE, upstream.toString()).using(lending);
        final String commit =
                git(root, "--git-dir", mirror.toString(), "rev-parse", "refs/heads/main")
                        .standardOutput()
                        .strip();
        return String.valueOf(gate.passOn("porelo/task-1", commit));
    }

    static String pkt(String payload) {
        return String.format(
                        "%04x",
                        payload.getBytes(java.nio.charset.StandardCharsets.UTF_8).length + 4)
                + payload;
    }

    /**
     * A runner whose git reads this test's own global configuration, so a signing key set up here -
     * and nothing of the machine's - is what signs.
     */
    CommandRunner withGitConfig(Path config) {
        return command ->
                runner.run(
                        command.withEnvironment(
                                Map.of(
                                        "GIT_CONFIG_GLOBAL",
                                        config.toString(),
                                        "GIT_CONFIG_NOSYSTEM",
                                        "1",
                                        "GIT_TERMINAL_PROMPT",
                                        "0")));
    }

    Path upstreamWithMain() throws IOException {
        final Path upstream = root.resolve("upstream.git");
        git(root, "init", "--bare", "--initial-branch=main", upstream.toString());
        final Path seed = root.resolve("seed");
        git(root, "init", "--initial-branch=main", seed.toString());
        Files.writeString(seed.resolve("project.yml"), "project: {}\n");
        git(seed, "add", "project.yml");
        git(seed, "commit", "-m", "the project");
        git(seed, "push", upstream.toString(), "HEAD:refs/heads/main");
        return upstream;
    }

    void pendingEnrolment(GitGate gate) throws IOException {
        git(root, "clone", "--quiet", mirror.toString(), work.toString());
        git(work, "fetch", "--quiet", root.resolve("upstream.git").toString(), "main");
        git(work, "checkout", "--quiet", "-B", "enrol", "FETCH_HEAD");
        makeCommit("allowed_signers", "porelo@second ssh-ed25519 AAAA\n");
        git(
                work,
                "push",
                "--quiet",
                mirror.toString(),
                "HEAD:" + GitGate.INCOMING + "enroll-second");
        assertThat(gate.pending()).containsExactly("enroll-second");
    }

    /** Makes a commit of an empty tree in the mirror and returns its id. */
    String commitInMirror(final String message) {
        final String tree = object("tree", "");
        return git(root, "--git-dir", mirror.toString(), "commit-tree", tree, "-m", message)
                .standardOutput()
                .strip();
    }

    /**
     * The mirror's waiting refs - each task's and each rescue - by the name a person reviews them
     * under, with the commit each points at.
     */
    Map<String, String> incomingRefs() {
        final Map<String, String> refs = new java.util.TreeMap<>();
        for (final String line :
                git(
                                root,
                                "--git-dir",
                                mirror.toString(),
                                "for-each-ref",
                                "--format=%(refname) %(objectname)",
                                GitGate.INCOMING,
                                GitGate.RESCUES)
                        .standardOutput()
                        .lines()
                        .toList()) {
            final String[] fields = line.split(" ");
            refs.put(java.util.Objects.requireNonNull(GitGate.nameOf(fields[0])), fields[1]);
        }
        return refs;
    }

    void pushAs(String name) throws IOException {
        final TaskToken token = TaskToken.mint();
        try (GitHttpServer server = serve(token)) {
            git(root, "init", "--initial-branch=main", work.toString());
            git(work, "config", "http.extraHeader", "Authorization: " + token.basicAuthorization());
            makeCommit(name + ".txt", "written by the agent");
            git(work, "push", url(server), "HEAD:" + GitGate.INCOMING + name);
        }
    }

    String url(GitHttpServer server) {
        return "http://"
                + InetAddress.getLoopbackAddress().getHostAddress()
                + ":"
                + server.port()
                + "/mirror.git";
    }

    /**
     * Puts work in the mirror the direct way. What these tests are about is the checkout, so the
     * push path - which has tests of its own above - is not part of them.
     */
    void pushWork(String name, String file) throws Exception {
        git(root, "init", "--initial-branch=main", work.toString());
        makeCommit(file, "written by the agent");
        git(work, "push", mirror.toString(), "HEAD:" + GitGate.refOf(name));
    }

    static byte[] uncheckedBounded(byte[] body, long limit) {
        try {
            return RequestBodySpool.bounded(new java.io.ByteArrayInputStream(body), limit);
        } catch (java.io.IOException ex) {
            throw new IllegalStateException(ex);
        }
    }

    /** A bare mirror whose stale main and whose default, trunk, hold different files. */
    Path mirrorWithTrunkAndAStaleMain() throws IOException {
        final Path upstream = upstreamWithMain();
        final Path seed = root.resolve("seed");
        git(seed, "checkout", "-q", "-b", "trunk");
        Files.writeString(seed.resolve("current.txt"), "on trunk\n");
        git(seed, "add", "current.txt");
        git(seed, "commit", "-m", "trunk moved on");
        git(seed, "push", upstream.toString(), "HEAD:refs/heads/trunk");
        git(upstream, "symbolic-ref", "HEAD", "refs/heads/trunk");
        git(root, "clone", "--quiet", "--bare", upstream.toString(), mirror.toString());
        return mirror;
    }

    static List<String> tree(Path root) throws IOException {
        try (var each = Files.walk(root)) {
            return each.map(path -> root.relativize(path).toString()).sorted().toList();
        }
    }
}
