package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Keeps the kernel to locations and values: no main class in the module names picocli, writes a
 * file or starts a process, so a change to how Porelo writes or runs anything never reaches the
 * module every area compiles against.
 *
 * <p>A source scan of the module's main code with its comments taken out: a file write is a call of
 * {@code Files} that writes, creates, moves, copies or deletes, or a writer or channel of a file; a
 * start is a process builder, runner, replacement or runtime exec. Porelo's file and process
 * helpers count too; a wildcard static import of {@code Files} could hide any of its writes.
 */
class KernelScanTest {

    private static final String KERNEL = "apps/app-kernel/src/main/java";

    /** What no kernel class may name. */
    private static final Pattern FORBIDDEN =
            Pattern.compile(
                    "\\bpicocli\\b"
                            + "|\\bnew\\s+(?:java\\s*\\.\\s*io\\s*\\.\\s*)?PrintWriter\\s*\\("
                            + "|\\bPrintWriter\\s*::\\s*new\\b"
                            + "|\\bFiles\\s*(?:\\.|::)\\s*(?:write\\w*|create\\w*|move|copy|delete\\w*"
                            + "|newOutputStream|newBufferedWriter|newByteChannel|setPosixFilePermissions"
                            + "|setAttribute|setOwner|setLastModifiedTime)\\b"
                            + "|\\bimport\\s+static\\s+java\\.nio\\.file\\.Files\\s*\\.\\s*\\*"
                            + "|\\b(?:FileChannel|FileOutputStream|FileWriter|RandomAccessFile"
                            + "|AsynchronousFileChannel)\\b"
                            + "|\\bDirectories\\b"
                            + "|\\bGrantedNames\\s*(?:\\.|::)\\s*"
                            + "(?:add|remove|withdraw|supersede|\\*)(?!\\w)"
                            + "|\\bGrantedAddresses\\s*(?:\\.|::)\\s*(?:add|removeCovered|\\*)(?!\\w)"
                            + "|\\bHelperPid\\s*(?:\\.|::)\\s*(?:record|\\*)(?!\\w)"
                            + "|\\bSidecar\\s*(?:\\.|::)\\s*(?:recordId|\\*)(?!\\w)"
                            + "|(?:\\.|::)\\s*(?:writeTo|asking|answered)\\b"
                            + "|\\bSocketContext\\s*(?:\\.|::)\\s*"
                            + "(?:openUnixSocket|available|refused|\\*)(?!\\w)"
                            + "|\\bVarlinkServer\\b"
                            + "|\\b(?:ProcessBuilder|CommandRunner|ProcessCommandRunner"
                            + "|Exec|DescribeOutput)\\b"
                            + "|\\bRuntime\\s*\\.\\s*getRuntime\\b|\\.\\s*exec\\s*\\(");

    @Test
    void noKernelClassNamesPicocliWritesAFileOrStartsAProcess() {
        final Path kernel = RepositoryFiles.root().resolve(KERNEL);

        assertThat(sources(kernel)).as("the kernel's main sources").hasSizeGreaterThan(20);
        assertThat(offenders(kernel)).as("the kernel classes that write or start").isEmpty();
    }

    @Test
    void aPlantedKernelClassThatWritesAFileIsFound() {
        final Path planted =
                RepositoryFiles.root()
                        .resolve("architecture-tests/src/test/java/org/fuin/porelo/app/kernel");

        assertThat(offenders(planted))
                .as("the planted kernel classes that write or start")
                .anyMatch(line -> line.startsWith("PlantedKernelWriter.java:"));
    }

    @Test
    void theScanTellsAWriteFromAValue() {
        assertThat(FORBIDDEN.matcher("Files.writeString(file, text);").find())
                .as("a write")
                .isTrue();
        assertThat(FORBIDDEN.matcher("new ProcessBuilder(command)").find()).as("a start").isTrue();
        assertThat(FORBIDDEN.matcher("import picocli.CommandLine;").find()).as("picocli").isTrue();
        assertThat(FORBIDDEN.matcher("Directories.create(directory);").find())
                .as("a directory creation through the file helper")
                .isTrue();
        assertThat(FORBIDDEN.matcher("new ProcessCommandRunner().run(command);").find())
                .as("a start through the process runner implementation")
                .isTrue();
        assertThat(FORBIDDEN.matcher("Exec.replaceCurrentProcess(arguments);").find())
                .as("a process replacement")
                .isTrue();
        assertThat(
                        FORBIDDEN
                                .matcher(
                                        "import static java.nio.file.Files.*;"
                                                + " writeString(file, text);")
                                .find())
                .as("a write through a wildcard static import")
                .isTrue();
        assertThat(
                        FORBIDDEN
                                .matcher(
                                        "import static java.nio.file.Files.writeString;"
                                                + " writeString(file, text);")
                                .find())
                .as("a write through a named static import")
                .isTrue();
        assertThat(FORBIDDEN.matcher("Files.newByteChannel(file, WRITE);").find())
                .as("a writable byte channel")
                .isTrue();
        assertThat(FORBIDDEN.matcher("paths.forEach(Files::deleteIfExists);").find())
                .as("a write through a method reference")
                .isTrue();
        assertThat(FORBIDDEN.matcher("new PrintWriter(path.toString(), UTF_8)").find())
                .as("a writer opened on a file")
                .isTrue();
        assertThat(FORBIDDEN.matcher("new java.io.PrintWriter(path.toString(), UTF_8)").find())
                .as("a writer opened on a file by its qualified name")
                .isTrue();
        assertThat(
                        FORBIDDEN
                                .matcher("Function<String, PrintWriter> open = PrintWriter::new;")
                                .find())
                .as("a writer's constructor by reference")
                .isTrue();
        assertThat(FORBIDDEN.matcher("void ask(PrintWriter out) { out.println(text); }").find())
                .as("a writer handed in, which the kernel only prints to")
                .isFalse();
        assertThat(FORBIDDEN.matcher("Runtime rt = Runtime.getRuntime();").find())
                .as("a runtime retained for a later start")
                .isTrue();
        assertThat(FORBIDDEN.matcher("rt.exec(command);").find())
                .as("a start through a retained runtime")
                .isTrue();
        for (final String write :
                List.of(
                        "GrantedNames.add(state, name);",
                        "GrantedNames.remove(state, name);",
                        "GrantedNames.withdraw(state, name);",
                        "GrantedNames.supersede(state, name);",
                        "GrantedAddresses.add(state, name, address);",
                        "GrantedAddresses.removeCovered(state, name, remaining);",
                        "HelperPid.record(file);",
                        "Sidecar.recordId(state, id);",
                        "Sidecar sidecar = value; sidecar.writeTo(file);",
                        "TaskProfile profile = value; profile.writeTo(state);",
                        "Waiting waiting = value; waiting.asking(about);",
                        "Waiting waiting = value; waiting.answered();",
                        "SocketContext.openUnixSocket();",
                        "SocketContext.available();",
                        "SocketContext.refused();",
                        "new VarlinkServer(socket, interfaceName);")) {
            assertThat(FORBIDDEN.matcher(write).find())
                    .as("a file helper write: %s", write)
                    .isTrue();
        }
        assertThat(FORBIDDEN.matcher("DescribeOutput.start(builder, mostBytes);").find())
                .as("a start through the adapter output helper")
                .isTrue();
        assertThat(
                        FORBIDDEN
                                .matcher(
                                        "import static java.nio.file.Files.readString;"
                                                + " import static java.nio.file.Files.exists;"
                                                + " readString(file); exists(file);")
                                .find())
                .as("a statically imported read and check")
                .isFalse();
        assertThat(
                        FORBIDDEN
                                .matcher(
                                        "GrantedNames.all(state);"
                                                + " GrantedNames.withdrawnAfter(state, name, sequence);"
                                                + " GrantedAddresses.all(state);"
                                                + " HelperPid.verified(file); Waiting.about(state);"
                                                + " Sidecar.readFrom(file); TaskProfile.readFrom(state);"
                                                + " SocketContext.selinuxPresent();")
                                .find())
                .as("file helper reads")
                .isFalse();
        assertThat(
                        FORBIDDEN
                                .matcher(
                                        "import org.fuin.porelo.core.process.Command;"
                                                + " Files.readString(file); Files.exists(file);")
                                .find())
                .as("a command value, a read and a check")
                .isFalse();
    }

    /** Each forbidden name in the folder's sources, as {@code <file>:<line> <name>}. */
    private static Set<String> offenders(final Path folder) {
        final Set<String> found = new TreeSet<>();
        for (final Path file : sources(folder)) {
            final String code = code(file);
            final Matcher matcher = FORBIDDEN.matcher(code);
            while (matcher.find()) {
                final long line = code.substring(0, matcher.start()).lines().count();
                found.add(file.getFileName() + ":" + Math.max(1, line) + " " + matcher.group());
            }
        }
        return found;
    }

    private static List<Path> sources(final Path folder) {
        try (Stream<Path> files = Files.walk(folder)) {
            final List<Path> sources =
                    files.filter(file -> file.toString().endsWith(".java")).sorted().toList();
            if (sources.isEmpty()) {
                throw new IllegalStateException("no source found in " + folder);
            }
            return sources;
        } catch (final IOException e) {
            throw new UncheckedIOException("cannot read " + folder, e);
        }
    }

    private static String code(final Path file) {
        try {
            return JavaSource.withoutComments(Files.readString(file, StandardCharsets.UTF_8));
        } catch (final IOException e) {
            throw new UncheckedIOException("cannot read " + file, e);
        }
    }
}
