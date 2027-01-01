package org.fuin.porelo.containers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.lang.reflect.Proxy;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.core.archive.Archive;
import org.fuin.porelo.core.archive.TarEntry;
import org.fuin.porelo.core.archive.TarReader;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Copies in and out, with this machine's own shell and tar in the place of a container's. */
class CopiesTest {

    private static final String ID = "1".repeat(64);

    private static final Copies.Bounds SMALL =
            new Copies.Bounds(3, 10_000, 20_000, Duration.ofSeconds(20));

    @TempDir Path dir;

    private Path inside;

    private final List<LocalTools.Local> begun = new CopyOnWriteArrayList<>();

    private Copies copies;

    @BeforeEach
    void open() throws IOException {
        inside = Files.createDirectory(dir.resolve("inside"));
        copies = copies(SMALL);
    }

    private Copies copies(final Copies.Bounds bounds) {
        return new Copies(
                (id, command) -> {
                    final LocalTools.Local local = LocalTools.Local.of(command);
                    begun.add(local);
                    return local;
                },
                LocalTools.carried(dir.resolve("carrier"), "bash", "sleep", "tar"),
                bounds);
    }

    @AfterEach
    void close() {
        copies.close();
        begun.forEach(LocalTools.Local::close);
    }

    private void in(final Path folder, final byte[] archive) throws IOException {
        copies.in(
                ID,
                CopyPath.absolute(folder.toString()),
                new ByteArrayInputStream(archive),
                () -> {});
    }

    /** Copies out and gives what the client got; the stat is kept in the first place. */
    private byte[] out(final Path path, final Map<String, Object> stat) throws IOException {
        final ByteArrayOutputStream client = new ByteArrayOutputStream();
        copies.out(
                ID,
                CopyPath.absolute(path.toString()),
                (said, copy) -> {
                    final String text =
                            new String(Base64.getDecoder().decode(said), StandardCharsets.UTF_8);
                    ((Map<?, ?>) Json.parse(text))
                            .forEach((key, value) -> stat.put(String.valueOf(key), value));
                    return client;
                },
                () -> {});
        return client.toByteArray();
    }

    @Test
    void aFileThatIsNamedFromTheRootLiesWithItsModeWhereItIsCopied() throws IOException {
        in(
                inside,
                new Archive()
                        .folder("/init.d/")
                        .entry('0', "/init.d/run.sh", "", 0750, Archive.latin("marker"))
                        .ended());

        assertThat(inside.resolve("init.d/run.sh")).hasContent("marker");
        assertThat(
                        PosixFilePermissions.toString(
                                Files.getPosixFilePermissions(inside.resolve("init.d/run.sh"))))
                .isEqualTo("rwxr-x---");
    }

    @Test
    void aFolderAndALinkThatAreThereStayAsTheyAre() throws IOException {
        // Harm: a copy to /bin/x takes the link /bin away, and nothing in the container runs.
        Files.createDirectory(inside.resolve("real"));
        Files.setPosixFilePermissions(
                inside.resolve("real"), PosixFilePermissions.fromString("rwx------"));
        Files.createSymbolicLink(inside.resolve("bin"), Path.of("real"));

        in(inside, new Archive().folder("./").folder("bin").file("bin/x", "marker").ended());

        assertThat(inside.resolve("bin")).isSymbolicLink();
        assertThat(inside.resolve("real/x")).hasContent("marker");
        assertThat(
                        PosixFilePermissions.toString(
                                Files.getPosixFilePermissions(inside.resolve("real"))))
                .isEqualTo("rwx------");
    }

    @ParameterizedTest
    @ValueSource(strings = {"../out", "a/../../out", "/../out"})
    void aNameThatLeadsUpwardsIsRefused(final String name) {
        assertThatThrownBy(() -> in(inside, new Archive().file(name, "marker").ended()))
                .isInstanceOf(Refused.class)
                .hasMessageContaining("holds ..");
        assertThat(dir.resolve("out")).doesNotExist();
    }

    @ParameterizedTest
    @ValueSource(chars = {'1', '2', '3', '4', '6'})
    void aLinkOrADeviceIsRefusedAndNothingFollowsThroughIt(final char type) throws IOException {
        // Harm: a link in the archive, then a file through it, writes where the link leads.
        final Path outside = Files.createDirectory(dir.resolve("outside"));

        assertThatThrownBy(
                        () ->
                                in(
                                        inside,
                                        new Archive()
                                                .entry(
                                                        type,
                                                        "link",
                                                        outside.toString(),
                                                        0777,
                                                        new byte[0])
                                                .file("link/planted", "marker")
                                                .ended()))
                .isInstanceOf(Refused.class)
                .hasMessageContaining("is a link or a device");
        assertThat(outside).isEmptyDirectory();
        assertThat(inside).isEmptyDirectory();
    }

    @Test
    void aCopyStopsAtItsBounds() throws IOException {
        final Archive many = new Archive();
        for (int i = 0; i < 4; i++) {
            many.file("f" + i, "");
        }
        assertThatThrownBy(() -> in(inside, many.ended()))
                .isInstanceOfSatisfying(
                        Refused.class, ex -> assertThat(ex.status()).isEqualTo(413));
        // The size in the head is enough: not a byte of the content was sent.
        assertThatThrownBy(
                        () ->
                                in(
                                        inside,
                                        new Archive()
                                                .head('0', "large", "", 0, 10_001, "ustar\00000")
                                                .open()))
                .hasMessageContaining("one copy holds at most 3 files and folders and 10000 bytes");
        assertThat(inside.resolve("large")).doesNotExist();
    }

    @Test
    void theCopiesOfATaskHaveABoundTogether() throws IOException {
        // Harm: many small copies fill the disk that no single one could.
        final byte[] half = new Archive().file("half", "x".repeat(9_000)).ended();
        in(inside, half);
        in(inside, half);

        assertThatThrownBy(() -> in(inside, half))
                .isInstanceOf(Refused.class)
                .hasMessageContaining("a task copies at most 20000 bytes");
    }

    @Test
    void whatDidNotArriveIsNotCounted() throws IOException {
        final byte[] broken =
                new Archive().head('0', "half", "", 0644, 9_000, "ustar\00000").open();
        for (int i = 0; i < 5; i++) {
            assertThatThrownBy(() -> in(inside, broken)).hasMessageContaining("ends early");
        }

        in(inside, new Archive().file("whole", "x".repeat(9_000)).ended());

        assertThat(inside.resolve("whole")).hasSize(9_000);
    }

    @Test
    void aFolderThatIsNotThereOrIsNoneIsTold() throws IOException {
        final byte[] archive = new Archive().file("one", "marker").ended();
        final Path file = Files.writeString(inside.resolve("file"), "marker");

        assertThatThrownBy(() -> in(inside.resolve("none"), archive))
                .isInstanceOfSatisfying(
                        Refused.class, ex -> assertThat(ex.status()).isEqualTo(404));
        assertThatThrownBy(() -> in(file, archive))
                .isInstanceOf(Refused.class)
                .hasMessageContaining("is no folder");
        assertThatThrownBy(() -> CopyPath.absolute("etc"))
                .isInstanceOf(Refused.class)
                .hasMessageContaining("begins with /");
    }

    @Test
    void whatTheProgramSaysOfAFailureIsPassedOn() throws IOException {
        Files.createDirectories(inside.resolve("taken/full"));

        assertThatThrownBy(() -> in(inside, new Archive().file("taken", "marker").ended()))
                .isInstanceOf(EngineException.class)
                .hasMessageContaining("the copy failed in the container: ")
                .hasMessageContaining("taken");
    }

    @Test
    void aClientThatSendsNothingMoreEndsItsCopyAndItsProgram() throws Exception {
        copies.close();
        copies = copies(new Copies.Bounds(3, 10_000, 20_000, Duration.ofMillis(500)));
        try (ServerSocket listening = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
                Socket client = new Socket(listening.getInetAddress(), listening.getLocalPort());
                Socket served = listening.accept()) {
            client.getOutputStream().write(new Archive().file("one", "marker").open());

            assertThatThrownBy(
                            () ->
                                    copies.in(
                                            ID,
                                            CopyPath.absolute(inside.toString()),
                                            served.getInputStream(),
                                            () -> quietly(served)))
                    .isInstanceOf(IOException.class);
        }
        assertThat(begun.getFirst().process().waitFor(10, TimeUnit.SECONDS)).isTrue();
    }

    private static void quietly(final Socket socket) {
        try {
            socket.close();
        } catch (IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        }
    }

    // Harm: a file of the build belongs to whichever user of the container has its number.
    @Test
    void theFilesBelongToRootWhateverTheArchiveSays() throws IOException {
        copies.close();
        final Path sent = dir.resolve("sent.tar");
        copies =
                new Copies(
                        (id, command) ->
                                LocalTools.Local.of(List.of("sh", "-c", "cat > '" + sent + "'")),
                        LocalTools.carried(dir.resolve("carrier"), "bash", "sleep", "tar"),
                        SMALL);
        final byte[] archive = new Archive().file("one", "marker").ended();
        assertThat(new TarReader(new ByteArrayInputStream(archive)).next())
                .satisfies(entry -> assertThat(entry.user()).isPositive())
                .satisfies(entry -> assertThat(entry.group()).isPositive());

        in(inside, archive);

        final TarEntry entry = new TarReader(Files.newInputStream(sent)).next();
        assertThat(entry.name()).isEqualTo("one");
        assertThat(entry.user()).isZero();
        assertThat(entry.group()).isZero();
    }

    // Harm: a task that copies for days holds every program it ever ran, until the server is full.
    @Test
    void aProgramThatHasEndedIsHeldNoLonger() throws IOException {
        copies.close();
        final AtomicInteger closes = new AtomicInteger();
        copies =
                new Copies(
                        (id, command) -> {
                            final LocalTools.Local local = LocalTools.Local.of(command);
                            begun.add(local);
                            return (Transfer)
                                    Proxy.newProxyInstance(
                                            Transfer.class.getClassLoader(),
                                            new Class<?>[] {Transfer.class},
                                            (self, method, arguments) -> {
                                                switch (method.getName()) {
                                                    case "hashCode" -> {
                                                        return 1;
                                                    }
                                                    case "equals" -> {
                                                        return self == arguments[0];
                                                    }
                                                    case "close" -> closes.incrementAndGet();
                                                    default -> {}
                                                }
                                                return method.invoke(local, arguments);
                                            });
                        },
                        LocalTools.carried(dir.resolve("carrier"), "bash", "sleep", "tar"),
                        SMALL);
        in(inside, new Archive().file("one", "marker").ended());
        out(inside.resolve("one"), new java.util.HashMap<>());
        assertThat(closes).hasValue(2);

        copies.close();

        assertThat(closes).hasValue(2);
    }

    @Test
    void onlySoManyCopiesRunAtOnce() throws Exception {
        final List<PipedOutputStream> clients = new CopyOnWriteArrayList<>();
        final CountDownLatch ended = new CountDownLatch(Copies.AT_ONCE);
        for (int i = 0; i < Copies.AT_ONCE; i++) {
            final PipedInputStream archive = new PipedInputStream();
            clients.add(new PipedOutputStream(archive));
            Thread.ofPlatform()
                    .daemon(true)
                    .start(
                            () -> {
                                try {
                                    copies.in(
                                            ID,
                                            CopyPath.absolute(inside.toString()),
                                            archive,
                                            () -> {});
                                } catch (IOException | RuntimeException ex) {
                                    // Its client went away.
                                } finally {
                                    ended.countDown();
                                }
                            });
        }
        final long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (begun.size() < Copies.AT_ONCE && System.nanoTime() < end) {
            Thread.sleep(10);
        }
        final byte[] archive = new Archive().file("one", "marker").ended();

        assertThatThrownBy(() -> in(inside, archive))
                .isInstanceOfSatisfying(
                        Refused.class, ex -> assertThat(ex.status()).isEqualTo(503));

        for (final PipedOutputStream each : clients) {
            each.close();
        }
        assertThat(ended.await(20, TimeUnit.SECONDS)).isTrue();
        in(inside, archive);
        assertThat(inside.resolve("one")).hasContent("marker");
    }

    @Test
    void aFolderIsCopiedOutWithItsLinksAsLinks() throws Exception {
        final Path secret = Files.writeString(dir.resolve("secret"), "planted-secret");
        final Path folder = Files.createDirectory(inside.resolve("folder"));
        Files.writeString(folder.resolve("file"), "marker");
        Files.createSymbolicLink(folder.resolve("link"), secret);
        final Process fifo = new ProcessBuilder("mkfifo", folder + "/fifo").start();
        assertThat(fifo.waitFor()).isZero();
        final Map<String, Object> stat = new java.util.HashMap<>();

        final byte[] archive = out(folder, stat);

        assertThat(new String(archive, StandardCharsets.ISO_8859_1))
                .contains("marker")
                .doesNotContain("planted-secret");
        final TarReader reader = new TarReader(new ByteArrayInputStream(archive));
        final Map<String, TarEntry.Kind> found = new java.util.TreeMap<>();
        TarEntry entry;
        while ((entry = reader.next()) != null) {
            found.put(entry.name(), entry.kind());
        }
        assertThat(found)
                .containsExactly(
                        Map.entry("folder", TarEntry.Kind.FOLDER),
                        Map.entry("folder/file", TarEntry.Kind.FILE),
                        Map.entry("folder/link", TarEntry.Kind.LINK));
        assertThat(stat).containsEntry("name", "folder").containsEntry("linkTarget", "");
        assertThat(((Number) stat.get("mode")).longValue() >> 31).isEqualTo(1);
    }

    @Test
    void aLinkIsTheLinkItself() throws IOException {
        final Path link = inside.resolve("link");
        Files.createSymbolicLink(link, Path.of("/etc/passwd"));
        final Map<String, Object> stat = new java.util.HashMap<>();

        final byte[] archive = out(link, stat);

        assertThat(new String(archive, StandardCharsets.ISO_8859_1)).doesNotContain("root:");
        assertThat(stat).containsEntry("linkTarget", "/etc/passwd");
        assertThat(Files.exists(link, LinkOption.NOFOLLOW_LINKS)).isTrue();
    }

    @Test
    void aLinksWholeTargetIsTold() throws IOException {
        // Harm: a build reads where a link leads and is told a shortened or changed place.
        final String target = "/folder/\u00e4\n" + "n".repeat(230);
        Files.createSymbolicLink(inside.resolve("link"), Path.of(target));
        final Map<String, Object> stat = new java.util.HashMap<>();

        out(inside.resolve("link"), stat);

        assertThat(stat.get("linkTarget")).isEqualTo(target);
        assertThat(((Number) stat.get("size")).longValue())
                .isEqualTo(target.getBytes(StandardCharsets.UTF_8).length);
    }

    @Test
    void whatIsNotThereOrNoFileIsRefusedBeforeAnAnswerBegins() throws Exception {
        final Process fifo = new ProcessBuilder("mkfifo", inside + "/fifo").start();
        assertThat(fifo.waitFor()).isZero();

        assertThatThrownBy(() -> out(inside.resolve("none"), Map.of()))
                .isInstanceOfSatisfying(
                        Refused.class, ex -> assertThat(ex.status()).isEqualTo(404));
        assertThatThrownBy(() -> out(inside.resolve("fifo"), Map.of()))
                .isInstanceOf(Refused.class)
                .hasMessageContaining("no file, folder or link");
        assertThatThrownBy(() -> out(Path.of("/"), Map.of()))
                .isInstanceOf(Refused.class)
                .hasMessageContaining("not copied whole");
    }

    @Test
    void theProgramInTheContainerEndsWithItsInput() throws Exception {
        // Harm: a client that goes away leaves tar reading a folder without an end.
        final Path large = inside.resolve("large");
        try (var file = new java.io.RandomAccessFile(large.toFile(), "rw")) {
            file.setLength(1L << 40);
        }

        final List<ProcessHandle> children = new CopyOnWriteArrayList<>();
        assertThatThrownBy(
                        () ->
                                copies.out(
                                        ID,
                                        CopyPath.absolute(large.toString()),
                                        (stat, copy) -> {
                                            children.addAll(
                                                    begun.getFirst()
                                                            .process()
                                                            .descendants()
                                                            .toList());
                                            copy.endInput();
                                            return OutputStream.nullOutputStream();
                                        },
                                        () -> {}))
                .isInstanceOf(Exception.class);

        assertThat(begun.getFirst().process().waitFor(20, TimeUnit.SECONDS)).isTrue();
        assertThat(children).as("tar, and what waits for the end").hasSizeGreaterThan(1);
        for (final ProcessHandle each : children) {
            each.onExit().get(20, TimeUnit.SECONDS);
        }
    }

    // Harm: four clients that read no more keep every other copy of the task out.
    @Test
    void aClientThatReadsNothingMoreEndsItsCopyAndItsConnection() throws Exception {
        copies.close();
        copies = copies(new Copies.Bounds(3, 10_000, 20_000, Duration.ofMillis(500)));
        final Path large = inside.resolve("large");
        try (var file = new java.io.RandomAccessFile(large.toFile(), "rw")) {
            file.setLength(1L << 40);
        }
        try (ServerSocket listening = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
                Socket client = new Socket(listening.getInetAddress(), listening.getLocalPort());
                Socket served = listening.accept()) {
            assertThat(client.isConnected()).isTrue();
            final CompletableFuture<Object> copy =
                    CompletableFuture.supplyAsync(
                            () -> {
                                try {
                                    copies.out(
                                            ID,
                                            CopyPath.absolute(large.toString()),
                                            (stat, program) -> served.getOutputStream(),
                                            () -> quietly(served));
                                    return "whole";
                                } catch (IOException ex) {
                                    return ex;
                                }
                            });

            assertThat(copy.get(20, TimeUnit.SECONDS)).isInstanceOf(IOException.class);
        }
    }

    // Harm: a client with a slow line loses its copy while its bytes arrive.
    @Test
    void whatArrivesSlowlyButSteadilyIsTaken() throws Exception {
        copies.close();
        copies = copies(new Copies.Bounds(3, 10_000, 20_000, Duration.ofMillis(1000)));
        final byte[] archive =
                new Archive().extension("comment", "x".repeat(3000)).file("one", "marker").ended();
        final InputStream arrived = new ByteArrayInputStream(archive);
        final InputStream slow =
                new InputStream() {
                    @Override
                    public int read() throws IOException {
                        return arrived.read();
                    }

                    @Override
                    public int read(final byte[] to, final int at, final int length)
                            throws IOException {
                        try {
                            Thread.sleep(100);
                        } catch (InterruptedException ex) {
                            Thread.currentThread().interrupt();
                        }
                        return arrived.read(to, at, Math.min(length, 128));
                    }
                };

        copies.in(ID, CopyPath.absolute(inside.toString()), slow, () -> {});

        assertThat(inside.resolve("one")).hasContent("marker");
    }
}
