package org.fuin.porelo.dist;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Exercises the root entry as an ordinary account against an isolated filesystem and commands. */
class GvisorScriptTest {
    private static final Path ROOT = Path.of("").toAbsolutePath().getParent().getParent();
    private static final String NAMED = "20261224.0";
    @TempDir Path dir;
    private Path machine;
    private Path bin;
    private Path archive;
    private Path calls;
    private String digest;

    @BeforeEach
    void machine() throws Exception {
        final Process uid = new ProcessBuilder("/usr/bin/id", "-u").start();
        assertThat(new String(uid.getInputStream().readAllBytes()).strip())
                .as("these tests must never run the entry as root")
                .isNotEqualTo("0");
        assertThat(uid.waitFor()).isZero();
        machine = Files.createDirectories(dir.resolve("root"));
        bin = Files.createDirectories(dir.resolve("bin"));
        calls = dir.resolve("calls");
        Files.writeString(calls, "");
        for (String part : List.of("usr/lib", "etc/tmpfiles.d", "run", "proc")) {
            Files.createDirectories(machine.resolve(part));
        }
        try (var paths = Files.walk(machine)) {
            for (Path path : paths.toList()) {
                Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rwxr-xr-x"));
            }
        }
        Files.writeString(machine.resolve("etc/os-release"), "ID=ubuntu\n");
        final Path payload = Files.createDirectories(dir.resolve("payload/gvisor-bin"));
        executable(payload.resolve("sandbox"), "exit 0\n");
        executable(payload.getParent().resolve("runsc"), "exit 0\n");
        executable(payload.getParent().resolve("containerd-shim-runsc-v1"), "exit 0\n");
        archive = dir.resolve("gvisor.tar.zstd");
        final Process tar =
                new ProcessBuilder(
                                "tar",
                                "-cf",
                                archive.toString(),
                                "-C",
                                payload.getParent().toString(),
                                "runsc",
                                "containerd-shim-runsc-v1",
                                "gvisor-bin")
                        .inheritIO()
                        .start();
        assertThat(tar.waitFor()).isZero();
        digest =
                HexFormat.of()
                        .formatHex(
                                MessageDigest.getInstance("SHA-256")
                                        .digest(Files.readAllBytes(archive)));
        pin(NAMED, digest);
        command(
                "curl",
                "while [ $# -gt 0 ]; do case $1 in -o) out=$2; shift 2 ;; *) shift ;; esac; done\n"
                        + "cp '"
                        + archive
                        + "' \"$out\"\necho download-output\n");
        command("zstd", "exec /bin/cat\n");
        // The script serves x86-64 only, and these tests also run on arm64.
        command("uname", "echo Linux x86_64\n");
        command(
                "df",
                "printf 'Filesystem 1024-blocks Used Available Capacity Mounted\\nfs 9999999 1 9999998 1%% /\\n'\n");
        command("porelo", "exit 0\n");
        command(
                "systemd-tmpfiles",
                "mkdir -p '"
                        + machine.resolve("run/porelo-features/gvisor.d")
                        + "'\nchmod 1777 '"
                        + machine.resolve("run/porelo-features/gvisor.d")
                        + "'\ntouch '"
                        + machine.resolve("run/porelo-features/gvisor.lock")
                        + "'\n");
    }

    @Test
    void changedDigestInstallsNothingAndNeverUnpacks() throws Exception {
        pin(NAMED, "0".repeat(64));
        final Answer answer = run("install", "--json");
        assertThat(answer.exit()).as(answer.err()).isEqualTo(5);
        assertThat(answer.err()).contains("digest");
        assertThat(base()).doesNotExist();
        assertThat(machine.resolve("etc/tmpfiles.d/porelo-feature-gvisor.conf")).doesNotExist();
        assertThat(Files.readString(calls).lines())
                .noneMatch(
                        line -> line.startsWith("zstd ") || line.startsWith("systemd-tmpfiles "));
        assertThat(answer.out().lines()).hasSize(1);
    }

    @Test
    void installPublishesAWholeReleaseAndSecondInstallChangesNothing() throws Exception {
        final Answer first = run("install", "--json");
        assertThat(first.exit()).as(first.err()).isZero();
        assertThat(first.out())
                .isEqualTo("{\"v\":1,\"changed\":true,\"release\":\"" + NAMED + "\"}\n");
        assertThat(Files.readSymbolicLink(base().resolve("current"))).isEqualTo(Path.of(NAMED));
        assertThat(base().resolve(NAMED + "/gvisor-bin/sandbox")).isExecutable();
        assertThat(Files.readString(machine.resolve("etc/tmpfiles.d/porelo-feature-gvisor.conf")))
                .contains(
                        "d /run/porelo-features 0755 root root -",
                        "f /run/porelo-features/gvisor.lock 0644 root root -",
                        "d /run/porelo-features/gvisor.d 1777 root root -");
        Files.writeString(calls, "");
        final Answer second = run("install", "--json");
        assertThat(second.exit()).as(second.err()).isZero();
        assertThat(second.out()).contains("\"changed\":false");
        assertThat(Files.readString(calls)).isEmpty();
        assertThat(run("status", "--json").out()).isEqualTo(installed(NAMED));
    }

    @ParameterizedTest
    @ValueSource(strings = {"install", "remove"})
    void showPrintsTheCommandsAndRunsNone(String action) throws Exception {
        if (action.equals("remove")) {
            assertThat(run("install").exit()).isZero();
        }
        command("grep", "exec /usr/bin/grep \"$@\"\n");
        Files.writeString(calls, "");
        final Answer answer = run(action, "--show", "--json");
        assertThat(answer.exit()).as(answer.err()).isZero();
        assertThat(Files.readString(calls))
                .as("no external command, including queries, runs under --show")
                .isEmpty();
        assertThat(answer.out().lines()).hasSize(1);
        if (action.equals("install")) {
            assertThat(answer.err())
                    .contains(
                            "df -Pk",
                            "curl --disable",
                            "sha256sum",
                            "tar --zstd",
                            "systemd-tmpfiles --create",
                            "ln -s",
                            "mv -Tf",
                            "apt-get -o DPkg::Lock::Timeout=300");
            assertThat(base()).doesNotExist();
        } else {
            assertThat(answer.err()).contains("porelo feature take gvisor --until-pid", "rm -rf");
            assertThat(base().resolve("current")).isSymbolicLink();
        }
    }

    @Test
    void allSourcesFailBeforeAnythingIsPublished() throws Exception {
        command("curl", "exit 7\n");
        final Answer answer = run("install", "--json");
        assertThat(answer.exit()).as(answer.err()).isEqualTo(5);
        assertThat(answer.err()).contains("download");
        assertThat(Files.readString(calls).lines().filter(line -> line.startsWith("curl ")))
                .hasSize(2);
        assertThat(base()).doesNotExist();
    }

    @Test
    void mirrorIsAddressedByDigestAndItsDownloadIsChecked() throws Exception {
        command(
                "curl",
                "case \"$*\" in *https://example.invalid/archive*) exit 7 ;; esac\n"
                        + "while [ $# -gt 0 ]; do case $1 in -o) out=$2; shift 2 ;; *) shift ;; esac; done\n"
                        + "cp '"
                        + archive
                        + "' \"$out\"\n");
        assertThat(run("install").exit()).isZero();
        assertThat(Files.readString(calls))
                .contains("https://mirror.invalid/pinned/" + digest + "/archive.tar.zstd");
    }

    @Test
    void statusAnswersAbsentWithoutCallingPorelo() throws Exception {
        final Answer answer = run("status", "--json");
        assertThat(answer.exit()).as(answer.err()).isZero();
        assertThat(answer.out())
                .isEqualTo(
                        "{\"v\":1,\"state\":\"absent\",\"named\":\""
                                + NAMED
                                + "\",\"oldest\":\""
                                + NAMED
                                + "\"}\n");
        assertThat(Files.readString(calls)).isEmpty();
    }

    @Test
    void olderAcceptedReleaseIsInstalledAndTooOldIsPartial() throws Exception {
        assertThat(run("install").exit()).isZero();
        pin("20261225.0", digest);
        assertThat(run("status", "--json").out())
                .isEqualTo(
                        installed(NAMED).replace("\"named\":\"" + NAMED, "\"named\":\"20261225.0"));
        Files.writeString(
                dir.resolve("pin"),
                Files.readString(dir.resolve("pin")).replace("|" + NAMED + "|", "|20261225.0|"));
        final Answer answer = run("status", "--json");
        assertThat(answer.exit()).as(answer.err()).isZero();
        assertThat(answer.out())
                .contains("\"state\":\"partial\"", "\"missing\":[\"gVisor 20261225.0\"]");
    }

    @Test
    void missingHelperAndMissingLockArePartial() throws Exception {
        assertThat(run("install").exit()).isZero();
        Files.delete(base().resolve(NAMED + "/containerd-shim-runsc-v1"));
        Files.delete(machine.resolve("run/porelo-features/gvisor.lock"));
        final Answer answer = run("status", "--json");
        assertThat(answer.exit()).as(answer.err()).isZero();
        assertThat(answer.out())
                .contains("\"state\":\"partial\"", "containerd-shim-runsc-v1", "feature lock");
    }

    @ParameterizedTest
    @ValueSource(strings = {"usr/lib", "usr/lib/porelo-gvisor", "etc/tmpfiles.d"})
    void writablePathsAreUnreadAndCannotBeInstalled(String part) throws Exception {
        final Path path = Files.createDirectories(machine.resolve(part));
        Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rwxrwxrwx"));
        final Answer answer = run("status", "--json");
        assertThat(answer.exit()).as(answer.err()).isEqualTo(69);
        assertThat(answer.out()).contains("\"state\":\"unread\"", "\"msg\":");
        assertThat(run("install", "--json").exit()).isEqualTo(69);
        assertThat(Files.readString(calls)).isEmpty();
    }

    @Test
    void aLinkedAncestorIsRefusedWithoutFollowingIt() throws Exception {
        Files.delete(machine.resolve("usr/lib"));
        Files.createSymbolicLink(machine.resolve("usr/lib"), dir.resolve("payload"));
        assertThat(run("install", "--json").exit()).isEqualTo(69);
        assertThat(run("status", "--json").out()).contains("\"state\":\"unread\"");
        assertThat(Files.readString(calls)).isEmpty();
    }

    @Test
    void aWritableReleaseFileIsUnread() throws Exception {
        assertThat(run("install").exit()).isZero();
        Files.setPosixFilePermissions(
                base().resolve(NAMED + "/runsc"), PosixFilePermissions.fromString("rwxrwxrwx"));
        assertThat(run("status", "--json").exit()).isEqualTo(69);
    }

    @Test
    void removeTakesTheLockAndRemovesOnlyItsOwnFiles() throws Exception {
        assertThat(run("install").exit()).isZero();
        final Path unrelated = machine.resolve("usr/bin/runsc");
        Files.createDirectories(unrelated.getParent());
        Files.writeString(unrelated, "a person's runtime");
        Files.writeString(calls, "");
        final Answer answer = run("remove", "--json");
        assertThat(answer.exit()).as(answer.err()).isZero();
        assertThat(answer.out()).contains("\"changed\":true", "\"release\":\"" + NAMED + "\"");
        assertThat(answer.err()).contains("Stopped gVisor tasks keep their files");
        assertThat(Files.readString(calls)).contains("porelo feature take gvisor --until-pid");
        assertThat(base()).doesNotExist();
        assertThat(machine.resolve("run/porelo-features/gvisor.lock")).doesNotExist();
        assertThat(unrelated).hasContent("a person's runtime");
        assertThat(run("status", "--json").out()).contains("\"state\":\"absent\"");
        assertThat(run("remove", "--json").out()).contains("\"changed\":false");
    }

    @ParameterizedTest
    @ValueSource(ints = {69, 75})
    void aLockThatCannotBeTakenLeavesEverythingInPlace(int exit) throws Exception {
        assertThat(run("install").exit()).isZero();
        command("porelo", "exit " + exit + "\n");
        final Answer answer = run("remove", "--json");
        assertThat(answer.exit()).as(answer.err()).isEqualTo(exit);
        assertThat(run("status", "--json").out()).isEqualTo(installed(NAMED));
    }

    @Test
    void failedRemovalGivesTheLockBackAndRestoresTheInstallation() throws Exception {
        assertThat(run("install").exit()).isZero();
        command("mv", "exit 1\n");
        Files.writeString(calls, "");
        assertThat(run("remove", "--json").exit()).isEqualTo(5);
        assertThat(Files.readString(calls)).contains("porelo feature give-back gvisor");
        assertThat(run("status", "--json").out()).isEqualTo(installed(NAMED));
    }

    @Test
    void aFailureBeforePublicationKeepsThePreviousRelease() throws Exception {
        assertThat(run("install").exit()).isZero();
        pin("20261225.0", digest);
        command("systemd-tmpfiles", "exit 1\n");
        final Answer answer = run("install", "--json");
        assertThat(answer.exit()).as(answer.err()).isEqualTo(5);
        assertThat(Files.readSymbolicLink(base().resolve("current"))).isEqualTo(Path.of(NAMED));
        assertThat(base().resolve("20261225.0")).doesNotExist();
        command("systemd-tmpfiles", "exit 0\n");
        assertThat(run("install").exit()).isZero();
    }

    @Test
    void aSignalAtPublicationCannotLeaveADanglingCurrentLink() throws Exception {
        assertThat(run("install").exit()).isZero();
        pin("20261225.0", digest);
        command(
                "mv",
                "/bin/mv \"$@\" || exit 1\ncase \"$*\" in *'/current') kill -TERM \"$PPID\" ;; esac\n");
        final Answer answer = run("install", "--json");
        assertThat(answer.exit()).as(answer.err()).isZero();
        assertThat(base().resolve("current/runsc")).isExecutable();
        assertThat(Files.readSymbolicLink(base().resolve("current")))
                .isEqualTo(Path.of("20261225.0"));
    }

    @Test
    void aSignalAtTheRemovalCommitCannotRestoreItOrReportUnchanged() throws Exception {
        assertThat(run("install").exit()).isZero();
        command(
                "mv",
                "/bin/mv \"$@\" || exit 1\ncase \"$*\" in *'/removed-base') kill -TERM \"$PPID\" ;; esac\n");
        final Answer answer = run("remove", "--json");
        assertThat(answer.exit()).as(answer.err()).isZero();
        assertThat(answer.out()).contains("\"changed\":true");
        assertThat(base()).doesNotExist();
        assertThat(run("status", "--json").out()).contains("\"state\":\"absent\"");
    }

    @Test
    void aHeldKernelLockRefusesRemoval() throws Exception {
        assertThat(run("install").exit()).isZero();
        final Path lock = machine.resolve("run/porelo-features/gvisor.lock");
        command(
                "porelo",
                "/usr/bin/flock -x -n '"
                        + lock
                        + "' true\nanswer=$?\n"
                        + "case $answer in 0) exit 0 ;; 1) exit 75 ;; *) exit 69 ;; esac\n");
        final Process holder =
                new ProcessBuilder(
                                "flock",
                                "-s",
                                lock.toString(),
                                "/bin/sh",
                                "-c",
                                "printf ready; read -r done")
                        .start();
        try {
            assertThat(new String(holder.getInputStream().readNBytes(5))).isEqualTo("ready");
            final Answer answer = run("remove", "--json");
            assertThat(answer.exit()).as(answer.err()).isEqualTo(75);
            assertThat(base().resolve("current/runsc")).isExecutable();
        } finally {
            holder.getOutputStream().write('\n');
            holder.getOutputStream().close();
            assertThat(holder.waitFor(10, TimeUnit.SECONDS)).isTrue();
            holder.destroyForcibly();
        }
    }

    @Test
    void missingLockRefusesRemovalAndExplainsRecovery() throws Exception {
        assertThat(run("install").exit()).isZero();
        Files.delete(machine.resolve("run/porelo-features/gvisor.lock"));
        Files.writeString(calls, "");
        final Answer answer = run("remove", "--json");
        assertThat(answer.exit()).as(answer.err()).isEqualTo(69);
        assertThat(answer.err()).contains("install first", "then remove");
        assertThat(base().resolve("current/runsc")).isExecutable();
        assertThat(machine.resolve("etc/tmpfiles.d/porelo-feature-gvisor.conf")).isRegularFile();
        assertThat(Files.readString(calls))
                .doesNotContain("porelo feature take", "porelo feature give-back");
    }

    @Test
    void runningProcessRefusesRemovalAfterTakingTheLock() throws Exception {
        assertThat(run("install").exit()).isZero();
        final Path exe = machine.resolve("proc/42/exe");
        Files.createDirectories(exe.getParent());
        Files.createSymbolicLink(exe, base().resolve(NAMED + "/gvisor-bin/sandbox"));
        Files.writeString(calls, "");
        final Answer answer = run("remove", "--json");
        assertThat(answer.exit()).as(answer.err()).isEqualTo(75);
        assertThat(base().resolve("current/runsc")).isExecutable();
        assertThat(Files.readString(calls))
                .contains(
                        "porelo feature take gvisor --until-pid",
                        "porelo feature give-back gvisor");
    }

    @Test
    void aBusyOldReleaseStaysUntilALaterInstall() throws Exception {
        assertThat(run("install").exit()).isZero();
        final Path exe = machine.resolve("proc/42/exe");
        Files.createDirectories(exe.getParent());
        Files.createSymbolicLink(exe, base().resolve(NAMED + "/gvisor-bin/sandbox"));
        pin("20261225.0", digest);
        assertThat(run("install").exit()).isZero();
        assertThat(base().resolve(NAMED)).isDirectory();
        Files.delete(exe);
        assertThat(run("install").exit()).isZero();
        assertThat(base().resolve(NAMED)).doesNotExist();
    }

    @Test
    void aNonRootInstallWithoutTestPrivilegeChangesNothing() throws Exception {
        Files.writeString(dir.resolve("privileged"), "no\n");
        assertThat(run("install", "--json").exit()).isEqualTo(4);
        assertThat(base()).doesNotExist();
        assertThat(Files.readString(calls)).isEmpty();
    }

    @Test
    void unsupportedProcessorAndLowSpaceChangeNothing() throws Exception {
        command("uname", "echo Linux aarch64\n");
        assertThat(run("install", "--json").exit()).isEqualTo(3);
        command("uname", "echo Linux x86_64\n");
        command(
                "df",
                "printf 'Filesystem 1024-blocks Used Available Capacity Mounted\\nfs 1 1 0 100%% /\\n'\n");
        assertThat(run("install", "--json").exit()).isEqualTo(5);
        assertThat(base()).doesNotExist();
    }

    @Test
    void failedFreshInstallRollsBackLockLinesAndDirectories() throws Exception {
        command("systemd-tmpfiles", "exit 1\n");
        assertThat(run("install", "--json").exit()).isEqualTo(5);
        assertThat(base()).doesNotExist();
        assertThat(machine.resolve("etc/tmpfiles.d/porelo-feature-gvisor.conf")).doesNotExist();
        assertThat(run("status", "--json").out()).contains("\"state\":\"absent\"");
    }

    @ParameterizedTest
    @ValueSource(strings = {"nonsense", "status --show", "install --unknown"})
    void wrongArgumentsAreRefused(String arguments) throws Exception {
        final Answer answer = run((arguments + " --json").split(" "));
        assertThat(answer.exit()).as(answer.err()).isEqualTo(2);
        assertThat(answer.out().lines()).hasSize(1);
        assertThat(Files.readString(calls)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"configuration", "configuration content", "lock", "records"})
    void repairingMetadataKeepsTheCompleteActiveRelease(String part) throws Exception {
        assertThat(run("install").exit()).isZero();
        final Object inode = Files.getAttribute(base().resolve(NAMED + "/runsc"), "unix:ino");
        final Path exe = machine.resolve("proc/42/exe");
        Files.createDirectories(exe.getParent());
        Files.createSymbolicLink(exe, base().resolve(NAMED + "/gvisor-bin/sandbox"));
        switch (part) {
            case "configuration" ->
                    Files.delete(machine.resolve("etc/tmpfiles.d/porelo-feature-gvisor.conf"));
            case "configuration content" ->
                    Files.writeString(
                            machine.resolve("etc/tmpfiles.d/porelo-feature-gvisor.conf"),
                            "different\n");
            case "lock" -> Files.delete(machine.resolve("run/porelo-features/gvisor.lock"));
            case "records" -> Files.delete(machine.resolve("run/porelo-features/gvisor.d"));
            default -> throw new IllegalArgumentException(part);
        }
        Files.writeString(calls, "");
        command("curl", "exit 1\n");
        final Answer answer = run("install", "--json");
        assertThat(answer.exit()).as(answer.err()).isZero();
        assertThat(Files.getAttribute(base().resolve(NAMED + "/runsc"), "unix:ino"))
                .isEqualTo(inode);
        assertThat(Files.readString(calls).lines()).noneMatch(line -> line.startsWith("curl "));
        assertThat(answer.out()).contains("\"changed\":true");
        assertThat(run("status", "--json").out()).isEqualTo(installed(NAMED));
    }

    @Test
    void anIncompleteActiveReleaseCannotBeReplacedWhileUsed() throws Exception {
        assertThat(run("install").exit()).isZero();
        Files.delete(base().resolve(NAMED + "/containerd-shim-runsc-v1"));
        final Path exe = machine.resolve("proc/42/exe");
        Files.createDirectories(exe.getParent());
        Files.createSymbolicLink(exe, base().resolve(NAMED + "/gvisor-bin/sandbox"));
        Files.writeString(calls, "");
        final Answer answer = run("install", "--json");
        assertThat(answer.exit()).as(answer.err()).isEqualTo(75);
        assertThat(base().resolve(NAMED + "/containerd-shim-runsc-v1")).doesNotExist();
        assertThat(base().resolve("current/runsc")).isExecutable();
        assertThat(answer.out()).contains("\"changed\":false");
        assertThat(Files.readString(calls)).isEmpty();
    }

    @Test
    void replacementRechecksUsersAfterPreparingTheArchive() throws Exception {
        assertThat(run("install").exit()).isZero();
        Files.delete(base().resolve(NAMED + "/containerd-shim-runsc-v1"));
        final Object inode = Files.getAttribute(base().resolve(NAMED + "/runsc"), "unix:ino");
        command(
                "curl",
                "mkdir -p '"
                        + machine.resolve("proc/42")
                        + "'\nln -s '"
                        + base().resolve(NAMED + "/gvisor-bin/sandbox")
                        + "' '"
                        + machine.resolve("proc/42/exe")
                        + "'\nwhile [ \"$1\" != -o ]; do shift; done\ncp '"
                        + archive
                        + "' \"$2\"\n");
        final Answer answer = run("install", "--json");
        assertThat(answer.exit()).as(answer.err()).isEqualTo(75);
        assertThat(answer.out()).contains("\"changed\":false");
        assertThat(Files.getAttribute(base().resolve(NAMED + "/runsc"), "unix:ino"))
                .isEqualTo(inode);
        assertThat(base().resolve(NAMED + "/containerd-shim-runsc-v1")).doesNotExist();
    }

    @ParameterizedTest
    @ValueSource(strings = {"HUP", "INT", "TERM"})
    void cleanupIgnoresFurtherSignalsWhileRestoringTheConfiguration(String signal)
            throws Exception {
        assertThat(run("install").exit()).isZero();
        pin("20261225.0", digest);
        command("systemd-tmpfiles", "exit 1\n");
        command(
                "mv",
                "case \"$*\" in *'/previous-config '*) kill -"
                        + signal
                        + " \"$PPID\" ;; esac\nexec /bin/mv \"$@\"\n");
        final Answer answer = run("install", "--json");
        assertThat(answer.exit()).as(answer.err()).isEqualTo(5);
        assertThat(answer.out().lines()).hasSize(1);
        assertThat(answer.out()).contains("\"changed\":false");
        assertThat(base().resolve("current/runsc")).isExecutable();
        assertThat(base().resolve("20261225.0")).doesNotExist();
        assertThat(machine.resolve("etc/tmpfiles.d/porelo-feature-gvisor.conf")).isRegularFile();
    }

    @Test
    void removalRefusesACrossFilesystemFolderMove() throws Exception {
        assertThat(run("install").exit()).isZero();
        command(
                "stat",
                "case \"$*\" in *'%d -- "
                        + base()
                        + "') echo different-device; exit 0 ;; esac\nexec /usr/bin/stat \"$@\"\n");
        final Answer answer = run("remove", "--json");
        assertThat(answer.exit()).as(answer.err()).isEqualTo(5);
        assertThat(answer.out()).contains("\"changed\":false");
        assertThat(base().resolve("current/runsc")).isExecutable();
        assertThat(Files.readString(calls)).contains("porelo feature give-back gvisor");
    }

    @Test
    void removalMovesOnlyTheRuntimeFolder() throws Exception {
        assertThat(run("install").exit()).isZero();
        command(
                "mv",
                "case \" $* \" in *' --no-copy '*) ;; *) exit 1 ;; esac\ncase \"$*\" in *'/removed-base') exec /bin/mv \"$@\" ;; *) exit 1 ;; esac\n");
        Files.writeString(calls, "");
        final Answer answer = run("remove", "--json");
        assertThat(answer.exit()).as(answer.err()).isZero();
        assertThat(Files.readString(calls).lines().filter(line -> line.startsWith("mv ")))
                .hasSize(1);
        assertThat(machine.resolve("etc/tmpfiles.d/porelo-feature-gvisor.conf")).doesNotExist();
        assertThat(machine.resolve("run/porelo-features/gvisor.lock")).doesNotExist();
    }

    @ParameterizedTest
    @ValueSource(strings = {"configuration", "records", "lock", "staging"})
    void failedDeletionAfterCommitReportsChangesAndALaterRemovalFinishes(String part)
            throws Exception {
        assertThat(run("install").exit()).isZero();
        final String match =
                switch (part) {
                    case "configuration" -> "*porelo-feature-gvisor.conf";
                    case "records" -> "*/gvisor.d";
                    case "lock" -> "*/gvisor.lock";
                    case "staging" -> "*.porelo-gvisor*";
                    default -> throw new IllegalArgumentException(part);
                };
        command("rm", "case \"$*\" in " + match + ") exit 1 ;; esac\nexec /bin/rm \"$@\"\n");
        final Answer answer = run("remove", "--json");
        assertThat(answer.exit()).as(answer.err()).isEqualTo(5);
        assertThat(answer.out()).contains("\"changed\":true");
        assertThat(answer.err()).contains("removal committed", "remains:");
        assertThat(base()).doesNotExist();
        Files.delete(bin.resolve("rm"));
        final Answer retry = run("remove", "--json");
        assertThat(retry.exit()).as(retry.err()).isZero();
        assertThat(run("status", "--json").out()).contains("\"state\":\"absent\"");
        try (var files = Files.list(machine.resolve("usr/lib"))) {
            assertThat(files.map(path -> path.getFileName().toString()))
                    .noneMatch(name -> name.startsWith(".porelo-gvisor-remove."));
        }
    }

    @Test
    void failedFinalDirectoryCleanupReportsItsPathAndCanBeRetried() throws Exception {
        assertThat(run("install").exit()).isZero();
        command("rmdir", "exit 1\n");
        final Answer answer = run("remove", "--json");
        assertThat(answer.exit()).as(answer.err()).isEqualTo(5);
        assertThat(answer.out()).contains("\"changed\":true");
        assertThat(answer.err()).contains(machine.resolve("run/porelo-features").toString());
        Files.delete(bin.resolve("rmdir"));
        assertThat(run("remove").exit()).isZero();
        assertThat(machine.resolve("run/porelo-features")).doesNotExist();
    }

    @Test
    void anInterruptedMetadataDeletionIsCommittedAndCanBeFinished() throws Exception {
        assertThat(run("install").exit()).isZero();
        command(
                "rm",
                "case \"$*\" in *porelo-feature-gvisor.conf) kill -TERM \"$PPID\"; exit 1 ;; esac\nexec /bin/rm \"$@\"\n");
        final Answer answer = run("remove", "--json");
        assertThat(answer.exit()).as(answer.err()).isEqualTo(5);
        assertThat(answer.out()).contains("\"changed\":true");
        assertThat(answer.err()).contains("removal committed", "remains:");
        assertThat(base()).doesNotExist();
        Files.delete(bin.resolve("rm"));
        assertThat(run("remove").exit()).isZero();
        assertThat(run("status", "--json").out()).contains("\"state\":\"absent\"");
    }

    @Test
    void aZombieOfThisTestDoesNotPreventAnUpgrade() throws Exception {
        assertThat(run("install").exit()).isZero();
        final String parent =
                """
                import os, sys, time
                child = os.fork()
                if child == 0:
                    os._exit(0)
                try:
                    for attempt in range(500):
                        with open('/proc/%d/stat' % child) as stat:
                            if stat.read().rsplit(') ', 1)[1].startswith('Z '):
                                break
                        time.sleep(.01)
                    else:
                        raise RuntimeError('child did not become a zombie')
                    print(child, flush=True)
                    sys.stdin.readline()
                finally:
                    os.waitpid(child, 0)
                """;
        final Process owner = new ProcessBuilder("python3", "-I", "-c", parent).start();
        try {
            final var reader =
                    new java.io.BufferedReader(
                            new java.io.InputStreamReader(
                                    owner.getInputStream(),
                                    java.nio.charset.StandardCharsets.UTF_8));
            final String pid = java.util.Objects.requireNonNull(reader.readLine());
            assertThat(pid).matches("[0-9]+");
            Files.createSymbolicLink(machine.resolve("proc/" + pid), Path.of("/proc/" + pid));
            pin("20261225.0", digest);
            final Answer answer = run("install", "--json");
            assertThat(answer.exit()).as(answer.err()).isZero();
            assertThat(base().resolve(NAMED)).doesNotExist();
        } finally {
            owner.getOutputStream().close();
            if (!owner.waitFor(10, TimeUnit.SECONDS)) {
                owner.destroyForcibly();
            }
        }
    }

    @Test
    void aLeaderWithoutAnExecutableStillProtectsItsSurvivingThread() throws Exception {
        assertThat(run("install").exit()).isZero();
        final Path process = Files.createDirectories(machine.resolve("proc/42/task/43"));
        Files.createSymbolicLink(
                process.resolve("exe"), base().resolve(NAMED + "/gvisor-bin/sandbox"));
        pin("20261225.0", digest);
        final Answer answer = run("install", "--json");
        assertThat(answer.exit()).as(answer.err()).isZero();
        assertThat(base().resolve(NAMED)).isDirectory();
    }

    @Test
    void anExecutableReadErrorStillRefusesRemovalAndGivesBackTheLock() throws Exception {
        assertThat(run("install").exit()).isZero();
        Files.createDirectories(machine.resolve("proc/42"));
        command(
                "readlink",
                "case \"$*\" in */proc/42/exe) echo 'readlink: Permission denied' >&2; exit 1 ;; esac\nexec /usr/bin/readlink \"$@\"\n");
        final Answer answer = run("remove", "--json");
        assertThat(answer.exit()).as(answer.err()).isEqualTo(69);
        assertThat(Files.readString(calls)).contains("porelo feature give-back gvisor");
        assertThat(base().resolve("current/runsc")).isExecutable();
    }

    private void missingZstd() throws IOException {
        Files.delete(bin.resolve("zstd"));
        Files.writeString(machine.resolve("proc/uptime"), "0.00 0\n");
        command(
                "sleep",
                "read -r up rest < '"
                        + machine.resolve("proc/uptime")
                        + "'\nprintf '%s.00 0\\n' \"$((${up%%.*} + $1))\" > '"
                        + machine.resolve("proc/uptime")
                        + "'\n");
    }

    @Test
    void aptUpdateRetriesOnlyListLockContention() throws Exception {
        missingZstd();
        final Path attempted = dir.resolve("apt-attempted");
        command(
                "apt-get",
                "case \"$*\" in *update*) if [ ! -e '"
                        + attempted
                        + "' ]; then touch '"
                        + attempted
                        + "'; echo 'E: Could not get lock /var/lib/apt/lists/lock. It is held by process 1'; exit 100; fi ;; *install*) printf '#!/bin/sh\\nexec /bin/cat\\n' > '"
                        + bin.resolve("zstd")
                        + "'; chmod 755 '"
                        + bin.resolve("zstd")
                        + "' ;; esac\n");
        final Answer answer = run("install", "--json");
        assertThat(answer.exit()).as(answer.err()).isZero();
        assertThat(
                        Files.readString(calls)
                                .lines()
                                .filter(
                                        line ->
                                                line.startsWith("apt-get ")
                                                        && line.contains(" update ")))
                .hasSize(2);
        assertThat(Files.readString(calls).lines().filter(line -> line.startsWith("apt-get ")))
                .allMatch(line -> line.contains("DPkg::Lock::Timeout=300"));
    }

    @Test
    void aptListLockHasOneDeadlineForAllAttempts() throws Exception {
        missingZstd();
        command(
                "apt-get",
                "read -r up rest < '"
                        + machine.resolve("proc/uptime")
                        + "'\nnext=$((${up%%.*} + 100)); [ \"$next\" -le 300 ] || next=300\nprintf '%s.00 0\\n' \"$next\" > '"
                        + machine.resolve("proc/uptime")
                        + "'\necho 'E: Could not get lock /var/lib/apt/lists/lock. It is held by process 1'\nexit 100\n");
        final Answer answer = run("install", "--json");
        assertThat(answer.exit()).as(answer.err()).isEqualTo(5);
        assertThat(answer.err()).contains("300-second");
        assertThat(Files.readString(calls).lines().filter(line -> line.startsWith("apt-get ")))
                .hasSize(3);
        assertThat(base()).doesNotExist();
    }

    @Test
    void aptErrorsOtherThanListLockContentionAreNotRetried() throws Exception {
        missingZstd();
        command("apt-get", "echo 'E: repository returned 403'\nexit 100\n");
        final Answer answer = run("install", "--json");
        assertThat(answer.exit()).as(answer.err()).isEqualTo(5);
        assertThat(Files.readString(calls).lines().filter(line -> line.startsWith("apt-get ")))
                .hasSize(1);
        assertThat(Files.readString(calls).lines()).noneMatch(line -> line.startsWith("sleep "));
    }

    private void pin(String release, String sha) throws IOException {
        Files.writeString(
                dir.resolve("pin"),
                release
                        + "|"
                        + NAMED
                        + "|"
                        + sha
                        + "|"
                        + Files.size(archive)
                        + "|https://example.invalid/archive.tar.zstd|https://mirror.invalid\n");
    }

    private Path base() {
        return machine.resolve("usr/lib/porelo-gvisor");
    }

    private static String installed(String release) {
        return "{\"v\":1,\"state\":\"installed\",\"release\":\""
                + release
                + "\",\"named\":\""
                + NAMED
                + "\",\"oldest\":\""
                + NAMED
                + "\"}\n";
    }

    private void command(String name, String body) throws IOException {
        executable(
                bin.resolve(name),
                "printf '%s\\n' '" + name + " '\"$*\" >> '" + calls + "'\n" + body);
    }

    private static void executable(Path path, String body) throws IOException {
        Files.writeString(path, "#!/bin/sh\n" + body);
        Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rwxr-xr-x"));
    }

    private Answer run(String... args) throws Exception {
        final List<String> command =
                new ArrayList<>(
                        List.of(
                                "/bin/sh",
                                ROOT.resolve("dist/dist-setup/porelo-gvisor.sh").toString(),
                                "--test-dir",
                                dir.toString()));
        command.addAll(List.of(args));
        final Path out = dir.resolve("out");
        final Path err = dir.resolve("err");
        final Process process =
                new ProcessBuilder(command)
                        .redirectOutput(out.toFile())
                        .redirectError(err.toFile())
                        .start();
        final boolean ended = process.waitFor(30, TimeUnit.SECONDS);
        if (!ended) {
            process.destroyForcibly();
        }
        assertThat(ended).as("the script ended within 30 seconds").isTrue();
        return new Answer(process.exitValue(), Files.readString(out), Files.readString(err));
    }

    private record Answer(int exit, String out, String err) {}
}
