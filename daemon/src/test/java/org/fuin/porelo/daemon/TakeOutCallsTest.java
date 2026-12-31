package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.contracts.http.ContractException;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.runtime.recording.RecordingRuntime;
import org.fuin.porelo.testing.DaemonClient;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

/**
 * TakeOut and FilesOf on the person's socket.
 *
 * <p>The harm guarded: a file of an agent's comes out though nobody was reminded what it may do, a
 * refusal that does not say what is wrong, and a daemon without the function that loses the
 * hand-ins with it.
 */
@ExtendWith(WatcherStandIn.class)
class TakeOutCallsTest {

    private static final String TASK = "porelo-uc-shell";

    private static final String FILE = "/workspace/report.txt";

    @TempDir Path dir;

    private final RecordingRuntime runtime = new RecordingRuntime();

    private interface Calls {
        void with(DaemonClient client) throws Exception;
    }

    @BeforeEach
    void aStoppedTaskWithAFile() {
        final RecordingRuntime.Task task = new RecordingRuntime.Task(TASK, "c1");
        task.running = false;
        task.files.put(FILE, "marker");
        runtime.state().tasks.put(TASK, task);
    }

    private void serving(final OfferedFunctions functions, final Calls calls) throws Exception {
        final XdgPaths xdg =
                new XdgPaths(
                        dir.resolve("config"),
                        dir.resolve("data"),
                        dir.resolve("state"),
                        dir.resolve("run"),
                        dir);
        final PoreloContext context =
                new PoreloContext(
                                new FakeCommandRunner(),
                                new PoreloPaths(xdg, dir.resolve("bin")),
                                arguments -> 0)
                        .withRuntimes(settings -> runtime);
        final Path socket = dir.resolve("porelod.sock");
        try (DaemonSocket server =
                PoreloDaemon.serving(
                        context,
                        socket,
                        org.fuin.porelo.core.process.SocketPeer::read,
                        null,
                        null,
                        new ReadingSweep(Duration.ofMinutes(1)),
                        null,
                        null,
                        functions)) {
            final Thread thread = Thread.ofVirtual().start(server);
            try (DaemonClient client = new DaemonClient(socket)) {
                calls.with(client);
            } finally {
                server.close();
                thread.join(Duration.ofSeconds(5));
            }
        }
    }

    private static Map<String, Object> asking(final String path, final Object... more) {
        final Map<String, Object> request = new LinkedHashMap<>();
        request.put("task", TASK);
        request.put("path", path);
        request.put("accepted", true);
        request.put("offset", 0);
        for (int n = 0; n < more.length; n += 2) {
            request.put((String) more[n], more[n + 1]);
        }
        return request;
    }

    /** The error a call ends with and what it says. */
    private static String refused(
            final DaemonClient client, final String call, final Map<String, Object> request)
            throws Exception {
        try {
            return "answered " + client.call(call, request);
        } catch (final ContractException ex) {
            return ex.error() + " " + ex.parameters();
        }
    }

    @Test
    void whoTookAFileIsWrittenDownOnceAndTheTasksOwnLimitHolds() throws Exception {
        final Path limit = Files.createDirectories(dir.resolve("run/" + TASK));
        Files.writeString(limit.resolve("take-out.limit"), "6");
        serving(
                OfferedFunctions.ALL,
                client -> {
                    final Object copy = client.call("TakeOut", asking(FILE)).get("copy");
                    client.call("TakeOut", asking(FILE, "copy", copy));
                    client.call("TakeOut", asking(FILE, "copy", copy, "offset", 6));

                    Files.writeString(limit.resolve("take-out.limit"), "5");
                    assertThat(refused(client, "TakeOut", asking(FILE)))
                            .isEqualTo("FileTooLarge {bytes=6, limit=5}");
                    Files.writeString(limit.resolve("take-out.limit"), "lots");
                    assertThat(refused(client, "TakeOut", asking(FILE)))
                            .startsWith("Failed")
                            .contains("limit");
                });

        assertThat(dir.resolve("state/taken-files/" + TASK + ".jsonl"))
                .content()
                .as("one line for three parts, and none for what was refused")
                .hasLineCount(1)
                .contains(FILE, "\"bytes\":6", System.getProperty("user.name"))
                .doesNotContain("marker");
    }

    @Test
    void aFileOfAStoppedTaskComesOutWholeAndItsCopyGoesAfterTheEnd() throws Exception {
        serving(
                OfferedFunctions.ALL,
                client -> {
                    final Map<String, Object> first = client.call("TakeOut", asking(FILE));
                    assertThat(
                                    new String(
                                            Base64.getDecoder().decode((String) first.get("part")),
                                            StandardCharsets.UTF_8))
                            .isEqualTo("marker");
                    assertThat(first).containsEntry("name", "report.txt");
                    final Object copy = first.get("copy");

                    assertThat(client.call("TakeOut", asking(FILE, "copy", copy, "offset", 6)))
                            .containsEntry("part", "");
                    final long until = System.nanoTime() + Duration.ofSeconds(20).toNanos();
                    String last;
                    do {
                        last = refused(client, "TakeOut", asking(FILE, "copy", copy));
                    } while (last.startsWith("answered") && System.nanoTime() < until);
                    assertThat(last).isEqualTo("CopyGone {copy=" + copy + "}");
                    assertThat(runtime.state().tasks.get(TASK).running)
                            .as("the task stays stopped")
                            .isFalse();
                });
    }

    @Test
    void nothingOfTheTaskIsLookedAtBeforeTheReminderIsAccepted() throws Exception {
        serving(
                OfferedFunctions.ALL,
                client -> {
                    final Object copy = client.call("TakeOut", asking(FILE)).get("copy");
                    runtime.state().asked.clear();

                    assertThat(refused(client, "TakeOut", asking(FILE, "accepted", false)))
                            .isEqualTo("ReminderNotAccepted {path=" + FILE + "}");
                    assertThat(
                                    refused(
                                            client,
                                            "TakeOut",
                                            asking(FILE, "accepted", false, "copy", copy)))
                            .as("a later part")
                            .isEqualTo("ReminderNotAccepted {path=" + FILE + "}");
                    final Map<String, Object> silent = asking(FILE);
                    silent.remove("accepted");
                    assertThat(refused(client, "TakeOut", silent))
                            .isEqualTo("InvalidParameter {parameter=accepted}");
                    assertThat(runtime.state().asked).isEmpty();
                });
    }

    @Test
    void eachRefusalNamesWhatIsWrong() throws Exception {
        serving(
                OfferedFunctions.ALL,
                client -> {
                    assertThat(refused(client, "TakeOut", asking("report.txt")))
                            .isEqualTo("InvalidParameter {parameter=path}");
                    assertThat(refused(client, "TakeOut", asking("/a\nb")))
                            .isEqualTo("InvalidParameter {parameter=path}");
                    assertThat(refused(client, "TakeOut", asking(FILE, "offset", 1)))
                            .as("a new copy begins at its beginning")
                            .isEqualTo("InvalidParameter {parameter=offset}");
                    assertThat(refused(client, "TakeOut", asking("/workspace/x/../none")))
                            .isEqualTo("NoSuchPath {task=" + TASK + ", path=/workspace/none}");
                    assertThat(refused(client, "TakeOut", asking(FILE, "task", "porelo-uc-none")))
                            .isEqualTo("NoSuchTask {task=porelo-uc-none}");
                });
    }

    @Test
    void aFolderIsListedPageByPageAndAPageOfAnotherListingIsRefused() throws Exception {
        final Command command = Command.of("podman", "unshare");
        final String entry =
                "{\"name\":\"%s\",\"path\":\"/workspace/%s\",\"folder\":false,\"link\":false,"
                        + "\"readable\":true,\"bytes\":6}";
        runtime.state().beside =
                question ->
                        new CommandResult(
                                command,
                                0,
                                question.contains("\"after\":\"a\"")
                                        ? "{\"refused\":null,\"entries\":["
                                                + entry.replace("%s", "b")
                                                + "],\"after\":null}"
                                        : "{\"refused\":null,\"entries\":["
                                                + entry.replace("%s", "a")
                                                + "],\"after\":\"a\"}",
                                "");
        serving(
                OfferedFunctions.ALL,
                client -> {
                    final Map<String, Object> first = client.call("FilesOf", Map.of("task", TASK));
                    assertThat(first)
                            .containsEntry("path", "/workspace")
                            .containsEntry("home", "/workspace")
                            .containsEntry("parent", "/");
                    final Object next = first.get("next");
                    assertThat(next).isNotNull();
                    final Map<String, Object> second =
                            client.call("FilesOf", Map.of("task", TASK, "from", next));
                    assertThat(String.valueOf(second.get("entries"))).contains("/workspace/b");
                    assertThat(second.get("next")).isNull();
                    assertThat(
                                    refused(
                                            client,
                                            "FilesOf",
                                            Map.of("task", TASK, "path", "/", "from", next)))
                            .isEqualTo("InvalidParameter {parameter=from}");
                });
    }

    // Harm: a daemon without the function serves no hand-ins either, or names what it lacks.
    @Test
    void withoutTakingOutTheHandInsAreStillServed() throws Exception {
        final Set<String> rest = new HashSet<>(OfferedFunctions.ALL.offered());
        rest.remove("TakeOut");
        serving(
                new OfferedFunctions(rest),
                client -> {
                    assertThat(client.call("HandIns", Map.of("task", TASK))).containsKey("record");
                    for (final String call : List.of("TakeOut", "FilesOf")) {
                        assertThat(refused(client, call, asking(FILE)))
                                .as(call)
                                .startsWith("MethodNotFound");
                    }
                    assertThat(client.described())
                            .contains("HandIns")
                            .doesNotContain("TakeOut", "FilesOf");
                    assertThat(String.valueOf(client.call("Describe", Map.of()).get("functions")))
                            .contains("TaskFiles")
                            .doesNotContain("TakeOut");
                });
        assertThat(Files.exists(dir.resolve("state/take-outs"))).isFalse();
    }
}
