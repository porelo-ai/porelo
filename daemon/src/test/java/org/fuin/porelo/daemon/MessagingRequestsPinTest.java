package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.PrintWriter;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.Mailbox;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloPaths;
import org.fuin.porelo.app.messaging.Conversations;
import org.fuin.porelo.app.messaging.MessageDispatch;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.project.ProjectReader;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.Json;
import org.fuin.porelo.wire.varlink.VarlinkClient;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.fuin.porelo.wire.varlink.VarlinkServer;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * What the messaging methods answer for each shape of call a client can send, over the socket: a
 * change to how they read their parameters keeps every one of these answers.
 *
 * <p>The harm guarded: a held message released, refused or read that a client meant otherwise; a
 * person's words written to another task or peer than the call named; a peer held or released for
 * another project; a person joined, parted or a machine let in or out on a field read wrong; a
 * refusal that loses the field that says what it is about; and a method that refuses a call it
 * answered before, or answers one it refused.
 */
class MessagingRequestsPinTest {

    /** The project with a conversation. */
    private static final String PROJECT = "p";

    /** A project without one. */
    private static final String QUIET = "q";

    /** A task of {@link #PROJECT} with a mailbox. */
    private static final String TASK = "porelo-p-t";

    /** A project that writes down one peer, and has no conversation. */
    private static final String WRITING = "r";

    /** A task of {@link #WRITING}. */
    private static final String WRITING_TASK = "porelo-r-t";

    /** The login this account has, whatever the machine running the tests has. */
    private static final String LOGIN = "core-2";

    @TempDir Path dir;

    private final FakeCommandRunner runner = new FakeCommandRunner();

    private @Nullable String machineLogin;

    private PoreloContext context;

    @BeforeEach
    void setUp() throws Exception {
        machineLogin = System.getProperty("user.name");
        System.setProperty("user.name", LOGIN);
        context = context();
    }

    @AfterEach
    void restoreLogin() {
        if (machineLogin == null) {
            System.clearProperty("user.name");
        } else {
            System.setProperty("user.name", machineLogin);
        }
    }

    // ---------------------------------------------------------------- the calls

    private interface Calls {
        void with(VarlinkClient client) throws Exception;
    }

    private void serving(final Calls calls) throws Exception {
        try (VarlinkServer server = PoreloDaemon.serving(context, dir.resolve("porelod.sock"))) {
            final Thread thread = Thread.ofVirtual().start(server);
            try (VarlinkClient client = new VarlinkClient(server.socketPath())) {
                calls.with(client);
            } finally {
                server.close();
                thread.join(java.time.Duration.ofSeconds(5));
            }
        }
    }

    private static Map<String, Object> call(
            final VarlinkClient client, final String method, final Map<String, Object> parameters) {
        return client.call(PoreloDaemon.INTERFACE + "." + method, parameters);
    }

    /** The answer or the refusal, as one value two calls can be compared by. */
    private static Object outcome(
            final VarlinkClient client, final String method, final Map<String, Object> parameters) {
        try {
            return call(client, method, parameters);
        } catch (final VarlinkException ex) {
            return Map.of("error", ex.getErrorName(), "fields", ex.getParameters());
        }
    }

    /** Fails unless the call is refused with the contract's error and exactly these fields. */
    private static void refused(
            final VarlinkClient client,
            final String method,
            final Map<String, Object> parameters,
            final String error,
            final Map<String, Object> fields) {
        assertThatThrownBy(() -> call(client, method, parameters))
                .as("%s with %s", method, parameters)
                .isInstanceOfSatisfying(
                        VarlinkException.class,
                        ex -> {
                            assertThat(ex.getErrorName())
                                    .isEqualTo(PoreloDaemon.INTERFACE + "." + error);
                            assertThat(ex.getParameters())
                                    .as("the fields of %s", error)
                                    .isEqualTo(fields);
                        });
    }

    /** Fails unless the call is refused with the contract's error carrying exactly these keys. */
    private static Map<String, Object> refusedWith(
            final VarlinkClient client,
            final String method,
            final Map<String, Object> parameters,
            final String error,
            final String... keys) {
        final Object outcome = outcome(client, method, parameters);
        assertThat(outcome).as("%s with %s is refused", method, parameters).isInstanceOf(Map.class);
        final Map<?, ?> refusal = (Map<?, ?>) outcome;
        assertThat(refusal.get("error"))
                .as("%s with %s", method, parameters)
                .isEqualTo(PoreloDaemon.INTERFACE + "." + error);
        @SuppressWarnings("unchecked")
        final Map<String, Object> fields = (Map<String, Object>) refusal.get("fields");
        assertThat(fields).as("the fields of %s", error).containsOnlyKeys(keys);
        return fields;
    }

    /** Fails unless both calls are answered alike, answer or refusal. */
    private static void alike(
            final VarlinkClient client,
            final String method,
            final Map<String, Object> sent,
            final Map<String, Object> as) {
        assertThat(outcome(client, method, sent))
                .as("%s with %s answers as with %s", method, sent, as)
                .isEqualTo(outcome(client, method, as));
    }

    private static Map<String, Object> with(
            final Map<String, Object> fields, final String name, final Object value) {
        final Map<String, Object> changed = new HashMap<>(fields);
        changed.put(name, value);
        return changed;
    }

    // ---------------------------------------------------------------- the methods

    @Test
    void messageKeyAndTalkAnswerAFieldTheyDoNotTakeAsWithoutIt() throws Exception {
        serving(
                client -> {
                    final Map<String, Object> key = call(client, "MessageKey", Map.of());
                    assertThat(key).containsOnlyKeys("principal", "key", "line", "fingerprint");
                    assertThat(call(client, "MessageKey", Map.of("unknown", 7)))
                            .as("MessageKey with a field it does not take")
                            .isEqualTo(key);
                    refused(client, "Talk", Map.of(), "StreamRequired", Map.of("method", "Talk"));
                    refused(
                            client,
                            "Talk",
                            Map.of("task", TASK),
                            "StreamRequired",
                            Map.of("method", "Talk"));
                });
    }

    @Test
    void peersRefuseAMissingTaskAndProjectByNameAndListAGoodCallsPeers() throws Exception {
        serving(
                client -> {
                    refused(client, "Peers", Map.of(), "NoSuchTask", Map.of("task", ""));
                    refused(
                            client,
                            "Peers",
                            Map.of("task", 7, "project", PROJECT),
                            "NoSuchTask",
                            Map.of("task", ""));
                    refused(
                            client,
                            "Peers",
                            Map.of("task", "porelo-p-none", "project", PROJECT),
                            "NoSuchTask",
                            Map.of("task", "porelo-p-none"));
                    refused(client, "Peers", Map.of("task", TASK), "ProjectRequired", Map.of());
                    refused(
                            client,
                            "Peers",
                            Map.of("task", TASK, "project", 7),
                            "ProjectRequired",
                            Map.of());

                    final Map<String, Object> peers =
                            call(client, "Peers", Map.of("task", TASK, "project", PROJECT));
                    assertThat(peers).containsOnlyKeys("peers");
                    assertThat(peers.get("peers")).isInstanceOf(List.class);
                });
    }

    @Test
    void peersListTheTasksPeerAsItsProjectWritesItAndReadTheCallsProjectsDecisions()
            throws Exception {
        recorded(WRITING_TASK, WRITING);
        mailbox(WRITING_TASK);
        serving(
                client -> {
                    assertThat(
                                    call(
                                            client,
                                            "Moderate",
                                            Map.of(
                                                    "project",
                                                    WRITING,
                                                    "name",
                                                    "reviewer",
                                                    "held",
                                                    true)))
                            .isEqualTo(Map.of("name", "reviewer", "mode", "prompt", "held", true));

                    final Map<String, Object> row = new HashMap<>();
                    row.put("name", "reviewer");
                    row.put("address", "local:peer");
                    row.put("trust", "vouched");
                    row.put("perDay", 7L);
                    row.put("sentToday", 0L);
                    row.put("receivedToday", 0L);
                    row.put("mode", "prompt");
                    row.put("held", true);
                    assertThat(
                                    call(
                                            client,
                                            "Peers",
                                            Map.of("task", WRITING_TASK, "project", WRITING)))
                            .as("the written peer, held as its project decided")
                            .isEqualTo(Map.of("peers", List.of(row)));

                    // The rows are the task's peers; mode and hold are read from the project the
                    // call names, where nobody held this peer and the name is not written down.
                    final Map<String, Object> elsewhere = new HashMap<>(row);
                    elsewhere.put("mode", "allow");
                    elsewhere.put("held", false);
                    assertThat(
                                    call(
                                            client,
                                            "Peers",
                                            Map.of("task", WRITING_TASK, "project", PROJECT)))
                            .as("the decisions of the project the call names")
                            .isEqualTo(Map.of("peers", List.of(elsewhere)));
                });
    }

    @Test
    void sayWritesAGoodCallAndRefusesAMissingTaskAndAPeerNothingCarries() throws Exception {
        recorded(TASK);
        // Another task of the project, which a good call to TASK must leave alone.
        final Mailbox bystander = mailbox("porelo-p-u");
        serving(
                client -> {
                    refused(
                            client,
                            "Say",
                            Map.of("peer", "x", "text", "hello"),
                            "NoSuchTask",
                            Map.of("task", ""));
                    refused(
                            client,
                            "Say",
                            Map.of("task", 7, "peer", "x", "text", "hello"),
                            "NoSuchTask",
                            Map.of("task", ""));
                    final Map<String, Object> noPeer =
                            refusedWith(
                                    client,
                                    "Say",
                                    Map.of("task", "porelo-q-t", "peer", "nobody", "text", "hi"),
                                    "NoSuchPeer",
                                    "peer",
                                    "detail");
                    assertThat(noPeer.get("peer")).isEqualTo("nobody");
                    assertThat(String.valueOf(noPeer.get("detail"))).isNotBlank();

                    final Map<String, Object> said =
                            call(
                                    client,
                                    "Say",
                                    Map.of(
                                            "task", TASK,
                                            "peer", "other",
                                            "kind", "status",
                                            "text", "hello",
                                            "context", "ctx-1"));
                    assertThat(said).containsOnlyKeys("message", "outcome");
                    assertThat(said.get("outcome")).isEqualTo("WRITTEN");
                    final Map<?, ?> message = written(said);
                    assertThat(message.get("contextId"))
                            .as("the conversation named")
                            .isEqualTo("ctx-1");
                    assertThat(message.get("metadata"))
                            .as("to the peer named, as the kind named")
                            .isEqualTo(Map.of("to", "other", "kind", "status"));
                    assertThat(message.get("parts"))
                            .as("the words said")
                            .isEqualTo(List.of(Map.of("text", "hello", "mediaType", "text/plain")));
                    assertThat(
                                    ((Map<?, ?>)
                                                    written(
                                                                    call(
                                                                            client,
                                                                            "Say",
                                                                            Map.of(
                                                                                    "task", TASK,
                                                                                    "peer", "other",
                                                                                    "kind", "",
                                                                                    "text", "hi")))
                                                            .get("metadata"))
                                            .get("kind"))
                            .as("an empty kind is a question")
                            .isEqualTo("question");

                    for (final Object context : new Object[] {"", 7}) {
                        final Map<String, Object> anew =
                                call(
                                        client,
                                        "Say",
                                        Map.of(
                                                "task", TASK, "peer", "other", "kind", 7, "text",
                                                "hello", "context", context));
                        assertThat(anew.get("outcome")).isEqualTo("WRITTEN");
                        final Map<?, ?> fresh = written(anew);
                        assertThat(String.valueOf(fresh.get("contextId")))
                                .as("a context of %s starts a new conversation", context)
                                .startsWith("c-");
                        assertThat(((Map<?, ?>) fresh.get("metadata")).get("kind"))
                                .as("a kind that is no string is a question")
                                .isEqualTo("question");
                    }
                    final Map<String, Object> without =
                            call(client, "Say", Map.of("task", TASK, "peer", "other", "text", "x"));
                    assertThat(String.valueOf(written(without).get("contextId"))).startsWith("c-");
                    assertThat(entries(bystander.person()))
                            .as("nothing is written to a task the call did not name")
                            .isEmpty();
                });
    }

    @Test
    void tellWritesAGoodCallAndRefusesNothingToTellAndAMissingTask() throws Exception {
        // Another task with a mailbox, which a call naming TASK must leave alone.
        final Mailbox bystander = mailbox("porelo-p-u");
        serving(
                client -> {
                    refused(client, "Tell", Map.of("text", "hi"), "NoSuchTask", Map.of("task", ""));
                    refused(
                            client,
                            "Tell",
                            Map.of("task", 7, "text", "hi"),
                            "NoSuchTask",
                            Map.of("task", ""));
                    for (final Map<String, Object> empty :
                            List.<Map<String, Object>>of(
                                    Map.of("task", TASK),
                                    Map.of("task", TASK, "text", "  "),
                                    Map.of("task", TASK, "text", 7))) {
                        refused(
                                client,
                                "Tell",
                                empty,
                                "Failed",
                                Map.of("message", "nothing to tell"));
                    }
                    final Map<String, Object> told =
                            call(client, "Tell", Map.of("task", TASK, "text", " hi "));
                    assertThat(told).containsOnlyKeys("message");
                    final Path note =
                            mailboxOf(TASK).inboxNew().resolve(String.valueOf(told.get("message")));
                    assertThat(note).as("in the named task's inbox").isRegularFile();
                    assertThat(((Map<?, ?>) Json.parse(Files.readString(note))).get("parts"))
                            .as("the person's words, stripped")
                            .isEqualTo(List.of(Map.of("text", "hi", "mediaType", "text/plain")));
                    assertThat(entries(mailboxOf(TASK).inboxNew()))
                            .as("one note, and none for an empty call")
                            .hasSize(1);
                    assertThat(entries(bystander.inboxNew()))
                            .as("nothing for a task the call did not name")
                            .isEmpty();
                });
    }

    @Test
    void readHeldFindsAHeldMessageAndAnswersAWrongTypedIdAsAnEmptyOne() throws Exception {
        hold(mailbox(TASK), "m-1");
        serving(
                client -> {
                    refused(
                            client,
                            "ReadHeld",
                            Map.of("id", "m-1"),
                            "NoSuchTask",
                            Map.of("task", ""));
                    final Map<String, Object> found =
                            call(client, "ReadHeld", Map.of("task", TASK, "id", "m-1"));
                    assertThat(found.get("outcome")).isEqualTo("FOUND");
                    assertThat(found.get("message")).isEqualTo("m-1.json");
                    assertThat(found)
                            .containsOnlyKeys(
                                    "outcome",
                                    "standing",
                                    "message",
                                    "id",
                                    "role",
                                    "peer",
                                    "kind",
                                    "at",
                                    "text",
                                    "reason",
                                    "direction",
                                    "mark");
                    assertThat(call(client, "ReadHeld", Map.of("task", TASK, "id", "m-2")))
                            .containsEntry("outcome", "NO_SUCH_MESSAGE");
                    alike(
                            client,
                            "ReadHeld",
                            Map.of("task", TASK, "id", 7),
                            Map.of("task", TASK, "id", ""));
                    alike(client, "ReadHeld", Map.of("task", TASK), Map.of("task", TASK, "id", ""));
                });
    }

    @Test
    void heldListsEveryMailboxWithoutATaskAndOneTasksWithOne() throws Exception {
        hold(mailbox(TASK), "m-1");
        hold(mailbox("porelo-p-u"), "m-2");
        serving(
                client -> {
                    final Map<String, Object> every = call(client, "Held", Map.of());
                    assertThat(tasks(every))
                            .as("every mailbox's held message")
                            .containsExactlyInAnyOrder(TASK, "porelo-p-u");
                    for (final Object none : new Object[] {"", 7}) {
                        assertThat(call(client, "Held", Map.of("task", none)))
                                .as("Held with task %s lists every mailbox", none)
                                .isEqualTo(every);
                    }
                    assertThat(tasks(call(client, "Held", Map.of("task", TASK))))
                            .as("the one task's held message")
                            .containsExactly(TASK);
                    refused(
                            client,
                            "Held",
                            Map.of("task", "porelo-p-none"),
                            "NoSuchTask",
                            Map.of("task", "porelo-p-none"));
                    refused(
                            client,
                            "Held",
                            Map.of("task", ".."),
                            "NoSuchTask",
                            Map.of("task", ".."));
                });
    }

    @Test
    void releaseRefusesOnlyOnATrueRefuseAndReadsAWrongTypedOneAsNone() throws Exception {
        // Twin mailboxes hold the same message, so every call is judged on equal ground.
        final List<String> twins =
                List.of(
                        "porelo-p-a",
                        "porelo-p-b",
                        "porelo-p-c",
                        "porelo-p-d",
                        "porelo-p-e",
                        "porelo-p-f");
        for (final String task : twins) {
            hold(mailbox(task), "m-1");
        }
        serving(
                client -> {
                    refused(
                            client,
                            "Release",
                            Map.of("id", "m-1"),
                            "NoSuchTask",
                            Map.of("task", ""));
                    final Map<String, Object> missing =
                            call(client, "Release", Map.of("task", "porelo-p-a", "id", "m-9"));
                    assertThat(missing.get("outcome")).isEqualTo("NO_SUCH_MESSAGE");
                    assertThat(missing).doesNotContainKey("code");

                    final Map<String, Object> released =
                            Map.of(
                                    "outcome", "RELEASED",
                                    "message", "m-1.json",
                                    "id", "m-1",
                                    "detail", "");
                    assertThat(call(client, "Release", Map.of("task", "porelo-p-a", "id", "m-1")))
                            .as("a call without refuse releases the message")
                            .isEqualTo(released);
                    released(mailboxOf("porelo-p-a"));
                    for (final Map.Entry<String, Object> notTrue :
                            Map.<String, Object>of("porelo-p-b", false, "porelo-p-c", "true")
                                    .entrySet()) {
                        assertThat(
                                        call(
                                                client,
                                                "Release",
                                                Map.of(
                                                        "task",
                                                        notTrue.getKey(),
                                                        "id",
                                                        "m-1",
                                                        "refuse",
                                                        notTrue.getValue())))
                                .as("a refuse of %s releases it", notTrue.getValue())
                                .isEqualTo(released);
                        released(mailboxOf(notTrue.getKey()));
                    }

                    final Map<String, Object> refusedForGood =
                            Map.of(
                                    "outcome", "REFUSED",
                                    "message", "m-1.json",
                                    "id", "m-1",
                                    "detail", "");
                    assertThat(
                                    call(
                                            client,
                                            "Release",
                                            Map.of(
                                                    "task", "porelo-p-d",
                                                    "id", "m-1",
                                                    "refuse", true,
                                                    "reason", "not this")))
                            .isEqualTo(refusedForGood);
                    assertThat(refusalTold(mailboxOf("porelo-p-d")))
                            .as("the sender is told the person's reason")
                            .isEqualTo("a person refused to send it. They said: not this");

                    assertThat(
                                    call(
                                            client,
                                            "Release",
                                            Map.of(
                                                    "task",
                                                    "porelo-p-e",
                                                    "id",
                                                    "m-1",
                                                    "refuse",
                                                    true,
                                                    "reason",
                                                    7)))
                            .as("a refusal with a reason that is no string is one without")
                            .isEqualTo(refusedForGood);
                    assertThat(
                                    call(
                                            client,
                                            "Release",
                                            Map.of(
                                                    "task", "porelo-p-f",
                                                    "id", "m-1",
                                                    "refuse", true)))
                            .isEqualTo(refusedForGood);
                    for (final String task : List.of("porelo-p-e", "porelo-p-f")) {
                        assertThat(refusalTold(mailboxOf(task)))
                                .as("the sender of %s is told without a reason", task)
                                .isEqualTo("a person refused to send it");
                    }
                });
    }

    @Test
    void moderateHoldsForTheNamedProjectAndRefusesAModeByName() throws Exception {
        serving(
                client -> {
                    refused(client, "Moderate", Map.of("name", "x"), "ProjectRequired", Map.of());
                    refused(
                            client,
                            "Moderate",
                            Map.of("project", 7, "name", "x"),
                            "ProjectRequired",
                            Map.of());
                    final Map<String, Object> mode =
                            refusedWith(
                                    client,
                                    "Moderate",
                                    Map.of("project", PROJECT, "name", "x", "mode", "deny"),
                                    "Failed",
                                    "message");
                    assertThat(String.valueOf(mode.get("message"))).contains("project.yml");

                    final Map<String, Object> plain =
                            call(client, "Moderate", Map.of("project", PROJECT, "name", "x"));
                    assertThat(plain).containsOnlyKeys("name", "mode", "held");
                    assertThat(plain.get("held")).isEqualTo(false);
                    for (final Map<String, Object> asPlain :
                            List.<Map<String, Object>>of(
                                    Map.of("project", PROJECT, "name", "x", "mode", ""),
                                    Map.of("project", PROJECT, "name", "x", "mode", 7),
                                    Map.of("project", PROJECT, "name", "x", "held", "true"),
                                    Map.of("project", PROJECT, "name", "x", "task", 7),
                                    Map.of("project", PROJECT, "name", "x", "task", TASK))) {
                        assertThat(call(client, "Moderate", asPlain))
                                .as("Moderate with %s", asPlain)
                                .isEqualTo(plain);
                    }
                    assertThat(
                                    call(
                                            client,
                                            "Moderate",
                                            Map.of("project", PROJECT, "name", "x", "held", true)))
                            .isEqualTo(
                                    Map.of("name", "x", "mode", plain.get("mode"), "held", true));
                    assertThat(
                                    call(
                                            client,
                                            "Moderate",
                                            Map.of("project", PROJECT, "name", 7, "held", false)))
                            .as("a name that is no string is the empty name")
                            .containsEntry("name", "");
                });
    }

    @Test
    void messageMembersListsTheJoinedAndRefusesAProjectWithoutAConversation() throws Exception {
        serving(
                client -> {
                    assertThat(call(client, "MessageMembers", Map.of("project", PROJECT)))
                            .isEqualTo(
                                    Map.of(
                                            "members",
                                            List.of(Map.of("person", "alice", "user", "@alice"))));
                    refused(
                            client,
                            "MessageMembers",
                            Map.of("project", QUIET),
                            "NoConversation",
                            Map.of("project", QUIET));
                    alike(client, "MessageMembers", Map.of("project", 7), Map.of("project", ""));
                    alike(client, "MessageMembers", Map.of(), Map.of("project", ""));
                });
    }

    @Test
    void joinMessagesRefusesASecondJoinWithoutATrueResetAsMemberExists() throws Exception {
        serving(
                client -> {
                    for (final Map<String, Object> again :
                            List.<Map<String, Object>>of(
                                    Map.of("project", PROJECT, "person", "alice"),
                                    Map.of("project", PROJECT, "person", "alice", "reset", false),
                                    Map.of(
                                            "project", PROJECT,
                                            "person", "alice",
                                            "reset", "true"))) {
                        refused(
                                client,
                                "JoinMessages",
                                again,
                                "MemberExists",
                                Map.of("person", "alice", "user", "@alice"));
                    }
                    final Map<String, Object> reset =
                            call(
                                    client,
                                    "JoinMessages",
                                    Map.of("project", PROJECT, "person", "alice", "reset", true));
                    assertThat(reset).containsOnlyKeys("transport", "login", "shown", "invited");
                    alike(
                            client,
                            "JoinMessages",
                            Map.of("project", PROJECT, "person", 7),
                            Map.of("project", PROJECT, "person", ""));
                    alike(
                            client,
                            "JoinMessages",
                            Map.of("project", 7, "person", "bob"),
                            Map.of("project", "", "person", "bob"));
                });
    }

    @Test
    void removeMessageMemberRefusesAnUnknownPersonAsNoSuchMember() throws Exception {
        serving(
                client -> {
                    refused(
                            client,
                            "RemoveMessageMember",
                            Map.of("project", PROJECT, "person", "missing"),
                            "NoSuchMember",
                            Map.of("person", "missing"));
                    alike(
                            client,
                            "RemoveMessageMember",
                            Map.of("project", PROJECT, "person", 7),
                            Map.of("project", PROJECT, "person", ""));
                    alike(
                            client,
                            "RemoveMessageMember",
                            Map.of("project", 7, "person", "missing"),
                            Map.of("project", "", "person", "missing"));
                });
    }

    @Test
    void setUpAdmitAndDismissAnswerAWrongTypedFieldAsAnEmptyOne() throws Exception {
        serving(
                client -> {
                    final Map<String, Object> refusal =
                            refusedWith(
                                    client,
                                    "SetUpMessages",
                                    Map.of("project", "default"),
                                    "ConversationRefused",
                                    "message",
                                    "code");
                    assertThat(((Number) refusal.get("code")).intValue()).isEqualTo(78);
                    alike(client, "SetUpMessages", Map.of("project", 7), Map.of("project", ""));
                    alike(client, "SetUpMessages", Map.of(), Map.of("project", ""));
                    for (final String method : List.of("AdmitMachine", "DismissMachine")) {
                        refusedWith(
                                client,
                                method,
                                Map.of("project", "default", "machine", "host2"),
                                "ConversationRefused",
                                "message",
                                "code");
                        alike(
                                client,
                                method,
                                Map.of("project", PROJECT, "machine", 7),
                                Map.of("project", PROJECT, "machine", ""));
                        alike(
                                client,
                                method,
                                Map.of("project", 7, "machine", "host2"),
                                Map.of("project", "", "machine", "host2"));
                    }
                });
    }

    @Test
    void roomMembersRefusesByNameWhatNoTransportOrRoomAnswers() throws Exception {
        serving(
                client -> {
                    refused(
                            client,
                            "RoomMembers",
                            Map.of("project", PROJECT),
                            "NoTransport",
                            Map.of("project", PROJECT, "transport", "room"));
                    refused(
                            client,
                            "RoomMembers",
                            Map.of("project", QUIET),
                            "NoRoom",
                            Map.of("project", QUIET));
                    refused(
                            client,
                            "RoomMembers",
                            Map.of("project", 7),
                            "NoSuchProject",
                            Map.of("project", ""));
                    alike(client, "RoomMembers", Map.of(), Map.of("project", ""));
                });
    }

    @Test
    void roomMembersPageRefusesAMissingOrWrongTypedFromBeforeItsReading() throws Exception {
        serving(
                client -> {
                    for (final Map<String, Object> bad :
                            List.<Map<String, Object>>of(
                                    Map.of("project", PROJECT, "reading", "0".repeat(32)),
                                    Map.of(
                                            "project",
                                            PROJECT,
                                            "reading",
                                            "0".repeat(32),
                                            "from",
                                            "1"),
                                    Map.of(
                                            "project",
                                            PROJECT,
                                            "reading",
                                            "0".repeat(32),
                                            "from",
                                            1.5))) {
                        assertThat(outcome(client, "RoomMembersPage", bad))
                                .as("RoomMembersPage with %s", bad)
                                .isEqualTo(
                                        Map.of(
                                                "error",
                                                TypedMethods.INVALID_PARAMETER,
                                                "fields",
                                                Map.of("parameter", "from")));
                    }
                    refused(
                            client,
                            "RoomMembersPage",
                            Map.of("project", PROJECT, "reading", "0".repeat(32), "from", 1),
                            "RoomMembersReadingGone",
                            Map.of("project", PROJECT, "reading", "0".repeat(32)));
                    refused(
                            client,
                            "RoomMembersPage",
                            Map.of("project", 7, "reading", 7, "from", 0),
                            "RoomMembersReadingGone",
                            Map.of("project", "", "reading", ""));
                });
    }

    // ---------------------------------------------------------------- the fixture

    /** The mailbox of a task the fixture made. */
    private Mailbox mailboxOf(final String task) {
        return new Mailbox(context.paths().messaging().mailbox(task));
    }

    /** Fails unless the held message left the hold and lies released, to be sent. */
    private static void released(final Mailbox mailbox) {
        assertThat(mailbox.hold().resolve("m-1.json")).as("no longer held").doesNotExist();
        assertThat(mailbox.accepted().resolve("m-1.json")).as("to be sent").isRegularFile();
        assertThat(mailbox.accepted().resolve("m-1.json" + MessageDispatch.RELEASED_SUFFIX))
                .as("marked as a person's release")
                .isRegularFile();
        assertThat(mailbox.rejected().resolve("m-1.json")).as("not refused").doesNotExist();
    }

    /** What the one answer written to the sender of a refused message says. */
    private static String refusalTold(final Mailbox mailbox) throws Exception {
        assertThat(mailbox.hold().resolve("m-1.json")).as("no longer held").doesNotExist();
        assertThat(mailbox.rejected().resolve("m-1.json")).as("refused").isRegularFile();
        assertThat(mailbox.accepted().resolve("m-1.json")).as("not sent").doesNotExist();
        final List<Path> answers = entries(mailbox.feedback());
        assertThat(answers).as("one answer to the sender").hasSize(1);
        final Map<?, ?> answer = (Map<?, ?>) Json.parse(Files.readString(answers.get(0)));
        assertThat(((Map<?, ?>) answer.get("metadata")).get("inReplyToMessageId"))
                .as("about the refused message")
                .isEqualTo("m-1");
        return String.valueOf(((Map<?, ?>) ((List<?>) answer.get("parts")).get(0)).get("text"));
    }

    /** The tasks a Held answer lists, in its order. */
    private static List<String> tasks(final Map<String, Object> held) {
        return ((List<?>) held.get("messages"))
                .stream().map(each -> String.valueOf(((Map<?, ?>) each).get("task"))).toList();
    }

    /** The message a Say wrote, read from where the named task's person writes. */
    private Map<?, ?> written(final Map<String, Object> said) throws Exception {
        final Path written = mailboxOf(TASK).person().resolve(String.valueOf(said.get("message")));
        assertThat(written).as("in the named task's mailbox").isRegularFile();
        return (Map<?, ?>) Json.parse(Files.readString(written));
    }

    /** What a directory holds that is not a dot file, or nothing when it is not there. */
    private static List<Path> entries(final Path directory) throws Exception {
        if (!Files.isDirectory(directory)) {
            return List.of();
        }
        try (java.util.stream.Stream<Path> listed = Files.list(directory)) {
            return listed.filter(each -> !each.getFileName().toString().startsWith(".")).toList();
        }
    }

    /** Records the task as a start of project p records it, so its project is known. */
    private void recorded(final String task) throws Exception {
        recorded(task, PROJECT);
    }

    /** Records the task as a start of the project records it, so its project is known. */
    private void recorded(final String task, final String project) throws Exception {
        final Path runtime = context.paths().tasks().containerState(task);
        final Path record = Files.createDirectories(context.paths().tasks().taskRecord(task));
        Files.writeString(
                record.resolve(org.fuin.porelo.wire.Sidecar.RECORDED_ID), "0123456789abcdef\n");
        new org.fuin.porelo.wire.Sidecar(
                        org.fuin.porelo.wire.Sidecar.VERSION,
                        project,
                        "guarded",
                        runtime.resolve("r.nft").toString(),
                        runtime.resolve("dns.conf").toString(),
                        "/usr/bin/porelo",
                        runtime.toString())
                .writeTo(record.resolve("sidecar.json"));
    }

    private Mailbox mailbox(final String task) throws Exception {
        final Mailbox mailbox = new Mailbox(context.paths().messaging().mailbox(task));
        mailbox.create();
        return mailbox;
    }

    /** Holds an outgoing message of the task for a person, as the pass holds one. */
    private static void hold(final Mailbox mailbox, final String id) throws Exception {
        Files.writeString(
                mailbox.hold().resolve(id + ".json"),
                "{\"messageId\":\"" + id + "\",\"role\":\"ROLE_AGENT\"}");
        new org.fuin.porelo.app.messaging.MessageRecord(mailbox)
                .append(
                        org.fuin.porelo.app.messaging.MessageRecord.HELD,
                        id + ".json",
                        "",
                        "",
                        "held for a person",
                        org.fuin.porelo.app.messaging.MessageRecord.OUT,
                        "");
    }

    private PoreloContext context() throws Exception {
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
        final PoreloContext made =
                new PoreloContext(runner, new PoreloPaths(xdg, dir.resolve("bin")), arguments -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN)
                        .asking(prompt -> passphrase.clone());
        Files.createDirectories(made.vault().path().getParent());
        made.vault().write(Map.of(), passphrase);
        assertThat(made.openerAsking(false, new PrintWriter(Writer.nullWriter())))
                .as("the fixture opens its own vault without a kernel keyring")
                .isPresent();
        final Path adapters = Files.createDirectories(dir.resolve("data/porelo/adapters"));
        final Path adapter = org.fuin.porelo.testing.Adapters.file(adapters, "room");
        Files.writeString(adapter, TransportFixture.standIn(adapter));
        assertThat(adapter.toFile().setExecutable(true)).as("the transport runs").isTrue();
        runner.answering(
                "describe",
                "{"
                        + TransportFixture.SERVICES
                        + "\"scheme\":\"room\",\"poll\":true,\"takes\":[\"login\"],"
                        + "\"lifecycle\":[\"setup\",\"join\",\"part\"]}");
        runner.answering(
                " setup ", "{\"account\":{\"ADMIN\":\"a-1\"},\"secrets\":{\"POLLER\":\"p-1\"}}");
        runner.answering(" join ", "{\"login\":{\"user\":\"@alice\"}}");
        final Path registry = Files.createDirectories(made.paths().projects().projectRegistry());
        final Path talking = dir.resolve("project.yml");
        Files.writeString(
                talking,
                "project:\n  name: p\n  security_class: guarded\nimage:\n  from: ubuntu:24.04\n"
                        + "mail:\n  transports:\n    room: {}\n");
        Files.writeString(registry.resolve(PROJECT), talking + "\n");
        final Path quiet = dir.resolve("quiet.yml");
        Files.writeString(
                quiet,
                "project:\n  name: q\n  security_class: guarded\nimage:\n  from: ubuntu:24.04\n");
        Files.writeString(registry.resolve(QUIET), quiet + "\n");
        final Path writing = dir.resolve("writing.yml");
        Files.writeString(
                writing,
                "project:\n  name: r\n  security_class: guarded\nimage:\n  from: ubuntu:24.04\n"
                        + "mail:\n  peers:\n    reviewer:\n      address: \"local:peer\"\n"
                        + "      trust: vouched\n      per_day: 7\n      mode: prompt\n");
        Files.writeString(registry.resolve(WRITING), writing + "\n");
        Conversations.join(made, ProjectReader.read(talking), "alice", false);
        new Mailbox(made.paths().messaging().mailbox(TASK)).create();
        new Mailbox(made.paths().messaging().mailbox("porelo-q-t")).create();
        return made;
    }
}
