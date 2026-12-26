package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.account.DefaultProject;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.SubtreeSources;
import org.fuin.porelo.contracts.http.ContractException;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.fuin.porelo.testing.DaemonClient;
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
        void with(DaemonClient client) throws Exception;
    }

    private void serving(final Calls calls) throws Exception {
        try (DaemonSocket server = PoreloDaemon.serving(context, dir.resolve("porelod.sock"))) {
            Thread.ofVirtual().start(server);
            try (DaemonClient client = new DaemonClient(server.socket())) {
                calls.with(client);
            }
        }
    }

    private static Map<String, Object> call(
            final DaemonClient client, final String method, final Map<String, Object> fields)
            throws Exception {
        return client.call(method, fields);
    }

    private static void refused(
            final DaemonClient client,
            final String method,
            final Map<String, Object> fields,
            final String error,
            final String... names) {
        final ContractException refused =
                catchThrowableOfType(ContractException.class, () -> call(client, method, fields));
        assertThat(refused).as(method + " " + fields).isNotNull();
        assertThat(refused.error()).as(method + " " + fields).isEqualTo(error);
        assertThat(refused.parameters()).containsOnlyKeys(names);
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

    // Harm: the addresses confirmed for one repository are used for another.
    @Test
    void addToDefaultTakesOverACheckoutsSourcesAndRefusesAnotherRepositorys() throws Exception {
        final String upstream = "https://forge.example/you/app.git";
        git(app, "remote", "add", "origin", "git@forge.example:you/app.git");
        // What a commit or a remote names for 'two' is a suggestion, also in the record's own form.
        git(app, "remote", "add", "two", two.toString());
        final Path record = context.paths().projects().subtreeSources();
        serving(
                client -> {
                    call(client, "KeepSubtreeSource", keeping(two));
                    Files.copy(record, app.resolve(record.getFileName()));
                    call(
                            client,
                            "ForgetSubtreeSource",
                            Map.of("checkout", app.toString(), "directory", "two"));
                    call(client, "KeepSubtreeSource", keeping(one));
                    refused(
                            client,
                            "AddToDefault",
                            Map.of("upstream", upstream, "checkout", dir.toString()),
                            "NoSuchCheckout",
                            "checkout");
                    final Map<String, Object> another =
                            Map.of(
                                    "upstream",
                                    "https://forge.example/you/other.git",
                                    "checkout",
                                    app.toString());
                    final ContractException notThat =
                            catchThrowableOfType(
                                    ContractException.class,
                                    () -> call(client, "AddToDefault", another));
                    assertThat(notThat).isNotNull();
                    assertThat(notThat.error()).isEqualTo("NotThatCheckout");
                    assertThat(notThat.parameters())
                            .isEqualTo(
                                    Map.of(
                                            "checkout",
                                            app.toString(),
                                            "origin",
                                            "git@forge.example:you/app.git"));
                    assertThat(
                                    (List<?>)
                                            call(client, "DefaultRepositories", Map.of())
                                                    .get("repositories"))
                            .as("nothing is added by a refused call")
                            .isEmpty();

                    call(
                            client,
                            "AddToDefault",
                            Map.of(
                                    "upstream",
                                    upstream,
                                    "checkout",
                                    app.resolve("one").toString()));
                });

        final DefaultProject.Entry entry = new DefaultProject(context).withUpstream(upstream);
        assertThat(entry).isNotNull();
        assertThat(new SubtreeSources(context).all(SubtreeSources.place(context, entry)))
                .extracting(SubtreeSources.Kept::directory, SubtreeSources.Kept::address)
                .as("what the account keeps, and nothing the checkout names")
                .containsExactly(org.assertj.core.api.Assertions.tuple("one", one.toString()));

        serving(
                client ->
                        assertThat(call(client, "RemoveFromDefault", Map.of("name", entry.name())))
                                .containsEntry("removed", true));
        assertThat(new SubtreeSources(context).all(SubtreeSources.place(context, entry)))
                .as("gone with the entry")
                .isEmpty();
        assertThat(new SubtreeSources(context).kept(app, "one")).isNotNull();
    }

    // Harm: the repository is added without its addresses, and nobody is told.
    @Test
    void addToDefaultAddsNothingWhileTheRecordOfKeptAddressesDoesNotRead() throws Exception {
        final Path record = context.paths().projects().subtreeSources();
        Files.createDirectories(record.getParent());
        Files.writeString(record, "broken");
        serving(
                client -> {
                    refused(
                            client,
                            "AddToDefault",
                            Map.of("upstream", app.toString(), "checkout", app.toString()),
                            "Failed",
                            "message");
                    assertThat(
                                    (List<?>)
                                            call(client, "DefaultRepositories", Map.of())
                                                    .get("repositories"))
                            .isEmpty();
                });
    }

    @Test
    void aCheckoutThatIsTheUpstreamItselfKeepsItsSources() throws Exception {
        serving(
                client -> {
                    call(client, "KeepSubtreeSource", keeping(one));
                    call(
                            client,
                            "AddToDefault",
                            Map.of("upstream", app.toString(), "checkout", app.toString()));
                });
        assertThat(new SubtreeSources(context).all(app))
                .extracting(SubtreeSources.Kept::directory)
                .containsExactly("one");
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
                            "PullSubtrees",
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
                            "InvalidParameter",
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
                            "InvalidParameter",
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
