package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Collectors;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.contracts.http.ContractException;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.fuin.porelo.testing.DaemonClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The folders and the checkouts of this machine, asked over the socket with real folders and real
 * git. The harm guarded: a credential of an origin that reaches the window, a program started by a
 * folder somebody looks at, work started in another checkout than the one chosen, and a contract
 * the window reads.
 */
class MachineFoldersTest {

    @TempDir Path dir;

    private final List<Command> ran = new CopyOnWriteArrayList<>();

    private final Map<String, String> environment =
            new HashMap<>(Map.of("GIT_CONFIG_GLOBAL", "/dev/null", "GIT_CONFIG_NOSYSTEM", "1"));

    private final CommandRunner runner =
            command -> {
                ran.add(command);
                return new ProcessCommandRunner().run(command.withEnvironment(environment));
            };

    private Path home;

    private DaemonSocket server;

    private DaemonClient client;

    @BeforeEach
    void aHomeAndADaemon() throws IOException {
        home = Files.createDirectory(dir.resolve("home"));
        final PoreloContext context =
                new PoreloContext(
                                runner,
                                new PoreloPaths(
                                        new XdgPaths(
                                                dir.resolve("config"),
                                                dir.resolve("data"),
                                                dir.resolve("state"),
                                                dir.resolve("run"),
                                                home),
                                        dir.resolve("bin")),
                                arguments -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
        server = PoreloDaemon.serving(context, dir.resolve("porelod.sock"));
        Thread.ofVirtual().start(server);
        client = new DaemonClient(server.socket());
        ran.clear();
    }

    @AfterEach
    void end() throws Exception {
        client.close();
        server.close();
    }

    @Test
    void theHomeIsListedWithEachKindOfFolderAndNoProgramStarted() throws IOException {
        Files.createDirectories(home.resolve("b-checkout/.git"));
        Files.writeString(Files.createDirectory(home.resolve("C-worktree")).resolve(".git"), "x");
        Files.createDirectory(home.resolve("a-folder"));
        Files.createSymbolicLink(home.resolve("d-link"), home.resolve("b-checkout"));
        Files.createSymbolicLink(home.resolve("e-nowhere"), home.resolve("none"));
        Files.createDirectory(home.resolve(".hidden"));
        Files.createFile(home.resolve("file"));

        final Map<String, Object> answer = call("Folder", Map.of());

        assertThat(answer)
                .containsEntry("path", home.toString())
                .containsEntry("parent", dir.toString())
                .containsEntry("home", home.toString())
                .containsEntry("checkout", false)
                .doesNotContainKey("next");
        assertThat(answer.get("entries"))
                .isEqualTo(
                        List.of(
                                entry("a-folder", false, false, true),
                                entry("b-checkout", true, false, true),
                                entry("C-worktree", true, false, true),
                                entry("d-link", true, true, true)));
        assertThat(names(call("Folder", Map.of("hidden", true)))).contains(".hidden");
        assertThat(ran).as("programs started for a list").isEmpty();
    }

    @Test
    void aFolderSaysWhetherItIsACheckoutAndKeepsTheLinkItWasNamedBy() throws IOException {
        Files.createDirectories(home.resolve("app/.git"));
        final Path link = Files.createSymbolicLink(home.resolve("link"), home.resolve("app"));

        assertThat(call("Folder", Map.of("path", home + "/app/../link/.")))
                .containsEntry("path", link.toString())
                .containsEntry("parent", home.toString())
                .containsEntry("checkout", true);
        assertThat(call("Folder", Map.of("path", "/")))
                .containsEntry("path", "/")
                .doesNotContainKey("parent");
    }

    @Test
    void aNameThatIsNoTextIsListedAsOneThatCannotBeOpened() throws IOException {
        final CommandResult made =
                runner.run(
                        Command.of(
                                        "sh",
                                        "-c",
                                        "mkdir \"$(printf 'x\\377')\" \"$(printf 'y\\303\\274')\"")
                                .in(home));
        assertThat(made.successful()).as(made.standardError()).isTrue();

        final Map<String, Object> answer = call("Folder", Map.of());

        assertThat(names(answer)).last().isEqualTo("y\u00fc");
        assertThat(
                        ((List<?>) answer.get("entries"))
                                .stream()
                                        .map(each -> (Object) ((Map<?, ?>) each).get("readable"))
                                        .toList())
                .isEqualTo(List.of(false, true));
    }

    @Test
    void everyFolderComesOnceOverTheAnswers() throws IOException {
        final List<String> all = new ArrayList<>();
        for (int i = 0; i < 2001; i++) {
            final String name = "f%04d".formatted(i);
            all.add(name);
            Files.createDirectory(home.resolve(name));
        }

        final List<String> found = new ArrayList<>();
        Object from = 0;
        int answers = 0;
        while (from != null) {
            final Map<String, Object> answer = call("Folder", Map.of("from", from));
            found.addAll(names(answer));
            from = answer.get("next");
            answers++;
        }

        assertThat(found).isEqualTo(all);
        assertThat(answers).as("answers of at most 1000").isEqualTo(3);
        assertThat(call("Folder", Map.of("from", 5000)))
                .as("past the end")
                .containsEntry("entries", List.of())
                .doesNotContainKey("next");
    }

    @Test
    void aWindowThatLeavesDuringAListKeepsNoThread() throws Exception {
        for (int i = 0; i < 2000; i++) {
            Files.createDirectory(home.resolve("f" + i));
        }
        call("Folder", Map.of());
        final Set<Thread> before = serving();

        for (int i = 0; i < 20; i++) {
            try (SocketChannel leaving =
                    SocketChannel.open(UnixDomainSocketAddress.of(server.socket()))) {
                leaving.write(
                        ByteBuffer.wrap(
                                ("POST /"
                                                + DaemonClient.path("Folder")
                                                + " HTTP/1.1\r\nHost: localhost\r\n"
                                                + "Content-Type: application/json\r\n"
                                                + "Accept: application/json\r\n"
                                                + "Content-Length: 2\r\n\r\n{}")
                                        .getBytes(StandardCharsets.UTF_8)));
            }
        }

        // Connections are accepted in turn: once a later one is answered, each of those has its
        // thread.
        try (DaemonClient later = new DaemonClient(server.socket())) {
            assertThat(names(later.call("Folder", Map.of()))).hasSize(1000);
        }
        final Set<Thread> left = serving();
        left.removeAll(before);
        final long end = System.nanoTime() + Duration.ofSeconds(20).toNanos();
        for (final Thread thread : left) {
            thread.join(Duration.ofNanos(Math.max(1, end - System.nanoTime())));
        }
        assertThat(left).as("threads that still serve a connection").noneMatch(Thread::isAlive);
    }

    private static Set<Thread> serving() {
        return Thread.getAllStackTraces().keySet().stream()
                .filter(thread -> thread.getName().startsWith("porelo-http-connection"))
                .collect(Collectors.toCollection(HashSet::new));
    }

    @Test
    void whatCannotBeReadIsRefusedWithItsReason() throws IOException {
        final Path file = Files.createFile(home.resolve("file"));
        final Path shut = Files.createDirectory(home.resolve("shut"));
        Files.createDirectory(shut.resolve(".git"));
        Files.setPosixFilePermissions(shut, PosixFilePermissions.fromString("---------"));
        try {
            assertThat(call("Folder", Map.of()).get("entries"))
                    .as("a folder the account cannot open is listed as one")
                    .isEqualTo(List.of(entry("shut", false, false, false)));
            for (final String method : List.of("Folder", "Checkout")) {
                refused(method, home.resolve("none"), "NOT_THERE");
                refused(method, file, "NO_FOLDER");
                refused(method, file.resolve("below"), "NOT_THERE");
                refused(method, shut, "NO_ACCESS");
                refused(method, shut.resolve("inside"), "NO_ACCESS");
            }
        } finally {
            Files.setPosixFilePermissions(shut, PosixFilePermissions.fromString("rwx------"));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "home", "~", "/a\0b"})
    void aPathThatIsNotAbsoluteIsAWrongParameter(final String path) {
        for (final String method : List.of("Folder", "Checkout")) {
            invalid(method, Map.of("path", path), "path");
        }
    }

    @Test
    void aListCannotBeginBeforeItsStart() {
        invalid("Folder", Map.of("from", -1), "from");
    }

    @Test
    void aCheckoutSaysItsBranchAndItsOriginWithoutTheCredential() throws IOException {
        final Path app = repository("app", "feature-x");
        git(app, "remote", "add", "origin", "https://me:planted-secret@example.invalid/me/app.git");
        ran.clear();

        assertThat(call("Checkout", Map.of("path", app.toString())))
                .isEqualTo(
                        Map.of(
                                "path", app.toString(),
                                "branch", "feature-x",
                                "origin", "https://example.invalid/me/app.git",
                                "central", "https://example.invalid/me/app.git"));
        assertThat(ran)
                .as("no remote address is asked")
                .noneMatch(
                        command ->
                                command.arguments().contains("ls-remote")
                                        || command.arguments().contains("fetch"));
    }

    // Harm: a person is shown the checkout's origin and an online task's work goes elsewhere.
    @Test
    void theCentralOfACheckoutIsWhatItsOwnFilesNameAndNoneWhereNoOnlineTaskCouldStart()
            throws IOException {
        final Path app = repository("app", "main");
        assertThat(call("Checkout", Map.of("path", app.toString()))).containsEntry("central", "");
        git(app, "remote", "add", "origin", "https://example.invalid/me/app.git");
        final Path own = app.resolve(".porelo.yml");
        Files.writeString(
                own,
                "project:\n  central: https://me:planted-secret@example.invalid/team/app.git\n");

        assertThat(call("Checkout", Map.of("path", app.toString())))
                .containsEntry("origin", "https://example.invalid/me/app.git")
                .containsEntry("central", "https://example.invalid/team/app.git");

        Files.writeString(own, "project:\n  central: ''\n");
        assertThat(call("Checkout", Map.of("path", app.toString())))
                .as("never origin in its place")
                .containsEntry("central", "");
    }

    @Test
    void aCheckoutsOwnSettingsStartNoProgram() throws IOException {
        final Path app = repository("app", "main");
        final Path trace = dir.resolve("trace");
        final Path planted = dir.resolve("planted");
        Files.writeString(planted, "#!/bin/sh\ntouch '" + trace + "'\n");
        Files.setPosixFilePermissions(planted, PosixFilePermissions.fromString("rwx------"));
        git(app, "remote", "add", "origin", "ssh://example.invalid/app.git");
        for (final String setting :
                List.of("core.fsmonitor", "core.sshCommand", "core.pager", "credential.helper")) {
            git(app, "config", setting, planted.toString());
        }
        Files.createSymbolicLink(app.resolve(".git/hooks/post-index-change"), planted);
        Files.deleteIfExists(trace);

        assertThat(call("Checkout", Map.of("path", app.toString())))
                .containsEntry("origin", "ssh://example.invalid/app.git");
        assertThat(trace).as("the planted program's trace").doesNotExist();

        runner.run(Command.of("git", "-C", app.toString(), "status"));
        assertThat(trace).as("the trace once git does read that setting").exists();
    }

    @Test
    void aWorktreeOnNoBranchWithoutAnOriginSaysNeither() throws IOException {
        final Path app = repository("app", "main");
        git(app, "commit", "-q", "--allow-empty", "-m", "one");
        final Path tree = home.resolve("tree");
        git(app, "worktree", "add", "-q", "--detach", tree.toString());

        assertThat(call("Checkout", Map.of("path", tree.toString())))
                .isEqualTo(
                        Map.of("path", tree.toString(), "branch", "", "origin", "", "central", ""));
    }

    @Test
    void aFolderInsideAnotherCheckoutIsNeverReadAsThatOne() throws IOException {
        final Path outer = repository("outer", "main");
        final Path plain = Files.createDirectory(outer.resolve("plain"));
        final Path broken = Files.createDirectory(outer.resolve("broken"));
        Files.createDirectory(broken.resolve(".git"));

        refused("Checkout", plain, "NO_CHECKOUT");
        refused("Checkout", broken, "NO_CHECKOUT");
    }

    @Test
    void aCheckoutOfAnotherAccountIsRefusedAndNotAnsweredEmpty() throws IOException {
        final Path app = repository("app", "main");
        environment.put("GIT_TEST_ASSUME_DIFFERENT_OWNER", "1");

        refused("Checkout", app, "NO_CHECKOUT");
    }

    private Map<String, Object> call(final String method, final Map<String, Object> fields) {
        return client.answer(method, fields);
    }

    private Map<String, Object> entry(
            final String name, final boolean checkout, final boolean link, final boolean readable) {
        return Map.of(
                "name", name,
                "path", home.resolve(name).toString(),
                "checkout", checkout,
                "link", link,
                "readable", readable);
    }

    private static List<String> names(final Map<String, Object> answer) {
        return ((List<?>) answer.get("entries"))
                .stream().map(each -> (String) ((Map<?, ?>) each).get("name")).toList();
    }

    private void refused(final String method, final Path path, final String reason) {
        assertThatThrownBy(() -> call(method, Map.of("path", path.toString())))
                .as("%s of %s", method, path)
                .isInstanceOfSatisfying(
                        ContractException.class,
                        ex -> {
                            assertThat(ex.error()).isEqualTo("FolderRefused");
                            assertThat(ex.parameters())
                                    .isEqualTo(Map.of("path", path.toString(), "reason", reason));
                        });
    }

    private void invalid(
            final String method, final Map<String, Object> fields, final String parameter) {
        assertThatThrownBy(() -> call(method, fields))
                .isInstanceOfSatisfying(
                        ContractException.class,
                        ex -> {
                            assertThat(ex.error()).isEqualTo("InvalidParameter");
                            assertThat(ex.parameters()).isEqualTo(Map.of("parameter", parameter));
                        });
    }

    private Path repository(final String name, final String branch) throws IOException {
        final Path made = Files.createDirectory(home.resolve(name));
        git(made, "init", "-q", "-b", branch);
        return made;
    }

    private void git(final Path in, final String... arguments) {
        final List<String> all =
                new ArrayList<>(
                        List.of(
                                "git",
                                "-c",
                                "user.name=T",
                                "-c",
                                "user.email=t@example.org",
                                "-C",
                                in.toString()));
        all.addAll(List.of(arguments));
        final CommandResult result = runner.run(Command.of(all));
        assertThat(result.successful()).as("%s: %s", all, result.standardError()).isTrue();
    }
}
