package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.contracts.http.ContractException;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.runtime.recording.RecordingRuntime;
import org.fuin.porelo.testing.DaemonClient;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * What the task methods answer for each shape of call a client can send, over the person's socket
 * on a machine without tasks: a change to how a method reads its fields keeps every one of these
 * answers, the order of its refusals included.
 *
 * <p>The harm guarded: a call refused that was answered before, or answered that was refused; a
 * malformed call told a different error than before, so a client's handling of it breaks; and a
 * refusal that names a task or a log before it judged the call's fields, given up for one that
 * names a field.
 */
class TaskRequestsPinTest {

    private static final String TASK = "porelo-uc-work";
    private static final String INVALID = "InvalidParameter";

    @TempDir Path dir;

    private final FakeCommandRunner runner = new FakeCommandRunner();

    private final RecordingRuntime runtime = new RecordingRuntime();

    private PoreloContext context() {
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
        return new PoreloContext(runner, new PoreloPaths(xdg, dir.resolve("bin")), args -> 0)
                .withRuntimes(settings -> runtime);
    }

    private interface Calls {
        void with(DaemonClient client) throws Exception;
    }

    private void serving(final Calls calls) throws Exception {
        try (DaemonSocket server = PoreloDaemon.serving(context(), dir.resolve("porelod.sock"))) {
            Thread.ofVirtual().start(server);
            try (DaemonClient client = new DaemonClient(server.socket())) {
                calls.with(client);
            }
        }
    }

    /** The answer to a call: its reply, or the error's name and fields, numbers as text. */
    private static Map<String, Object> answer(
            final DaemonClient client, final String method, final Map<String, Object> fields) {
        try {
            return client.answer(method, fields);
        } catch (final ContractException ex) {
            final Map<String, Object> said = new LinkedHashMap<>();
            said.put("error", ex.error());
            ex.parameters().forEach((key, value) -> said.put(key, String.valueOf(value)));
            return said;
        }
    }

    private static Map<String, Object> error(final String name, final Object... fields) {
        final Map<String, Object> said = new LinkedHashMap<>();
        said.put("error", name.contains(".") ? name : name);
        for (int i = 0; i < fields.length; i += 2) {
            said.put(String.valueOf(fields[i]), String.valueOf(fields[i + 1]));
        }
        return said;
    }

    private static Map<String, Object> invalid(final String field) {
        return error(INVALID, "parameter", field);
    }

    /**
     * A refusal naming one of these fields: which one of several wrong ones comes first is open.
     */
    private static void oneOf(final Map<String, Object> refused, final String... fields) {
        assertThat(java.util.stream.Stream.of(fields).map(TaskRequestsPinTest::invalid))
                .contains(refused);
    }

    private static Map<String, Object> fields(final Object... pairs) {
        final Map<String, Object> fields = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            fields.put(String.valueOf(pairs[i]), pairs[i + 1]);
        }
        return fields;
    }

    /** A reply with every value as text, as {@link #answer} gives an error's fields. */
    private static Map<String, Object> said(final Map<String, Object> answer) {
        final Map<String, Object> said = new LinkedHashMap<>();
        answer.forEach((key, value) -> said.put(key, String.valueOf(value)));
        return said;
    }

    @Test
    void aTaskSentAsNoStringOrLeftOutIsRefusedAndAnEmptyOneIsAnsweredAsNoTask() throws Exception {
        final Map<String, Map<String, Object>> expected = new LinkedHashMap<>();
        for (final String method :
                List.of(
                        "Usage",
                        "Result",
                        "RefreshTask",
                        "WorkHeld",
                        "HandIns",
                        "TakeBack",
                        "LogArchive")) {
            expected.put(method, error("NoSuchTask", "task", ""));
        }
        expected.put("Logs", fields("logs", "[]"));
        expected.put(
                "Stop",
                fields("outcome", "NOT_A_TASK", "helpers", "0", "surviving", "[]", "detail", ""));
        expected.put(
                "Remove",
                fields(
                        "outcome",
                        "NOT_A_TASK",
                        "work",
                        "",
                        "rescuedRef",
                        "",
                        "removed",
                        "false",
                        "detail",
                        "",
                        "discarded",
                        "0"));
        expected.put("Label", fields("outcome", "NOT_A_TASK", "label", ""));
        serving(
                client -> {
                    expected.forEach(
                            (method, answered) -> {
                                assertThat(answer(client, method, fields("task", 7)))
                                        .as("%s with a task that is a number", method)
                                        .isEqualTo(invalid("task"));
                                // TakeBack takes a name too, which a well-typed call sends.
                                final Map<String, Object> empty =
                                        "TakeBack".equals(method)
                                                ? fields("task", "", "name", "")
                                                : fields("task", "");
                                assertThat(said(answer(client, method, empty)))
                                        .as("%s with an empty task", method)
                                        .isEqualTo(answered);
                                assertThat(answer(client, method, fields()))
                                        .as("%s without a task", method)
                                        .isEqualTo(invalid("task"));
                            });
                    assertThat(answer(client, "LogArchive", fields("task", "nobody")))
                            .isEqualTo(error("NoSuchTask", "task", "nobody"));
                });
    }

    @Test
    void aFlagOrTextSentAsAnotherTypeIsRefusedNamingItAndNothingActs() throws Exception {
        // A running task that holds no work: Remove refuses it unless forced or rescued.
        runningTask();
        new org.fuin.porelo.wire.TaskProfile(
                        org.fuin.porelo.wire.TaskProfile.VERSION,
                        "alpha",
                        org.fuin.porelo.wire.TaskMode.UNATTENDED,
                        "work",
                        null,
                        "2026-11-08T00:00:00Z",
                        "deny",
                        null,
                        null,
                        null,
                        null,
                        0,
                        null)
                .writeTo(
                        java.nio.file.Files.createDirectories(
                                context().paths().tasks().containerState(TASK)));
        final Map<String, Object> stillRunning =
                fields(
                        "outcome",
                        "STILL_RUNNING",
                        "work",
                        "",
                        "rescuedRef",
                        "",
                        "removed",
                        "false",
                        "detail",
                        "",
                        "discarded",
                        "0");
        serving(
                client -> {
                    assertThat(said(answer(client, "Remove", fields("task", TASK))))
                            .as("a running task, neither forced nor rescued")
                            .isEqualTo(stillRunning);
                    final Map<Map<String, Object>, String> refused = new LinkedHashMap<>();
                    refused.put(fields("force", "true"), "force");
                    refused.put(fields("rescue", "true"), "rescue");
                    refused.put(fields("rescue", "true", "force", "true"), "rescue");
                    refused.put(fields("force", 1, "rescue", 1), "rescue");
                    refused.put(fields("force", List.of(true)), "force");
                    refused.forEach(
                            (flags, field) -> {
                                final Map<String, Object> call =
                                        new LinkedHashMap<>(fields("task", TASK));
                                call.putAll(flags);
                                assertThat(answer(client, "Remove", call))
                                        .as("%s", flags)
                                        .isEqualTo(invalid(field));
                            });
                    final Map<String, Object> neither =
                            fields("task", TASK, "force", false, "rescue", false);
                    assertThat(said(answer(client, "Remove", neither)))
                            .as("false asks for neither")
                            .isEqualTo(stillRunning);
                    assertThat(runtime.state().asked)
                            .as("nothing stopped and nothing removed")
                            .noneMatch(
                                    line ->
                                            line.startsWith("stop ")
                                                    || line.startsWith("remove ")
                                                    || line.startsWith("forceRemove "));
                    assertThat(runtime.state().tasks.get(TASK))
                            .as("the task is still there, running")
                            .isNotNull()
                            .extracting(held -> held.running)
                            .isEqualTo(true);
                    assertThat(
                                    answer(
                                            client,
                                            "LogArchive",
                                            fields("task", "nobody", "withAgentOutput", "yes")))
                            .isEqualTo(invalid("withAgentOutput"));
                    assertThat(answer(client, "Label", fields("task", TASK, "label", "caption")))
                            .as("a caption a recorded task takes")
                            .isEqualTo(Map.of("outcome", "LABELLED", "label", "caption"));
                    final Map<String, Object> cleared = Map.of("outcome", "CLEARED", "label", "");
                    assertThat(answer(client, "Label", fields("task", TASK, "label", 7)))
                            .as("a label that is a number is refused, and the caption stays")
                            .isEqualTo(invalid("label"));
                    assertThat(answer(client, "Label", fields("task", TASK, "label", "")))
                            .isEqualTo(cleared);
                    assertThat(answer(client, "Label", fields("task", TASK))).isEqualTo(cleared);
                });
    }

    @Test
    void aPanicWithDryRunGivenAsTextIsRefusedAndNeverARealRun() throws Exception {
        serving(
                client -> {
                    assertThat(answer(client, "Panic", fields("dryRun", true)))
                            .as("a dry run")
                            .containsEntry("previewed", true);
                    assertThat(answer(client, "Panic", fields("dryRun", "true")))
                            .as("dryRun \"true\" is no boolean: refused, not run")
                            .isEqualTo(invalid("dryRun"));
                    assertThat(answer(client, "Panic", fields()))
                            .as("without dryRun, a real run")
                            .containsEntry("previewed", false);
                });
    }

    @Test
    void aLockNamingAVaultThatIsNoStringIsRefusedNamingTheVault() throws Exception {
        serving(
                client -> {
                    final Map<String, Object> empty = answer(client, "Lock", fields("vault", ""));
                    assertThat(empty).as("no vault this daemon owns").containsKey("error");
                    assertThat(answer(client, "Lock", fields("vault", 7)))
                            .isEqualTo(invalid("vault"));
                    assertThat(answer(client, "Lock", fields("vault", List.of())))
                            .isEqualTo(invalid("vault"));
                });
    }

    @Test
    void recordsRefusesNamingWhatIsWrong() throws Exception {
        serving(
                client -> {
                    oneOf(answer(client, "Records", fields()), "project", "since");
                    oneOf(
                            answer(client, "Records", fields("project", 7, "since", "x")),
                            "project",
                            "since");
                    oneOf(
                            answer(client, "Records", fields("project", "", "from", "x")),
                            "project",
                            "since",
                            "from");
                    oneOf(
                            answer(
                                    client,
                                    "Records",
                                    fields("project", "uc", "since", "x", "from", "x")),
                            "since",
                            "from");
                    oneOf(
                            answer(
                                    client,
                                    "Records",
                                    fields("project", "uc", "since", 2026, "from", "x")),
                            "since",
                            "from");
                    assertThat(
                                    answer(
                                            client,
                                            "Records",
                                            fields(
                                                    "project",
                                                    "uc",
                                                    "since",
                                                    "2026-01-01",
                                                    "from",
                                                    "x")))
                            .isEqualTo(invalid("from"));
                    assertThat(
                                    answer(
                                            client,
                                            "Records",
                                            fields(
                                                    "project",
                                                    "uc",
                                                    "since",
                                                    "2026-01-01",
                                                    "from",
                                                    Map.of(
                                                            "asOf",
                                                            "not a time",
                                                            "startedAt",
                                                            "",
                                                            "task",
                                                            ""))))
                            .isEqualTo(invalid("from"));
                    oneOf(
                            answer(
                                    client,
                                    "Records",
                                    fields(
                                            "project",
                                            "uc",
                                            "since",
                                            "2026-01-01",
                                            "from",
                                            Map.of(
                                                    "asOf",
                                                    "2026-01-01T00:00:00Z",
                                                    "startedAt",
                                                    7,
                                                    "task",
                                                    ""))),
                            "from.startedAt");
                });
    }

    @Test
    void recordCallsRefusesNamingWhatIsWrong() throws Exception {
        serving(
                client -> {
                    oneOf(
                            answer(client, "RecordCalls", fields()),
                            "project",
                            "task",
                            "startedAt",
                            "from");
                    oneOf(
                            answer(client, "RecordCalls", fields("project", "", "from", "x")),
                            "project",
                            "task",
                            "startedAt",
                            "from");
                    oneOf(
                            answer(client, "RecordCalls", fields("project", "uc")),
                            "task",
                            "startedAt",
                            "from");
                    assertThat(
                                    answer(
                                            client,
                                            "RecordCalls",
                                            fields(
                                                    "project",
                                                    "uc",
                                                    "task",
                                                    TASK,
                                                    "startedAt",
                                                    "2026-01-01T00:00:00Z",
                                                    "from",
                                                    "1")))
                            .isEqualTo(invalid("from"));
                    assertThat(
                                    answer(
                                            client,
                                            "RecordCalls",
                                            fields(
                                                    "project",
                                                    "uc",
                                                    "task",
                                                    TASK,
                                                    "startedAt",
                                                    "2026-01-01T00:00:00Z",
                                                    "from",
                                                    1.5)))
                            .isEqualTo(invalid("from"));
                    assertThat(
                                    answer(
                                            client,
                                            "RecordCalls",
                                            fields(
                                                    "project",
                                                    "uc",
                                                    "task",
                                                    TASK,
                                                    "startedAt",
                                                    "2026-01-01T00:00:00Z",
                                                    "updatedAt",
                                                    7,
                                                    "from",
                                                    0)))
                            .as("an updatedAt of another type")
                            .isEqualTo(invalid("updatedAt"));
                    assertThat(
                                    answer(
                                            client,
                                            "RecordCalls",
                                            fields(
                                                    "project",
                                                    "uc",
                                                    "task",
                                                    TASK,
                                                    "startedAt",
                                                    "2026-01-01T00:00:00Z",
                                                    "from",
                                                    0)))
                            .as("a record that is not stored")
                            .isEqualTo(error("RecordChanged", "task", TASK));
                });
    }

    @Test
    void shownRefusesAnUnknownFieldFirstThenATaskThatIsNoTasksName() throws Exception {
        serving(
                client -> {
                    assertThat(answer(client, "Shown", fields("task", 7, "zz", 1, "aa", 1)))
                            .as("the first unknown field by name, before the task")
                            .isEqualTo(invalid("aa"));
                    assertThat(answer(client, "Shown", fields())).isEqualTo(invalid("task"));
                    assertThat(answer(client, "Shown", fields("task", 7)))
                            .isEqualTo(invalid("task"));
                    assertThat(answer(client, "Shown", fields("task", "../" + TASK)))
                            .isEqualTo(invalid("task"));
                    assertThat(answer(client, "Shown", fields("task", TASK)))
                            .as("a task that showed nothing")
                            .isEqualTo(Map.of("drafts", List.of()));
                });
    }

    @Test
    void shownContentRefusesInTheOrderUnknownTaskNumberOffset() throws Exception {
        serving(
                client -> {
                    assertThat(
                                    answer(
                                            client,
                                            "ShownContent",
                                            fields("task", 7, "number", "x", "extra", 1)))
                            .isEqualTo(invalid("extra"));
                    assertThat(answer(client, "ShownContent", fields("task", 7, "number", "x")))
                            .isEqualTo(invalid("task"));
                    assertThat(answer(client, "ShownContent", fields("task", TASK)))
                            .isEqualTo(invalid("number"));
                    assertThat(
                                    answer(
                                            client,
                                            "ShownContent",
                                            fields("task", TASK, "number", "1", "offset", -1)))
                            .isEqualTo(invalid("number"));
                    assertThat(answer(client, "ShownContent", fields("task", TASK, "number", 1.5)))
                            .isEqualTo(invalid("number"));
                    assertThat(
                                    answer(
                                            client,
                                            "ShownContent",
                                            fields("task", TASK, "number", 1, "offset", -1)))
                            .isEqualTo(invalid("offset"));
                    assertThat(
                                    answer(
                                            client,
                                            "ShownContent",
                                            fields("task", TASK, "number", 1, "offset", "0")))
                            .isEqualTo(invalid("offset"));
                    assertThat(answer(client, "ShownContent", fields("task", TASK, "number", 1)))
                            .isEqualTo(error("NoSuchDraft", "task", TASK, "number", 1));
                    assertThat(
                                    answer(
                                            client,
                                            "ShownContent",
                                            fields("task", TASK, "number", 1, "offset", 0)))
                            .isEqualTo(error("NoSuchDraft", "task", TASK, "number", 1));
                });
    }

    @Test
    void reportsRefusesInTheOrderUnknownTaskAfter() throws Exception {
        serving(
                client -> {
                    assertThat(answer(client, "Reports", fields("task", 7, "x", 1)))
                            .isEqualTo(invalid("x"));
                    assertThat(answer(client, "Reports", fields("task", 7, "after", -1)))
                            .isEqualTo(invalid("task"));
                    assertThat(answer(client, "Reports", fields("task", TASK, "after", -1)))
                            .isEqualTo(invalid("after"));
                    assertThat(answer(client, "Reports", fields("task", TASK, "after", "1")))
                            .isEqualTo(invalid("after"));
                    final Map<String, Object> none =
                            answer(client, "Reports", fields("task", TASK));
                    assertThat(none).as("a task that reported nothing").doesNotContainKey("error");
                    assertThat(answer(client, "Reports", fields("task", TASK, "after", 0)))
                            .isEqualTo(none);
                });
    }

    @Test
    void verifySignatureRefusesInTheOrderServiceProjectTheBytesThenTheOperation() throws Exception {
        serving(
                client -> {
                    assertThat(answer(client, "VerifySignature", fields()))
                            .isEqualTo(invalid("service"));
                    assertThat(
                                    answer(
                                            client,
                                            "VerifySignature",
                                            fields("service", 7, "project", 7)))
                            .isEqualTo(invalid("service"));
                    assertThat(
                                    answer(
                                            client,
                                            "VerifySignature",
                                            fields("service", "review", "project", 7)))
                            .isEqualTo(invalid("project"));
                    assertThat(
                                    answer(
                                            client,
                                            "VerifySignature",
                                            fields(
                                                    "service",
                                                    "review",
                                                    "project",
                                                    "uc",
                                                    "bytes",
                                                    "!!",
                                                    "signature",
                                                    "!!")))
                            .as("a project with no file here, then bytes that are no base64")
                            .isEqualTo(invalid("bytes"));
                    assertThat(
                                    answer(
                                            client,
                                            "VerifySignature",
                                            fields(
                                                    "service",
                                                    "review",
                                                    "project",
                                                    "uc",
                                                    "bytes",
                                                    "AAAA",
                                                    "signature",
                                                    "!!")))
                            .isEqualTo(invalid("signature"));
                    assertThat(
                                    answer(
                                            client,
                                            "VerifySignature",
                                            fields(
                                                    "service",
                                                    "review",
                                                    "project",
                                                    "uc",
                                                    "bytes",
                                                    "AAAA",
                                                    "signature",
                                                    "AAAA")))
                            .as("both read, and nothing says what is to be called")
                            .isEqualTo(invalid("operation"));
                });
    }

    @Test
    void logBeforeRefusesNamingWhatIsWrongBeforeAMissingLog() throws Exception {
        serving(
                client -> {
                    final Map<String, Object> good =
                            fields(
                                    "task", TASK, "log", "agent", "of", "x", "before", 0, "lines",
                                    1);
                    oneOf(
                            answer(client, "LogBefore", with(good, "lines", 0, "before", "x")),
                            "lines",
                            "before");
                    assertThat(answer(client, "LogBefore", with(good, "lines", 1001)))
                            .isEqualTo(invalid("lines"));
                    assertThat(answer(client, "LogBefore", with(good, "lines", "1")))
                            .isEqualTo(invalid("lines"));
                    assertThat(answer(client, "LogBefore", with(good, "lines", 1L << 33)))
                            .isEqualTo(invalid("lines"));
                    oneOf(
                            answer(client, "LogBefore", with(good, "before", -1, "of", 7)),
                            "before",
                            "of");
                    assertThat(answer(client, "LogBefore", with(good, "before", "0")))
                            .isEqualTo(invalid("before"));
                    assertThat(answer(client, "LogBefore", with(good, "of", 7)))
                            .isEqualTo(invalid("of"));
                    assertThat(answer(client, "LogBefore", good))
                            .as("a log that is not there")
                            .isEqualTo(error("NoSuchLog", "task", TASK, "log", "agent"));
                    assertThat(answer(client, "LogBefore", with(good, "formatted", "yes")))
                            .isEqualTo(invalid("formatted"));
                    oneOf(
                            answer(client, "LogBefore", with(good, "task", 7, "log", 7)),
                            "task",
                            "log");
                    assertThat(answer(client, "LogBefore", with(good, "log", 7)))
                            .isEqualTo(invalid("log"));
                });
    }

    @Test
    void aWrongFieldIsAnsweredBeforeATaskOrLogMissing() throws Exception {
        // The call is read before anything is looked up: a malformed one is told so first.
        serving(
                client -> {
                    assertThat(
                                    answer(
                                            client,
                                            "Tail",
                                            fields("task", TASK, "log", "agent", "last", "x")))
                            .isEqualTo(invalid("last"));
                    assertThat(answer(client, "Tail", fields("task", TASK, "log", "agent")))
                            .isEqualTo(error("NoSuchLog", "task", TASK, "log", "agent"));
                    assertThat(answer(client, "Screen", fields("task", TASK, "last", "x")))
                            .isEqualTo(invalid("last"));
                    assertThat(answer(client, "Screen", fields("task", TASK)))
                            .isEqualTo(error("NoSuchTask", "task", TASK));
                    oneOf(
                            answer(
                                    client,
                                    "ScreenBefore",
                                    fields("task", "nobody", "lines", 0, "before", "x")),
                            "lines",
                            "before",
                            "of");
                    assertThat(
                                    answer(
                                            client,
                                            "ScreenBefore",
                                            fields(
                                                    "task", "nobody", "lines", 1, "before", 0, "of",
                                                    "x")))
                            .isEqualTo(error("NoSuchTask", "task", "nobody"));
                    oneOf(
                            answer(
                                    client,
                                    "HandIn",
                                    fields(
                                            "task", TASK, "bytes", "x", "offset", "x", "part",
                                            "!!")),
                            "name",
                            "bytes",
                            "sha256",
                            "offset",
                            "part");
                });
    }

    @Test
    void theTasksOwnMethodsAnswerAWrongFieldBeforeThePersonNotItsOwn() throws Exception {
        // Read strictly first, as every method is; an unknown field is refused by those that take
        // none, and a well-formed call from the person is not its own.
        serving(
                client -> {
                    assertThat(answer(client, "Report", fields("task", TASK, "extra", 1)))
                            .isEqualTo(invalid("extra"));
                    assertThat(answer(client, "Report", fields("task", TASK, "kind", 7)))
                            .isEqualTo(invalid("kind"));
                    assertThat(answer(client, "Show", fields("task", TASK, "path", 7)))
                            .isEqualTo(invalid("path"));
                    assertThat(answer(client, "Show", fields("task", TASK, "extra", 1)))
                            .isEqualTo(invalid("extra"));
                    assertThat(answer(client, "Done", fields("task", TASK, "outcome", "x")))
                            .isEqualTo(invalid("outcome"));
                    assertThat(answer(client, "Done", fields("task", TASK, "extra", 1)))
                            .isEqualTo(invalid("extra"));
                    assertThat(answer(client, "Done", fields("task", TASK)))
                            .isEqualTo(error("NotItsOwn", "task", TASK, "parent", ""));
                });
    }

    @Test
    void listAndWatchAnswerAnUnknownFieldAsWithoutIt() throws Exception {
        serving(
                client -> {
                    for (final String method : List.of("List", "Watch")) {
                        final Map<String, Object> plain = answer(client, method, fields());
                        assertThat(plain).as(method).containsKeys("tasks", "unrecognized");
                        assertThat(answer(client, method, fields("unknown", 7)))
                                .as("%s with a field it does not take", method)
                                .isEqualTo(plain);
                    }
                });
    }

    @Test
    void aRunningTaskOrAFoundLogAnswersAWrongFieldByName() throws Exception {
        runningTask();
        serving(
                client -> {
                    final Path state =
                            context().paths().tasks().containerState(TASK).resolve("task.log");
                    java.nio.file.Files.createDirectories(state.getParent());
                    java.nio.file.Files.writeString(state, "one\ntwo\n");
                    assertThat(
                                    answer(
                                            client,
                                            "Tail",
                                            fields("task", TASK, "log", "task.log", "last", "x")))
                            .isEqualTo(invalid("last"));
                    assertThat(
                                    answer(
                                            client,
                                            "Tail",
                                            fields(
                                                    "task",
                                                    TASK,
                                                    "log",
                                                    "task.log",
                                                    "last",
                                                    1L << 33)))
                            .isEqualTo(invalid("last"));
                    assertThat(answer(client, "Screen", fields("task", TASK, "last", 1.5)))
                            .isEqualTo(invalid("last"));
                    oneOf(
                            answer(
                                    client,
                                    "ScreenBefore",
                                    fields("task", TASK, "lines", 0, "before", "x")),
                            "lines",
                            "before",
                            "of");
                    oneOf(
                            answer(
                                    client,
                                    "ScreenBefore",
                                    fields("task", TASK, "lines", 1, "before", -1)),
                            "before",
                            "of");
                    assertThat(
                                    answer(
                                            client,
                                            "ScreenBefore",
                                            fields("task", TASK, "lines", 1, "before", 0, "of", 7)))
                            .isEqualTo(invalid("of"));
                    final Map<String, Object> handIn =
                            fields(
                                    "task",
                                    TASK,
                                    "name",
                                    "a.txt",
                                    "bytes",
                                    8,
                                    "sha256",
                                    "0".repeat(64),
                                    "offset",
                                    0,
                                    "part",
                                    "aGFsZg==");
                    assertThat(answer(client, "HandIn", with(handIn, "part", "!!", "bytes", "x")))
                            .as("a field of another type before a part that is no base64")
                            .isEqualTo(invalid("bytes"));
                    assertThat(answer(client, "HandIn", with(handIn, "part", "!!")))
                            .isEqualTo(invalid("part"));
                    assertThat(answer(client, "HandIn", with(handIn, "bytes", "x", "offset", "x")))
                            .isEqualTo(invalid("bytes"));
                    assertThat(answer(client, "HandIn", with(handIn, "part", 7, "bytes", "x")))
                            .as("bytes is read before the part")
                            .isEqualTo(invalid("bytes"));
                    assertThat(answer(client, "HandIn", with(handIn, "offset", -0.5)))
                            .isEqualTo(invalid("offset"));
                });
    }

    /**
     * Puts {@link #TASK} running into the runtime, labelled with its project and class, with the id
     * Porelo recorded for it when it made it.
     */
    private void runningTask() throws java.io.IOException {
        final String id = "a".repeat(64);
        final RecordingRuntime.Task task = new RecordingRuntime.Task(TASK, id);
        task.running = true;
        task.labels.put(org.fuin.porelo.wire.Sidecar.PROJECT_LABEL, "uc");
        task.labels.put(org.fuin.porelo.wire.Sidecar.CLASS_LABEL, "guarded");
        runtime.state().tasks.put(TASK, task);
        org.fuin.porelo.wire.Sidecar.recordId(context().paths().tasks().containerState(TASK), id);
    }

    private static Map<String, Object> with(final Map<String, Object> base, final Object... pairs) {
        final Map<String, Object> changed = new LinkedHashMap<>(base);
        changed.putAll(fields(pairs));
        return changed;
    }

    @Test
    void aRemovalWhoseCountCouldNotBeReadLeavesTheCountOut() {
        // Harm: a count the runtime could not give shown to the window as nothing discarded.
        final org.fuin.porelo.app.task.TaskControl.Stopped uncounted =
                new org.fuin.porelo.app.task.TaskControl.Stopped(
                        org.fuin.porelo.app.task.TaskControl.Outcome.STOPPED,
                        null,
                        null,
                        true,
                        0,
                        List.of(),
                        null,
                        null,
                        null,
                        null);
        final org.fuin.porelo.app.task.TaskControl.Stopped counted =
                new org.fuin.porelo.app.task.TaskControl.Stopped(
                        org.fuin.porelo.app.task.TaskControl.Outcome.STOPPED,
                        null,
                        null,
                        true,
                        0,
                        List.of(),
                        null,
                        null,
                        0L,
                        null);

        assertThat(ContractCalls.document(TaskLifecycleMethods.removeAnswer(uncounted)))
                .containsEntry("removed", true)
                .doesNotContainKey("discarded");
        assertThat(ContractCalls.document(TaskLifecycleMethods.removeAnswer(counted)))
                .containsEntry("discarded", 0L);
    }
}
