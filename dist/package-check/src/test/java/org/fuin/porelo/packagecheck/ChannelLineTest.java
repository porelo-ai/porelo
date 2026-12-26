package org.fuin.porelo.packagecheck;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests for {@link ChannelLine}. Harm guarded: a channel the line cannot install from, or that
 * offers a test's package, passing; a failure before the line is asked reading as a pass.
 */
class ChannelLineTest {

    @TempDir Path dir;

    private final ByteArrayOutputStream printed = new ByteArrayOutputStream();

    private final Report report =
            new Report(new PrintStream(printed, true, StandardCharsets.UTF_8));

    private String said() {
        return printed.toString(StandardCharsets.UTF_8);
    }

    private static Commands.Result asked(final int exit, final String... lines) {
        return new Commands.Result(
                exit, "noise\n" + ChannelLine.ASKED + "\n" + String.join("\n", lines) + "\n");
    }

    @Test
    void aChannelThatInstallsPasses() {
        ChannelLine.verdict(
                "releases",
                asked(0, "Inst porelo (1 x)", "Conf porelo (1 x)", "Inst keepassxc (2 x)"),
                report);

        assertThat(report.failures()).as("what it said: %s", said()).isZero();
    }

    @Test
    void aConflictFailsAndSaysWhatAptSaid() {
        ChannelLine.verdict(
                "snapshots",
                asked(100, "porelo-build-forge : Conflicts: porelo-adapter-forge"),
                report);

        assertThat(report.failures()).as("two packages cannot install as one").isEqualTo(1);
        assertThat(said()).as("what apt said").contains("Conflicts: porelo-adapter-forge");
    }

    @Test
    void theStubOfferedFailsAndIsNamed() {
        ChannelLine.verdict(
                "snapshots", asked(0, "Inst porelo (1 x)", "Inst porelo-agent-stub (1 x)"), report);

        assertThat(report.failures()).as("a test's agent, as if it were a real one").isEqualTo(1);
        assertThat(said()).as("which").contains("porelo-agent-stub");
    }

    @Test
    void aFailureBeforeTheLineIsAskedFailsAndSaysWhatItGot() {
        ChannelLine.verdict(
                "releases", new Commands.Result(100, "E: the index could not be read\n"), report);

        assertThat(report.failures()).as("nothing was judged, so nothing passed").isEqualTo(1);
        assertThat(said()).as("what it got").contains("the index could not be read");
    }

    @Test
    void anAnswerWithoutPoreloFails() {
        ChannelLine.verdict("releases", asked(0, "Inst keepassxc (2 x)"), report);

        assertThat(report.failures()).as("a glob that matched nothing of ours").isEqualTo(1);
    }

    @Test
    void aNameTheRepositoryNoLongerBuildsFails() {
        ChannelLine.neverOfferedIsBuiltHere(dir, report);

        assertThat(report.failures()).as("a list that guards nothing").isEqualTo(1);
    }

    @Test
    void aNameTheRepositoryBuildsPasses() throws Exception {
        Files.createDirectories(dir.resolve("agents/stub"));
        Files.writeString(dir.resolve("agents/stub/pom.xml"), "<name>porelo-agent-stub</name>");

        ChannelLine.neverOfferedIsBuiltHere(dir, report);

        assertThat(report.failures()).as("what it said: %s", said()).isZero();
    }

    @Test
    void theScriptTypesTheLineAndChecksTheKeyAsThePageDoes() {
        assertThat(ChannelLine.script("snapshots", Lists.SAMPLE, false))
                .as("the line itself, simulated, and the fingerprint before the key is used")
                .contains("apt-get -s install 'porelo*' keepassxc")
                .contains("BF27A2FA637F505CAFBE431768D19D175D904415")
                .contains("snapshots main")
                .doesNotContain("apt-get install -y -qq porelo");
    }

    static void writeLists(final Path root) throws java.io.IOException {
        final Path lists = Files.createDirectories(root.resolve(Mirrors.DIRECTORY));
        Files.writeString(lists.resolve("ubuntu.list"), "http://u.test/ubuntu/\tpriority:1\n");
        Files.writeString(
                lists.resolve("ubuntu-arm64.list"), "http://p.test/ubuntu-ports/\tpriority:1\n");
        Files.writeString(lists.resolve("debian.list"), "http://d.test/debian/\tpriority:1\n");
        Files.writeString(
                lists.resolve("debian-security.list"),
                "http://d.test/debian-security/\tpriority:1\n");
    }

    @Test
    void everyChannelIsAskedOnEveryDistribution() throws Exception {
        Files.createDirectories(dir.resolve("agents/stub"));
        Files.writeString(dir.resolve("agents/stub/pom.xml"), "porelo-agent-stub");
        writeLists(dir);
        final List<String> ran = new ArrayList<>();

        final boolean passed =
                new ChannelLine(
                                (command, limit) -> {
                                    ran.add(command.getLast());
                                    return asked(0, "Inst porelo (1 x)");
                                })
                        .check(dir, new PrintStream(printed, true, StandardCharsets.UTF_8));

        assertThat(passed).as("what it said: %s", said()).isTrue();
        assertThat(ran).as("two channels on two distributions").hasSize(4);
        assertThat(ran)
                .as("one of them, releases")
                .filteredOn(script -> script.contains(" releases main"))
                .hasSize(2);
    }

    @Test
    void mirrorsAreTriedInOrderInsideOneContainerAndTheFirstThatUpdatesWins() throws Exception {
        final String script = ChannelLine.script("releases", Lists.SAMPLE, false);

        assertThat(script)
                .as(
                        "the list's entries in the list's order, in one loop that stops at the first update")
                .containsSubsequence(Lists.AZURE, Lists.ARCHIVE, Lists.KERNEL)
                .contains(
                        "if timeout 90 apt-get update -qq --error-on=any; then updated=yes; break; fi")
                .contains("[ -n \"$updated\" ] || { echo \"no mirror answered\" >&2; exit 1; }")
                .doesNotContain("trusted=yes")
                .doesNotContain("allow-unauthenticated");
        final Path sources =
                Files.writeString(dir.resolve("ubuntu.sources"), "URIs: x\nSuites: y\n");
        final String trial =
                script.substring(script.indexOf("for mirror"), script.indexOf("apt-get install"))
                        .replace("/etc/apt/sources.list.d/ubuntu.sources", sources.toString())
                        .replace("apt-get update", "false");
        final Commands.Result result =
                Commands.runMerged(List.of("sh", "-c", "updated=; " + trial + "echo END"));
        assertThat(result.output())
                .as("every update failed, so none wins and the run ends non-zero")
                .contains("no mirror answered")
                .doesNotContain("END");
        assertThat(Files.readString(sources))
                .as("the last entry was the last set")
                .contains("URIs: " + Lists.KERNEL);
    }

    @Test
    void debianContainersSetTheirTwoStanzasPerMirror() throws Exception {
        final String script = ChannelLine.script("releases", Lists.SAMPLE, true);
        final Path sources =
                Files.writeString(
                        dir.resolve("debian.sources"),
                        "Types: deb\nURIs: http://old.test/debian\nSuites: trixie\n\n"
                                + "Types: deb\nURIs: http://old.test/debian-security\nSuites: trixie-security\n");
        final String trial =
                script.substring(script.indexOf("for mirror"), script.indexOf("apt-get install"))
                        .replace("/etc/apt/sources.list.d/*.sources", sources.toString())
                        .replace("apt-get update", "true");

        final Commands.Result result = Commands.runMerged(List.of("sh", "-c", trial));

        assertThat(result.exit()).as(result.output()).isZero();
        assertThat(Files.readString(sources))
                .as("the first Debian pair: the mirror, and the security mirror for its stanza")
                .contains("URIs: http://first.test/debian/\n")
                .contains("URIs: http://first.test/debian-security/\n")
                .doesNotContain("old.test");
    }

    @Test
    void theKeyIsFetchedWithBoundsAndRetriedOnlyOnAServerFault() throws Exception {
        final String script = ChannelLine.script("releases", Lists.SAMPLE, false);
        assertThat(script)
                .contains("--connect-timeout 30 --speed-limit 1024 --speed-time 60")
                .contains("Acquire::http::Timeout \"20\"")
                .contains("Acquire::Retries \"5\"");
        final String loop =
                script.substring(script.indexOf("for attempt"), script.indexOf("gpg --show-keys"));
        final Path bin = Files.createDirectories(dir.resolve("bin"));
        final Path count = dir.resolve("count");
        final Path curl = bin.resolve("curl");
        Files.writeString(curl, "#!/bin/sh\necho x >> " + count + "\nprintf '%s' \"$CODE\"\n");
        curl.toFile().setExecutable(true);
        final Path sleep = bin.resolve("sleep");
        Files.writeString(sleep, "#!/bin/sh\nexit 0\n");
        sleep.toFile().setExecutable(true);
        final List<String> shell = List.of("env", "PATH=" + bin + ":/usr/bin:/bin");

        final Commands.Result clientFault = fetch(shell, "404", loop);
        assertThat(clientFault.ok()).as("a 4xx ends the run").isFalse();
        assertThat(Files.readAllLines(count)).as("and is asked once").hasSize(1);

        Files.delete(count);
        final Commands.Result serverFault = fetch(shell, "503", loop);
        assertThat(serverFault.ok()).as("a 5xx that stays ends the run").isFalse();
        assertThat(Files.readAllLines(count)).as("after three attempts").hasSize(3);

        Files.delete(count);
        assertThat(fetch(shell, "200", loop).ok()).as("an answer passes").isTrue();
        assertThat(Files.readAllLines(count)).hasSize(1);
    }

    private static Commands.Result fetch(
            final List<String> shell, final String code, final String loop) {
        final List<String> line = new ArrayList<>(shell);
        line.addAll(List.of("CODE=" + code, "sh", "-c", "set -e\n" + loop + "echo DONE"));
        return Commands.runMerged(line);
    }

    @Test
    void everyPodmanRunNeverPulls() throws Exception {
        writeLists(dir);
        Files.createDirectories(dir.resolve("agents/stub"));
        Files.writeString(dir.resolve("agents/stub/pom.xml"), "porelo-agent-stub");
        final List<List<String>> ran = new ArrayList<>();

        new ChannelLine(
                        (command, limit) -> {
                            ran.add(command);
                            return asked(0, "Inst porelo (1 x)");
                        })
                .check(dir, new PrintStream(printed, true, StandardCharsets.UTF_8));

        assertThat(ran)
                .hasSize(4)
                .allSatisfy(command -> assertThat(command).contains("--pull=never"));
    }

    @Test
    void aMissingImageIsNamedWithWhatBringsIt() throws Exception {
        writeLists(dir);
        Files.createDirectories(dir.resolve("agents/stub"));
        Files.writeString(dir.resolve("agents/stub/pom.xml"), "porelo-agent-stub");

        final boolean passed =
                new ChannelLine(
                                (command, limit) ->
                                        new Commands.Result(
                                                125,
                                                "Error: " + command.get(4) + ": image not known"))
                        .check(dir, new PrintStream(printed, true, StandardCharsets.UTF_8));

        assertThat(passed).isFalse();
        assertThat(said()).contains("is not loaded", "porelo-image.sh fetch and load");
    }
}
