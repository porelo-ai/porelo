package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.PrintWriter;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.messaging.Conversations;
import org.fuin.porelo.contracts.http.ContractException;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.fuin.porelo.testing.DaemonClient;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Holds conversation revocation and its distinct refusals at the daemon boundary. */
class MessagingMethodsTest {

    /** The account's owner, who decides about a held message. */
    private static final org.fuin.porelo.contracts.http.Caller.Owner PERSON =
            new org.fuin.porelo.contracts.http.Caller.Owner("person");

    @TempDir Path dir;

    private final FakeCommandRunner runner = new FakeCommandRunner();

    @Test
    void aTalkEventCarriesTheRecordsMarkAndNeverOneTheMessageWrote() {
        // A mark read from the message would be the sender's word; a lying sender leaves it out.
        final Map<String, Object> marked =
                MessagingMethods.talkEvent(
                                "porelo-p-t",
                                Map.of(
                                        "at", "2026-11-13T00:00:00Z",
                                        "event", "held",
                                        "message", "m.json",
                                        "mark", "unsigned"))
                        .toDocument();
        final Map<String, Object> unmarked =
                MessagingMethods.talkEvent(
                                "porelo-p-t", Map.of("event", "delivered", "message", "m.json"))
                        .toDocument();

        assertThat(marked).containsEntry("mark", "unsigned").containsEntry("event", "held");
        assertThat(unmarked)
                .as("a line without a verdict says none; the client never guesses one")
                .containsEntry("mark", "")
                .containsKeys("task", "at", "event", "message", "id", "peer", "detail");
    }

    @Test
    void aPersonsRefusalOfAnUnsignedMessageReachesTheLiveStreamWithItsVerdict(
            @TempDir final Path mail) throws Exception {
        // The stream reads each line alone: the refusal's own line must carry what intake found.
        final org.fuin.porelo.app.mailbox.Mailbox mailbox =
                new org.fuin.porelo.app.mailbox.Mailbox(mail.resolve("porelo-p-t"));
        mailbox.create();
        Files.writeString(
                mailbox.hold().resolve("m-1.json"),
                "{\"messageId\":\"m-1\",\"role\":\"ROLE_AGENT\"}");
        new org.fuin.porelo.app.messaging.MessageRecord(mailbox)
                .append(
                        org.fuin.porelo.app.messaging.MessageRecord.HELD,
                        "m-1.json",
                        "",
                        "",
                        "it was not sent: no key of its own",
                        org.fuin.porelo.app.messaging.MessageRecord.OUT,
                        org.fuin.porelo.app.model.TrustMark.UNSIGNED);

        new org.fuin.porelo.app.messaging.MessageRelease().decide(mailbox, "m-1", true, PERSON);

        final java.util.List<Map<String, Object>> lines =
                new org.fuin.porelo.app.messaging.MessageRecord(mailbox).entries();
        assertThat(MessagingMethods.talkEvent("porelo-p-t", lines.getLast()).toDocument())
                .containsEntry("event", org.fuin.porelo.app.messaging.MessageRecord.REFUSED)
                .containsEntry("mark", org.fuin.porelo.app.model.TrustMark.UNSIGNED);
    }

    @Test
    void aJoinAndTheSetupBeforeItAreGivenThisAccountsLogin() throws Exception {
        // A transport suffixes every account it makes with the login: without it, two persons'
        // tasks of one name would share an account on the homeserver a host runs for all its
        // people.
        final PoreloContext context = context(false);
        runner.answering(
                " join ",
                "{\"where\":{\"homeserver\":\"https://h.example\",\"loopback\":false},"
                        + "\"user\":\"@alice:h.example\",\"room\":\"!r\",\"shown\":\"sign in\"}");

        final Map<String, Object> joined = join(context);

        assertThat(joined).as("the answer's shape").containsOnlyKeys("transport", "login", "shown");
        assertThat(joined.get("login"))
                .as("the login is built from the transport's answer")
                .isEqualTo(
                        Map.of(
                                "homeserver",
                                "https://h.example",
                                "user",
                                "@alice:h.example",
                                "room",
                                "!r"));
        assertThat(joined.get("shown")).isEqualTo("sign in");
        for (final String verb : new String[] {" setup ", " join "}) {
            assertThat(runner.only(verb).arguments())
                    .as(verb.strip() + " names the person's login")
                    .containsSubsequence("--login", LOGIN);
        }
    }

    @Test
    void aJoinAtThisMachinesLoopbackCarriesThePortAClientForwards() throws Exception {
        // A client elsewhere reaches a server on this machine's loopback only through that port.
        final PoreloContext context = context(false);
        runner.answering(
                " join ",
                "{\"where\":{\"homeserver\":\"http://127.0.0.1:8008\",\"port\":8008,"
                        + "\"loopback\":true},\"user\":\"@alice:h\",\"room\":\"!r\","
                        + "\"shown\":\"sign in\"}");

        assertThat(join(context).get("login"))
                .isEqualTo(
                        Map.of(
                                "homeserver",
                                "http://127.0.0.1:8008",
                                "port",
                                "8008",
                                "user",
                                "@alice:h",
                                "room",
                                "!r"));
    }

    private Map<String, Object> join(final PoreloContext context) throws Exception {
        return daemon(
                context,
                "JoinMessages",
                Map.of("project", "p", "conversation", "plan-1", "person", "alice"));
    }

    @Test
    void aConversationThatDoesNotReadAsANameIsRefusedBeforeAnyTransportRuns() throws Exception {
        // Handed on, a name with a separator would name another conversation's account or room.
        final PoreloContext context = context(false);
        final int before = runner.invocations().size();

        for (final String name : new String[] {"", "a/b", "--token", "Plan", "a".repeat(49)}) {
            assertThatThrownBy(
                            () ->
                                    daemon(
                                            context,
                                            "JoinMessages",
                                            Map.of(
                                                    "project",
                                                    "p",
                                                    "conversation",
                                                    name,
                                                    "person",
                                                    "alice")))
                    .as("the conversation '" + name + "'")
                    .isInstanceOf(ContractException.class);
        }
        assertThat(runner.invocations().subList(before, runner.invocations().size()))
                .as("no transport was run")
                .isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"Core", "runner_1"})
    void anAccountWhoseLoginNoTransportTakesIsRefusedBeforeAnyTransportRuns(final String login)
            throws Exception {
        // An account made with a login the transport's rule refuses is one nobody can tell apart.
        final PoreloContext context = context(false);
        System.setProperty("user.name", login);

        assertThatThrownBy(
                        () ->
                                daemon(
                                        context,
                                        "JoinMessages",
                                        Map.of(
                                                "project",
                                                "p",
                                                "conversation",
                                                "plan-1",
                                                "person",
                                                "alice")))
                .isInstanceOfSatisfying(
                        ContractException.class,
                        ex -> {
                            assertThat(ex.error())
                                    .as("the named refusal")
                                    .isEqualTo("ConversationRefused");
                            assertThat(((Number) ex.parameters().get("code")).intValue())
                                    .as("a refused login's code")
                                    .isEqualTo(78);
                        });
        assertThat(runner.invocations())
                .as("no transport set up or joined")
                .noneMatch(command -> command.arguments().contains("setup"))
                .noneMatch(command -> command.arguments().contains("join"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"Alice", "--token", "-x", "al_ice"})
    void aPersonNoTransportTakesIsNotJoinedWithoutAnAccessFile(final String person)
            throws Exception {
        // With no access file nobody is checked against the persons; a person read as an option
        // reached the transport as one.
        final PoreloContext context = context();
        final int before = runner.invocations().size();

        assertThatThrownBy(
                        () ->
                                daemon(
                                        context,
                                        "JoinMessages",
                                        Map.of(
                                                "project",
                                                "p",
                                                "conversation",
                                                "plan-1",
                                                "person",
                                                person)))
                .as("a join for '" + person + "'")
                .isInstanceOfSatisfying(
                        ContractException.class,
                        ex ->
                                assertThat(ex.error())
                                        .as("the named refusal")
                                        .isEqualTo("ConversationRefused"));
        assertThat(runner.invocations().subList(before, runner.invocations().size()))
                .as("no transport is run for '" + person + "'")
                .noneMatch(command -> command.arguments().contains("--person"))
                .noneMatch(command -> command.arguments().contains("setup"));
    }

    /** The login this account has, whatever the machine running the tests has. */
    private static final String LOGIN = "core-2";

    private @Nullable String machineLogin;

    @BeforeEach
    void login() {
        machineLogin = System.getProperty("user.name");
        System.setProperty("user.name", LOGIN);
    }

    @AfterEach
    void restoreLogin() {
        if (machineLogin == null) {
            System.clearProperty("user.name");
        } else {
            System.setProperty("user.name", machineLogin);
        }
    }

    /** Asks the daemon, over its socket, as a client does. */
    private Map<String, Object> daemon(
            final PoreloContext context, final String method, final Map<String, Object> parameters)
            throws Exception {
        final Path socket = dir.resolve("porelod.sock");
        try (DaemonSocket server = PoreloDaemon.serving(context, socket)) {
            final Thread thread = Thread.ofVirtual().start(server);
            try (DaemonClient client = new DaemonClient(socket)) {
                return client.call(method, parameters);
            } finally {
                server.close();
                thread.join(java.time.Duration.ofSeconds(5));
            }
        }
    }

    private PoreloContext context() throws Exception {
        return context(true);
    }

    private PoreloContext context(final boolean joined) throws Exception {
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
        final char[] passphrase = "fixture passphrase".toCharArray();
        final PoreloContext context =
                new PoreloContext(runner, new PoreloPaths(xdg, dir.resolve("bin")), arguments -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN)
                        .asking(prompt -> passphrase.clone());
        Files.createDirectories(context.vault().path().getParent());
        context.vault().write(Map.of(), passphrase);
        assertThat(context.openerAsking(false, new PrintWriter(Writer.nullWriter())))
                .as("the fixture opens its own vault without a kernel keyring")
                .isPresent();
        final Path adapters = Files.createDirectories(dir.resolve("data/porelo/adapters"));
        final Path adapter = org.fuin.porelo.testing.Adapters.file(adapters, "room");
        Files.writeString(adapter, TransportFixture.standIn(adapter) + "");
        adapter.toFile().setExecutable(true);
        runner.answering(
                "describe",
                "{"
                        + TransportFixture.SERVICES
                        + "\"scheme\":\"room\",\"poll\":true,\"takes\":[\"login\"],\"conversations\":true,\"lifecycle\":[\"setup\",\"join\",\"part\"]}");
        runner.answering(
                " setup ", "{\"account\":{\"ADMIN\":\"a-1\"},\"secrets\":{\"POLLER\":\"p-1\"}}");
        runner.answering(
                " join ",
                "{\"where\":{\"homeserver\":\"https://example.org\"},\"user\":\"@alice\",\"room\":\"!r\"}");
        final Path project = dir.resolve("project.yml");
        Files.writeString(
                project,
                "project:\n  name: p\n  security_class: guarded\nimage:\n  from: ubuntu:24.04\nmail:\n  transports:\n    room: {}\n");
        Files.createDirectories(context.paths().projects().projectRegistry());
        Files.writeString(
                context.paths().projects().projectRegistry().resolve("p"), project + "\n");
        if (joined) {
            final org.fuin.porelo.core.project.Project read = ProjectReader.plain().read(project);
            Conversations.join(context, read, Conversations.named(read, "plan-1"), "alice");
        }
        return context;
    }

    // Harm: a client shows a weaker task's message as an ordinary one, or a stranger's as a task's.
    @Test
    void aTalkEventSaysHowTheSendingTaskWasHeldAndNothingOfAStranger() {
        assertThat(
                        MessagingMethods.talkEvent(
                                        "porelo-p-t",
                                        Map.of(
                                                "event",
                                                "delivered",
                                                "runtime",
                                                "standard",
                                                "lacks",
                                                java.util.List.of("gate"),
                                                "weaker",
                                                true))
                                .toDocument())
                .containsEntry("runtime", "standard")
                .containsEntry("lacks", java.util.List.of("gate"))
                .containsEntry("weaker", true);
        assertThat(
                        MessagingMethods.talkEvent("porelo-p-t", Map.of("event", "delivered"))
                                .toDocument())
                .as("a sender that is no task of this machine")
                .doesNotContainKeys("runtime", "lacks", "weaker");
        assertThat(MessagingMethods.talkEvent("porelo-p-t", Map.of("event", "taken")).toDocument())
                .as("the task's own message whose line says nothing of it")
                .containsEntry("weaker", true)
                .doesNotContainKeys("runtime", "lacks");
    }

    @Test
    @org.junit.jupiter.api.Timeout(60)
    void heldSaysHowTheSendingTaskWasHeldAndNothingOfAStranger() throws Exception {
        final PoreloContext context = context(false);
        final var mailbox =
                new org.fuin.porelo.app.mailbox.Mailbox(
                        context.paths().messaging().mailbox("porelo-p-t"));
        mailbox.create();
        final var record = new org.fuin.porelo.app.messaging.MessageRecord(mailbox);
        for (final String way :
                java.util.List.of(
                        org.fuin.porelo.app.messaging.MessageRecord.IN,
                        org.fuin.porelo.app.messaging.MessageRecord.OUT)) {
            Files.writeString(
                    mailbox.hold().resolve(way + ".json"), "{\"messageId\":\"" + way + "\"}");
            record.append(
                    org.fuin.porelo.app.messaging.MessageRecord.HELD,
                    way + ".json",
                    way,
                    "somebody",
                    "asked",
                    way);
        }

        final java.util.List<?> held =
                (java.util.List<?>) daemon(context, "Held", Map.of()).get("messages");

        assertThat(held)
                .hasSize(2)
                .allSatisfy(
                        each -> {
                            final Map<?, ?> row = (Map<?, ?>) each;
                            assertThat(row.containsKey("weaker"))
                                    .as("%s", row)
                                    .isEqualTo(
                                            org.fuin.porelo.app.messaging.MessageRecord.OUT.equals(
                                                    row.get("direction")));
                        });
    }
}
