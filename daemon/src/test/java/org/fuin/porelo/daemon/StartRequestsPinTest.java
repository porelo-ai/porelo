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
import org.fuin.porelo.app.base.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.runtime.recording.RecordingRuntime;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.varlink.VarlinkClient;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.fuin.porelo.wire.varlink.VarlinkServer;
import org.junit.jupiter.api.Test;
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
    private static final String INVALID = "org.varlink.service.InvalidParameter";

    @TempDir Path dir;

    private final FakeCommandRunner runner = new FakeCommandRunner();

    private final RecordingRuntime runtime = new RecordingRuntime();

    private interface Calls {
        void with(VarlinkClient client) throws Exception;
    }

    private void serving(final Calls calls) throws Exception {
        final PoreloContext context = hooked();
        projectFile();
        runtime.state().version = "5.8.1";
        PoreloDaemonTest.installedExample(context);
        final Path socket = dir.resolve("porelod.sock");
        try (VarlinkServer server = PoreloDaemon.serving(context, socket)) {
            final Thread thread = Thread.ofVirtual().start(server);
            try (VarlinkClient client = new VarlinkClient(socket)) {
                calls.with(client);
            } finally {
                server.close();
                thread.join(java.time.Duration.ofSeconds(5));
            }
        }
    }

    /** The answer to a call: its reply, or the error's name and fields, as text. */
    private static Map<String, Object> answer(
            final VarlinkClient client, final String method, final Map<String, Object> fields) {
        try {
            return client.call(PoreloDaemon.INTERFACE + "." + method, fields);
        } catch (final VarlinkException ex) {
            return error(ex);
        }
    }

    /** Every reply of a streamed call, the error's name and fields last when it ends in one. */
    private static List<Map<String, Object>> streamed(
            final VarlinkClient client, final String method, final Map<String, Object> fields) {
        final List<Map<String, Object>> replies = new ArrayList<>();
        try {
            client.callMore(
                    PoreloDaemon.INTERFACE + "." + method,
                    fields,
                    reply -> {
                        replies.add(reply);
                        return true;
                    });
        } catch (final VarlinkException ex) {
            replies.add(error(ex));
        }
        return replies;
    }

    private static Map<String, Object> error(final VarlinkException ex) {
        final Map<String, Object> said = new LinkedHashMap<>();
        said.put("error", ex.getErrorName());
        ex.getParameters().forEach((key, value) -> said.put(key, String.valueOf(value)));
        return said;
    }

    private static Map<String, Object> error(final String name, final Object... fields) {
        final Map<String, Object> said = new LinkedHashMap<>();
        said.put("error", name.contains(".") ? name : PoreloDaemon.INTERFACE + "." + name);
        for (int i = 0; i < fields.length; i += 2) {
            said.put(String.valueOf(fields[i]), String.valueOf(fields[i + 1]));
        }
        return said;
    }

    private static Map<String, Object> invalid(final String field) {
        return error(INVALID, "parameter", field);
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
                            .as("the project is asked for before a part is judged")
                            .isEqualTo(error("ProjectRequired"));
                    assertThat(answer(client, "Start", dryRun()))
                            .containsEntry("exitCode", 0L)
                            .doesNotContainKey("reason");
                });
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
    void aFieldOfAnotherTypeThatTheStartReadsLenientlyIsAnsweredAsLeftOut() throws Exception {
        serving(
                client -> {
                    final Map<String, Object> plain = answer(client, "Start", dryRun());
                    assertThat(
                                    answer(
                                            client,
                                            "Start",
                                            dryRun(
                                                    "clearance",
                                                    5,
                                                    "rm",
                                                    "yes",
                                                    "steps",
                                                    "yes",
                                                    "screenGiven",
                                                    "no",
                                                    "branch",
                                                    5,
                                                    "from",
                                                    5,
                                                    "credentials",
                                                    "x",
                                                    "parameters",
                                                    "x",
                                                    "waitForSignIn",
                                                    "x",
                                                    "certify",
                                                    "x")))
                            .isEqualTo(plain);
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
    void minutesOfAnotherTypeOrBeyondTheirBoundsAreRefusedAsWrongUseNamingWhatWasSent()
            throws Exception {
        serving(
                client -> {
                    wrongUse(
                            answer(client, "Start", dryRun("minutes", "ten")),
                            "minutes takes a whole number of minutes from 1 to",
                            "not 'ten'");
                    wrongUse(answer(client, "Start", dryRun("minutes", 2.5)), "not 2.5");
                    wrongUse(answer(client, "Start", dryRun("minutes", 0)), "not 0");
                    wrongUse(answer(client, "Start", dryRun("minutes", true)), "not true");
                });
    }

    @Test
    void subagentsOfAnotherTypeOrBelowZeroAreRefusedAsWrongUseNamingWhatWasSent() throws Exception {
        serving(
                client -> {
                    wrongUse(
                            answer(client, "Start", dryRun("subagents", "two")),
                            "subagents takes a whole number from 0 to",
                            "not 'two'");
                    wrongUse(answer(client, "Start", dryRun("subagents", -1)), "not -1");
                    wrongUse(answer(client, "Start", dryRun("subagents", 2.5)), "not 2.5");
                });
    }

    @Test
    void aStartWithoutAnAgentRefusesWhatOnlyAnAgentTakesNamingWhatWasSent() throws Exception {
        serving(
                client -> {
                    wrongUse(
                            answer(client, "Start", dryRun("noAgent", "yes")),
                            "noAgent takes true or false");
                    wrongUse(
                            answer(
                                    client,
                                    "Start",
                                    dryRun(
                                            "noAgent",
                                            true,
                                            "agent",
                                            5,
                                            "mode",
                                            "shell",
                                            "credentials",
                                            Map.of(),
                                            "waitForSignIn",
                                            false,
                                            "rights",
                                            List.of())),
                            "so it takes no agent, mode shell");
                    // False and an empty map name nothing, whatever type the field takes; a field
                    // that refuses
                    // a value of another type itself (effort, tokenHours, maxTurns) does so first.
                    assertThat(
                                    answer(
                                            client,
                                            "Start",
                                            dryRun(
                                                    "noAgent",
                                                    true,
                                                    "agent",
                                                    false,
                                                    "prompt",
                                                    false,
                                                    "model",
                                                    Map.of(),
                                                    "provider",
                                                    false,
                                                    "credentialType",
                                                    Map.of())))
                            .isEqualTo(answer(client, "Start", dryRun("noAgent", true)));
                    wrongUse(
                            answer(
                                    client,
                                    "Start",
                                    dryRun("noAgent", true, "rights", List.of("nope"))),
                            "so it takes no rights");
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
                    refused.put(dryRun("rights", "x"), "rights");
                    refused.put(dryRun("rights", List.of("nope")), "rights");
                    refused.put(dryRun("readLanded", 5), "readLanded");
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
                    assertThat(answer(client, "Start", dryRun("short", 5, "minutes", "ten")))
                            .isEqualTo(invalid("short"));
                    wrongUse(
                            answer(client, "Start", dryRun("noAgent", "yes", "subagents", "two")),
                            "noAgent takes true or false");
                    wrongUse(
                            answer(client, "Start", dryRun("minutes", "ten", "subagents", "two")),
                            "subagents takes");
                    wrongUse(
                            answer(client, "Start", dryRun("minutes", "ten", "certifiedAhead", 5)),
                            "minutes takes");
                    assertThat(answer(client, "Start", dryRun("certifiedAhead", 5, "callerKey", 5)))
                            .isEqualTo(invalid("certifiedAhead"));
                    assertThat(answer(client, "Start", dryRun("tokenHours", 2.5, "effort", 5)))
                            .isEqualTo(invalid("tokenHours"));
                    assertThat(answer(client, "Start", dryRun("upstream", "-x", "maxTurns", "x")))
                            .isEqualTo(invalid("upstream"));
                    assertThat(answer(client, "Start", dryRun("effort", 5, "rights", "x")))
                            .isEqualTo(invalid("effort"));
                    assertThat(answer(client, "Start", dryRun("rights", "x", "place", "x")))
                            .isEqualTo(invalid("rights"));
                    assertThat(
                                    answer(
                                            client,
                                            "Start",
                                            dryRun("role", "reviewer", "projectServices", "x")))
                            .isEqualTo(invalid("role"));
                });
    }

    @Test
    void aStreamedStartIsRefusedAsTheOneNotStreamed() throws Exception {
        serving(
                client -> {
                    final List<Map<String, Object>> wrong =
                            streamed(client, "Start", dryRun("minutes", "ten"));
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
    void canStartReadsFieldsOfAnotherTypeAsLeftOutAndRefusesTheOnesItJudges() throws Exception {
        serving(
                client -> {
                    final Map<String, Object> plain =
                            answer(client, "CanStart", fields("project", PROJECT));
                    assertThat(plain).containsKey("outcome").doesNotContainKey("error");
                    assertThat(
                                    answer(
                                            client,
                                            "CanStart",
                                            fields(
                                                    "project",
                                                    PROJECT,
                                                    "task",
                                                    7,
                                                    "agent",
                                                    5,
                                                    "provider",
                                                    5,
                                                    "noGate",
                                                    "x",
                                                    "readOnly",
                                                    "x",
                                                    "branch",
                                                    5,
                                                    "from",
                                                    5,
                                                    "credentials",
                                                    "x")))
                            .isEqualTo(plain);
                    assertThat(answer(client, "CanStart", fields()))
                            .containsKey("outcome")
                            .doesNotContainKey("error");
                    final Map<Map<String, Object>, String> refused = new LinkedHashMap<>();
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
                    refused.put(
                            fields(
                                    "project",
                                    PROJECT,
                                    "parameters",
                                    Map.of("p", Map.of("values", List.of(1))),
                                    "short",
                                    5),
                            "parameters");
                    refused.put(fields("project", PROJECT, "short", 5, "given", "x"), "short");
                    refused.put(fields("project", PROJECT, "rights", "x", "effort", 5), "rights");
                    refused.forEach(
                            (call, field) ->
                                    assertThat(answer(client, "CanStart", call))
                                            .as("%s", call)
                                            .isEqualTo(invalid(field)));
                    assertThat(answer(client, "CanStart", fields("project", "nope", "rights", "x")))
                            .as("a project this machine lacks is answered before a part is judged")
                            .containsEntry("outcome", "NO_PROJECT_FILE");
                });
    }

    @Test
    void theMethodsBesideTheStartReadAFieldOfAnotherTypeAsLeftOut() throws Exception {
        serving(
                client -> {
                    assertThat(answer(client, "Certify", fields("start", 7, "certificate", 5)))
                            .isEqualTo(answer(client, "Certify", fields()))
                            .isEqualTo(
                                    error(
                                            "Failed",
                                            "message",
                                            "Certify takes a certificate or the words it was"
                                                    + " refused with"));
                    assertThat(answer(client, "Certify", fields("start", 7, "refused", "no")))
                            .isEqualTo(error("NoSuchStart", "start", ""));
                    assertThat(answer(client, "BeginRun", fields("task", 7)))
                            .isEqualTo(answer(client, "BeginRun", fields()));
                    assertThat(answer(client, "ImageSettings", fields("task", 7)))
                            .isEqualTo(answer(client, "ImageSettings", fields()))
                            .isEqualTo(error("NoSuchTask", "task", ""));
                    assertThat(
                                    answer(
                                            client,
                                            "AllowSettings",
                                            fields("repository", 5, "hash", 5, "project", 5)))
                            .isEqualTo(answer(client, "AllowSettings", fields()))
                            .isEqualTo(Map.of("outcome", "CHANGED"));
                    assertThat(
                                    answer(
                                            client,
                                            "Prepare",
                                            fields(
                                                    "project", 7, "agent", 5, "rebuild", 5,
                                                    "dryRun", "x")))
                            .isEqualTo(answer(client, "Prepare", fields()));
                    assertThat(answer(client, "Prepare", fields("rebuild", "NOPE")))
                            .isEqualTo(error("UnknownRebuild", "rebuild", "NOPE"));
                    assertThat(answer(client, "FirstStart", fields("checkout", 7, "proxy", "x")))
                            .isEqualTo(answer(client, "FirstStart", fields()))
                            .isEqualTo(
                                    error(
                                            "FirstStartRefused",
                                            "reason",
                                            "NOT_A_CHECKOUT",
                                            "detail",
                                            "a checkout is named by its absolute path"));
                    assertThat(
                                    answer(
                                            client,
                                            "ConfirmFirstStart",
                                            fields("checkout", 7, "hash", 5, "proxy", 5)))
                            .isEqualTo(answer(client, "ConfirmFirstStart", fields()));
                    assertThat(answer(client, "LiftStartsHold", fields("kind", 7, "id", 7)))
                            .isEqualTo(answer(client, "LiftStartsHold", fields()));
                    assertThat(answer(client, "EndStock", fields("project", 7, "purpose", 7)))
                            .isEqualTo(answer(client, "EndStock", fields()));
                    assertThat(answer(client, "StockLeft", fields("project", 7, "purpose", 7)))
                            .isEqualTo(answer(client, "StockLeft", fields()));
                });
    }

    @Test
    void aKeyStockCallIsRefusedNamingItsFirstMalformedField() throws Exception {
        serving(
                client -> {
                    assertThat(answer(client, "KeyStock", fields()))
                            .as("count is judged first")
                            .isEqualTo(invalid("count"));
                    assertThat(answer(client, "KeyStock", fields("count", "x", "until", "bad")))
                            .isEqualTo(invalid("count"));
                    assertThat(answer(client, "KeyStock", fields("count", 1.5)))
                            .isEqualTo(invalid("count"));
                    assertThat(answer(client, "KeyStock", fields("count", 3_000_000_000L)))
                            .isEqualTo(invalid("count"));
                    assertThat(answer(client, "KeyStock", fields("count", 1, "until", "bad")))
                            .isEqualTo(invalid("until"));
                    assertThat(answer(client, "KeyStock", fields("count", 1.0, "until", 5)))
                            .isEqualTo(invalid("until"));
                    assertThat(answer(client, "CertifyStock", fields()))
                            .isEqualTo(invalid("certificates"));
                    assertThat(answer(client, "CertifyStock", fields("certificates", "x")))
                            .isEqualTo(invalid("certificates"));
                    assertThat(answer(client, "CertifyStock", fields("certificates", List.of(7))))
                            .isEqualTo(invalid("certificates"));
                });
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
}
