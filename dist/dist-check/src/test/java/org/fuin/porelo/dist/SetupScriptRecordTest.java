package org.fuin.porelo.dist;

import static org.assertj.core.api.Assertions.assertThat;
import static org.fuin.porelo.dist.StoodInMachine.HEAD;
import static org.fuin.porelo.dist.StoodInMachine.packageLine;
import static org.fuin.porelo.dist.StoodInMachine.subids;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Runs the setup script for real against a machine stood in for by a folder, and holds it to what
 * it writes down of what it adds. Harm guarded: taking Porelo off reads this record as root, so a
 * line too many takes a person's own package or account away, and one too few leaves Porelo's
 * behind.
 */
class SetupScriptRecordTest {

    @TempDir private Path folder;

    private StoodInMachine machine;

    @BeforeEach
    void aFreshMachine() throws IOException {
        machine = new StoodInMachine(folder);
    }

    @Test
    void eachThingAddedHasItsLineAndWhatWasThereHasNone() throws Exception {
        assertThat(machine.run("--without", "porelo", "--user", "anna")).as(machine.err()).isZero();

        assertThat(machine.record())
                .as("a new package and what it brings along")
                .contains(packageLine("podman"), packageLine("libpodman"), packageLine("acl"))
                .as("what was there before, raised or not")
                .doesNotContain(packageLine("curl"), packageLine("ca-certificates"))
                .contains(
                        HEAD + "\"source\",\"path\":\"" + folder + "/porelo.gpg\"}",
                        HEAD + "\"source\",\"path\":\"" + folder + "/porelo.list\"}",
                        HEAD + "\"account\",\"name\":\"anna\",\"uid\":1001}",
                        HEAD + "\"linger\",\"account\":\"anna\"}",
                        subids("anna", "uid", 100000),
                        subids("anna", "gid", 100000));
        assertThat(Files.readString(machine.resolve("record-at-install")))
                .as("the record when the packages were installed")
                .contains(packageLine("podman"), packageLine("libpodman"));
    }

    @Test
    void aSecondRunChangesNothingAndAddsNoLine() throws Exception {
        machine.run("--without", "porelo", "--user", "anna");
        final String before = Files.readString(machine.recordFile());

        assertThat(machine.run("--without", "porelo", "--user", "anna", "--json"))
                .as(machine.err())
                .isZero();

        assertThat(machine.out()).isEqualTo("{\"v\":1,\"changed\":false,\"parts\":[]}\n");
        assertThat(machine.recordFile()).hasContent(before);
    }

    @Test
    void anAccountThatWasThereIsTakenAndGetsNoLine() throws Exception {
        assertThat(machine.run("--without", "porelo", "--user", "zoe")).as(machine.err()).isZero();

        assertThat(machine.record())
                .noneMatch(line -> line.contains("\"kind\":\"account\""))
                .contains(HEAD + "\"linger\",\"account\":\"zoe\"}");
        assertThat(machine.called()).doesNotContain("useradd");
    }

    @Test
    void aRangeOfIdsIsNobodyElses() throws Exception {
        machine.write("etc/subuid", "carl:300000:65536\n");
        // An account whose own uid lies where the next range would begin.
        machine.write(
                "etc/passwd",
                Files.readString(machine.resolve("etc/passwd")) + "far:x:366000:1::/:/x\n");

        machine.run("--without", "porelo", "--user", "anna");
        assertThat(machine.run("--without", "porelo", "--user", "bert")).as(machine.err()).isZero();

        assertThat(machine.resolve("etc/subuid"))
                .hasContent("carl:300000:65536\nanna:366001:65536\nbert:431537:65536\n");
        assertThat(machine.resolve("etc/subgid"))
                .hasContent("anna:100000:65536\nbert:165536:65536\n");
    }

    @Test
    void aRangeOfIdsLeavesOutAnAccountOnlyADirectoryKnows() throws Exception {
        machine.write("directory", "ldap-far:x:100005:1::/home/ldap-far:/bin/sh\n");

        assertThat(machine.run("--without", "porelo", "--user", "anna")).as(machine.err()).isZero();

        assertThat(machine.resolve("etc/subuid")).hasContent("anna:100006:65536\n");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {"carl:300000", "carl:x:65536", "carl:300000:0", "carl:4294967000:65536", ""})
    void aLineThatIsNoRangeIsRefused(final String line) throws Exception {
        machine.write("etc/subuid", line + "\n");

        assertThat(machine.run("--without", "porelo", "--user", "anna")).isEqualTo(5);

        assertThat(machine.err()).contains("subuid cannot be used");
        assertThat(machine.called()).doesNotContain("usermod");
    }

    @Test
    void theBaseAloneTouchesNoAccountAndInstallsNoPackageOfPorelo() throws Exception {
        final String passwd = Files.readString(machine.resolve("etc/passwd"));

        assertThat(machine.run("--without", "account", "--without", "porelo", "--json"))
                .as(machine.err())
                .isZero();

        assertThat(machine.out())
                .isEqualTo(
                        "{\"v\":1,\"changed\":true,\"parts\":[\"packages\",\"key\",\"source\"]}\n");
        assertThat(machine.resolve("etc/passwd")).hasContent(passwd);
        assertThat(machine.resolve("etc/subuid")).isEmptyFile();
        assertThat(machine.resolve("linger")).isEmptyDirectory();
        assertThat(Files.readAllLines(machine.resolve("packages")))
                .noneMatch(name -> name.contains("porelo"))
                .contains("podman", "catatonit", "acl");
    }

    @Test
    void withoutSystemdNothingIsChanged() throws Exception {
        Files.delete(machine.resolve("systemd"));

        assertThat(machine.run("--user", "anna")).isEqualTo(6);

        assertThat(machine.err()).contains("systemd is not running here");
        assertThat(machine.called()).isEmpty();
        assertThat(machine.resolve("record")).doesNotExist();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "{\"v\":1, \"by\":\"porelo-setup\",\"kind\":\"package\",\"name\":\"x\"}\n",
                "{\"v\":1,\"kind\":\"package\",\"by\":\"porelo-setup\",\"name\":\"x\"}\n",
                "{\"v\":1,\"by\":\"porelo-setup\",\"kind\":\"package\",\"name\":\"x\\\"y\"}\n",
                "{\"v\":1,\"by\":\"porelo-setup\",\"kind\":\"package\",\"name\":\"\"}\n",
                "{\"v\":1,\"by\":\"somebody\",\"kind\":\"package\",\"name\":\"x\"}\n",
                "{\"v\":1,\"by\":\"porelo-setup\",\"kind\":\"car\",\"name\":\"x\"}\n",
                "{\"v\":1,\"by\":\"porelo-setup\",\"kind\":\"account\",\"name\":\"x\",\"uid\":01}\n",
                "{\"v\":1,\"by\":\"porelo-setup\",\"kind\":\"package\",\"name\":\"x\"}",
                "\n"
            })
    void aLineOfAnotherFormStopsBeforeAnyChange(final String line) throws Exception {
        machine.recordFolder();
        machine.write("record/added.jsonl", line);
        machine.mode("record/added.jsonl", "rw-r--r--");

        assertThat(machine.run("--user", "anna")).as(machine.out()).isEqualTo(5);

        assertThat(machine.err()).containsAnyOf("in another form", "is not whole");
        assertThat(machine.called()).doesNotContain("install", "useradd");
        assertThat(machine.recordFile()).hasContent(line);
    }

    @ParameterizedTest
    @ValueSource(strings = {"record", "record/added.jsonl", "record/added.lock"})
    void aRecordAnotherAccountCanWriteStops(final String path) throws Exception {
        machine.recordFolder();
        machine.write("record/added.jsonl", packageLine("podman") + "\n");
        machine.write("record/added.lock", "");
        machine.mode("record/added.jsonl", "rw-r--r--");
        machine.mode("record/added.lock", "rw-------");
        final Path open = machine.resolve(path);
        Files.setPosixFilePermissions(
                open,
                PosixFilePermissions.fromString(
                        Files.isDirectory(open) ? "rwxrwxrwx" : "rw-rw-r--"));

        assertThat(machine.run("--user", "anna")).isEqualTo(5);

        assertThat(machine.err()).contains(path + " can be written by another account than root");
        assertThat(machine.called()).doesNotContain("install", "useradd");
    }

    @Test
    void aRecordThatIsALinkStops() throws Exception {
        machine.recordFolder();
        machine.write("elsewhere", "");
        Files.createSymbolicLink(machine.recordFile(), machine.resolve("elsewhere"));

        assertThat(machine.run("--user", "anna")).isEqualTo(5);

        assertThat(machine.err()).contains("is a link");
        assertThat(machine.resolve("elsewhere")).isEmptyFile();
    }

    @Test
    void anAccountThatCouldNotBeMadeLeavesNoLine() throws Exception {
        machine.write("useradd-fails", "");

        assertThat(machine.run("--without", "porelo", "--user", "anna")).isEqualTo(5);

        assertThat(machine.record())
                .noneMatch(line -> line.contains("anna"))
                .contains(packageLine("podman"));
    }

    @Test
    void aLineWhoseThingIsGoneIsTakenOutAndAnothersLineStays() throws Exception {
        machine.run("--without", "porelo", "--user", "anna");
        final String foreign =
                "{\"v\":1,\"by\":\"porelo-host\",\"kind\":\"package\",\"name\":\"nginx\"}";
        Files.writeString(machine.recordFile(), foreign + "\n", StandardOpenOption.APPEND);
        // The same name with another uid is another account.
        machine.write(
                "etc/passwd", "root:x:0:0::/root:/bin/sh\nanna:x:2000:2000::/home/anna:/bin/sh\n");
        machine.write("etc/subuid", "");

        assertThat(machine.run("--without", "porelo", "--without", "account"))
                .as(machine.err())
                .isZero();

        assertThat(machine.record())
                .doesNotContain(
                        HEAD + "\"account\",\"name\":\"anna\",\"uid\":1001}",
                        subids("anna", "uid", 100000))
                .contains(foreign, subids("anna", "gid", 100000), packageLine("podman"));
    }

    @Test
    void aFailedTrialRunInstallsNothing() throws Exception {
        machine.write("apt-fails", "");

        assertThat(machine.run("--user", "anna")).isEqualTo(5);

        assertThat(machine.err()).contains("E: no such package", "cannot be installed");
        assertThat(machine.called().lines().filter(call -> call.contains(" install ")))
                .allMatch(call -> call.contains(" -s "));
    }

    @ParameterizedTest
    @ValueSource(strings = {"-x", "1000", "a b", "a:b", "../x"})
    void whatIsNoNameOfAnAccountIsRefused(final String name) throws Exception {
        assertThat(machine.run("--user", name)).isEqualTo(2);

        assertThat(machine.called()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "--inspect --take-off",
                "--list --close-server",
                "--only-account anna",
                "--undo ssh",
                "--shown 00",
                "--without porelo --with porelo-pi",
                "--between-users on"
            })
    void optionsThatDoNotFitAreRefusedBeforeAnyChange(final String options) throws Exception {
        assertThat(machine.run(options.split(" "))).isEqualTo(2);

        assertThat(machine.called()).isEmpty();
    }
}
