package org.fuin.porelo.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.fuin.porelo.acceptance.AnsweringServer.Document;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The functions the scenarios ask the daemon with, run by a real shell against the contracts' own
 * server.
 *
 * <p>Harm guarded: a fault in one of them fails, or worse passes, every scenario that asks the
 * daemon, and is seen only on a machine hours later.
 */
class DaemonCallsTest {

    @TempDir private Path runtime;

    private AnsweringServer server;

    @BeforeEach
    void start() throws Exception {
        final Path directory =
                Files.createDirectory(
                        runtime.resolve("porelo"),
                        PosixFilePermissions.asFileAttribute(
                                PosixFilePermissions.fromString("rwx------")));
        server =
                new AnsweringServer(
                        directory.resolve("porelod.sock"),
                        (call, answers) -> {
                            final Object asked = call.request().toDocument().get("asked");
                            if (answers.streaming()) {
                                answers.more(new Document(Map.of("line", "first")));
                            }
                            answers.last(new Document(Map.of("heard", String.valueOf(asked))));
                        });
    }

    @AfterEach
    void stop() {
        server.close();
    }

    @Test
    void aScriptThatAsksNothingStaysAsItWas() {
        assertThat(DaemonCalls.with("echo marker")).isEqualTo("echo marker");
    }

    @Test
    void theShellFunctionPrintsOneAnswerALineAndAnErrorsNameAllTheSame() throws Exception {
        assertThat(
                        bash(
                                """
                                ask_daemon 10 Stub/Call '{"asked":"it'"'"'s"}'
                                printf '{"asked":"piped"}' | ask_daemon 10 Stub/Call @-
                                ask_daemon 10 Stub/Call
                                ask_daemon 10 Stub/Absent
                                ask_daemon 10 Stub/Call '{}' -N -H 'Accept: text/event-stream' | grep '^data: '
                                """))
                .isEqualTo(
                        """
                        {"heard":"it's"}
                        {"heard":"piped"}
                        {"heard":"null"}
                        {"error":"MethodNotFound","parameters":{"method":"Stub/Absent"}}
                        data: {"line":"first"}
                        data: {"heard":"null"}
                        """);
    }

    @Test
    void theShellFunctionIsTakenAlongIntoAFile() throws Exception {
        assertThat(
                        bash(
                                """
                                declare -f ask_daemon > "$XDG_RUNTIME_DIR/kept.sh"
                                bash -c '. "$XDG_RUNTIME_DIR/kept.sh"; ask_daemon 10 Stub/Call "{\\"asked\\":\\"later\\"}"'
                                """))
                .isEqualTo("{\"heard\":\"later\"}\n");
    }

    @Test
    void thePythonFunctionsReadAnAnswerAnErrorAndEveryEventOfAStream() throws Exception {
        assertThat(
                        bash(
                                """
                                { daemon_python; cat <<'PY'; } | python3 - marker
                                import sys
                                print(daemon_ask("Stub/Call", {"asked": sys.argv[1]}))
                                print(daemon_ask("Stub/Absent", {})["error"])
                                for event, answer in daemon_stream("Stub/Call", {}):
                                    print(event, answer)
                                for event, answer in daemon_stream("Stub/Absent", {}):
                                    print(event, answer["error"])
                                PY
                                """))
                .isEqualTo(
                        """
                        {'heard': 'marker'}
                        MethodNotFound
                        more {'line': 'first'}
                        last {'heard': 'null'}
                        error MethodNotFound
                        """);
    }

    @Test
    void theStepsOwnCallAsksTheSameSocket() throws Exception {
        assertThat(bash(DaemonCalls.ask(10, "Stub/Call", Map.of("asked", "a 'quoted' word"))))
                .isEqualTo("{\"heard\":\"a 'quoted' word\"}\n");
    }

    private String bash(final String script) throws Exception {
        final ProcessBuilder builder =
                new ProcessBuilder("bash", "-c", DaemonCalls.with(script))
                        .redirectErrorStream(true)
                        .redirectOutput(runtime.resolve("said").toFile());
        builder.environment().put("XDG_RUNTIME_DIR", runtime.toString());
        final Process process = builder.start();
        process.getOutputStream().close();
        assertThat(process.waitFor(60, TimeUnit.SECONDS)).as("the script ended").isTrue();
        return Files.readString(runtime.resolve("said"), StandardCharsets.UTF_8);
    }
}
