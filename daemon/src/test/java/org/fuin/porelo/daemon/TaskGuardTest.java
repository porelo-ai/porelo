package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.fuin.porelo.app.kernel.TaskIdentity;
import org.fuin.porelo.app.task.TaskCallRules;
import org.fuin.porelo.app.taskstate.TaskIdentities;
import org.fuin.porelo.contracts.base.WireRecord;
import org.fuin.porelo.contracts.daemon.common.TaskSource;
import org.fuin.porelo.contracts.daemon.taskcontrol.ListAnswer;
import org.fuin.porelo.contracts.daemon.taskcontrol.Operation;
import org.fuin.porelo.contracts.daemon.taskcontrol.SourceCheck;
import org.fuin.porelo.contracts.daemon.taskcontrol.SourcesRefused;
import org.fuin.porelo.contracts.daemon.taskcontrol.TailAnswer;
import org.fuin.porelo.contracts.daemon.taskcontrol.Task;
import org.fuin.porelo.contracts.daemon.taskcontrol.TaskControlRoutes;
import org.fuin.porelo.contracts.daemon.taskcontrol.TaskControlServer;
import org.fuin.porelo.contracts.http.Allowed;
import org.fuin.porelo.contracts.http.Answers;
import org.fuin.porelo.contracts.http.Call;
import org.fuin.porelo.contracts.http.CallFailedException;
import org.fuin.porelo.contracts.http.Caller;
import org.fuin.porelo.contracts.http.CallerSource;
import org.fuin.porelo.contracts.http.ContractException;
import org.fuin.porelo.contracts.http.HttpServer;
import org.fuin.porelo.contracts.http.Limits;
import org.fuin.porelo.contracts.http.Peer;
import org.fuin.porelo.core.project.McpEndpoint;
import org.fuin.porelo.testing.DaemonClient;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * What a call on a task's socket may reach, asked over a real socket: an agent's container holds
 * the other end, so what it is not allowed must reach no handler and look as if it did not exist.
 */
class TaskGuardTest {

    private static final String LEAD = "porelo-uc-lead";

    private static final String CHILD = "porelo-uc-child";

    private static final String OTHER = "porelo-uc-other";

    @TempDir Path dir;

    /** What the project's file allows now. */
    private volatile McpEndpoint endpoint = allowing("Stop", "Tail", "List", "Remove", "Agents");

    /** Whom the socket's connections are of. */
    private volatile Caller caller = Callers.task(LEAD);

    /** Who the socket says calls, asked for every call. */
    private CallerSource callers = (channel, call) -> caller;

    /** Runs inside every handler, before it answers. */
    private volatile Runnable inside = () -> {};

    /** The calls that reached the daemon's handlers, by name. */
    private final List<String> ran = new CopyOnWriteArrayList<>();

    private final Map<String, WireRecord> answers = new HashMap<>();

    private static McpEndpoint allowing(final String... calls) {
        return new McpEndpoint(List.of(calls), Map.of(), 2, 60, List.of());
    }

    @FunctionalInterface
    private interface Asking {
        void with(DaemonClient client) throws IOException;
    }

    private void serving(final Asking asking) throws IOException {
        serving(Map.of(), Map.of(), asking);
    }

    private void serving(
            final Map<String, TaskGuard.Rule> own,
            final Map<String, TaskGuard.Cut> cuts,
            final Asking asking)
            throws IOException {
        final DaemonContracts contracts =
                new DaemonContracts(
                        new TaskGuard(
                                Callers.task(LEAD),
                                () -> endpoint,
                                (task, now, operation) -> now.methods().contains(operation.call()),
                                new TaskCallRules(new Tasks()),
                                own,
                                cuts));
        // Agents is the person's alone here, though the file names it.
        contracts.<Operation>add(
                guard ->
                        TaskControlRoutes.of(
                                handlers(),
                                operation ->
                                        operation == Operation.AGENTS
                                                ? Allowed.OWNER
                                                : Allowed.OWNER_OR_TASK,
                                guard));
        final Path socket = dir.resolve("task.sock");
        try (HttpServer server =
                        HttpServer.bind(
                                new HttpServer.Settings(
                                        socket,
                                        contracts.routes(),
                                        callers,
                                        null,
                                        () ->
                                                DaemonDocument.of(
                                                        contracts.routes(), Callers.task(LEAD)),
                                        Limits.LARGEST_ANSWER,
                                        Limits.LARGEST_ANSWER,
                                        line -> {}));
                DaemonClient client = new DaemonClient(socket)) {
            Thread.ofVirtual().start(server);
            asking.with(client);
        }
    }

    /** Two tasks of the caller's project, the lead's child and one another task started. */
    private static final class Tasks implements TaskCallRules.Tasks {

        @Override
        public TaskIdentities.Result lookup(final String task, final @Nullable String project) {
            return List.of(LEAD, CHILD, OTHER).contains(task)
                    ? new TaskIdentities.Found(
                            new TaskIdentity(
                                    TaskIdentity.Format.values()[0],
                                    "uc",
                                    task,
                                    task,
                                    "a".repeat(64)))
                    : new TaskIdentities.Refused(TaskIdentities.Reason.values()[0], task);
        }

        @Override
        public @Nullable String parentOf(final String container) {
            return switch (container) {
                case CHILD -> LEAD;
                case OTHER -> CHILD;
                default -> null;
            };
        }
    }

    /** Every handler of the contract: each notes its call and answers what the test set. */
    private TaskControlServer handlers() {
        return (TaskControlServer)
                Proxy.newProxyInstance(
                        TaskControlServer.class.getClassLoader(),
                        new Class<?>[] {TaskControlServer.class},
                        (proxy, method, arguments) -> handled(method, arguments));
    }

    @SuppressWarnings("unchecked") // the generated handler's own answers
    private @Nullable Object handled(final Method method, final Object[] arguments)
            throws IOException {
        final String name =
                Character.toUpperCase(method.getName().charAt(0)) + method.getName().substring(1);
        // As a real handler does: what cannot be read is refused before anything runs.
        ((Call<?>) arguments[0]).request();
        ran.add(name);
        inside.run();
        final WireRecord answer = answers.get(name);
        if (answer == null) {
            throw new IllegalStateException("The test set no answer of " + name);
        }
        if (method.getReturnType() == void.class) {
            ((Answers<WireRecord>) arguments[1]).last(answer);
            return null;
        }
        return answer;
    }

    private static void refused(
            final DaemonClient client,
            final String call,
            final Map<String, Object> members,
            final String error) {
        assertThatThrownBy(() -> client.call(call, members))
                .as(call + " " + members)
                .isInstanceOfSatisfying(
                        ContractException.class, ex -> assertThat(ex.error()).isEqualTo(error));
    }

    @Test
    void aCallTheFileDoesNotNameIsAnsweredAsOneThatDoesNotExist() throws IOException {
        endpoint = allowing("List");
        serving(
                client -> {
                    final List<String> said = new ArrayList<>();
                    for (final String path :
                            List.of("TaskControl/Stop", "TaskControl/Agents", "TaskControl/None")) {
                        assertThatThrownBy(() -> client.call(path, Map.of("task", CHILD)))
                                .isInstanceOfSatisfying(
                                        ContractException.class,
                                        ex ->
                                                said.add(
                                                        ex.status()
                                                                + ex.error()
                                                                + ex.parameters()
                                                                        .toString()
                                                                        .replace(path, "")));
                    }
                    assertThat(said).hasSize(3);
                    assertThat(said.stream().distinct())
                            .as("nothing tells one that is withheld from one that never was")
                            .hasSize(1);
                    assertThat(said.getFirst()).startsWith("404MethodNotFound");
                    assertThat(client.described()).containsExactly("List");
                });
        assertThat(ran).isEmpty();
    }

    @Test
    void whatIsThePersonsAloneIsNotCarriedThoughTheFileNamesIt() throws IOException {
        serving(
                client -> {
                    refused(client, "Agents", Map.of(), "MethodNotFound");
                    assertThat(client.described())
                            .containsExactlyInAnyOrder("List", "Remove", "Stop", "Tail");
                });
        assertThat(ran).isEmpty();
    }

    @Test
    void aFileThatChangesHoldsFromTheNextCallAndTheNextDescription() throws IOException {
        answers.put("List", RecordOf.of(ListAnswer.class, Map.of()));
        serving(
                client -> {
                    client.call("List", Map.of());
                    endpoint = allowing("Tail");

                    refused(client, "List", Map.of(), "MethodNotFound");
                    assertThat(client.described()).containsExactly("Tail");
                });
        assertThat(ran).containsExactly("List");
    }

    @Test
    void aConnectionThatIsNotATasksReachesNothingHere() throws IOException {
        caller = Callers.PERSON;
        serving(client -> refused(client, "List", Map.of(), "MethodNotFound"));
        assertThat(ran).isEmpty();
    }

    @Test
    void aRunningCallIsAnsweredAndARetiredSocketsNextCallReachesNoHandler() throws Exception {
        final McpTaskSockets.TaskCallers source =
                new McpTaskSockets.TaskCallers(
                        channel -> new Peer(1000, 123, true),
                        Callers.task(LEAD),
                        () -> "id",
                        () -> true,
                        "id");
        callers = source;
        answers.put("List", RecordOf.of(ListAnswer.class, Map.of()));
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        inside =
                () -> {
                    entered.countDown();
                    try {
                        release.await(10, TimeUnit.SECONDS);
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                    }
                };
        serving(
                client -> {
                    final CompletableFuture<Map<String, Object>> running =
                            CompletableFuture.supplyAsync(
                                    () -> {
                                        try {
                                            return client.call("List", Map.of());
                                        } catch (IOException ex) {
                                            throw new UncheckedIOException(ex);
                                        }
                                    });
                    try {
                        assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
                    } catch (InterruptedException ex) {
                        throw new IOException(ex);
                    }
                    source.retire();
                    release.countDown();

                    assertThat(running.orTimeout(10, TimeUnit.SECONDS).join())
                            .as("the running call ends as it began")
                            .containsKey("tasks");
                    assertThatThrownBy(() -> client.call("List", Map.of()))
                            .as("the next one is answered nothing")
                            .isInstanceOf(CallFailedException.class);
                });
        assertThat(ran).containsExactly("List");
    }

    @Test
    void anotherTasksCallIsRefusedBeforeTheRequestIsRead() throws IOException {
        serving(
                client -> {
                    // A malformed member would otherwise tell which names exist.
                    final Map<String, Object> malformed =
                            Map.of("task", OTHER, "force", "not a flag", "unknown", 1);
                    refused(client, "Remove", malformed, "NotItsOwn");
                    refused(client, "Remove", Map.of("force", true), "NotItsOwn");
                    refused(client, "Remove", Map.of("task", 7), "NotItsOwn");
                    refused(client, "Remove", Map.of("task", "porelo-other-x"), "NotItsOwn");
                    refused(
                            client,
                            "Remove",
                            Map.of("task", CHILD, "force", "not a flag"),
                            "InvalidParameter");
                });
        assertThat(ran).as("not one of them reached the daemon").isEmpty();
    }

    @Test
    void aTaskStopsItsChildrenAloneAndReadsItselfToo() throws IOException {
        answers.put(
                "Stop",
                RecordOf.of(
                        org.fuin.porelo.contracts.daemon.taskcontrol.StopAnswer.class,
                        Map.of("outcome", "STOPPED")));
        answers.put("Tail", RecordOf.of(TailAnswer.class, Map.of("of", "log")));
        serving(
                client -> {
                    assertThat(client.call("Stop", Map.of("task", CHILD)))
                            .containsEntry("outcome", "STOPPED");
                    refused(client, "Stop", Map.of("task", LEAD), "NotItsOwn");
                    assertThat(client.call("Tail", Map.of("task", LEAD, "log", "task.log")))
                            .containsEntry("of", "log");
                });
        assertThat(ran).containsExactly("Stop", "Tail");
    }

    @Test
    void noAnswerCarriesTheAddressOfThePersonsSource() throws IOException {
        final String address = "ssh://git@forge.example/secret/repo";
        final TaskSource source =
                RecordOf.of(
                        TaskSource.class,
                        Map.of("directory", "/workspace/lib", "address", address));
        final Task task =
                RecordOf.of(
                        Task.class,
                        Map.of(
                                "name",
                                LEAD,
                                "sources",
                                List.of(source),
                                "startDetail",
                                "cloned " + address));
        answers.put("List", RecordOf.of(ListAnswer.class, Map.of("tasks", List.of(task))));
        serving(
                client ->
                        assertThat(client.call("List", Map.of()).toString())
                                .contains("/workspace/lib")
                                .doesNotContain("forge.example"));
    }

    @Test
    void noRefusalCarriesTheAddressOfThePersonsSource() throws IOException {
        final String address = "ssh://git@forge.example/secret/repo";
        inside =
                () -> {
                    throw new SourcesRefused(
                            List.of(
                                    SourceCheck.builder()
                                            .directory("/workspace/lib")
                                            .outcome("UNREACHABLE")
                                            .detail("no answer from " + address)
                                            .address(address)
                                            .build()));
                };
        serving(
                client ->
                        assertThatThrownBy(() -> client.call("List", Map.of()))
                                .isInstanceOfSatisfying(
                                        ContractException.class,
                                        ex -> {
                                            assertThat(ex.error()).isEqualTo("SourcesRefused");
                                            assertThat(ex.status()).isEqualTo(409);
                                            assertThat(ex.parameters().toString())
                                                    .contains("/workspace/lib")
                                                    .doesNotContain("forge.example");
                                        }));
    }

    @Test
    void aCutIsMadeWhereTheSectionTheCallWasLetInByIsBound() throws IOException {
        // The cuts of List and Watch read the section as they are made.
        answers.put("List", RecordOf.of(ListAnswer.class, Map.of()));
        final AtomicReference<@Nullable McpEndpoint> bound = new AtomicReference<>();
        serving(
                Map.of(),
                Map.of(
                        "List",
                        (task, to) -> {
                            bound.set(TaskGuard.ALLOWED.get());
                            return only(to);
                        }),
                client -> assertThat(client.call("List", Map.of())).containsKey("tasks"));
        assertThat(bound.get()).isSameAs(endpoint);
    }

    @Test
    void aCallWithARuleOfItsOwnRunsOnlyWhereTheRuleHandsItOnAndWithTheCutsAnswers()
            throws IOException {
        answers.put("List", RecordOf.of(ListAnswer.class, Map.of("unrecognized", List.of("x"))));
        final AtomicReference<@Nullable McpEndpoint> bound = new AtomicReference<>();
        final boolean[] admits = {false};
        final TaskGuard.Rule rule =
                (task, call, to, handler) -> {
                    bound.set(TaskGuard.ALLOWED.get());
                    if (admits[0]) {
                        handler.handle(call, to);
                    } else {
                        throw new ContractException("NotRunning", 409, Map.of());
                    }
                };
        final TaskGuard.Cut nothing =
                (task, to) ->
                        new Answers<>() {
                            @Override
                            public boolean streaming() {
                                return to.streaming();
                            }

                            @Override
                            public void more(final WireRecord answer) throws IOException {
                                to.more(RecordOf.of(ListAnswer.class, Map.of()));
                            }

                            @Override
                            public void last(final WireRecord answer) throws IOException {
                                to.last(RecordOf.of(ListAnswer.class, Map.of()));
                            }

                            @Override
                            public boolean open() {
                                return to.open();
                            }
                        };
        serving(
                Map.of("List", rule),
                Map.of("List", nothing),
                client -> {
                    refused(client, "List", Map.of(), "NotRunning");
                    assertThat(ran).isEmpty();
                    admits[0] = true;
                    assertThat(client.call("List", Map.of()))
                            .containsEntry("unrecognized", List.of());
                });
        assertThat(ran).containsExactly("List");
        assertThat(bound.get()).as("the section the call was let in by").isSameAs(endpoint);
    }

    @SuppressWarnings("unchecked") // every answer is a record
    private static Answers<WireRecord> only(final Answers<? super WireRecord> to) {
        return (Answers<WireRecord>) to;
    }
}
