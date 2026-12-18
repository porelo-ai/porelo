package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.fuin.porelo.wire.varlink.VarlinkClient;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.fuin.porelo.wire.varlink.VarlinkServer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** What the four methods about subtrees answer on the wire, each error by its name and fields. */
class SubtreeMethodsTest {

    private static final Map<String, String> ALONE =
            Map.of("GIT_CONFIG_GLOBAL", "/dev/null", "GIT_CONFIG_NOSYSTEM", "1");

    @TempDir Path dir;

    private PoreloContext context;

    private Path one;

    private Path two;

    private Path app;

    @BeforeEach
    void aCheckout() throws IOException {
        context =
                new PoreloContext(
                        command -> new ProcessCommandRunner().run(command.withEnvironment(ALONE)),
                        new PoreloPaths(
                                new XdgPaths(
                                        dir.resolve("config"),
                                        dir.resolve("data"),
                                        dir.resolve("state"),
                                        dir.resolve("run"),
                                        dir),
                                dir.resolve("bin")),
                        arguments -> 0);
        one = repository("one");
        two = repository("two");
        app = repository("app").toRealPath();
        for (final Path source : List.of(one, two)) {
            git(
                    app,
                    "subtree",
                    "add",
                    "-q",
                    "--squash",
                    "--prefix=" + source.getFileName(),
                    source.toString(),
                    "main");
        }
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

    private static Map<String, Object> call(
            final VarlinkClient client, final String method, final Map<String, Object> fields) {
        return client.call(PoreloDaemon.INTERFACE + "." + method, fields);
    }

    private static void refused(
            final VarlinkClient client,
            final String method,
            final Map<String, Object> fields,
            final String error,
            final String... names) {
        final VarlinkException refused =
                catchThrowableOfType(VarlinkException.class, () -> call(client, method, fields));
        assertThat(refused).as(method + " " + fields).isNotNull();
        assertThat(refused.getErrorName())
                .as(method + " " + fields)
                .isEqualTo(error.contains(".") ? error : PoreloDaemon.INTERFACE + "." + error);
        assertThat(refused.getParameters()).containsOnlyKeys(names);
    }

    private Map<String, Object> keeping(final Path source) {
        return Map.of(
                "checkout",
                app.toString(),
                "directory",
                source.getFileName().toString(),
                "address",
                source.toString());
    }

    @Test
    void aSourceIsKeptListedPulledAndForgotten() throws Exception {
        serving(
                client -> {
                    final Map<?, ?> kept =
                            (Map<?, ?>)
                                    call(client, "KeepSubtreeSource", keeping(one)).get("subtree");
                    assertThat(kept.get("addressFrom")).isEqualTo("kept");
                    assertThat(kept.get("branch")).isEqualTo("main");
                    assertThat(kept.get("moved")).isEqualTo(false);

                    final Map<String, Object> listed =
                            call(client, "Subtrees", Map.of("checkout", app.toString()));
                    assertThat(listed)
                            .containsOnlyKeys("subtrees", "submodules", "origin", "branch")
                            .containsEntry("branch", "main");
                    final List<?> subtrees = (List<?>) listed.get("subtrees");
                    assertThat(subtrees).hasSize(2);
                    assertThat(subtrees.contains(kept)).as("as it was answered").isTrue();

                    commit(one, "next\n");
                    assertThat(
                                    call(
                                            client,
                                            "PullSubtrees",
                                            Map.of(
                                                    "checkout",
                                                    app.toString(),
                                                    "directories",
                                                    List.of("one"))))
                            .as("without more, the last directory's end alone")
                            .containsEntry("directory", "one")
                            .containsEntry("state", "pulled")
                            .containsKey("commit");
                    assertThat(app.resolve("one/FILE")).hasContent("next\n");

                    final Map<String, Object> one =
                            Map.of("checkout", app.toString(), "directory", "one");
                    assertThat(call(client, "ForgetSubtreeSource", one))
                            .isEqualTo(Map.of("forgotten", true));
                    assertThat(call(client, "ForgetSubtreeSource", one))
                            .isEqualTo(Map.of("forgotten", false));
                });
    }

    @Test
    void withMoreEachChangeOfADirectoryIsAReply() throws Exception {
        serving(
                client -> {
                    call(client, "KeepSubtreeSource", keeping(one));
                    commit(one, "next\n");
                    final List<String> replies = new ArrayList<>();

                    client.callMore(
                            PoreloDaemon.INTERFACE + ".PullSubtrees",
                            Map.of(
                                    "checkout",
                                    app.toString(),
                                    "directories",
                                    List.of("two", "one")),
                            reply ->
                                    replies.add(reply.get("directory") + " " + reply.get("state")));

                    assertThat(replies)
                            .containsExactly(
                                    "two pulling", "two failed", "one pulling", "one pulled");
                });
    }

    @Test
    void eachRefusalIsItsOwnError() throws Exception {
        final String at = app.toString();
        serving(
                client -> {
                    refused(
                            client,
                            "Subtrees",
                            Map.of("checkout", dir.toString()),
                            "NoSuchCheckout",
                            "checkout");
                    refused(
                            client,
                            "Subtrees",
                            Map.of("project", "none", "repository", "none"),
                            "NoSuchProject",
                            "project");
                    refused(
                            client,
                            "Subtrees",
                            Map.of("checkout", at, "project", "p"),
                            TypedMethods.INVALID_PARAMETER,
                            "parameter");
                    refused(
                            client,
                            "PullSubtrees",
                            Map.of("checkout", at, "directories", List.of("three")),
                            "NoSuchSubtree",
                            "checkout",
                            "directory");
                    refused(
                            client,
                            "PullSubtrees",
                            Map.of("checkout", at, "directories", List.of()),
                            TypedMethods.INVALID_PARAMETER,
                            "parameter");
                    refused(
                            client,
                            "KeepSubtreeSource",
                            Map.of("checkout", at, "directory", "one", "address", two.toString()),
                            "NotThatSource",
                            "address",
                            "detail");
                    refused(
                            client,
                            "KeepSubtreeSource",
                            Map.of(
                                    "checkout",
                                    at,
                                    "directory",
                                    "one",
                                    "address",
                                    "ext::sh -c 'echo marker'"),
                            "NotAllowed",
                            "message");
                    Files.writeString(app.resolve("FILE"), "changed\n");
                    refused(
                            client,
                            "PullSubtrees",
                            Map.of("checkout", at, "directories", List.of("one")),
                            "CheckoutNotClean",
                            "checkout",
                            "files");
                });
    }

    private Path repository(final String name) throws IOException {
        final Path made = dir.resolve(name);
        git(dir, "init", "-q", "-b", "main", made.toString());
        git(made, "config", "user.name", name);
        git(made, "config", "user.email", name + "@example.org");
        commit(made, name + "\n");
        return made;
    }

    private static void commit(final Path repository, final String content) throws IOException {
        Files.writeString(repository.resolve("FILE"), content);
        git(repository, "add", "FILE");
        git(repository, "commit", "-q", "-m", "change");
    }

    private static void git(final Path in, final String... arguments) {
        final List<String> all = new ArrayList<>(List.of("git", "-C", in.toString()));
        all.addAll(List.of(arguments));
        new ProcessCommandRunner().runOrFail(Command.of(all).withEnvironment(ALONE));
    }
}
