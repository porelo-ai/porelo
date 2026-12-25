package org.fuin.porelo.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.util.HexFormat;
import org.fuin.porelo.machines.Ssh;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tests for {@link ContainerRuntimeSteps}, its scripts run here in a home of the test's own. */
class ContainerRuntimeStepsTest {

    @TempDir private Path home;

    /** Stands in for the download: copies the package the test made, wherever it was to go. */
    private String fetching(final Path made) {
        return "curl() { while [ \"$1\" != -o ]; do shift; done; cp -- '" + made + "' \"$2\"; }; ";
    }

    /** A package as Debian's are laid out, holding two programs. */
    private Path made() throws Exception {
        final Path root = Files.createDirectories(home.resolve("made/usr/bin/gvisor-bin"));
        final var executable =
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwxr-xr-x"));
        Files.writeString(Files.createFile(root.resolve("gvisor_sentry"), executable), "sentry");
        Files.writeString(
                Files.createFile(root.resolveSibling("runsc"), executable),
                "#!/bin/sh\necho runsc runs\n");
        final Path data = home.resolve("data.tar.gz");
        assertThat(run("tar -C '" + home + "/made' -czf '" + data + "' usr").status()).isZero();
        final java.io.ByteArrayOutputStream archive = new java.io.ByteArrayOutputStream();
        archive.write("!<arch>\n".getBytes(StandardCharsets.US_ASCII));
        // The first member has an odd length, after which one byte is left out.
        member(archive, "debian-binary", "2.0".getBytes(StandardCharsets.US_ASCII));
        member(archive, "data.tar.gz", Files.readAllBytes(data));
        return Files.write(home.resolve("made.deb"), archive.toByteArray());
    }

    private static void member(
            final java.io.ByteArrayOutputStream archive, final String name, final byte[] content)
            throws IOException {
        archive.write(
                "%-16s%-12s%-6s%-6s%-8s%-10d`\n"
                        .formatted(name, "0", "0", "0", "100644", content.length)
                        .getBytes(StandardCharsets.US_ASCII));
        archive.write(content);
        if (content.length % 2 == 1) {
            archive.write('\n');
        }
    }

    private Ssh.Output run(final String command) throws IOException {
        return new LocalScript(home).run("unset XDG_DATA_HOME; " + command);
    }

    private static String sha256(final Path file) throws Exception {
        return HexFormat.of()
                .formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)));
    }

    @Test
    void podmanIsToldToUseTheProgramOfTheCheckedPackage() throws Exception {
        final Path made = made();

        final Ssh.Output prepared =
                run(
                        fetching(made)
                                + ContainerRuntimeSteps.install("https://x.test/r", sha256(made))
                                + " && "
                                + ContainerRuntimeSteps.configure());

        assertThat(prepared.status()).as(prepared.all()).isZero();
        final Path programs =
                home.resolve(
                        ".local/share/porelo-acceptance/runsc-" + ContainerRuntimeSteps.RELEASE);
        assertThat(run("'" + programs + "/runsc'").out()).isEqualTo("runsc runs\n");
        assertThat(programs.resolve("gvisor-bin/gvisor_sentry"))
                .as("what runsc looks for beside itself")
                .hasContent("sentry");
        final Path conf =
                home.resolve(
                        "config/containers/containers.conf.d/90-porelo-acceptance-runtime.conf");
        assertThat(conf)
                .content()
                .contains(
                        "[engine]\nruntime = \"runsc\"\n",
                        "[engine.runtimes]\nrunsc = [\"" + programs + "/runsc\"]\n",
                        "[engine.runtimes_flags]\nrunsc = [\"ignore-cgroups\"]\n");

        assertThat(run(ContainerRuntimeSteps.RESTORE).status()).isZero();
        assertThat(conf).as("the account's podman is as it was").doesNotExist();
    }

    @Test
    void aPackageThatDiffersFromThePinnedOneIsNeverUnpacked() throws Exception {
        final Ssh.Output prepared =
                run(
                        fetching(made())
                                + ContainerRuntimeSteps.install("https://x.test/r", "0".repeat(64))
                                + " && "
                                + ContainerRuntimeSteps.configure());

        assertThat(prepared.status()).isNotZero();
        assertThat(prepared.all()).contains("differs from the pinned one");
        assertThat(home.resolve(".local/share/porelo-acceptance")).isEmptyDirectory();
        assertThat(home.resolve("config")).as("podman keeps its own setting").doesNotExist();
    }

    @Test
    void theStartNamesNoAgentAndNothingOnlyAnAgentUses() {
        assertThat(ContainerRuntimeSteps.startCommand("plain", "netheld"))
                .isEqualTo(
                        "timeout 900 porelo task start 'plain' --project 'netheld' --repository"
                                + " 'netheld' --no-agent --detach --json");
    }

    @Test
    void theStartedTaskHasTheStateDirectoryItsScriptsName() {
        final String answer = Recorded.answer("task-start.json");

        assertThat(ContainerRuntimeSteps.started(new Ssh.Output(answer, "a notice", 0)))
                .hasValueSatisfying(
                        task -> {
                            assertThat(task.container()).isEqualTo("porelo-live_live");
                            assertThat(task.state())
                                    .as("what {state} stands for")
                                    .isEqualTo("/run/user/1000/porelo/tasks/porelo-live_live");
                            assertThat(task.said()).contains("a notice");
                        });
        assertThat(ContainerRuntimeSteps.started(new Ssh.Output("", "refused", 70))).isEmpty();
    }
}
