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
import org.fuin.porelo.app.messaging.AdmitMachineRequest;
import org.fuin.porelo.app.messaging.Conversations;
import org.fuin.porelo.app.messaging.DismissMachineRequest;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.varlink.VarlinkClient;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.fuin.porelo.wire.varlink.VarlinkServer;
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
    private static final org.fuin.porelo.wire.varlink.Caller.Owner PERSON =
            new org.fuin.porelo.wire.varlink.Caller.Owner("person");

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
                                "mark", "unsigned"));
        final Map<String, Object> unmarked =
                MessagingMethods.talkEvent(
                        "porelo-p-t", Map.of("event", "delivered", "message", "m.json"));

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
        assertThat(MessagingMethods.talkEvent("porelo-p-t", lines.getLast()))
                .containsEntry("event", org.fuin.porelo.app.messaging.MessageRecord.REFUSED)
                .containsEntry("mark", org.fuin.porelo.app.model.TrustMark.UNSIGNED);
    }

    @Test
    void aJoinAndTheSetupBeforeItAreGivenThisAccountsLogin() throws Exception {
        // A transport suffixes every account it makes with the login: without it, two persons'
        // tasks of one name would share an account on a shared homeserver.
        final PoreloContext context = context(false);

        final Map<String, Object> joined =
                daemon(
                        context,
                        "JoinMessages",
                        Map.of(
                                "project",
                                "p",
                                "conversation",
                                "plan-1",
                                "person",
                                "alice",
                                "reset",
                                false));

        assertThat(joined.get("login"))
                .as("the daemon answers the transport's login")
                .isEqualTo(Map.of("user", "@alice"));
        for (final String verb : new String[] {" setup ", " join "}) {
            assertThat(runner.only(verb).arguments())
                    .as(verb.strip() + " names the person's login")
                    .containsSubsequence("--login", LOGIN);
        }
    }

    @Test
    void aJoinThatInvitedAnAccountThePersonHasSaysSo() throws Exception {
        // Told to sign in with a password that does not exist, a person asks for a new one and
        // loses their account's sessions; an invitation is accepted in the client they use.
        final PoreloContext context = context(false);
        runner.answering(" join ", "{\"login\":{\"user\":\"@alice\"},\"invited\":true}");

        final Map<String, Object> joined =
                daemon(
                        context,
                        "JoinMessages",
                        Map.of(
                                "project",
                                "p",
                                "conversation",
                                "plan-1",
                                "person",
                                "alice",
                                "reset",
                                false));

        assertThat(joined.get("invited"))
                .as("the transport's invitation reaches the window")
                .isEqualTo(true);
    }

    @Test
    void aJoinThatMadeAnAccountSaysItInvitedNobody() throws Exception {
        // An absent field read as an invitation would hide the password made once.
        final PoreloContext context = context(false);

        final Map<String, Object> joined =
                daemon(
                        context,
                        "JoinMessages",
                        Map.of(
                                "project",
                                "p",
                                "conversation",
                                "plan-1",
                                "person",
                                "alice",
                                "reset",
                                false));

        assertThat(joined.get("invited")).as("a made account is no invitation").isEqualTo(false);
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
                                                    "alice",
                                                    "reset",
                                                    false)))
                    .as("the conversation '" + name + "'")
                    .isInstanceOf(VarlinkException.class);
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
                                                "alice",
                                                "reset",
                                                false)))
                .isInstanceOfSatisfying(
                        VarlinkException.class,
                        ex -> {
                            assertThat(ex.getErrorName())
                                    .as("the named refusal")
                                    .isEqualTo(PoreloDaemon.INTERFACE + ".ConversationRefused");
                            assertThat(((Number) ex.getParameters().get("code")).intValue())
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
                                                person,
                                                "reset",
                                                false)))
                .as("a join for '" + person + "'")
                .isInstanceOfSatisfying(
                        VarlinkException.class,
                        ex ->
                                assertThat(ex.getErrorName())
                                        .as("the named refusal")
                                        .isEqualTo(
                                                PoreloDaemon.INTERFACE + ".ConversationRefused"));
        assertThat(runner.invocations().subList(before, runner.invocations().size()))
                .as("no transport is run for '" + person + "'")
                .noneMatch(command -> command.arguments().contains("--person"))
                .noneMatch(command -> command.arguments().contains("setup"));
    }

    @Test
    void anAdmissionCrossesTheWireWithItsSecretApartAndABadMachineNameIsARefusal()
            throws Exception {

        // Mixed into the admission, a client would show or log the token with the room's name; a
        // machine's name read as an option, the transport would take it for one.
        final PoreloContext context = context();
        runner.answering(
                "describe",
                "{"
                        + TransportFixture.SERVICES
                        + "\"scheme\":\"room\",\"conversations\":true,\"lifecycle\":[\"setup\",\"admit\",\"dismiss\","
                        + "\"settings\"]}");
        // It lists settings, so it is asked them, and says it has none to refuse.
        runner.answering(" settings", "{}");
        runner.answering(
                " admit ",
                "{\"admission\":{\"room\":\"!r\"},\"secrets\":{\"registration_token\":\"t-12345678\"}}");

        final Map<String, Object> admitted =
                MessagingMethods.admitMachine(context, new AdmitMachineRequest("p", "host2"));

        assertThat(admitted.get("admission"))
                .as("what the other machine sets, holding no secret")
                .isEqualTo(Map.of("room", "!r"));
        assertThat(admitted.get("secrets"))
                .as("the secret apart")
                .isEqualTo(Map.of("registration_token", "t-12345678"));
        assertThatThrownBy(
                        () ->
                                MessagingMethods.dismissMachine(
                                        context, new DismissMachineRequest("p", "--help")))
                .isInstanceOfSatisfying(
                        VarlinkException.class,
                        ex ->
                                assertThat(ex.getErrorName())
                                        .as("the named refusal, not a crash")
                                        .isEqualTo(
                                                PoreloDaemon.INTERFACE + ".ConversationRefused"));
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
        try (VarlinkServer server = PoreloDaemon.serving(context, socket)) {
            final Thread thread = Thread.ofVirtual().start(server);
            try (VarlinkClient client = new VarlinkClient(socket)) {
                return client.call(PoreloDaemon.INTERFACE + "." + method, parameters);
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
        runner.answering(" join ", "{\"login\":{\"user\":\"@alice\"}}");
        final Path project = dir.resolve("project.yml");
        Files.writeString(
                project,
                "project:\n  name: p\n  security_class: guarded\nimage:\n  from: ubuntu:24.04\nmail:\n  transports:\n    room: {}\n");
        Files.createDirectories(context.paths().projects().projectRegistry());
        Files.writeString(
                context.paths().projects().projectRegistry().resolve("p"), project + "\n");
        if (joined) {
            final org.fuin.porelo.core.project.Project read = ProjectReader.plain().read(project);
            Conversations.join(context, read, Conversations.named(read, "plan-1"), "alice", false);
        }
        return context;
    }
}
