package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.io.PrintWriter;
import java.io.SequenceInputStream;
import java.io.StringWriter;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

/**
 * Tests for {@link ServiceConnectCommand}, against real Unix sockets in a directory standing in for
 * the host's {@code /run}.
 *
 * <p>The harm guarded: bytes lost or sent to another service than the role named, and a socket a
 * stranger could have placed connected to with the person's own peer credentials, which the gates
 * behind the real sockets take as the person's login.
 */
@Timeout(value = 20, unit = TimeUnit.SECONDS)
class ServiceConnectCommandTest {

    @TempDir Path dir;

    private final StringWriter err = new StringWriter();

    private final ByteArrayOutputStream out = new ByteArrayOutputStream();

    private final Map<String, Path> sockets = new LinkedHashMap<>();

    /** Paths whose owner the fixture reports as another account than root. */
    private final Map<Path, Integer> owners = new HashMap<>();

    @BeforeEach
    void layOutTheHostsSockets() throws IOException {
        Files.createDirectories(dir.resolve("run/porelo-forge"));
        Files.createDirectories(dir.resolve("run/porelo-chat"));
        // As systemd makes them (DirectoryMode=0755), whatever the umask the build runs under.
        for (final String each : List.of("", "run", "run/porelo-forge", "run/porelo-chat")) {
            Files.setPosixFilePermissions(
                    dir.resolve(each), PosixFilePermissions.fromString("rwxr-xr-x"));
        }
        sockets.put("forge-web", dir.resolve("run/porelo-forge/web.sock"));
        sockets.put("forge-git", dir.resolve("run/porelo-forge/git.sock"));
        sockets.put("transport", dir.resolve("run/porelo-chat/client.sock"));
    }

    /**
     * The test account's own files read as root's, as the host's are, keeping their real type and
     * mode; everything above the test's directory reads as a root directory no one else may write.
     */
    private Map<String, Object> attributes(final Path path) throws IOException {
        if (!path.startsWith(dir)) {
            return Map.of("uid", 0, "mode", 040755);
        }
        final Map<String, Object> real =
                new HashMap<>(
                        Files.readAttributes(path, "unix:uid,mode", LinkOption.NOFOLLOW_LINKS));
        real.put("uid", owners.getOrDefault(path, 0));
        return real;
    }

    private int connect(final String role, final String input) {
        return connect(role, new ByteArrayInputStream(input.getBytes(StandardCharsets.UTF_8)), out);
    }

    private int connect(final String role, final InputStream input, final OutputStream output) {
        final ServiceConnectCommand command =
                new ServiceConnectCommand(
                        () -> sockets, none(), this::attributes, () -> 0, input, output);
        final CommandLine line = new CommandLine(command);
        line.setOut(new PrintWriter(new StringWriter()));
        line.setErr(new PrintWriter(err));
        return line.execute(role);
    }

    @Test
    void carriesALineToTheForgesWebAndItsAnswerBack() throws Exception {
        try (Server web = Server.echo(sockets.get("forge-web"))) {

            final int code = connect("forge-web", "GET / HTTP/1.0\r\n\r\n");

            assertThat(code).as("a carried connection ends well; err: %s", err).isZero();
            assertThat(out.toString(StandardCharsets.UTF_8))
                    .as("every byte sent comes back, after the input's end reached the service")
                    .isEqualTo("GET / HTTP/1.0\r\n\r\n");
            assertThat(web.accepted()).as("one connection per invocation").isEqualTo(1);
        }
    }

    @Test
    void reachesTheSocketOfTheRoleNamedAndNoOther() throws Exception {
        try (Server web = Server.answering(sockets.get("forge-web"), "web\n");
                Server git = Server.answering(sockets.get("forge-git"), "git\n");
                Server chat = Server.answering(sockets.get("transport"), "chat\n")) {

            assertThat(connect("forge-git", "")).as("err: %s", err).isZero();
            assertThat(out.toString(StandardCharsets.UTF_8))
                    .as("forge-git is the git socket")
                    .isEqualTo("git\n");
            out.reset();
            assertThat(connect("transport", "")).as("err: %s", err).isZero();
            assertThat(out.toString(StandardCharsets.UTF_8))
                    .as("transport is the transport's socket")
                    .isEqualTo("chat\n");
            assertThat(web.accepted()).as("the web socket was never reached").isZero();
        }
    }

    @Test
    void refusesAnUnknownNameWithItsOwnWords() {
        assertThat(connect("mail", ""))
                .as("a name that is no entry of the host's list is a usage error")
                .isEqualTo(64);
        assertThat(err.toString())
                .as("the refusal names the name and the names there are")
                .contains("'mail'")
                .contains("forge-web")
                .contains("forge-git")
                .contains("transport");
        assertThat(out.size()).as("nothing but a service's bytes on stdout").isZero();
    }

    /** No transport installed. */
    private static ServiceConnectCommand.Transports none() {
        return transports(Map.of());
    }

    /** Transports installed, each with the sockets its describe reports, by role. */
    private static ServiceConnectCommand.Transports transports(
            final Map<String, Map<String, Path>> installed) {
        final Map<String, ServiceConnectCommand.Reported> all = new LinkedHashMap<>();
        installed.forEach((name, roles) -> all.put(name, reported(roles)));
        return () -> all;
    }

    private static ServiceConnectCommand.Reported reported(final Map<String, Path> roles) {
        return new ServiceConnectCommand.Reported(roles, null);
    }

    private int connectWith(
            final ServiceConnectCommand.Transports installed,
            final ServiceConnectCommand.Sockets host,
            final String name) {
        final ServiceConnectCommand command =
                new ServiceConnectCommand(
                        host,
                        installed,
                        this::attributes,
                        () -> 0,
                        new ByteArrayInputStream(new byte[0]),
                        out);
        final CommandLine line = new CommandLine(command);
        line.setErr(new PrintWriter(err));
        return line.execute(name);
    }

    private static Map<String, Path> roles(final Object... pairs) {
        final Map<String, Path> map = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            map.put((String) pairs[i], (Path) pairs[i + 1]);
        }
        return map;
    }

    @Test
    void reachesTheSocketOfARoleExactlyOneInstalledTransportReportsWithNoHostFile()
            throws Exception {
        // Harm: a window's conversation reaches a transport only where the host's own file lists
        // it, so a transport installed after the host was set up cannot be reached.
        final Path reported = dir.resolve("run/porelo-chat/other.sock");
        final Path unrelated = dir.resolve("run/porelo-chat/unrelated.sock");
        try (Server chat = Server.answering(reported, "chat\n");
                Server other = Server.answering(unrelated, "other\n")) {

            final int code =
                    connectWith(
                            transports(
                                    Map.of(
                                            "room", roles("server", reported),
                                            "mail", roles("relay", unrelated))),
                            () -> {
                                throw new java.nio.file.NoSuchFileException("host.json");
                            },
                            "server");

            assertThat(code).as("err: %s", err).isZero();
            assertThat(out.toString(StandardCharsets.UTF_8)).isEqualTo("chat\n");
            assertThat(other.accepted()).isZero();
        }
    }

    @Test
    void takesTheOnlySocketOfATransportNamedWhateverItsRoleIsCalled() throws Exception {
        final Path reported = dir.resolve("run/porelo-chat/main.sock");
        try (Server chat = Server.answering(reported, "only\n")) {

            assertThat(
                            connectWith(
                                    transports(Map.of("room", roles("server", reported))),
                                    () -> Map.of(),
                                    "room"))
                    .as("err: %s", err)
                    .isZero();
            assertThat(out.toString(StandardCharsets.UTF_8)).isEqualTo("only\n");
        }
    }

    @Test
    void aTransportNamedWithSeveralSocketsIsRefusedNamingTheRolesAndNoRoleIsSpecial() {
        assertThat(
                        connectWith(
                                transports(
                                        Map.of(
                                                "room",
                                                roles(
                                                        "server", dir.resolve("a.sock"),
                                                        "client", dir.resolve("b.sock")))),
                                () -> Map.of(),
                                "room"))
                .isEqualTo(69);
        assertThat(err.toString())
                .contains("room")
                .contains("server")
                .contains("client")
                .contains("name one of the roles");
    }

    @Test
    void aTransportThatReportsNoSocketIsRefusedInPlainWords() {
        assertThat(connectWith(transports(Map.of("room", Map.of())), () -> Map.of(), "room"))
                .isEqualTo(69);
        assertThat(err.toString()).contains("room").contains("describe reports no socket");
    }

    @Test
    void aRoleTwoTransportsReportIsRefusedNamingBoth() {
        assertThat(
                        connectWith(
                                transports(
                                        Map.of(
                                                "room", roles("server", dir.resolve("a.sock")),
                                                "mail", roles("server", dir.resolve("b.sock")))),
                                () -> Map.of(),
                                "server"))
                .isEqualTo(69);
        assertThat(err.toString())
                .contains("server")
                .contains("room")
                .contains("mail")
                .contains("more than one");
    }

    @Test
    void anUnreadableHostFileIsSaidWhateverTransportsAreInstalledWhenTheNameIsNoOneOfThem() {
        // Harm: a host list that is not root's or not JSON hides behind "no service" and a person
        // looks for a typo.
        assertThat(
                        connectWith(
                                transports(Map.of("room", roles("server", dir.resolve("a.sock")))),
                                () -> {
                                    throw new IOException("refusing host.json: not owned by root");
                                },
                                "mail"))
                .isEqualTo(69);
        assertThat(err.toString()).contains("not owned by root");
    }

    @Test
    void aTransportSocketInADirectoryThatIsNotRootsIsRefused() throws Exception {
        final Path reported = dir.resolve("run/porelo-chat/other.sock");
        owners.put(dir.resolve("run/porelo-chat"), 1000);
        try (Server chat = Server.answering(reported, "chat\n")) {

            assertThat(
                            connectWith(
                                    transports(Map.of("room", roles("server", reported))),
                                    () -> Map.of(),
                                    "server"))
                    .isEqualTo(69);
            assertThat(err.toString()).contains("not owned by root");
            assertThat(chat.accepted()).isZero();
        }
    }

    @Test
    void aTransportWhoseDescribeIsRefusedIsSaidNamedAndAnotherOnesRoleStillWorks()
            throws Exception {
        final Path reported = dir.resolve("run/porelo-chat/other.sock");
        try (Server chat = Server.answering(reported, "chat\n")) {
            final ServiceConnectCommand.Transports installed =
                    () ->
                            Map.of(
                                    "bad",
                                    new ServiceConnectCommand.Reported(
                                            Map.of(), "its describe is refused"),
                                    "room",
                                    reported(roles("server", reported)));

            assertThat(connectWith(installed, () -> Map.of(), "bad")).isEqualTo(69);
            assertThat(err.toString()).contains("bad").contains("its describe is refused");
            assertThat(connectWith(installed, () -> Map.of(), "server")).isZero();
        }
    }

    @Test
    void aFailureOfTheDescribeIsShownAsOnePrintableLineWithTheProgram() {
        final ServiceConnectCommand.Reported failed =
                ServiceConnectCommand.describe(
                        command -> {
                            throw new IllegalStateException("bad\u001b[2Jword\nnext");
                        },
                        Path.of("/usr/libexec/porelo/adapters/room/adapter"),
                        org.fuin.porelo.wire.LimitFactors.DEFAULT);

        assertThat(failed.sockets()).isEmpty();
        assertThat(failed.failure()).contains("room").doesNotContain("\u001b").doesNotContain("\n");
    }

    @Test
    void aDescribeThatCannotBeRunOrIsRefusedGivesAFailureNotASocket() {
        final Path adapter = Path.of("/usr/libexec/porelo/adapters/room/adapter");

        final ServiceConnectCommand.Reported exited =
                ServiceConnectCommand.describe(
                        command ->
                                new org.fuin.porelo.core.process.CommandResult(
                                        command, 1, "", "no"),
                        adapter,
                        org.fuin.porelo.wire.LimitFactors.DEFAULT);
        final ServiceConnectCommand.Reported relative =
                ServiceConnectCommand.describe(
                        command ->
                                new org.fuin.porelo.core.process.CommandResult(
                                        command,
                                        0,
                                        "{\"adapter\":\"room\",\"services\":[{\"name\":\"transport\","
                                                + "\"contract\":\"Transport\",\"version\":\"1.0\","
                                                + "\"functions\":[\"send\"],"
                                                + "\"credentialKinds\":[\"token\"]}],"
                                                + "\"sockets\":[{\"role\":\"server\","
                                                + "\"path\":\"/run/../x.sock\"}],\"hosts\":[]}",
                                        ""),
                        adapter,
                        org.fuin.porelo.wire.LimitFactors.DEFAULT);

        assertThat(exited.failure()).isNotNull();
        assertThat(relative.sockets()).isEmpty();
        assertThat(relative.failure()).contains("misshapen sockets");
    }

    @Test
    void aSocketlessEntryOfTheHostsFileStopsTheLookupOfATransportOfTheSameName() {
        assertThat(
                        connectWith(
                                transports(Map.of("off", roles("server", dir.resolve("a.sock")))),
                                () -> {
                                    final Map<String, Path> listed = new LinkedHashMap<>();
                                    listed.put("off", null);
                                    return listed;
                                },
                                "off"))
                .isEqualTo(69);
        assertThat(err.toString()).contains("gives no socket");
    }

    @Test
    void readsEveryEntryOfTheHostsFileSocketlessOnesAsNull() throws Exception {
        final Map<String, Path> read =
                ServiceConnectCommand.entries(
                        "{\"services\":[{\"name\":\"on\",\"socket\":\"/run/a.sock\"},"
                                + "{\"name\":\"off\"}]}");

        assertThat(read).containsOnlyKeys("on", "off");
        assertThat(read.get("off")).isNull();
    }

    private static final String ESC = "\u001b[2J";

    @Test
    void aDescribeThatFailedIsNamedWithItsReasonWhenNothingResolvesTheName() {
        final ServiceConnectCommand.Transports installed =
                () ->
                        Map.of(
                                "bad",
                                new ServiceConnectCommand.Reported(
                                        Map.of(), "its describe is refused"),
                                "worse",
                                new ServiceConnectCommand.Reported(Map.of(), "it did not answer"));

        assertThat(connectWith(installed, () -> Map.of(), "server")).isEqualTo(69);
        assertThat(err.toString())
                .contains("bad (its describe is refused)")
                .contains("worse (it did not answer)")
                .contains("could not be asked");
    }

    @Test
    void aRoleOneOtherTransportReportsStillResolvesAndSaysWhichCouldNotBeAsked() throws Exception {
        final Path reported = dir.resolve("run/porelo-chat/other.sock");
        try (Server chat = Server.answering(reported, "chat\n")) {
            final ServiceConnectCommand.Transports installed =
                    () ->
                            Map.of(
                                    "bad",
                                    new ServiceConnectCommand.Reported(
                                            Map.of(), "its describe is refused"),
                                    "room",
                                    reported(roles("server", reported)));

            assertThat(connectWith(installed, () -> Map.of(), "server")).isZero();
            assertThat(err.toString()).contains("bad (its describe is refused)");
            assertThat(out.toString(StandardCharsets.UTF_8)).isEqualTo("chat\n");
        }
    }

    @Test
    void theNameAPersonTypedIsNeverPrintedRaw() {
        final String typed = "mail" + ESC;

        assertThat(connectWith(none(), () -> sockets, typed)).isEqualTo(64);
        assertThat(
                        connectWith(
                                none(),
                                () -> {
                                    throw new IOException("host" + ESC);
                                },
                                typed))
                .isEqualTo(69);
        assertThat(
                        connectWith(
                                transports(Map.of("room", roles("server", dir.resolve("a.sock")))),
                                () -> Map.of(),
                                typed))
                .isEqualTo(64);
        assertThat(err.toString()).doesNotContain("\u001b").contains("mail");
    }

    @Test
    void aFailureOfTheInstalledTransportsListIsShownWithoutControlCharacters() {
        assertThat(
                        connectWith(
                                () -> {
                                    throw new IOException("x" + ESC);
                                },
                                () -> Map.of(),
                                "server"))
                .isEqualTo(69);
        assertThat(err.toString()).contains("x").doesNotContain("\u001b");
    }

    @Test
    void severalRolesAreShownWithoutControlCharacters() {
        assertThat(
                        connectWith(
                                transports(
                                        Map.of(
                                                "room",
                                                roles(
                                                        "a" + ESC,
                                                        dir.resolve("a.sock"),
                                                        "b",
                                                        dir.resolve("b.sock")))),
                                () -> Map.of(),
                                "room"))
                .isEqualTo(69);
        assertThat(err.toString()).contains("b").doesNotContain("\u001b");
    }

    @Test
    void eachInstalledTransportIsDescribedOnce() throws Exception {
        final Path directory = dir.resolve("adapters");
        for (final String name : List.of("room", "mail")) {
            final Path executable = directory.resolve(name + "/adapter");
            Files.createDirectories(executable.getParent());
            Files.writeString(
                    executable,
                    "#!/bin/sh\ncat <<'EOF'\n"
                            + "{\"adapter\":\""
                            + name
                            + "\",\"services\":[{\"name\":\"transport\","
                            + "\"contract\":\"Transport\",\"version\":\"1.0\","
                            + "\"functions\":[\"send\"],\"credentialKinds\":[\"token\"]}],"
                            + "\"sockets\":[{\"role\":\"server\",\"path\":\"/run/"
                            + name
                            + "/s.sock\"}],\"hosts\":[]}\nEOF\n");
            Files.setPosixFilePermissions(executable, PosixFilePermissions.fromString("rwxr-xr-x"));
        }
        final AtomicInteger described = new AtomicInteger();
        final org.fuin.porelo.core.process.ProcessCommandRunner real =
                new org.fuin.porelo.core.process.ProcessCommandRunner();

        final Map<String, ServiceConnectCommand.Reported> all =
                ServiceConnectCommand.installed(
                        new org.fuin.porelo.app.mailbox.TransportDirectory(List.of(directory)),
                        command -> {
                            final List<String> arguments = command.arguments();
                            // The fence asks the machine's pasta for its options first, which
                            // differ by version: answered here as a pasta that has them, since
                            // this test is about how often a transport is asked.
                            if (arguments.getLast().equals("--help")) {
                                return new org.fuin.porelo.core.process.CommandResult(
                                        command,
                                        0,
                                        "Usage: pasta [OPTION]...\n  --map-host-loopback ADDR\n",
                                        "");
                            }
                            if (command.toString().contains("describe")) {
                                described.incrementAndGet();
                            }
                            // The transport's own command, without the fence around it.
                            return real.run(
                                    org.fuin.porelo.core.process.Command.of(
                                            arguments.subList(
                                                    arguments.lastIndexOf("--") + 1,
                                                    arguments.size())));
                        },
                        () -> org.fuin.porelo.wire.LimitFactors.DEFAULT);

        assertThat(all).containsOnlyKeys("room", "mail");
        assertThat(all.get("room").failure()).isNull();
        assertThat(described.get()).as("one describe for each of the two transports").isEqualTo(2);
    }

    @Test
    void anEntryOfTheHostsFileKeepsItsNameAgainstATransportOfTheSame() throws Exception {
        try (Server own = Server.answering(sockets.get("transport"), "host\n")) {

            assertThat(
                            connectWith(
                                    transports(
                                            Map.of(
                                                    "transport",
                                                    roles("server", dir.resolve("never.sock")))),
                                    () -> sockets,
                                    "transport"))
                    .as("err: %s", err)
                    .isZero();
            assertThat(out.toString(StandardCharsets.UTF_8)).isEqualTo("host\n");
        }
    }

    @Test
    void namesTheInstalledTransportsBesideTheHostsEntriesWhenANameIsUnknown() {
        assertThat(connectWith(transports(Map.of("room", Map.of())), () -> sockets, "mail"))
                .isEqualTo(64);
        assertThat(err.toString()).contains("forge-web").contains("room");
    }

    @Test
    void saysTheHostServesNoneWhenItHasNoServiceList() {
        final CommandLine cli =
                new CommandLine(
                        new ServiceConnectCommand(
                                () -> {
                                    throw new java.nio.file.NoSuchFileException("host.json");
                                },
                                none(),
                                this::attributes,
                                () -> 0,
                                new ByteArrayInputStream(new byte[0]),
                                out));
        cli.setErr(new PrintWriter(err));

        assertThat(cli.execute("forge-web")).isEqualTo(69);
        assertThat(err.toString()).contains("this host serves none");
    }

    @Test
    void readsTheSocketsOfTheEntriesTheHostsFileNames() throws Exception {
        final String file =
                """
                {"v":1,"services":[
                  {"name":"forge-web","port":3000,"opens":"browser","socket":"/run/forge/web.sock"},
                  {"name":"transport","port":8448,"opens":"messaging",
                   "socket":"/run/chat/client.sock","settings":{"anything":"unread"}},
                  {"name":"off","port":9000,"opens":"git"}]}
                """;

        assertThat(ServiceConnectCommand.sockets(file))
                .containsExactly(
                        Map.entry("forge-web", Path.of("/run/forge/web.sock")),
                        Map.entry("transport", Path.of("/run/chat/client.sock")));
        assertThat(ServiceConnectCommand.sockets("{}")).isEmpty();
    }

    @Test
    void refusesAHostsFileThatIsNoServiceListRatherThanGuessing() {
        for (final String bad :
                List.of(
                        "not json",
                        "[]",
                        "{\"services\":{}}",
                        "{\"services\":[1]}",
                        "{\"services\":[{\"socket\":\"/x\"}]}",
                        "{\"services\":[{\"name\":\"Bad\",\"socket\":\"/x\"}]}",
                        "{\"services\":[{\"name\":\"a\",\"socket\":\"x/y\"}]}",
                        "{\"services\":[{\"name\":\"a\",\"socket\":\"/x/../y\"}]}",
                        "{\"services\":[{\"name\":\"a\",\"socket\":5}]}",
                        "{\"services\":[{\"name\":\"a\",\"socket\":\"/x\"},"
                                + "{\"name\":\"a\",\"socket\":\"/y\"}]}")) {
            assertThatThrownBy(() -> ServiceConnectCommand.sockets(bad))
                    .as(bad)
                    .isInstanceOf(java.io.IOException.class);
        }
    }

    @Test
    void saysTheHostServesNoneWhenTheSocketIsMissing() {
        assertThat(connect("transport", "hello\n"))
                .as("a role this host does not serve is unavailable")
                .isEqualTo(69);
        assertThat(err.toString())
                .as("names the role and that no socket is there")
                .contains("transport")
                .contains("no socket");
        assertThat(out.size()).as("nothing on stdout").isZero();
    }

    @Test
    void saysTheSocketRefusesWhenNobodyAcceptsOnIt() throws Exception {
        final Path web = sockets.get("forge-web");
        try (ServerSocketChannel gone = ServerSocketChannel.open(StandardProtocolFamily.UNIX)) {
            gone.bind(UnixDomainSocketAddress.of(web));
        }
        assertThat(web).as("a closed listener leaves its file").exists();

        assertThat(connect("forge-web", "hello\n"))
                .as("a socket that refuses is unavailable")
                .isEqualTo(69);
        assertThat(err.toString())
                .as("names the role and that its socket refuses")
                .contains("forge-web")
                .contains("refuses");
        assertThat(out.size()).as("nothing on stdout").isZero();
    }

    @Test
    void refusesASocketInADirectoryOthersCanWrite() throws Exception {
        final Path directory = dir.resolve("run/porelo-forge");
        try (Server web = Server.echo(sockets.get("forge-web"))) {
            Files.setPosixFilePermissions(directory, PosixFilePermissions.fromString("rwxrwxrwx"));

            assertThat(connect("forge-web", "hello\n"))
                    .as("a socket anyone could have placed is refused")
                    .isEqualTo(69);
            assertThat(err.toString()).as("says why").contains(directory.toString());
            assertThat(web.accepted())
                    .as("the person's credentials never reach that socket")
                    .isZero();
        }
    }

    @Test
    void refusesASocketInADirectoryAnotherAccountOwns() throws Exception {
        final Path directory = dir.resolve("run/porelo-forge");
        owners.put(directory, 4321);
        try (Server web = Server.echo(sockets.get("forge-web"))) {

            assertThat(connect("forge-web", "hello\n"))
                    .as("a directory not root's could hold anybody's socket")
                    .isEqualTo(69);
            assertThat(err.toString()).as("says why").contains(directory.toString());
            assertThat(web.accepted())
                    .as("the person's credentials never reach that socket")
                    .isZero();
        }
    }

    @Test
    void refusesASocketOthersCanWrite() throws Exception {
        final Path socket = sockets.get("forge-web");
        try (Server web = Server.echo(socket)) {
            Files.setPosixFilePermissions(socket, PosixFilePermissions.fromString("rwxrwxrwx"));

            assertThat(connect("forge-web", "hello\n")).isEqualTo(69);
            assertThat(err.toString()).as("says why").contains(socket.toString());
            assertThat(web.accepted()).isZero();
        }
    }

    @Test
    void refusesAFileThatIsNoSocket() throws Exception {
        final Path socket = sockets.get("forge-web");
        Files.writeString(socket, "not a socket");

        assertThat(connect("forge-web", "hello\n")).isEqualTo(69);
        assertThat(err.toString()).as("says why").contains(socket.toString());
    }

    @Test
    @Timeout(value = 10, unit = TimeUnit.SECONDS)
    void failsWhenStandardInputBreaksOffMidRequest() throws Exception {
        final InputStream breaking =
                new SequenceInputStream(
                        new ByteArrayInputStream(
                                "POST / HTTP/1.0\r\n".getBytes(StandardCharsets.UTF_8)),
                        new InputStream() {
                            @Override
                            public int read() throws IOException {
                                throw new IOException("the client's pipe broke");
                            }
                        });
        try (Server web = Server.echo(sockets.get("forge-web"))) {

            assertThat(connect("forge-web", breaking, out))
                    .as("a request cut short is a failure, not an end; err: %s", err)
                    .isEqualTo(70);
            assertThat(err.toString())
                    .as("names what failed")
                    .contains("forge-web")
                    .contains("standard input")
                    .contains("the client's pipe broke");
        }
    }

    @Test
    @Timeout(value = 10, unit = TimeUnit.SECONDS)
    void failsWhenStandardOutputBreaksWhileTheServiceKeepsSending() throws Exception {
        // As System.out is: a PrintStream, which keeps its failures to itself.
        final PrintStream broken =
                new PrintStream(
                        new OutputStream() {
                            @Override
                            public void write(final int b) throws IOException {
                                throw new IOException("stdout is closed");
                            }
                        });
        try (Server web = Server.flooding(sockets.get("forge-web"))) {

            assertThat(connect("forge-web", new ByteArrayInputStream(new byte[0]), broken))
                    .as("bytes lost on the way out are a failure; err: %s", err)
                    .isEqualTo(70);
            assertThat(err.toString())
                    .as("names what failed")
                    .contains("forge-web")
                    .contains("standard output");
        }
    }

    /** A service on a Unix socket, for one test. */
    private static final class Server implements AutoCloseable {

        private final ServerSocketChannel channel;

        private final AtomicInteger accepted = new AtomicInteger();

        /** What the service does with one connection. */
        @FunctionalInterface
        private interface Serving {
            void serve(SocketChannel client) throws IOException;
        }

        private Server(final Path socket, final Serving serving) throws IOException {
            channel = ServerSocketChannel.open(StandardProtocolFamily.UNIX);
            channel.bind(UnixDomainSocketAddress.of(socket));
            Thread.ofVirtual()
                    .start(
                            () -> {
                                while (channel.isOpen()) {
                                    try {
                                        final SocketChannel client = channel.accept();
                                        accepted.incrementAndGet();
                                        Thread.ofVirtual().start(() -> serve(client, serving));
                                    } catch (IOException ex) {
                                        return;
                                    }
                                }
                            });
        }

        /** Echoes what arrives, after the input's end, then closes. */
        static Server echo(final Path socket) throws IOException {
            return new Server(
                    socket,
                    client -> {
                        final ByteArrayOutputStream held = new ByteArrayOutputStream();
                        final ByteBuffer buffer = ByteBuffer.allocate(1024);
                        while (client.read(buffer) >= 0) {
                            held.write(buffer.array(), 0, buffer.position());
                            buffer.clear();
                        }
                        writeAll(client, held.toByteArray());
                    });
        }

        /** Answers its own words at once and closes. */
        static Server answering(final Path socket, final String answer) throws IOException {
            return new Server(
                    socket, client -> writeAll(client, answer.getBytes(StandardCharsets.UTF_8)));
        }

        /** Sends without end, until the connection breaks. */
        static Server flooding(final Path socket) throws IOException {
            final byte[] page = new byte[64 * 1024];
            return new Server(
                    socket,
                    client -> {
                        while (true) {
                            writeAll(client, page);
                        }
                    });
        }

        /** One write may take part of the bytes only. */
        private static void writeAll(final SocketChannel client, final byte[] bytes)
                throws IOException {
            final ByteBuffer buffer = ByteBuffer.wrap(bytes);
            while (buffer.hasRemaining()) {
                client.write(buffer);
            }
        }

        private static void serve(final SocketChannel client, final Serving serving) {
            try (client) {
                serving.serve(client);
            } catch (IOException ex) {
                // The test sees what did or did not arrive.
            }
        }

        int accepted() {
            return accepted.get();
        }

        @Override
        public void close() throws IOException {
            channel.close();
        }
    }
}
