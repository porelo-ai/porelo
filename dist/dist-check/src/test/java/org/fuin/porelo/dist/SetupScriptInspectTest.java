package org.fuin.porelo.dist;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Holds the setup script's {@code --inspect} to one line a program can read and to telling nothing
 * as absent that it could not read.
 *
 * <p>A program decides by this line what it does to a machine: an account it does not name is taken
 * for one Porelo does not run for, and a vault told as missing for one to be made. The joined
 * script runs here with stand-ins for the programs it asks. The two places of systemd it looks at
 * are the only lines changed in it.
 */
class SetupScriptInspectTest {

    private static final Path ROOT = Path.of("").toAbsolutePath().getParent().getParent();

    private static final int ANNA = 1001;
    private static final int BERT = 1002;

    private static final String DEBIAN =
            "ID=debian\nVERSION_ID=\"13\"\nPRETTY_NAME=\"Debian GNU/Linux 13\"\n";

    private static final String DEBIAN_SYSTEM =
            "{\"v\":1,\"system\":{\"id\":\"debian\",\"version\":\"13\",\"name\":\"Debian GNU/Linux"
                    + " 13\",\"processor\":\"x86_64\"},\"supported\":true,";

    @TempDir Path dir;

    private Path stand;
    private Path homes;
    private Path linger;
    private Path systemd;
    private final List<Path> closed = new ArrayList<>();
    private final Map<String, String> environment = new TreeMap<>();
    private final StringBuilder accounts = new StringBuilder();

    @BeforeEach
    void aMachineWithoutPorelo() throws IOException {
        stand = Files.createDirectories(dir.resolve("bin"));
        homes = Files.createDirectories(dir.resolve("home"));
        linger = Files.createDirectories(dir.resolve("linger"));
        systemd = Files.createDirectories(dir.resolve("systemd"));
        standIn("uname", "echo x86_64");
        standIn("getconf", "echo 8");
        standIn("id", "echo 0");
        standIn(
                "df",
                "echo 'Filesystem 1024-blocks Used Available Capacity Mounted on'\n"
                        + "echo '/dev/a disk 9000 1000 8000 12% /home'");
        standIn("dpkg-query", "exit 1");
        standIn("rpm", "echo 'package porelo is not installed'; exit 1");
        // What would change the machine, or ask a service that may not run, leaves a trace.
        for (final String never :
                List.of(
                        "apt-get",
                        "dnf",
                        "curl",
                        "useradd",
                        "usermod",
                        "loginctl",
                        "systemctl",
                        "podman")) {
            standIn(never, "echo " + never + " >> '" + dir.resolve("called") + "'");
        }
        // Who owns what a link leads to, told by whose home that is in.
        standIn(
                "stat",
                "for last in \"$@\"; do :; done\ncase \"$*\" in -L\\ *) last=\"$(readlink -f"
                        + " \"$last\")\" ;; esac\ncase \"$last\" in */home/anna/*) echo "
                        + ANNA
                        + " ;; *) echo "
                        + BERT
                        + " ;; esac");
    }

    @AfterEach
    void openAgain() throws IOException {
        for (final Path path : closed) {
            Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rwx------"));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "--json"})
    void aMachineWithoutPoreloIsToldInOneLineAndNothingIsChanged(final String more)
            throws Exception {
        standIn("id", "echo " + ANNA);
        final List<String> before = everyFile();

        final String line = more.isEmpty() ? inspected(DEBIAN) : inspected(DEBIAN, more);

        assertThat(line)
                .isEqualTo(
                        DEBIAN_SYSTEM
                                + "\"systemd\":true,\"processors\":8,\"memory\":"
                                + memory()
                                + ",\"freeDisk\":8192000,\"accounts\":[]}");
        assertThat(everyFile()).as("the files after it").isEqualTo(before);
    }

    @Test
    void eachAccountIsNamedWithWhetherItsVaultIsThere() throws Exception {
        Files.writeString(porelo("anna", ANNA).resolve("vault.bin"), "marker");
        porelo("bert", BERT);

        assertThat(inspected(DEBIAN))
                .endsWith(
                        ",\"accounts\":[{\"name\":\"anna\",\"vault\":true},"
                                + "{\"name\":\"bert\",\"vault\":false}]}")
                .doesNotContain("vault.bin", homes.toString());
    }

    @Test
    void aVaultThatCannotBeReadIsLeftOut() throws Exception {
        Files.writeString(porelo("anna", ANNA).resolve("vault.bin"), "marker");
        final Path data = porelo("bert", BERT);
        Files.createDirectories(homes.resolve("bert/.config/porelo"));
        close(data.getParent());

        assertThat(inspected(DEBIAN))
                .endsWith(
                        ",\"accounts\":[{\"name\":\"anna\",\"vault\":true},{\"name\":\"bert\"}]}");
    }

    @Test
    void accountsAreLeftOutWhereAHomeCannotBeRead() throws Exception {
        porelo("anna", ANNA);
        porelo("bert", BERT);
        close(homes.resolve("bert"));

        assertThat(inspected(DEBIAN)).endsWith("\"freeDisk\":8192000}");
    }

    @Test
    void accountsAreLeftOutWhereTheLingeringOnesCannotBeRead() throws Exception {
        porelo("anna", ANNA);
        close(linger);

        assertThat(inspected(DEBIAN)).endsWith("\"freeDisk\":8192000}");
    }

    @Test
    void onlyAPersonsLingeringAccountWithAFolderOfPoreloCounts() throws Exception {
        porelo("service", 999);
        porelo("nobody", 65534);
        porelo("visitor", 1003);
        Files.delete(linger.resolve("visitor"));
        account("empty", 1004);
        Files.createFile(linger.resolve("gone"));
        porelo("anna", ANNA);
        // A link in place of the folder does not count, though what it leads to is the account's
        // own.
        account("linked", BERT);
        Files.createDirectories(homes.resolve("linked/.config"));
        Files.createSymbolicLink(
                homes.resolve("linked/.config/porelo"),
                Files.createDirectories(homes.resolve("linked/kept")));

        assertThat(inspected(DEBIAN))
                .endsWith(",\"accounts\":[{\"name\":\"anna\",\"vault\":false}]}");
    }

    /** Harm: a program takes the machine for one without Porelo while a daemon runs on it. */
    @Test
    void anAccountWhoseDaemonJustStartedIsNamed() throws Exception {
        account("anna", ANNA);
        Files.createDirectories(homes.resolve("anna/.local/state/porelo"));

        assertThat(inspected(DEBIAN))
                .endsWith(",\"accounts\":[{\"name\":\"anna\",\"vault\":false}]}");
    }

    @Test
    void aLinkIntoAnotherAccountsHomeTellsNothingOfItsVault() throws Exception {
        final Path others = porelo("bert", BERT).resolve("vault.bin");
        Files.writeString(others, "marker");
        Files.createSymbolicLink(porelo("anna", ANNA).resolve("vault.bin"), others);

        assertThat(inspected(DEBIAN))
                .endsWith(
                        ",\"accounts\":[{\"name\":\"anna\"},{\"name\":\"bert\",\"vault\":true}]}");
    }

    @Test
    void aLinkIntoTheAccountsOwnHomeIsFollowed() throws Exception {
        account("anna", ANNA);
        final Path own = Files.createDirectories(homes.resolve("anna/disk/porelo"));
        Files.writeString(own.resolve("vault.bin"), "marker");
        Files.createDirectories(homes.resolve("anna/.local"));
        Files.createSymbolicLink(homes.resolve("anna/.local/share"), own.getParent());

        assertThat(inspected(DEBIAN))
                .endsWith(",\"accounts\":[{\"name\":\"anna\",\"vault\":true}]}");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                ".profile",
                ".config/environment.d/porelo.conf",
                ".config/systemd/user/porelod.service.d/override.conf"
            })
    void aVaultThatMayLieElsewhereIsLeftOut(final String file) throws Exception {
        porelo("anna", ANNA);
        final Path sets = homes.resolve("anna").resolve(file);
        Files.createDirectories(sets.getParent());
        Files.writeString(sets, "# XDG_DATA_HOME=/marker\n");
        assertThat(inspected(DEBIAN)).endsWith("[{\"name\":\"anna\",\"vault\":false}]}");

        Files.writeString(sets, "PORELO_VAULT=/marker\n");
        assertThat(inspected(DEBIAN)).endsWith("[{\"name\":\"anna\"}]}");

        // A further file, which may set it.
        Files.writeString(sets, "EnvironmentFile=/marker\n");
        assertThat(inspected(DEBIAN)).endsWith("[{\"name\":\"anna\"}]}");
    }

    @Test
    void withoutRootAnotherAccountsVaultIsLeftOut() throws Exception {
        porelo("anna", ANNA);
        Files.writeString(porelo("bert", BERT).resolve("vault.bin"), "marker");
        standIn("id", "echo " + ANNA);

        assertThat(inspected(DEBIAN))
                .endsWith(
                        ",\"accounts\":[{\"name\":\"anna\",\"vault\":false},{\"name\":\"bert\"}]}");
    }

    @Test
    void theFreeDiskIsThatOfTheHomePoreloRunsIn() throws Exception {
        porelo("anna", ANNA);
        standIn(
                "df",
                "for last; do :; done\necho 'Filesystem 1024-blocks Used Available Capacity Mounted"
                        + " on'\ncase \"$last\" in */home/anna) echo '/dev/b 9000 7000 2000 78% /srv' ;;"
                        + " *) echo '/dev/a 9000 1000 8000 12% /home' ;; esac");

        assertThat(inspected(DEBIAN)).contains("\"freeDisk\":2048000,");
    }

    @Test
    void theFreeDiskOfAnotherPlaceIsNotToldInstead() throws Exception {
        porelo("anna", ANNA);
        standIn(
                "df",
                "for last; do :; done\ncase \"$last\" in */home/anna) exit 1 ;; esac\necho 'Filesystem"
                        + " 1024-blocks Used Available Capacity Mounted on'\necho '/dev/a 9000 1000 8000"
                        + " 12% /home'");

        assertThat(inspected(DEBIAN)).doesNotContain("freeDisk");
    }

    @Test
    void theCallersOwnVaultElsewhereIsLeftOut() throws Exception {
        porelo("anna", ANNA);
        standIn("id", "echo " + ANNA);
        environment.put("PORELO_VAULT", "/marker");

        assertThat(inspected(DEBIAN)).endsWith("[{\"name\":\"anna\"}]}").doesNotContain("marker");
    }

    @Test
    void anUnknownSystemIsAnAnswer() throws Exception {
        assertThat(inspected("ID=plan9\nPRETTY_NAME='Plan 9'\n"))
                .startsWith(
                        "{\"v\":1,\"system\":{\"id\":\"plan9\",\"name\":\"Plan"
                                + " 9\",\"processor\":\"x86_64\"},\"supported\":false,");
    }

    @Test
    void aNameWithAnyBytesStaysOneValidString() throws Exception {
        final byte[] name =
                "ID=debian\nPRETTY_NAME='a\"b\\c\nd\te%s \u00e4\u20ac\ud83d\ude00 XY Z'\n"
                        .getBytes(StandardCharsets.UTF_8);
        // No UTF-8: a byte that is never one, a slash written too long, half a pair, one cut short.
        final int at = new String(name, StandardCharsets.ISO_8859_1).indexOf("XY Z");
        name[at] = (byte) 0xff;
        name[at + 1] = (byte) 0xc0;
        name[at + 3] = (byte) 0xe2;
        final Path osRelease = dir.resolve("os-release");
        Files.write(osRelease, name);

        assertThat(inspected(osRelease))
                .contains(
                        "\"name\":\"a\\\"b\\\\c\\u000ad\\u0009e%s \\u00e4\\u20ac\\ud83d\\ude00"
                                + " \\ufffd\\ufffd \\ufffd\",");
    }

    @Test
    void withoutSystemdItSaysSoAndGoesOn() throws Exception {
        Files.delete(systemd);
        Files.delete(linger);

        assertThat(inspected(DEBIAN)).contains("\"systemd\":false,").endsWith(",\"accounts\":[]}");
    }

    @Test
    void whatNoProgramAnswersIsLeftOut() throws Exception {
        porelo("anna", ANNA);
        for (final String program : List.of("getconf", "nproc", "df", "dpkg-query", "getent")) {
            standIn(program, "exit 127");
        }

        assertThat(inspected(DEBIAN))
                .isEqualTo(DEBIAN_SYSTEM + "\"systemd\":true,\"memory\":" + memory() + "}");
    }

    @Test
    void theInstalledPoreloIsNamedWithItsVersion() throws Exception {
        standIn("dpkg-query", "echo 'ii |0.5.1~snapshot.312'");
        assertThat(inspected(DEBIAN)).contains(",\"porelo\":{\"version\":\"0.5.1~snapshot.312\"},");

        standIn("rpm", "echo 0.5.1");
        assertThat(inspected("ID=fedora\n")).contains(",\"porelo\":{\"version\":\"0.5.1\"},");
    }

    @Test
    void aRemovedPoreloThatLeftItsConfigurationIsNotInstalled() throws Exception {
        standIn("dpkg-query", "echo 'rc |0.5.1'");

        assertThat(inspected(DEBIAN)).doesNotContain("porelo");
    }

    @Test
    void whatTheSystemLeavesOutIsNotTakenFromTheEnvironment() throws Exception {
        for (final String name : List.of("ID_LIKE", "VERSION_ID", "PRETTY_NAME", "NAME")) {
            environment.put(name, "debian");
        }

        assertThat(inspected("ID=nixos\n"))
                .contains(
                        "\"system\":{\"id\":\"nixos\",\"name\":\"nixos\",", "\"supported\":false");
    }

    @Test
    void aSystemDescriptionInTheCurrentFolderIsRead() throws Exception {
        Files.writeString(dir.resolve("os-release"), "ID=nixos\n");

        assertThat(inspected(Path.of("os-release"))).contains("\"id\":\"nixos\"");
    }

    private void account(final String name, final int uid) throws IOException {
        final Path home = Files.createDirectories(homes.resolve(name));
        Files.createFile(linger.resolve(name));
        accounts.append(
                "%s) echo '%s:x:%d:%d::%s:/bin/sh' ;;%n".formatted(name, name, uid, uid, home));
    }

    /** Makes a lingering account with Porelo's data, and returns the folder of these. */
    private Path porelo(final String name, final int uid) throws IOException {
        account(name, uid);
        return Files.createDirectories(homes.resolve(name).resolve(".local/share/porelo"));
    }

    private void close(final Path path) throws IOException {
        closed.add(path);
        Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("---------"));
        assumeFalse(Files.isReadable(path), "root reads every folder");
    }

    private String inspected(final String system, final String... more)
            throws IOException, InterruptedException {
        final Path osRelease = dir.resolve("os-release");
        if (!Files.exists(osRelease) || !Files.readString(osRelease).equals(system)) {
            Files.writeString(osRelease, system);
        }
        return inspected(osRelease, more);
    }

    /** Runs the joined script and returns the one line of its standard output. */
    private String inspected(final Path osRelease, final String... more)
            throws IOException, InterruptedException {
        if (!Files.exists(stand.resolve("getent"))) {
            standIn("getent", "case \"$2\" in\n" + accounts + "*) exit 2 ;;\nesac");
        }
        final String shipped =
                Files.readString(ROOT.resolve("dist/dist-setup/target/porelo-setup.sh"));
        final String here =
                shipped.replace("=/run/systemd/system\n", "='" + systemd + "'\n")
                        .replace("=/var/lib/systemd/linger\n", "='" + linger + "'\n");
        assertThat(here).contains("'" + systemd + "'", "'" + linger + "'");
        final Path script = Files.createDirectories(dir.resolve("run")).resolve("setup.sh");
        Files.writeString(script, here);

        final List<String> command = new ArrayList<>();
        command.addAll(List.of("sh", script.toString(), "--inspect"));
        command.addAll(List.of("--os-release", osRelease.toString()));
        command.addAll(List.of(more));
        final Path errors = dir.resolve("run/errors");
        final ProcessBuilder builder = new ProcessBuilder(command).redirectError(errors.toFile());
        new ScriptEnvironment(dir).give(builder, stand);
        builder.environment().putAll(environment);
        final Process process = builder.start();
        final String out =
                new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertThat(process.waitFor(60, TimeUnit.SECONDS)).as("the script ended").isTrue();
        assertThat(process.exitValue())
                .as("the exit, after:%n%s%s", out, Files.readString(errors))
                .isZero();
        assertThat(out).endsWith("\n");
        assertThat(out.lines()).as("standard output").hasSize(1);
        assertThat(dir.resolve("called")).as("programs it must not call").doesNotExist();
        return out.strip();
    }

    private static long memory() throws IOException {
        try (Stream<String> lines = Files.lines(Path.of("/proc/meminfo"))) {
            return lines.filter(line -> line.startsWith("MemTotal:"))
                    .mapToLong(line -> Long.parseLong(line.replaceAll("\\D", "")) * 1024)
                    .findFirst()
                    .orElseThrow();
        }
    }

    /**
     * Lists the machine's files with when each was changed, but for what this test itself writes.
     */
    private List<String> everyFile() throws IOException {
        final List<String> found = new ArrayList<>();
        for (final Path part : List.of(homes, linger, systemd)) {
            try (Stream<Path> files = Files.walk(part)) {
                for (final Path file : files.sorted().toList()) {
                    found.add(file + " " + Files.getLastModifiedTime(file));
                }
            }
        }
        return found;
    }

    private void standIn(final String name, final String body) throws IOException {
        final Path file = stand.resolve(name);
        Files.writeString(file, "#!/bin/sh\n" + body + "\n");
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwxr-xr-x"));
    }
}
