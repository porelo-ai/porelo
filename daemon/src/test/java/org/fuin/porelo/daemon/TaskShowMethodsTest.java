package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.runtime.Podman;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.Sidecar;
import org.fuin.porelo.wire.varlink.VarlinkClient;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.fuin.porelo.wire.varlink.VarlinkServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A task shows its person a picture over its own socket, within its project file's bounds; the
 * person lists it and reads Porelo's copy.
 *
 * <p>The copy out of the container runs the daemon's own read script against a folder standing for
 * the task's workspace, through a stand-in podman that hands the script on with the folder before
 * the path: the link and path checks are the script's own.
 */
class TaskShowMethodsTest {
    private static final String TASK = "porelo-uc-work";
    private static final String OTHER = "porelo-uc-other";
    private static final String SHOW = PoreloDaemon.INTERFACE + ".Show";
    private static final String SHOWN = PoreloDaemon.INTERFACE + ".Shown";
    private static final String CONTENT = PoreloDaemon.INTERFACE + ".ShownContent";

    @TempDir Path dir;
    private final FakeCommandRunner runner = new FakeCommandRunner();
    private Path workspace;

    @BeforeEach
    void standIn() throws IOException {
        // The folder that stands for every task's container root: /workspace lies under it.
        final Path root = Files.createDirectories(dir.resolve("root"));
        workspace = Files.createDirectories(root.resolve("workspace"));
        final Path podman = dir.resolve("podman");
        // exec --user agent <container> sh -c <script> sh <path> <most>: the script runs here, on
        // the path under the folder.
        Files.writeString(
                podman,
                "#!/bin/sh\nexec sh -c \"$7\" sh \"" + root + "$9\" \"${10}\"\n",
                StandardCharsets.UTF_8);
        Files.setPosixFilePermissions(podman, PosixFilePermissions.fromString("rwx------"));
        System.setProperty(Podman.NAMED, podman.toString());
    }

    @AfterEach
    void noStandIn() {
        System.clearProperty(Podman.NAMED);
    }

    private PoreloContext context() throws IOException {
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
        final var context =
                new PoreloContext(runner, new PoreloPaths(xdg, dir.resolve("bin")), args -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
        recorded(context, TASK, "a".repeat(64));
        recorded(context, OTHER, "b".repeat(64));
        final StringBuilder listed = new StringBuilder();
        new java.util.TreeMap<>(Map.of(TASK, "a".repeat(64), OTHER, "b".repeat(64)))
                .forEach(
                        (task, id) ->
                                listed.append(task)
                                        .append("\tUp 1 minute\t1788500000\t0\tuc\tguarded\tr\t\t")
                                        .append(id)
                                        .append('\n'));
        runner.answering("ps", listed.toString());
        return context;
    }

    /** Records a task of project 'uc' under a container id, as its start does. */
    private static void recorded(final PoreloContext context, final String task, final String id)
            throws IOException {
        final Path state = context.paths().tasks().taskRecord(task);
        Sidecar.recordId(state, id);
        new Sidecar(
                        Sidecar.VERSION,
                        "uc",
                        "guarded",
                        "/rules",
                        "/dns",
                        "/porelo",
                        context.paths().tasks().containerState(task).toString())
                .writeTo(state.resolve("sidecar.json"));
        new org.fuin.porelo.app.model.RunPlace(
                        new org.fuin.porelo.gate.review.TaskParts(
                                org.fuin.porelo.gate.review.TaskParts.Workspace.OWN,
                                List.of(),
                                true,
                                java.util.Set.of(
                                        org.fuin.porelo.gate.review.Right.PUSH,
                                        org.fuin.porelo.gate.review.Right.REPLY),
                                false),
                        null,
                        task.substring("porelo-uc-".length()))
                .writeTo(Files.createDirectories(context.paths().tasks().containerState(task)));
    }

    /** Records the project 'uc' with a file allowing what {@code limits} says. */
    private void project(final String limits, final String methods) throws IOException {
        final Path file =
                Files.writeString(
                        dir.resolve("project.yml"),
                        "project:\n  name: uc\n  security_class: guarded\nimage:\n  from: ubuntu:24.04\n"
                                + limits
                                + "mcp:\n  methods: ["
                                + methods
                                + "]\n  agents:\n    example:\n  tasks: 1\n  minutes: 60\n");
        Files.writeString(
                Files.createDirectories(dir.resolve("data/porelo/projects")).resolve("uc"),
                file + "\n");
    }

    /**
     * A PNG of the given size in pixels, padded to {@code bytes}: at least its header and a chunk's
     * head after it.
     */
    private static byte[] png(final int width, final int height, final int bytes) {
        final byte[] png = new byte[Math.max(bytes, 45)];
        final byte[] head = {
            (byte) 0x89, 'P', 'N', 'G', 0x0d, 0x0a, 0x1a, 0x0a, 0, 0, 0, 13, 'I', 'H', 'D', 'R'
        };
        System.arraycopy(head, 0, png, 0, head.length);
        java.nio.ByteBuffer.wrap(png, 16, 8).putInt(width).putInt(height);
        return png;
    }

    private static Map<String, Object> show(final String task, final String path) {
        final Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("task", task);
        parameters.put("path", path);
        return parameters;
    }

    private void asThePerson(final PoreloContext context, final Body body) throws Exception {
        try (VarlinkServer server = PoreloDaemon.serving(context, dir.resolve("person.sock"))) {
            final Thread thread = Thread.ofPlatform().daemon().start(server);
            try (VarlinkClient client = new VarlinkClient(server.socketPath())) {
                body.run(client);
            } finally {
                server.close();
                thread.join(java.time.Duration.ofSeconds(5));
            }
        }
    }

    private static void asTheTask(final PoreloContext context, final String task, final Body body)
            throws Exception {
        try (McpTaskSockets sockets = new McpTaskSockets(context)) {
            final Path socket = sockets.open(task, "uc").orElseThrow();
            try (VarlinkClient client = new VarlinkClient(socket)) {
                body.run(client);
            }
        }
    }

    @FunctionalInterface
    private interface Body {
        void run(VarlinkClient client) throws Exception;
    }

    private static List<?> drafts(final Map<String, Object> answer) {
        return (List<?>) answer.get("drafts");
    }

    private static Map<String, Object> draft(final Object row) {
        final Map<String, Object> keyed = new LinkedHashMap<>();
        ((Map<?, ?>) row).forEach((key, value) -> keyed.put(String.valueOf(key), value));
        return keyed;
    }

    private static void refused(final Throwable thrown, final String error) {
        assertThat(thrown)
                .as("refused as " + error)
                .isInstanceOfSatisfying(
                        VarlinkException.class,
                        ex ->
                                assertThat(ex.getErrorName())
                                        .as("typed refusal")
                                        .isEqualTo(PoreloDaemon.INTERFACE + "." + error));
    }

    @Test
    void aShownPngIsKeptListedAndReadBackByteForByte() throws Exception {
        final PoreloContext context = context();
        project("limits:\n  shown: 3\n", "Show, List");
        final byte[] picture = png(640, 480, 300_000);
        Files.write(workspace.resolve("shot.png"), picture);
        asTheTask(
                context,
                TASK,
                client ->
                        assertThat(client.call(SHOW, show(TASK, "shot.png")))
                                .as("the first picture's number")
                                .containsEntry("number", 1L));
        asThePerson(
                context,
                client -> {
                    final Map<String, Object> answer = client.call(SHOWN, Map.of("task", TASK));
                    assertThat(drafts(answer)).as("one kept").hasSize(1);
                    assertThat(draft(drafts(answer).getFirst()))
                            .as("as Porelo read it")
                            .containsEntry("number", 1L)
                            .containsEntry("kind", "png")
                            .containsEntry("width", 640L)
                            .containsEntry("height", 480L)
                            .containsEntry("size", 300_000L)
                            .containsEntry("name", "shot.png")
                            .doesNotContainKey("dropped");
                    final java.io.ByteArrayOutputStream read = new java.io.ByteArrayOutputStream();
                    long offset = 0;
                    boolean more = true;
                    int parts = 0;
                    while (more) {
                        final Map<String, Object> part =
                                client.call(
                                        CONTENT,
                                        Map.of("task", TASK, "number", 1, "offset", offset));
                        final byte[] data = Base64.getDecoder().decode((String) part.get("data"));
                        read.write(data);
                        offset += data.length;
                        more = Boolean.TRUE.equals(part.get("more"));
                        parts++;
                    }
                    assertThat(read.toByteArray()).as("byte for byte").isEqualTo(picture);
                    assertThat(parts).as("in parts of at most 256 KiB").isEqualTo(2);
                });
    }

    @Test
    void aMalformedShowOfItsOwnTaskNamesTheFieldAndAnEmptyPathIsNoFile() throws Exception {
        // A path that is no string is a malformed call; an empty one is a path to no file.
        final PoreloContext context = context();
        project("limits:\n  shown: 3\n", "Show");
        asTheTask(
                context,
                TASK,
                client -> {
                    final Map<Map<String, Object>, String> named = new LinkedHashMap<>();
                    named.put(Map.of("task", TASK, "path", 7), "path");
                    named.put(Map.of("task", TASK), "path");
                    named.put(Map.of("task", TASK, "path", "a.png", "zz", 1, "aa", 1), "aa");
                    named.forEach(
                            (call, field) ->
                                    assertThat(
                                                    org.assertj.core.api.Assertions.catchThrowable(
                                                            () -> client.call(SHOW, call)))
                                            .as("%s", call)
                                            .isInstanceOfSatisfying(
                                                    VarlinkException.class,
                                                    ex -> {
                                                        assertThat(ex.getErrorName())
                                                                .isEqualTo(
                                                                        "org.varlink.service"
                                                                                + ".InvalidParameter");
                                                        assertThat(ex.getParameters())
                                                                .containsEntry("parameter", field);
                                                    }));
                    final Throwable empty =
                            org.assertj.core.api.Assertions.catchThrowable(
                                    () -> client.call(SHOW, show(TASK, "")));
                    refused(empty, "FileNameRefused");
                });
    }

    @Test
    void htmlNamedPngALinkOutAPathWithDotsAndAFileOverTheBoundAreEachRefusedByName()
            throws Exception {
        final PoreloContext context = context();
        project("limits:\n  shown: 3\n  shown_bytes: 1k\n", "Show");
        Files.writeString(workspace.resolve("page.png"), "<!DOCTYPE html><html><script>x</script>");
        Files.createSymbolicLink(workspace.resolve("passwd.png"), Path.of("/etc/passwd"));
        Files.createDirectories(dir.resolve("root/elsewhere"));
        Files.write(dir.resolve("root/elsewhere/real.png"), png(1, 1, 40));
        Files.createSymbolicLink(workspace.resolve("away"), dir.resolve("root/elsewhere"));
        Files.write(workspace.resolve("big.png"), png(10, 10, 2048));
        asTheTask(
                context,
                TASK,
                client -> {
                    final Throwable html =
                            org.assertj.core.api.Assertions.catchThrowable(
                                    () -> client.call(SHOW, show(TASK, "page.png")));
                    refused(html, "NotAPicture");
                    assertThat(((VarlinkException) html).getParameters())
                            .as("the kind its bytes were read as")
                            .containsEntry("kind", "html");
                    refused(
                            org.assertj.core.api.Assertions.catchThrowable(
                                    () -> client.call(SHOW, show(TASK, "passwd.png"))),
                            "FileNameRefused");
                    refused(
                            org.assertj.core.api.Assertions.catchThrowable(
                                    () -> client.call(SHOW, show(TASK, "away/real.png"))),
                            "FileNameRefused");
                    refused(
                            org.assertj.core.api.Assertions.catchThrowable(
                                    () ->
                                            client.call(
                                                    SHOW, show(TASK, "/workspace/../etc/passwd"))),
                            "FileNameRefused");
                    final Throwable big =
                            org.assertj.core.api.Assertions.catchThrowable(
                                    () -> client.call(SHOW, show(TASK, "big.png")));
                    refused(big, "PictureTooLarge");
                    assertThat(((VarlinkException) big).getParameters())
                            .as("the bound")
                            .containsEntry("limit", 1024L);
                });
        asThePerson(
                context,
                client ->
                        assertThat(drafts(client.call(SHOWN, Map.of("task", TASK))))
                                .as("nothing kept")
                                .isEmpty());
    }

    @Test
    void anSvgIsKeptOnlyAsCleanedAndItsHashIsThatOfTheCleanedBytes() throws Exception {
        final PoreloContext context = context();
        project("limits:\n  shown: 3\n", "Show");
        Files.writeString(
                workspace.resolve("chart.svg"),
                "<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"40\" height=\"30\">"
                        + "<script>console.log('marker')</script>"
                        + "<rect width=\"10\" height=\"10\" onclick=\"console.log('marker')\"/>"
                        + "</svg>");
        asTheTask(
                context,
                TASK,
                client ->
                        assertThat(client.call(SHOW, show(TASK, "chart.svg")))
                                .as("kept as the first picture")
                                .containsEntry("number", 1L));
        asThePerson(
                context,
                client -> {
                    final Map<String, Object> answer = client.call(SHOWN, Map.of("task", TASK));
                    assertThat(drafts(answer)).as("one kept").hasSize(1);
                    final Map<String, Object> draft = draft(drafts(answer).getFirst());
                    assertThat(draft)
                            .as("an svg of its stated size")
                            .containsEntry("kind", "svg")
                            .containsEntry("width", 40L)
                            .containsEntry("height", 30L)
                            .containsEntry("name", "chart.svg");
                    final Map<String, Object> part =
                            client.call(CONTENT, Map.of("task", TASK, "number", 1));
                    assertThat(part).as("in one part").containsEntry("more", false);
                    final byte[] kept = Base64.getDecoder().decode((String) part.get("data"));
                    assertThat(new String(kept, StandardCharsets.UTF_8))
                            .as("the cleaned svg, its drawing kept")
                            .contains("<rect width=\"10\" height=\"10\"/>")
                            .doesNotContain("script")
                            .doesNotContain("onclick")
                            .doesNotContain("marker");
                    assertThat(draft)
                            .as("size and hash of the cleaned bytes")
                            .containsEntry("size", (long) kept.length)
                            .containsEntry(
                                    "sha256",
                                    java.util.HexFormat.of()
                                            .formatHex(
                                                    java.security.MessageDigest.getInstance(
                                                                    "SHA-256")
                                                            .digest(kept)));
                });
    }

    @Test
    void anSvgLargerOnceCleanedIsRefusedByTheBoundAndNothingIsKept() throws Exception {
        final PoreloContext context = context();
        project("limits:\n  shown: 3\n  shown_bytes: 1k\n", "Show");
        // 900 quotes fit the bound; written as &quot; they are six bytes each.
        Files.writeString(
                workspace.resolve("quotes.svg"),
                "<svg xmlns=\"http://www.w3.org/2000/svg\" id='" + "\"".repeat(900) + "'/>");
        assertThat(Files.size(workspace.resolve("quotes.svg")))
                .as("within the bound as shown")
                .isLessThan(1024);
        asTheTask(
                context,
                TASK,
                client -> {
                    final Throwable thrown =
                            org.assertj.core.api.Assertions.catchThrowable(
                                    () -> client.call(SHOW, show(TASK, "quotes.svg")));
                    refused(thrown, "PictureTooLarge");
                    assertThat(((VarlinkException) thrown).getParameters())
                            .as("the bound")
                            .containsEntry("limit", 1024L);
                });
        asThePerson(
                context,
                client ->
                        assertThat(drafts(client.call(SHOWN, Map.of("task", TASK))))
                                .as("nothing kept")
                                .isEmpty());
    }

    @Test
    void anSvgWithADoctypeOrTooDeepIsRefusedAsNotAPictureAndNothingIsKept() throws Exception {
        final PoreloContext context = context();
        project("limits:\n  shown: 3\n", "Show");
        Files.writeString(
                workspace.resolve("doctype.svg"),
                "<!DOCTYPE svg [<!ENTITY marker \"marker\">]>"
                        + "<svg xmlns=\"http://www.w3.org/2000/svg\"><text>&marker;</text></svg>");
        Files.writeString(
                workspace.resolve("deep.svg"),
                "<svg xmlns=\"http://www.w3.org/2000/svg\">"
                        + "<g>".repeat(64)
                        + "</g>".repeat(64)
                        + "</svg>");
        asTheTask(
                context,
                TASK,
                client -> {
                    for (final String file : List.of("doctype.svg", "deep.svg")) {
                        final Throwable thrown =
                                org.assertj.core.api.Assertions.catchThrowable(
                                        () -> client.call(SHOW, show(TASK, file)));
                        refused(thrown, "NotAPicture");
                        assertThat(((VarlinkException) thrown).getParameters())
                                .as("%s named as an svg", file)
                                .containsEntry("kind", "svg");
                    }
                });
        asThePerson(
                context,
                client ->
                        assertThat(drafts(client.call(SHOWN, Map.of("task", TASK))))
                                .as("nothing kept")
                                .isEmpty());
    }

    @Test
    void pastTheBoundTheOldestIsPushedOutAndAWatchSeesBoth() throws Exception {
        final PoreloContext context = context();
        project("limits:\n  shown: 2\n", "Show");
        for (int index = 1; index <= 3; index++) {
            Files.write(workspace.resolve(index + ".png"), png(index, index, 64));
        }
        asTheTask(
                context,
                TASK,
                client -> {
                    client.call(SHOW, show(TASK, "1.png"));
                    client.call(SHOW, show(TASK, "2.png"));
                });
        final List<Map<String, Object>> seen = new java.util.concurrent.CopyOnWriteArrayList<>();
        asThePerson(
                context,
                client -> {
                    final Thread watch =
                            Thread.ofPlatform()
                                    .daemon()
                                    .start(
                                            () ->
                                                    client.callMore(
                                                            SHOWN,
                                                            Map.of("task", TASK),
                                                            reply -> {
                                                                seen.add(reply);
                                                                return seen.size() < 3;
                                                            },
                                                            java.time.Duration.ofSeconds(20)));
                    final long until = System.nanoTime() + 10_000_000_000L;
                    while (seen.isEmpty() && System.nanoTime() < until) {
                        Thread.sleep(20);
                    }
                    asTheTask(context, TASK, task -> task.call(SHOW, show(TASK, "3.png")));
                    watch.join(java.time.Duration.ofSeconds(20));
                });
        assertThat(seen).as("the kept ones, then the new one, then the pushed-out one").hasSize(3);
        assertThat(drafts(seen.get(0))).as("first the two kept").hasSize(2);
        final List<Object> changes = new ArrayList<>();
        changes.addAll(drafts(seen.get(1)));
        changes.addAll(drafts(seen.get(2)));
        assertThat(changes.stream().map(TaskShowMethodsTest::draft).toList())
                .as("number 3 kept and number 1 pushed out")
                .anySatisfy(
                        row ->
                                assertThat(row)
                                        .containsEntry("number", 3L)
                                        .doesNotContainKey("dropped"))
                .anySatisfy(
                        row ->
                                assertThat(row)
                                        .containsEntry("number", 1L)
                                        .containsEntry("dropped", true));
        asThePerson(
                context,
                client -> {
                    assertThat(drafts(client.call(SHOWN, Map.of("task", TASK))))
                            .as("the newest two")
                            .extracting(row -> draft(row).get("number"))
                            .containsExactly(2L, 3L);
                    refused(
                            org.assertj.core.api.Assertions.catchThrowable(
                                    () -> client.call(CONTENT, Map.of("task", TASK, "number", 1))),
                            "NoSuchDraft");
                });
    }

    @Test
    void aTaskSocketReadsNoPictureAndShowsNoneForAnother() throws Exception {
        final PoreloContext context = context();
        // A project cannot even list Shown or ShownContent for its tasks: its file is refused.
        project("limits:\n  shown: 2\n", "Show");
        Files.write(workspace.resolve("a.png"), png(2, 2, 64));
        asTheTask(
                context,
                TASK,
                client -> {
                    refused(
                            org.assertj.core.api.Assertions.catchThrowable(
                                    () -> client.call(SHOW, show(OTHER, "a.png"))),
                            "NotItsOwn");
                    assertThatThrownBy(() -> client.call(SHOWN, Map.of("task", TASK)))
                            .as("Shown is never a task's")
                            .isInstanceOf(VarlinkException.class);
                    assertThatThrownBy(
                                    () -> client.call(CONTENT, Map.of("task", TASK, "number", 1)))
                            .as("ShownContent is never a task's")
                            .isInstanceOf(VarlinkException.class);
                });
    }

    @Test
    void aProjectThatAllowsNoPictureRefusesShowByItsBound() throws Exception {
        final PoreloContext context = context();
        project("", "Show");
        Files.write(workspace.resolve("a.png"), png(2, 2, 64));
        asTheTask(
                context,
                TASK,
                client -> {
                    final Throwable thrown =
                            org.assertj.core.api.Assertions.catchThrowable(
                                    () -> client.call(SHOW, show(TASK, "a.png")));
                    refused(thrown, "NotAllowed");
                    assertThat(
                                    String.valueOf(
                                            ((VarlinkException) thrown)
                                                    .getParameters()
                                                    .get("message")))
                            .as("names the bound")
                            .contains("limits.shown");
                });
    }
}
