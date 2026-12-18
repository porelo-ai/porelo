package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.OrganizationProjects;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.varlink.VarlinkClient;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.fuin.porelo.wire.varlink.VarlinkServer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The branches of a repository, by its address or by its name in a project, over the wire. */
class RepositoryBranchesMethodsTest {

    private static final String ADDRESS = "git@forge.example:acme/shop.git";

    private static final String COMMIT = "1111111111111111111111111111111111111111";

    private static final String LISTED =
            "ref: refs/heads/main\tHEAD\n"
                    + COMMIT
                    + "\tHEAD\n"
                    + COMMIT
                    + "\trefs/heads/fix/login\n"
                    + COMMIT
                    + "\trefs/heads/main\n";

    private static final String INVALID = "org.varlink.service.InvalidParameter";

    @TempDir Path dir;

    private final FakeCommandRunner runner = new FakeCommandRunner();

    private PoreloContext context;

    @BeforeEach
    void machine() throws Exception {
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_CONFIG_HOME" -> dir.resolve("config").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        context =
                new PoreloContext(runner, new PoreloPaths(xdg, dir.resolve("bin")), args -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
        OrganizationProjects.of(context)
                .write(
                        new OrganizationProjects.Placed(
                                "acme",
                                "c0",
                                "https://forge.example/acme.git",
                                null,
                                List.of(),
                                null,
                                null));
        final Path clone =
                Files.createDirectories(context.paths().projects().organizationClone("acme"));
        Files.writeString(
                clone.resolve("project.yml"),
                "project:\n  name: acme\n  security_class: guarded\n"
                        + "image:\n  from: ubuntu:24.04\n"
                        + "repositories:\n  storefront:\n    upstream: \""
                        + ADDRESS
                        + "\"\n");
    }

    private interface Calls {
        void with(VarlinkClient client) throws Exception;
    }

    private void serving(final Calls calls) throws Exception {
        try (VarlinkServer server = PoreloDaemon.serving(context, dir.resolve("porelod.sock"))) {
            Thread.ofVirtual().start(server);
            try (VarlinkClient client = new VarlinkClient(server.socketPath())) {
                calls.with(client);
            }
        }
    }

    private static Map<String, Object> branches(
            final VarlinkClient client, final Map<String, Object> fields) {
        return client.call(PoreloDaemon.INTERFACE + ".RepositoryBranches", fields);
    }

    private static VarlinkException refused(
            final VarlinkClient client, final Map<String, Object> fields) {
        final VarlinkException refused =
                catchThrowableOfType(VarlinkException.class, () -> branches(client, fields));
        assertThat(refused).as("%s is refused", fields).isNotNull();
        return refused;
    }

    private long listings() {
        return runner.lines().stream().filter(each -> each.contains("ls-remote")).count();
    }

    private static Map<String, Object> row(final String name) {
        return Map.of("name", name, "commit", COMMIT);
    }

    @Test
    void anAddressAndAProjectsRepositoryAnswerTheirBranches() throws Exception {
        runner.answering("ls-remote", LISTED);
        serving(
                client -> {
                    for (final Map<String, Object> fields :
                            List.<Map<String, Object>>of(
                                    Map.of("address", ADDRESS),
                                    Map.of("project", "acme", "repository", "storefront"))) {
                        final Map<String, Object> reply = branches(client, fields);

                        assertThat(reply.get("branches"))
                                .as("the branches of %s", fields)
                                .isEqualTo(List.of(row("fix/login"), row("main")));
                        assertThat(reply).containsEntry("defaultBranch", "main");
                    }
                });
        assertThat(runner.lines())
                .filteredOn(each -> each.contains("ls-remote"))
                .as("both name the same address")
                .hasSize(2)
                .allSatisfy(each -> assertThat(each).contains("--end-of-options " + ADDRESS));
    }

    // Harm: each letter typed asks the forge, or a reading shows another repository's branches.
    @Test
    void aReadingIsSearchedWithoutAskingAgainAndOnlyForItsOwnAddress() throws Exception {
        runner.answering("ls-remote", LISTED);
        serving(
                client -> {
                    final Object reading =
                            branches(client, Map.of("address", ADDRESS)).get("reading");

                    final Map<String, Object> found =
                            branches(
                                    client,
                                    Map.of(
                                            "address", ADDRESS,
                                            "search", "LOGIN",
                                            "reading", reading));

                    assertThat(found.get("branches"))
                            .as("what it found")
                            .isEqualTo(List.of(row("fix/login")));
                    assertThat(listings()).as("times the forge was asked").isEqualTo(1);
                    final VarlinkException other =
                            refused(
                                    client,
                                    Map.of(
                                            "address",
                                            "git@forge.example:acme/other.git",
                                            "reading",
                                            reading));
                    assertThat(other.getErrorName())
                            .as("the reading for another address")
                            .isEqualTo(PoreloDaemon.INTERFACE + ".ForgeReadingGone");
                });
    }

    @Test
    void anEmptyRepositoryAnswersNoBranchesAndNoDefault() throws Exception {
        runner.answering("ls-remote", "");
        serving(
                client ->
                        assertThat(branches(client, Map.of("address", ADDRESS)))
                                .as("the reply")
                                .containsEntry("branches", List.of())
                                .doesNotContainKey("defaultBranch"));
    }

    // Harm: a call about two things is answered about one, or an option or a token reaches git.
    @Test
    void aCallThatNamesNotExactlyOneRepositoryIsRefusedByItsField() throws Exception {
        serving(
                client -> {
                    for (final Map.Entry<Map<String, Object>, String> each :
                            Map.<Map<String, Object>, String>of(
                                            Map.of(), "address",
                                            Map.of("address", ADDRESS, "project", "acme"),
                                                    "address",
                                            Map.of("address", ADDRESS, "repository", "storefront"),
                                                    "repository",
                                            Map.of("project", "acme"), "repository",
                                            Map.of("project", "acme", "repository", "nothere"),
                                                    "repository",
                                            Map.of("address", "--upload-pack=echo marker"),
                                                    "address",
                                            Map.of("address", "https://marker@forge.example/a/b"),
                                                    "address",
                                            Map.of("address", dir.toString()), "address")
                                    .entrySet()) {
                        final VarlinkException refused = refused(client, each.getKey());
                        assertThat(refused.getErrorName())
                                .as("the error for %s", each.getKey())
                                .isEqualTo(INVALID);
                        assertThat(refused.getParameters())
                                .as("the field of %s", each.getKey())
                                .isEqualTo(Map.of("parameter", each.getValue()));
                    }
                });
        assertThat(listings()).as("times git was asked").isZero();
    }

    // Harm: a person cannot confirm a host's key because the refusal does not carry it.
    @Test
    void aHostNeverMetIsAnsweredWithTheKeysItOffers() throws Exception {
        runner.failing(
                "ls-remote",
                128,
                "No ED25519 host key is known for forge.example and you have requested strict"
                        + " checking.\nHost key verification failed.");
        serving(
                client -> {
                    final VarlinkException refused = refused(client, Map.of("address", ADDRESS));

                    assertThat(refused.getErrorName())
                            .as("the error")
                            .isEqualTo(PoreloDaemon.INTERFACE + ".UnknownHostKey");
                    assertThat(refused.getParameters())
                            .as("its fields")
                            .containsEntry("host", "forge.example")
                            .containsKeys("hostKeys", "detail");
                });
        assertThat(runner.lines())
                .as("the host is asked for its keys")
                .anyMatch(each -> each.startsWith("ssh-keyscan"));
    }

    // Harm: a changed key is offered for confirmation like a new one.
    @Test
    void whatCannotBeReadIsAnsweredWithItsCause() throws Exception {
        for (final Map.Entry<String, String> each :
                Map.of(
                                "WARNING: REMOTE HOST IDENTIFICATION HAS CHANGED!\n"
                                        + "Host key verification failed.",
                                "UNKNOWN_HOST_KEY",
                                "ERROR: Repository not found.",
                                "NOT_FOUND",
                                "git@forge.example: Permission denied (publickey).",
                                "KEY_REFUSED",
                                "something else",
                                "UNREADABLE")
                        .entrySet()) {
            runner.failing("ls-remote", 128, each.getKey());
            unreadable(each.getValue());
        }
        runner.answering("ls-remote", COMMIT + "\trefs/heads/a\u001b[2Jb\n");
        unreadable("UNREADABLE");
        runner.timingOut("ls-remote");
        unreadable("UNREACHABLE");
    }

    private void unreadable(final String cause) throws Exception {
        serving(
                client -> {
                    final VarlinkException refused = refused(client, Map.of("address", ADDRESS));
                    assertThat(refused.getErrorName())
                            .as("the error for %s", cause)
                            .isEqualTo(PoreloDaemon.INTERFACE + ".UpstreamUnreadable");
                    assertThat(refused.getParameters())
                            .as("its fields")
                            .containsOnlyKeys("cause", "detail", "fix")
                            .containsEntry("cause", cause);
                });
    }

    // Harm: as many gits run as windows ask.
    @Test
    void onlySoManyListingsRunAtOnceAndTheRestWaitForAPlace() throws Exception {
        final int callers = SourceListMethods.MOST_LISTINGS + 3;
        final AtomicInteger running = new AtomicInteger();
        final AtomicInteger most = new AtomicInteger();
        final CountDownLatch full = new CountDownLatch(SourceListMethods.MOST_LISTINGS);
        final CommandRunner slow =
                command -> {
                    if (command.arguments().contains("ls-remote")) {
                        most.accumulateAndGet(running.incrementAndGet(), Math::max);
                        full.countDown();
                        try {
                            full.await(10, TimeUnit.SECONDS);
                            // Long enough for one that does not wait to be seen beside these.
                            Thread.sleep(200);
                        } catch (final InterruptedException ex) {
                            throw new IllegalStateException(ex);
                        } finally {
                            running.decrementAndGet();
                        }
                    }
                    return new CommandResult(command, 0, "", "");
                };
        context =
                new PoreloContext(slow, context.paths(), args -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
        try (VarlinkServer server = PoreloDaemon.serving(context, dir.resolve("porelod.sock"));
                ExecutorService windows = Executors.newVirtualThreadPerTaskExecutor()) {
            Thread.ofVirtual().start(server);
            final List<Future<Map<String, Object>>> asked = new ArrayList<>();
            for (int i = 0; i < callers; i++) {
                final String address = "git@forge.example:acme/r" + i + ".git";
                asked.add(
                        windows.submit(
                                () -> {
                                    try (VarlinkClient client =
                                            new VarlinkClient(server.socketPath())) {
                                        return branches(client, Map.of("address", address));
                                    }
                                }));
            }
            for (final Future<Map<String, Object>> each : asked) {
                assertThat(each.get(20, TimeUnit.SECONDS))
                        .as("every answer")
                        .containsKey("reading");
            }
        }
        assertThat(most.get()).as("gits at once").isEqualTo(SourceListMethods.MOST_LISTINGS);
    }
}
