package org.fuin.porelo.host;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.Executors;
import org.fuin.porelo.wire.TestPrograms;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@Timeout(60)
class ProjectScratchTest {
    private static final String PREFIX = "porelo-project-landing-";

    @TempDir Path root;
    private final StringWriter errors = new StringWriter();
    private ProjectFiles files;
    private Path parent;

    @BeforeEach
    void host() throws Exception {
        files = files(root);
        Files.createDirectory(files.at("/tmp"));
        parent = files.at("/var/lib/porelo-host/scratch");
    }

    private static ProjectFiles files(Path root) throws Exception {
        return new ProjectFiles(root, (int) Files.getAttribute(root, "unix:uid"));
    }

    private ProjectScratch make() throws Exception {
        return ProjectScratch.make(files, new PrintWriter(errors, true), PREFIX);
    }

    private static int mode(Path path) throws Exception {
        return (int) Files.getAttribute(path, "unix:mode", LinkOption.NOFOLLOW_LINKS) & 07777;
    }

    private List<Path> held() throws Exception {
        try (var entries = Files.list(parent)) {
            return entries.toList();
        }
    }

    // Harm: a repository fills the memory of the follow, or another account reads it.
    @Test
    void theFolderLiesOnDiskIsRootsAloneAndGoesWithItsRun() throws Exception {
        assertThat(parent).as("a host that never made one").doesNotExist();
        try (var scratch = make()) {
            assertThat(scratch.folder()).hasParentRaw(parent).isDirectory();
            for (Path each : List.of(parent, scratch.folder())) {
                assertThat(mode(each)).as(each.toString()).isEqualTo(0700);
                assertThat(Files.getAttribute(each, "unix:uid")).isEqualTo(files.owner);
            }
            Files.writeString(scratch.folder().resolve("pack"), "content");
        }
        assertThat(held()).isEmpty();
    }

    /** Makes a folder in a process of its own, whose umask the test chose. */
    public static final class Child {
        private Child() {}

        public static void main(String[] arguments) throws Exception {
            final var errors = new PrintWriter(System.out, true);
            try (var scratch = ProjectScratch.make(files(Path.of(arguments[0])), errors, PREFIX)) {
                System.out.println(mode(scratch.folder().getParent()) + " " + scratch.folder());
                if (arguments.length > 1) {
                    new HostPrograms(Duration.ZERO, 65536, TestPrograms::find)
                            .run(List.of("sleep", arguments[1]));
                }
            }
        }
    }

    private List<String> child(String... arguments) {
        final var command =
                new ArrayList<>(
                        List.of(
                                "/bin/sh",
                                "-c",
                                "umask 0777; exec \"$@\" 2>&1",
                                "scratch",
                                Path.of(System.getProperty("java.home"), "bin/java").toString(),
                                "-XX:-UsePerfData",
                                "-Djava.io.tmpdir=" + System.getProperty("java.io.tmpdir"),
                                "--enable-native-access=ALL-UNNAMED",
                                "-cp",
                                System.getProperty(
                                        "surefire.test.class.path",
                                        System.getProperty("java.class.path")),
                                Child.class.getName(),
                                root.toString()));
        command.addAll(List.of(arguments));
        return command;
    }

    // Harm: git cannot write where the caller's umask took the folder's rights.
    @Test
    void theFoldersRightsDoNotFollowTheUmask() throws Exception {
        final var made =
                new HostPrograms(Duration.ofSeconds(30), 65536, Path::of)
                        .run(child(), new byte[0], ProjectRuntime.SAFE_ENV);

        assertThat(made.exitCode()).as(made.output()).isZero();
        assertThat(made.output()).startsWith(0700 + " " + parent);
    }

    // Harm: a killed run's repository stays for ever, or a folder goes while its run uses it.
    @Test
    void aFolderGoesOnceItsRunWasKilledAndNeverBefore() throws Exception {
        final String time = "300." + System.nanoTime();
        final Process run = new ProcessBuilder(child(time)).start();
        try {
            final String said = run.inputReader().readLine();
            assertThat(said).as("the other run has its folder").contains(" " + parent + "/");
            final Path folder = Path.of(said.substring(said.indexOf(' ') + 1));
            Files.writeString(folder.resolve("pack"), "content");
            while (sleeping(time).isEmpty()) {
                assertThat(run.isAlive()).isTrue();
                Thread.sleep(20);
            }

            make().close();
            assertThat(folder.resolve("pack")).as("its run still uses it").exists();

            run.destroyForcibly().waitFor();
            assertThat(sleeping(time)).as("a program it started outlives it").isNotEmpty();
            make().close();

            assertThat(held()).as("that program does not keep the lock").isEmpty();
            assertThat(errors.toString()).isEmpty();
        } finally {
            run.destroyForcibly();
            sleeping(time).forEach(ProcessHandle::destroyForcibly);
        }
    }

    private static List<ProcessHandle> sleeping(String time) {
        return ProcessHandle.allProcesses()
                .filter(each -> each.info().commandLine().orElse("").endsWith("sleep " + time))
                .toList();
    }

    // Harm: a run removes the folder of another that is just making it.
    @Test
    void runsAtTheSameTimeKeepTheirFolders() throws Exception {
        try (var runs = Executors.newFixedThreadPool(4)) {
            final var all = new ArrayList<java.util.concurrent.Future<?>>();
            for (int run = 0; run < 4; run++) {
                all.add(
                        runs.submit(
                                () -> {
                                    for (int turn = 0; turn < 50; turn++) {
                                        try (var scratch = make()) {
                                            final Path pack = scratch.folder().resolve("pack");
                                            Files.writeString(pack, "content");
                                            Thread.sleep(1);
                                            assertThat(pack).exists();
                                        }
                                    }
                                    return null;
                                }));
            }
            for (var each : all) {
                each.get();
            }
        }
        assertThat(held()).isEmpty();
        assertThat(errors.toString()).isEmpty();
    }

    // Harm: a repository is written where another account can read or exchange it.
    @ParameterizedTest
    @ValueSource(strings = {"mode", "owner", "link", "link above"})
    void aParentThatIsNotRootsAloneIsRefused(String why) throws Exception {
        make().close();
        switch (why) {
            case "mode" -> Files.setAttribute(parent, "unix:mode", 0755);
            case "owner" ->
                    files =
                            new ProjectFiles(
                                    root,
                                    files.owner,
                                    Files::deleteIfExists,
                                    path -> {
                                        final var attributes =
                                                new HashMap<>(
                                                        Files.readAttributes(
                                                                path,
                                                                "unix:uid,mode",
                                                                LinkOption.NOFOLLOW_LINKS));
                                        if (path.equals(parent)) {
                                            attributes.put("uid", files.owner + 1);
                                        }
                                        return attributes;
                                    });
            default -> {
                final Path linked = why.equals("link") ? parent : parent.getParent();
                final Path elsewhere = root.resolve("elsewhere");
                Files.move(linked, elsewhere);
                Files.createSymbolicLink(linked, elsewhere);
            }
        }

        assertThatThrownBy(this::make)
                .isInstanceOfSatisfying(
                        HostRefusal.class, ex -> assertThat(ex.exitCode()).isEqualTo(69))
                .hasMessageContaining(
                        why.equals("link above")
                                ? parent.getParent().toString()
                                : parent.toString());
    }

    // Harm: one folder that cannot be removed ends every later landing.
    @Test
    void aFolderThatCannotBeRemovedIsNamedAndStopsNoRun() throws Exception {
        make().close();
        final Path left = Files.createDirectory(parent.resolve(PREFIX + "left"));
        Files.writeString(left.resolve("pack"), "content");
        Files.setAttribute(left, "unix:mode", 0500);
        try {
            make().close();
            assertThat(errors.toString()).contains("porelo-host: ", left.toString());
        } finally {
            Files.setAttribute(left, "unix:mode", 0700);
        }

        make().close();
        assertThat(held()).as("the next run clears the rest").isEmpty();
    }

    // Harm: a git that outlived its porelo-host keeps the folder of the killed run for ever.
    @Test
    void aFolderSomethingStillWritesIntoGoesOnceThatEnds() throws Exception {
        make().close();
        final Path left = Files.createDirectory(parent.resolve(PREFIX + "left"));
        final long end = System.nanoTime() + Duration.ofMillis(300).toNanos();
        final var started = new java.util.concurrent.CountDownLatch(1);
        try (var writer = Executors.newSingleThreadExecutor()) {
            final var writing =
                    writer.submit(
                            () -> {
                                for (int pack = 0; System.nanoTime() < end; pack++) {
                                    try {
                                        Files.createDirectories(left);
                                        Files.writeString(left.resolve("pack" + pack), "content");
                                    } catch (java.io.IOException ex) {
                                        // Removed in between; git would make its own files again.
                                    }
                                    started.countDown();
                                }
                                return null;
                            });
            started.await();
            final var removing = ProjectScratch.make(files, new PrintWriter(errors, true), PREFIX);
            writing.get();
            removing.close();
        }

        ProjectScratch.clear(files, new PrintWriter(errors, true));

        assertThat(held()).isEmpty();
        assertThat(errors.toString()).isEmpty();
    }

    // Harm: a lock file stays for ever for each run that was killed between the two removals.
    @Test
    void clearingTakesAFolderWithoutALockAndALockWithoutAFolder() throws Exception {
        ProjectScratch.clear(files, new PrintWriter(errors, true));
        assertThat(parent).as("clearing makes nothing").doesNotExist();
        try (var outer = make()) {
            Files.createDirectory(parent.resolve(PREFIX + "folder"));
            Files.createFile(parent.resolve(PREFIX + "gone.lock"));

            ProjectScratch.clear(files, new PrintWriter(errors, true));

            assertThat(held())
                    .as("only what this process itself still holds")
                    .containsExactlyInAnyOrder(
                            outer.folder(),
                            outer.folder().resolveSibling(outer.folder().getFileName() + ".lock"));
        }
        assertThat(errors.toString()).isEmpty();
    }

    // Harm: git puts its own temporary files into memory beside what it fetched.
    @Test
    void gitGetsATemporaryFolderInsideIt() throws Exception {
        try (var scratch = make()) {
            final Path temporary =
                    Path.of(
                            java.util.Objects.requireNonNull(
                                    scratch.environment().get("TMPDIR"), "git is given one"));
            assertThat(temporary).startsWith(scratch.folder()).isDirectory();
            assertThat(mode(temporary)).isEqualTo(0700);
        }
    }
}
