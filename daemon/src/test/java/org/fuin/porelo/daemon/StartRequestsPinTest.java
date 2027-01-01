package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.contracts.http.CallFailedException;
import org.fuin.porelo.contracts.http.ContractException;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.runtime.recording.RecordingRuntime;
import org.fuin.porelo.testing.DaemonClient;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/**
 * What a task's start and the methods beside it answer for each shape of call a client can send,
 * over the person's socket on a machine with one project and the fixture agent: a change to how
 * these methods read their fields keeps every one of these answers, the order of their refusals
 * included.
 *
 * <p>The harm guarded: a start refused that was answered before, or made that was refused; a
 * malformed call told a different error, or the same error naming another field, than before, so a
 * client's handling of it breaks; and a start that takes a value Porelo sets for itself from the
 * caller's call.
 */
class StartRequestsPinTest {

    private static final String PROJECT = "uc";
    private static final String INVALID = "InvalidParameter";

    @TempDir Path dir;

    private final FakeCommandRunner runner = new FakeCommandRunner();

    private final RecordingRuntime runtime = new RecordingRuntime();

    private interface Calls {
        void with(DaemonClient client) throws Exception;
    }

    private void serving(final Calls calls) throws Exception {
        final PoreloContext context = hooked();
        projectFile();
        runtime.state().version = "5.8.1";
        PoreloDaemonTest.installedExample(context);
        final Path socket = dir.resolve("porelod.sock");
        try (DaemonSocket server = PoreloDaemon.serving(context, socket)) {
            final Thread thread = Thread.ofVirtual().start(server);
            try (DaemonClient client = new DaemonClient(socket)) {
                calls.with(client);
            } finally {
                server.close();
                thread.join(java.time.Duration.ofSeconds(5));
            }
        }
    }

    /** The answer to a call: its reply, or the error's name and fields, as text. */
    private static Map<String, Object> answer(
            final DaemonClient client, final String method, final Map<String, Object> fields) {
        try {
            return client.call(method, fields);
        } catch (final ContractException ex) {
            return error(ex);
        } catch (final CallFailedException ex) {
            throw new AssertionError(method + " was not answered", ex);
        }
    }

    /** Every reply of a streamed call, the error's name and fields last when it ends in one. */
    private static List<Map<String, Object>> streamed(
            final DaemonClient client, final String method, final Map<String, Object> fields) {
        final List<Map<String, Object>> replies = new ArrayList<>();
        try {
            client.callMore(
                    method,
                    fields,
                    reply -> {
                        replies.add(reply);
                        return true;
                    });
        } catch (final ContractException ex) {
            replies.add(error(ex));
        } catch (final CallFailedException ex) {
            throw new AssertionError(method + " was not answered", ex);
        }
        return replies;
    }

    private static Map<String, Object> error(final ContractException ex) {
        final Map<String, Object> said = new LinkedHashMap<>();
        said.put("error", ex.error());
        ex.parameters().forEach((key, value) -> said.put(key, String.valueOf(value)));
        return said;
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
        assertThat(java.util.stream.Stream.of(fields).map(StartRequestsPinTest::invalid))
                .contains(refused);
    }

    private static Map<String, Object> fields(final Object... pairs) {
        final Map<String, Object> fields = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            fields.put(String.valueOf(pairs[i]), pairs[i + 1]);
        }
        return fields;
    }

    /** A dry run of task t1 in the project's one repository, with more fields. */
    private static Map<String, Object> dryRun(final Object... more) {
        final Map<String, Object> asked =
                fields("project", PROJECT, "task", "t1", "repository", PROJECT, "dryRun", true);
        asked.putAll(fields(more));
        return asked;
    }

    /** Asserts a start refused as wrong use, before anything was made, with the line said. */
    private static void wrongUse(final Map<String, Object> reply, final String... said) {
        assertThat(reply)
                .containsEntry("container", "")
                .containsEntry("exitCode", 64L)
                .containsEntry("reason", "wrong_use")
                .containsEntry("action", "CREATE");
        assertThat(String.join("\n", lines(reply))).contains(said);
    }

    private static List<String> lines(final Map<String, Object> reply) {
        final List<String> lines = new ArrayList<>();
        if (reply.get("output") instanceof List<?> output) {
            output.forEach(line -> lines.add(String.valueOf(line)));
        }
        return lines;
    }

    @Test
    void aStartWithEveryOptionalFieldLeftOutAsksForItsProject() throws Exception {
        serving(
                client -> {
                    assertThat(answer(client, "Start", fields()))
                            .isEqualTo(error("ProjectRequired"));
                    assertThat(answer(client, "Start", fields("task", "t1", "rights", "x")))
                            .as("a part of another type is refused before the project is asked for")
                            .isEqualTo(invalid("rights"));
                    assertThat(answer(client, "Start", dryRun()))
                            .containsEntry("exitCode", 0L)
                            .doesNotContainKey("reason");
                });
    }

    // Harm: a directory is mounted without the person's yes, or a preview opens it to a task.
    @Test
    void aDirectoryOfTheHostIsJudgedByADryRunWhichChangesNothing() throws Exception {
        final Path shared = Files.createDirectory(dir.resolve("shared"));
        final Path inside = Files.createDirectories(dir.resolve("state/porelo/inside"));
        final Path link = Files.createSymbolicLink(dir.resolve("link"), inside);
        runtime.state().layers = dir.resolve("storage/overlay");
        serving(
                client -> {
                    assertThat(answer(client, "Start", directory(dir.resolve("gone"), false)))
                            .as("not accepted, said before the disk is read")
                            .isEqualTo(refusedDirectory(dir.resolve("gone"), "NOT_ACCEPTED"));
                    assertThat(answer(client, "Start", directory(dir.resolve("gone"), true)))
                            .as("nothing there")
                            .isEqualTo(refusedDirectory(dir.resolve("gone"), "NOT_THERE"));
                    assertThat(answer(client, "Start", directory(link, true)))
                            .as("a link into Porelo's own state")
                            .isEqualTo(refusedDirectory(link, "KEPT_CLOSED"));
                    assertThat(answer(client, "Start", directory(Path.of("shared"), true)))
                            .as("no absolute path")
                            .isEqualTo(invalid("hostDirectory"));
                    assertThat(answer(client, "Start", directory(shared, true)))
                            .as("one that may be mounted")
                            .containsEntry("exitCode", 0L)
                            .doesNotContainKey("reason");
                });
        assertThat(dir.resolve("state/porelo/host-directories")).as("no record").doesNotExist();
        try (var open = org.fuin.porelo.core.hardening.LinuxReadDescriptor.open(shared, true)) {
            for (final var kind : org.fuin.porelo.core.hardening.DirectoryAccess.Kind.values()) {
                assertThat(
                                org.fuin.porelo.core.hardening.DirectoryAccess.ofSystem()
                                        .read(open, kind))
                        .as("the directory's %s list", kind)
                        .isNull();
            }
        }
    }

    private static Map<String, Object> directory(final Path path, final boolean accepted) {
        return dryRun("hostDirectory", path.toString(), "hostDirectoryAccepted", accepted);
    }

    private static Map<String, Object> refusedDirectory(final Path path, final String reason) {
        return error("HostDirectoryRefused", "path", path, "reason", reason);
    }

    @Test
    void aStartWithItsOptionalFieldsGivenIsAnsweredAsBefore() throws Exception {
        serving(
                client -> {
                    final Map<String, Object> given =
                            dryRun(
                                    "minutes",
                                    30,
                                    "tokenHours",
                                    4,
                                    "clearance",
                                    "prompt",
                                    "rm",
                                    false,
                                    "steps",
                                    false,
                                    "parameters",
                                    Map.of(),
                                    "credentials",
                                    Map.of(),
                                    "readOnly",
                                    false,
                                    "noGate",
                                    false,
                                    "screenGiven",
                                    true,
                                    "mode",
                                    "SHELL");
                    assertThat(answer(client, "Start", given))
                            .containsEntry("exitCode", 0L)
                            .doesNotContainKey("reason");
                });
    }

    @Test
    void aFieldOfAnotherTypeThatTheStartOnceReadAsLeftOutIsRefusedNamingIt() throws Exception {
        serving(
                client -> {
                    final Map<Map<String, Object>, String> refused = new LinkedHashMap<>();
                    refused.put(dryRun("clearance", 5), "clearance");
                    refused.put(dryRun("rm", "yes"), "rm");
                    refused.put(dryRun("steps", "yes"), "steps");
                    refused.put(dryRun("screenGiven", "no"), "screenGiven");
                    refused.put(dryRun("branch", 5), "branch");
                    refused.put(dryRun("from", 5), "from");
                    refused.put(dryRun("credentials", "x"), "credentials");
                    refused.put(dryRun("parameters", "x"), "parameters");
                    refused.put(dryRun("waitForSignIn", "x"), "waitForSignIn");
                    refused.put(dryRun("certify", "x"), "certify");
                    refused.forEach(
                            (call, field) ->
                                    assertThat(answer(client, "Start", call))
                                            .as("%s", call)
                                            .isEqualTo(invalid(field)));
                });
    }

    @Test
    void theNameNoteAndTheUnnamedMarkSentByACallerAreAnsweredAsLeftOut() throws Exception {
        serving(
                client -> {
                    assertThat(
                                    answer(
                                            client,
                                            "Start",
                                            dryRun(".nameNote", "held", ".unnamed", "yes")))
                            .isEqualTo(answer(client, "Start", dryRun()));
                    final Map<String, Object> unnamed =
                            fields("project", PROJECT, "repository", PROJECT, "dryRun", true);
                    final Map<String, Object> marked = new LinkedHashMap<>(unnamed);
                    marked.put(".nameNote", "the name t1 is held");
                    marked.put(".unnamed", "true");
                    final Map<String, Object> answered = answer(client, "Start", marked);
                    assertThat(answered).isEqualTo(answer(client, "Start", unnamed));
                    assertThat(answered.toString())
                            .as("a note sent by the caller is never said back")
                            .doesNotContain("the name t1 is held");
                });
    }

    @Test
    void minutesOfAnotherTypeAreAnInvalidParameterAndBeyondTheirBoundsWrongUse() throws Exception {
        serving(
                client -> {
                    assertThat(answer(client, "Start", dryRun("minutes", "ten")))
                            .isEqualTo(invalid("minutes"));
                    assertThat(answer(client, "Start", dryRun("minutes", 2.5)))
                            .isEqualTo(invalid("minutes"));
                    assertThat(answer(client, "Start", dryRun("minutes", true)))
                            .isEqualTo(invalid("minutes"));
                    // A whole number beyond the bounds keeps the start's own refusal.
                    wrongUse(
                            answer(client, "Start", dryRun("minutes", 0)),
                            "minutes takes a whole number of minutes from 1 to",
                            "not 0");
                });
    }

    @Test
    void subagentsOfAnotherTypeAreAnInvalidParameterAndBelowZeroWrongUse() throws Exception {
        serving(
                client -> {
                    assertThat(answer(client, "Start", dryRun("subagents", "two")))
                            .isEqualTo(invalid("subagents"));
                    assertThat(answer(client, "Start", dryRun("subagents", 2.5)))
                            .isEqualTo(invalid("subagents"));
                    // A whole number beyond the bounds keeps the start's own refusal.
                    wrongUse(
                            answer(client, "Start", dryRun("subagents", -1)),
                            "subagents takes a whole number from 0 to",
                            "not -1");
                });
    }

    // Harm: a session asked for at once in a task with no attended agent, refused only once the
    // task is made, or taken as started where none could be.
    @Test
    void aSessionAtOnceOutsideModeAgentIsWrongUseBeforeAnythingIsMade() throws Exception {
        serving(
                client -> {
                    assertThat(answer(client, "Start", dryRun("openSession", "yes")))
                            .isEqualTo(invalid("openSession"));
                    for (final String mode : List.of("SHELL", "UNATTENDED", "")) {
                        final Map<String, Object> start = dryRun("openSession", true);
                        start.remove("dryRun");
                        if (!mode.isEmpty()) {
                            start.put("mode", mode);
                        }
                        wrongUse(
                                answer(client, "Start", start),
                                "openSession starts an attended agent's session, so it takes mode"
                                        + " AGENT, not "
                                        + (mode.isEmpty()
                                                ? "the mode a start naming none gets"
                                                : mode));
                    }
                    assertThat(
                                    answer(
                                            client,
                                            "Start",
                                            dryRun("openSession", false, "mode", "SHELL")))
                            .containsEntry("exitCode", 0L)
                            .doesNotContainKey("reason");
                });
        assertThat(runner.lines()).as("no container made").noneMatch(l -> l.contains("create"));
    }

    // Harm: a start that is refused only once its task, or its account at a transport, is made.
    @Test
    void aNameThatIsNoConversationsIsWrongUseBeforeAnythingIsMade() throws Exception {
        serving(
                client -> {
                    final Map<String, Object> start = dryRun("conversation", "Plan 7");
                    start.remove("dryRun");
                    wrongUse(
                            answer(client, "Start", start),
                            "conversation: a conversation's name starts with a lower-case letter");
                    assertThat(answer(client, "Start", dryRun("conversation", "plan-7")))
                            .containsEntry("exitCode", 0L)
                            .doesNotContainKey("reason");
                });
        assertThat(runner.lines()).as("no container made").noneMatch(l -> l.contains("create"));
    }

    @Test
    void aStartWithoutAnAgentRefusesWhatOnlyAnAgentTakesNamingWhatWasSent() throws Exception {
        serving(
                client -> {
                    assertThat(answer(client, "Start", dryRun("noAgent", "yes")))
                            .isEqualTo(invalid("noAgent"));
                    wrongUse(
                            answer(
                                    client,
                                    "Start",
                                    dryRun(
                                            "noAgent",
                                            true,
                                            "agent",
                                            "a",
                                            "mode",
                                            "AGENT",
                                            "credentials",
                                            Map.of(),
                                            "waitForSignIn",
                                            false,
                                            "rights",
                                            List.of())),
                            "so it takes no agent, mode AGENT");
                    // A value of another type names nothing: it is refused, whatever noAgent says.
                    assertThat(answer(client, "Start", dryRun("noAgent", true, "agent", false)))
                            .isEqualTo(invalid("agent"));
                    assertThat(answer(client, "Start", dryRun("noAgent", true, "model", Map.of())))
                            .isEqualTo(invalid("model"));
                    assertThat(answer(client, "Start", dryRun("noAgent", true, "prompt", false)))
                            .isEqualTo(invalid("prompt"));
                    // A right no task has is no right at all, refused as the call is read.
                    assertThat(
                                    answer(
                                            client,
                                            "Start",
                                            dryRun("noAgent", true, "rights", List.of("nope"))))
                            .isEqualTo(invalid("rights[0]"));
                });
    }

    @Test
    void eachFieldTheStartRefusesIsNamedInItsInvalidParameter() throws Exception {
        serving(
                client -> {
                    final Map<Map<String, Object>, String> refused = new LinkedHashMap<>();
                    refused.put(dryRun("short", 5), "short");
                    refused.put(dryRun("effort", 5), "effort");
                    refused.put(dryRun("given", "x"), "given");
                    refused.put(dryRun("given", Map.of("a", 5)), "given");
                    refused.put(dryRun("result", 5), "result");
                    refused.put(dryRun("tokenHours", 2.5), "tokenHours");
                    refused.put(dryRun("maxTurns", "x"), "maxTurns");
                    refused.put(dryRun("upstream", "-x"), "upstream");
                    refused.put(
                            dryRun("parameters", Map.of("p", Map.of("values", List.of(1)))),
                            "parameters");
                    refused.put(dryRun("callerKey", 5), "callerKey");
                    refused.put(dryRun("certifiedAhead", 5), "certifiedAhead");
                    refused.put(dryRun("conversation", 5), "conversation");
                    refused.put(dryRun("rights", "x"), "rights");
                    refused.put(dryRun("rights", List.of("nope")), "rights[0]");
                    refused.put(dryRun("readLanded", 5), "readLanded");
                    refused.put(dryRun("fromLanded", "a"), "fromLanded");
                    refused.put(dryRun("goesOnIn", 5), "goesOnIn");
                    refused.put(dryRun("goesOnIn", "pull/7"), "goesOnIn");
                    refused.put(dryRun("fromLanded", Map.of("task", "../a")), "fromLanded");
                    refused.put(
                            dryRun("fromLanded", Map.of("task", "a", "commit", "main")),
                            "fromLanded");
                    refused.put(dryRun("place", "x"), "place");
                    refused.put(dryRun("place", Map.of()), "place");
                    refused.put(dryRun("projectServices", "x"), "projectServices");
                    refused.put(dryRun("role", "reviewer"), "role");
                    refused.forEach(
                            (call, field) ->
                                    assertThat(answer(client, "Start", call))
                                            .as("%s", call)
                                            .isEqualTo(invalid(field)));
                });
    }

    @Test
    void theStartsRefusalsComeInTheirOrder() throws Exception {
        serving(
                client -> {
                    oneOf(
                            answer(client, "Start", dryRun("short", 5, "minutes", "ten")),
                            "short",
                            "minutes");
                    oneOf(
                            answer(client, "Start", dryRun("noAgent", "yes", "subagents", "two")),
                            "noAgent",
                            "subagents");
                    oneOf(
                            answer(client, "Start", dryRun("minutes", "ten", "subagents", "two")),
                            "minutes",
                            "subagents");
                    oneOf(
                            answer(client, "Start", dryRun("minutes", "ten", "certifiedAhead", 5)),
                            "minutes",
                            "certifiedAhead");
                    oneOf(
                            answer(client, "Start", dryRun("certifiedAhead", 5, "callerKey", 5)),
                            "certifiedAhead",
                            "callerKey");
                    oneOf(
                            answer(client, "Start", dryRun("tokenHours", 2.5, "effort", 5)),
                            "tokenHours",
                            "effort");
                    oneOf(
                            answer(client, "Start", dryRun("upstream", "-x", "maxTurns", "x")),
                            "upstream",
                            "maxTurns");
                    oneOf(
                            answer(client, "Start", dryRun("effort", 5, "rights", "x")),
                            "effort",
                            "rights");
                    oneOf(
                            answer(client, "Start", dryRun("rights", "x", "place", "x")),
                            "rights",
                            "place");
                    oneOf(
                            answer(
                                    client,
                                    "Start",
                                    dryRun("role", "reviewer", "projectServices", "x")),
                            "role",
                            "projectServices");
                });
    }

    @Test
    void aStreamedStartIsRefusedAsTheOneNotStreamed() throws Exception {
        serving(
                client -> {
                    assertThat(streamed(client, "Start", dryRun("minutes", "ten")))
                            .as("refused before any reply")
                            .containsExactly(invalid("minutes"));
                    final List<Map<String, Object>> wrong =
                            streamed(client, "Start", dryRun("minutes", 0));
                    assertThat(wrong.getLast())
                            .containsEntry("exitCode", 64L)
                            .containsEntry("reason", "wrong_use");
                    assertThat(streamed(client, "Start", dryRun("effort", 5)).getLast())
                            .isEqualTo(invalid("effort"));
                    assertThat(streamed(client, "Start", fields()).getLast())
                            .isEqualTo(error("ProjectRequired"));
                    assertThat(streamed(client, "Start", dryRun()).getLast())
                            .containsEntry("exitCode", 0L)
                            .doesNotContainKey("reason");
                });
    }

    @Test
    void canStartRefusesEveryFieldOfAnotherTypeNamingIt() throws Exception {
        serving(
                client -> {
                    final Map<String, Object> plain =
                            answer(client, "CanStart", fields("project", PROJECT));
                    assertThat(plain).containsKey("outcome").doesNotContainKey("error");
                    assertThat(answer(client, "CanStart", fields()))
                            .containsKey("outcome")
                            .doesNotContainKey("error");
                    final Map<Map<String, Object>, String> refused = new LinkedHashMap<>();
                    refused.put(fields("project", PROJECT, "task", 7), "task");
                    refused.put(fields("project", PROJECT, "agent", 5), "agent");
                    refused.put(fields("project", PROJECT, "provider", 5), "provider");
                    refused.put(fields("project", PROJECT, "noGate", "x"), "noGate");
                    refused.put(fields("project", PROJECT, "readOnly", "x"), "readOnly");
                    refused.put(fields("project", PROJECT, "branch", 5), "branch");
                    refused.put(fields("project", PROJECT, "from", 5), "from");
                    refused.put(fields("project", PROJECT, "fromLanded", "a"), "fromLanded");
                    refused.put(fields("project", PROJECT, "goesOnIn", "pull/7"), "goesOnIn");
                    refused.put(fields("project", PROJECT, "credentials", "x"), "credentials");
                    refused.put(fields("project", PROJECT, "short", 5), "short");
                    refused.put(fields("project", PROJECT, "effort", 5), "effort");
                    refused.put(fields("project", PROJECT, "given", "x"), "given");
                    refused.put(fields("project", PROJECT, "upstream", "-x"), "upstream");
                    refused.put(
                            fields(
                                    "project",
                                    PROJECT,
                                    "parameters",
                                    Map.of("p", Map.of("values", List.of(1)))),
                            "parameters");
                    refused.put(fields("project", PROJECT, "rights", "x"), "rights");
                    refused.put(fields("project", PROJECT, "place", "x"), "place");
                    refused.put(fields("short", 5), "short");
                    refused.forEach(
                            (call, field) ->
                                    assertThat(answer(client, "CanStart", call))
                                            .as("%s", call)
                                            .isEqualTo(invalid(field)));
                    oneOf(
                            answer(
                                    client,
                                    "CanStart",
                                    fields(
                                            "project",
                                            PROJECT,
                                            "parameters",
                                            Map.of("p", Map.of("values", List.of(1))),
                                            "short",
                                            5)),
                            "parameters",
                            "short");
                    oneOf(
                            answer(
                                    client,
                                    "CanStart",
                                    fields("project", PROJECT, "short", 5, "given", "x")),
                            "short",
                            "given");
                    oneOf(
                            answer(
                                    client,
                                    "CanStart",
                                    fields("project", PROJECT, "rights", "x", "effort", 5)),
                            "rights",
                            "effort");
                    assertThat(answer(client, "CanStart", fields("project", "nope", "rights", "x")))
                            .as("a part of another type is refused before the project is looked up")
                            .isEqualTo(invalid("rights"));
                    assertThat(answer(client, "CanStart", fields("project", "nope")))
                            .containsEntry("outcome", "NO_PROJECT_FILE");
                });
    }

    // Harm: a yes for a call that Start refuses.
    @Test
    void canStartWithoutAnAgentRefusesWhatOnlyAnAgentTakesNamingIt() throws Exception {
        final Map<String, Object> wrong = new LinkedHashMap<>();
        wrong.put("effort", "high");
        wrong.put("agent", "a");
        wrong.put("provider", "p");
        wrong.put("credentialType", "t");
        wrong.put("credentials", Map.of("e", "d"));
        wrong.put("rights", List.of("push"));
        serving(
                client -> {
                    wrong.forEach(
                            (name, value) ->
                                    assertThat(
                                                    answer(
                                                            client,
                                                            "CanStart",
                                                            fields(
                                                                    "project", "nope", "noAgent",
                                                                    true, name, value)))
                                            .as("%s, before the project is looked up", name)
                                            .isEqualTo(invalid(name)));
                    final Map<String, Object> left = new LinkedHashMap<>(wrong);
                    for (final String first : wrong.keySet()) {
                        final Map<String, Object> call = fields("project", PROJECT);
                        call.put("noAgent", true);
                        call.putAll(left);
                        assertThat(answer(client, "CanStart", call))
                                .as("the first of %s", left.keySet())
                                .isEqualTo(invalid(first));
                        left.remove(first);
                    }
                    assertThat(
                                    answer(
                                            client,
                                            "CanStart",
                                            fields(
                                                    "project",
                                                    PROJECT,
                                                    "repository",
                                                    PROJECT,
                                                    "noAgent",
                                                    true,
                                                    "credentials",
                                                    Map.of(),
                                                    "rights",
                                                    List.of())))
                            .as("an empty map and an empty list name nothing")
                            .containsEntry("outcome", "READY")
                            .containsEntry("agent", "");
                });
    }

    @Test
    void theMethodsBesideTheStartRefuseAFieldMissingOrOfAnotherTypeNamingIt() throws Exception {
        serving(
                client -> {
                    final Map<String, Map<String, Object>> calls = new LinkedHashMap<>();
                    final Map<String, String> named = new LinkedHashMap<>();
                    calls.put("Certify of numbers", fields("start", 7, "certificate", 5));
                    named.put("Certify of numbers", "start");
                    calls.put("Certify", fields());
                    named.put("Certify", "start");
                    calls.put("Certify of a refusal", fields("start", 7, "refused", "no"));
                    named.put("Certify of a refusal", "start");
                    calls.put("BeginRun of a number", fields("task", 7));
                    named.put("BeginRun of a number", "task");
                    calls.put("BeginRun", fields());
                    named.put("BeginRun", "task");
                    calls.put("ImageSettings of a number", fields("task", 7));
                    named.put("ImageSettings of a number", "task");
                    calls.put("ImageSettings", fields());
                    named.put("ImageSettings", "task");
                    calls.put(
                            "AllowSettings of numbers",
                            fields("repository", 5, "hash", 5, "project", 5));
                    named.put("AllowSettings of numbers", "repository");
                    calls.put("AllowSettings", fields());
                    named.put("AllowSettings", "repository");
                    calls.put(
                            "Prepare of numbers",
                            fields("project", 7, "agent", 5, "rebuild", 5, "dryRun", "x"));
                    named.put("Prepare of numbers", "project");
                    calls.put("Prepare", fields("rebuild", "NOPE"));
                    named.put("Prepare", "project");
                    calls.put("FirstStart of numbers", fields("checkout", 7, "proxy", "x"));
                    named.put("FirstStart of numbers", "checkout");
                    calls.put("FirstStart", fields());
                    named.put("FirstStart", "checkout");
                    calls.put(
                            "ConfirmFirstStart of numbers",
                            fields("checkout", 7, "hash", 5, "proxy", 5));
                    named.put("ConfirmFirstStart of numbers", "checkout");
                    calls.put("LiftStartsHold of numbers", fields("kind", 7, "id", 7));
                    named.put("LiftStartsHold of numbers", "kind");
                    calls.put("EndStock of numbers", fields("project", 7, "purpose", 7));
                    named.put("EndStock of numbers", "project");
                    calls.put("StockLeft of numbers", fields("project", 7, "purpose", 7));
                    named.put("StockLeft of numbers", "project");
                    calls.forEach(
                            (asked, call) ->
                                    assertThat(answer(client, asked.split(" ")[0], call))
                                            .as(asked)
                                            .isEqualTo(invalid(named.get(asked))));
                });
    }

    @Test
    void aKeyStockCallIsRefusedNamingItsMalformedField() throws Exception {
        serving(
                client -> {
                    oneOf(
                            answer(client, "KeyStock", fields()),
                            "project",
                            "purpose",
                            "count",
                            "until",
                            "release");
                    oneOf(
                            answer(client, "KeyStock", stock("count", "x", "until", 5)),
                            "count",
                            "until");
                    for (final Object count : List.of("x", 1.5, 3_000_000_000L)) {
                        assertThat(answer(client, "KeyStock", stock("count", count)))
                                .as("a count of %s", count)
                                .isEqualTo(invalid("count"));
                    }
                    for (final Object until : List.of("bad", 5)) {
                        assertThat(answer(client, "KeyStock", stock("until", until)))
                                .as("an until of %s", until)
                                .isEqualTo(invalid("until"));
                    }
                    oneOf(
                            answer(client, "CertifyStock", fields()),
                            "project",
                            "purpose",
                            "certificates");
                    assertThat(answer(client, "CertifyStock", certified("x")))
                            .isEqualTo(invalid("certificates"));
                    assertThat(answer(client, "CertifyStock", certified(List.of(7))))
                            .isEqualTo(invalid("certificates[0]"));
                });
    }

    /** A call for a stock of one key, with some fields given otherwise. */
    private static Map<String, Object> stock(final Object... more) {
        final Map<String, Object> asked =
                fields(
                        "project",
                        PROJECT,
                        "purpose",
                        "nightly",
                        "count",
                        1,
                        "until",
                        "2026-12-31T00:00:00Z",
                        "release",
                        Map.of("work", "", "repositories", List.of(), "wholeProject", true));
        asked.putAll(fields(more));
        return asked;
    }

    private static Map<String, Object> certified(final Object certificates) {
        return fields("project", PROJECT, "purpose", "nightly", "certificates", certificates);
    }

    private PoreloContext hooked() throws IOException {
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
        final PoreloContext context =
                new PoreloContext(runner, new PoreloPaths(xdg, dir.resolve("bin")), arguments -> 0)
                        .withRuntimes(settings -> runtime)
                        .withEnforcement(org.fuin.porelo.app.testsupport.RulesLoadedAsPrepared::of);
        Files.createDirectories(dir.resolve("bin"));
        for (final String name :
                List.of("porelo-hook-nft", "porelo-hook-supervisor", "porelo-hook-reader")) {
            final Path binary = dir.resolve("bin").resolve(name);
            Files.writeString(binary, "#!/bin/sh\n");
            binary.toFile().setExecutable(true);
        }
        new org.fuin.porelo.runtime.HookInstaller(
                        context.paths().hooksDirectory(), context.paths().binaryDirectory())
                .install();
        return context;
    }

    private void projectFile() throws IOException {
        final Path file = dir.resolve("project.yml");
        Files.writeString(
                file,
                """
                project:
                  name: "uc"
                  security_class: "guarded"
                image:
                  from: "ubuntu:24.04"
                """);
        Files.createDirectories(dir.resolve("data/porelo/projects"));
        Files.writeString(
                dir.resolve("data/porelo/projects").resolve(PROJECT), file.toAbsolutePath() + "\n");
    }

    @Test
    void aStartOnLandedWorkBesideAnotherBaseIsRefusedAlikeByStartAndItsPreflight()
            throws Exception {
        Files.createDirectories(dir.resolve("data/porelo/mirrors/" + PROJECT + ".git"));
        runner.answering("--format=%H%n%s", "a".repeat(40) + "\nother work\n");
        pushedBy("other");
        final Map<String, Object> landed = Map.of("task", "a");
        serving(
                client -> {
                    final Map<Map<String, Object>, String> beside = new LinkedHashMap<>();
                    beside.put(dryRun("fromLanded", landed, "from", "main"), "--from");
                    beside.put(
                            dryRun(
                                    "fromLanded",
                                    landed,
                                    "rights",
                                    List.of("reply"),
                                    "place",
                                    Map.of("gatePush", Map.of("name", "other"))),
                            "place at another task's work");
                    beside.forEach(
                            (call, named) -> {
                                final String said =
                                        org.fuin.porelo.app.task.LaunchRequest.landedBeside(named);
                                wrongUse(answer(client, "Start", call), said);
                                final Map<String, Object> asked = new LinkedHashMap<>(call);
                                asked.remove("dryRun");
                                assertThat(answer(client, "CanStart", asked))
                                        .as("the preflight, beside %s", named)
                                        .containsEntry("ready", false)
                                        .containsEntry("outcome", "LANDED_REFUSED")
                                        .containsEntry("detail", said);
                            });
                });
    }

    @Test
    void aStartThatGoesOnInAPullRequestIsRefusedAlikeByStartAndItsPreflight() throws Exception {
        Files.createDirectories(dir.resolve("data/porelo/mirrors/" + PROJECT + ".git"));
        runner.answering("--format=%H%n%s", "a".repeat(40) + "\nother work\n");
        pushedBy("other");
        final String address = "https://forge.example/uc/shop/pull/7";
        serving(
                client -> {
                    final Map<Map<String, Object>, String> refused = new LinkedHashMap<>();
                    for (final String option : List.of("branch", "from")) {
                        refused.put(
                                dryRun("goesOnIn", address, option, "porelo/x"),
                                org.fuin.porelo.app.task.LaunchRequest.goesOnInBeside(
                                        "--" + option));
                    }
                    refused.put(
                            dryRun(
                                    "goesOnIn",
                                    address,
                                    "rights",
                                    List.of("reply"),
                                    "place",
                                    Map.of("gatePush", Map.of("name", "other"))),
                            org.fuin.porelo.app.task.LaunchRequest.goesOnInBeside(
                                    "place at another task's work"));
                    refused.forEach(
                            (call, said) -> {
                                wrongUse(answer(client, "Start", call), said);
                                final Map<String, Object> asked = new LinkedHashMap<>(call);
                                asked.remove("dryRun");
                                assertThat(answer(client, "CanStart", asked))
                                        .as("the preflight of %s", call)
                                        .containsEntry("ready", false)
                                        .containsEntry("outcome", "PULL_REQUEST_REFUSED")
                                        .containsEntry("detail", said);
                            });
                    wrongUse(
                            answer(client, "Start", dryRun("goesOnIn", address)),
                            "is not one of the repository");
                });
    }

    /** Leaves the record of the task whose push waits, as its start makes it. */
    private void pushedBy(final String task) throws IOException {
        final PoreloContext context = hooked();
        projectFile();
        final String container =
                org.fuin.porelo.app.taskstate.TaskRunner.of(context)
                        .containerName(
                                org.fuin.porelo.core.project.file.ProjectReader.plain()
                                        .read(dir.resolve("project.yml")),
                                task,
                                null);
        final Path state = context.paths().tasks().containerState(container);
        final Path durable = context.paths().tasks().taskRecord(container);
        org.fuin.porelo.wire.Sidecar.recordId(durable, "fedcba9876543210");
        new org.fuin.porelo.wire.Sidecar(
                        org.fuin.porelo.wire.Sidecar.VERSION,
                        PROJECT,
                        "guarded",
                        state.resolve("ruleset.nft").toString(),
                        "/usr/bin/porelo",
                        state.toString(),
                        task,
                        null,
                        null,
                        org.fuin.porelo.wire.LimitFactors.DEFAULT,
                        org.fuin.porelo.wire.Sidecar.NETWORK)
                .writeTo(durable.resolve("sidecar.json"));
    }

    // Harm: a password in the upstream is written into the mirror's settings, or said back.
    @Test
    void anUpstreamThatMayHoldAPasswordIsWrongUseAndNeverRepeated() throws Exception {
        serving(
                client -> {
                    final Map<String, Object> reply =
                            answer(
                                    client,
                                    "Start",
                                    dryRun(
                                            "upstream",
                                            "https://user:pa/marker-secret@host.example/x.git"));
                    wrongUse(reply, "may hold a password", "git remote");
                    assertThat(reply.toString()).doesNotContain("marker-secret", "host.example");
                });
    }

    // Harm: a person is told that a gVisor task is weaker, which has every protection that counts.
    @Test
    @Timeout(60)
    void aGvisorTaskOwesNoNoticeWithAGateOrWithout() throws Exception {
        serving(
                client -> {
                    Files.writeString(
                            dir.resolve("project.yml"),
                            """
                            project:
                              name: "uc"
                              security_class: "offline"
                              runtime: gvisor
                            image:
                              from: "ubuntu:24.04"
                            """);
                    assertThat(
                                    List.of(
                                            fields("project", PROJECT),
                                            fields("project", PROJECT, "noGate", true),
                                            fields("project", PROJECT, "readOnly", true),
                                            fields("project", PROJECT, "allRepositories", true)))
                            .allSatisfy(
                                    asked ->
                                            assertThat(answer(client, "CanStart", asked))
                                                    .containsKey("outcome")
                                                    .doesNotContainKeys("error", "runtimeNotice"));
                });
    }

    // Harm: the person is never told what tasks of a weaker runtime do without.
    @Test
    void theNoticeOwedIsGivenWithItsIdUntilItWasSaid() throws Exception {
        final org.fuin.porelo.app.kernel.PoreloPaths paths = hooked().paths();
        final List<String> lacks = List.of("gate", "egress_enforced");

        final var notice = TaskStartMethods.runtimeNotice(paths, "another", lacks);

        assertThat(notice).isNotNull();
        assertThat(notice.runtime()).isEqualTo("another");
        assertThat(notice.lacks()).containsExactly("egress_enforced", "gate");
        org.fuin.porelo.app.task.RuntimeNotice.shown(
                paths, Callers.PERSON, notice.id(), "another", lacks);
        assertThat(TaskStartMethods.runtimeNotice(paths, "another", lacks)).isNull();
    }
}
