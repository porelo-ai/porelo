package org.fuin.porelo.dist;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Holds the closing of a server to locking nobody out and to leaving nothing open it calls closed.
 *
 * <p>Runs the script's own functions on a folder that stands for the machine. The path has nothing
 * but stand-ins and programs that only read; what removes or moves a file refuses one outside the
 * folder, so no fault in the script reaches the machine the test runs on.
 */
class SetupScriptClosingTest {

    private static final Path ROOT = Path.of("").toAbsolutePath().getParent().getParent();

    private static final String KEY = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIGoodKey somebody\n";

    private static final String SSH_LINE =
            "{\"v\":1,\"by\":\"porelo-setup\",\"kind\":\"ssh\",\"path\":\"%s\",\"passwords\":\"yes\",\"root\":\"yes\"}";

    /** What sshd says where no file sets anything else. */
    private static final String DEFAULTS =
            """
            passwordauthentication yes
            kbdinteractiveauthentication yes
            gssapiauthentication yes
            hostbasedauthentication no
            permitrootlogin yes
            pubkeyauthentication yes
            authenticationmethods any
            authorizedkeysfile .ssh/authorized_keys
            revokedkeys none
            strictmodes yes
            usedns no
            requiredrsasize 1024
            pubkeyacceptedalgorithms ssh-ed25519,rsa-sha2-512
            listenaddress 0.0.0.0:22
            """;

    /** What systemd says of the service a socket starts, as Ubuntu ships it. */
    private static final String STARTED =
            """
            ExecStart={ path=@/sshd ; argv[]=@/sshd -D $SSHD_OPTS ; ignore_errors=no ; pid=0 }
            Environment=
            EnvironmentFiles=@/etc/default/ssh (ignore_errors=yes)
            """;

    @TempDir Path dir;

    private final Map<String, String> environment = new TreeMap<>();

    private String err = "";

    @BeforeEach
    void aServerOfOnesOwn() throws IOException {
        for (final String folder :
                List.of(
                        "bin",
                        "run/sshd",
                        "proc/7",
                        "record",
                        "home/root/.ssh",
                        "etc/ssh/sshd_config.d",
                        "etc/systemd/system")) {
            Files.createDirectories(dir.resolve(folder));
        }
        for (final String reader :
                List.of(
                        "awk",
                        "sed",
                        "grep",
                        "cat",
                        "tr",
                        "sort",
                        "paste",
                        "cut",
                        "stat",
                        "readlink",
                        "dirname",
                        "cksum",
                        "sync")) {
            program(reader, "exec " + found(reader) + " \"$@\"");
        }
        // What changes a file does so in this folder alone.
        for (final String changer :
                List.of("rm", "mv", "cp", "mkdir", "rmdir", "truncate", "mktemp")) {
            program(
                    changer,
                    "for each; do case \"$each\" in /dev/null) ;; *..* | /*) case \"$each\" in *..*) exit 97 ;; '"
                            + dir
                            + "'/*) ;; *) echo \"outside: $each\" >&2; exit 97 ;; esac ;; esac; done\nexec "
                            + found(changer)
                            + " \"$@\"");
        }
        program("sh", "exec " + found("sh") + " \"$@\"");
        program("sleep", ":");
        program("id", "case $1 in -u) echo 0 ;; *) echo root ;; esac");
        program(
                "getent",
                "case $2 in root | 0) echo 'root:x:0:0::"
                        + dir
                        + "/home/root:/bin/sh' ;; anna | 1000) echo 'anna:x:1000:1000::"
                        + dir
                        + "/home/root:/bin/sh' ;; bert) echo 'bert:x:1001:1001::"
                        + dir
                        + "/home/bert:/bin/sh' ;; service) echo 'service:x:990:990::"
                        + dir
                        + "/home/service:/usr/sbin/nologin' ;; *) exit 2 ;; esac");
        program(
                "setpriv",
                "[ ! -e '"
                        + dir
                        + "/unreadable' ] || exit 1\nwhile [ \"$1\" != -- ]; do shift; done; shift; exec \"$@\"");
        write("start", STARTED.replace("@", dir.toString()));
        // Here whoever runs the tests stands for root.
        program("stat", found("stat") + " \"$@\" | " + found("sed") + " 's/^" + uid() + " /0 /'");
        program(
                "ssh-keygen",
                "read -r kind key\ncase $key in *Good*) echo \"3072 SHA256:x\" ;; *Small*) echo \"1000 SHA256:x\" ;; *) exit 1 ;; esac");
        program("ss", "cat '" + dir + "/listening'");
        program("ip", "echo \"$4 from $6 via 192.0.2.1 dev $(cat '" + dir + "/way') uid 0\"");
        write("way", "eth0");
        network("eth0", 1);
        write("listening", "LISTEN 0 128 0.0.0.0:22 0.0.0.0:* users:((\"sshd\",pid=7,fd=3))\n");
        write("proc/7/cmdline", "sshd: " + dir + "/sshd -D [listener] 0 of 10-100 startups");
        write("defaults", DEFAULTS);
        write("etc/ssh/sshd_config", "Include sshd_config.d/*.conf\n");
        write("home/root/.ssh/authorized_keys", KEY);
        mode("home/root", "rwx------");
        mode("home/root/.ssh", "rwx------");
        mode("home/root/.ssh/authorized_keys", "rw-------");
        // The first value among the folder's files holds, else the one it has by itself.
        programAt(
                "sshd",
                "d=\"${SSHD_D:-"
                        + dir
                        + "/etc/ssh/sshd_config.d}\"\n"
                        + "case \" $* \" in\n"
                        + "*' -ddd '*) for f in '"
                        + dir
                        + "/etc/ssh/sshd_config' \"$d\"/*.conf; do [ ! -e \"$f\" ] || printf 'debug2: load_server_config: filename %s\\r\\n' \"$f\" >&2; done ;;\n"
                        + "*' -t '*) ! cat \"$d\"/*.conf 2>/dev/null | grep -q broken ;;\n"
                        + "*) cat \"$d\"/*.conf /dev/null 2>/dev/null | sed '/^Match/,$d' | cat - '"
                        + dir
                        + "/defaults' | awk '/^#/ || !NF { next } { k = tolower($1) } !(k in seen) { seen[k] = 1; $1 = k; print }' ;;\nesac");
        program(
                "unshare",
                "case $1 in\n"
                        + "-n) shift 5; grep -v '^#' \"$1\" | sed '1,2d' ;;\n"
                        + "-m) shift 5; SSHD_D=$1; [ -n \"$1\" ] || unset SSHD_D; export SSHD_D 2>/dev/null; shift 2; exec \"$@\" ;;\n"
                        + "*) exit 97 ;;\nesac");
        program(
                "nft",
                "t='"
                        + dir
                        + "/table'\ncase \"$1 $2\" in\n"
                        + "'list table') [ -e \"$t\" ] && cat \"$t\" ;;\n"
                        + "'delete table') echo \"nft delete\" >> '"
                        + dir
                        + "/called'; rm \"$t\" ;;\n"
                        + "*) exit 97 ;;\nesac");
        program(
                "systemctl",
                "R='"
                        + dir
                        + "'\n[ \"$1\" != -q ] || shift\ncase \"$1 $2\" in\n"
                        + "'is-active ssh.service') [ ! -e \"$R/socket\" ] ; exit ;;\n"
                        + "'is-active ssh.socket') [ -e \"$R/socket\" ] ; exit ;;\n"
                        + "'is-active porelo-firewall.service' | 'is-enabled porelo-firewall.service') [ -e \"$R/enabled\" ]; exit ;;\n"
                        + "is-active*) exit 3 ;;\n"
                        + "show*) case \"$*\" in *MainPID*) echo 7 ;; *ExecStart*) cat \"$R/start\" ;; *Accept*) echo no ;; *) cat \"$R/socket\" ;; esac; exit ;;\nesac\n"
                        + "echo \"systemctl $*\" >> \"$R/called\"\n"
                        + "case \"$1 $2\" in\n"
                        + "'enable porelo-firewall.service') : > \"$R/enabled\" ;;\n"
                        + "'disable porelo-firewall.service') rm \"$R/enabled\" ;;\n"
                        + "'restart porelo-firewall.service') grep -v '^#' \"$R/etc/porelo/firewall.nft\" | sed '1,2d' > \"$R/table\" ;;\n"
                        + "'reload ssh.service') [ ! -e \"$R/reload-fails\" ] || exit 1\n"
                        + "cat \"$R\"/etc/ssh/sshd_config.d/*.conf > \"$R/read-by-sshd\" 2>/dev/null || : ;;\nesac");
        environment.put("SSH_CONNECTION", "198.51.100.7 50000 192.0.2.9 22");
    }

    @Test
    void closesAndASecondRunChangesNothing() throws Exception {
        assertThat(close()).as(err).isZero();

        assertThat(read("read-by-sshd"))
                .contains(
                        "PasswordAuthentication no",
                        "KbdInteractiveAuthentication no",
                        "GSSAPIAuthentication no",
                        "HostbasedAuthentication no",
                        "PermitRootLogin prohibit-password");
        assertThat(read("table"))
                .contains(
                        "policy drop;",
                        "meta nfproto ipv4 tcp dport 22 accept",
                        "ct status dnat drop");
        assertThat(read("record/added.jsonl").lines())
                .containsExactly(
                        SSH_LINE.formatted(dir + "/etc/ssh/sshd_config.d/00-porelo.conf"),
                        "{\"v\":1,\"by\":\"porelo-setup\",\"kind\":\"firewall\",\"path\":\""
                                + dir
                                + "/etc/porelo/firewall.nft\",\"unit\":\"porelo-firewall.service\"}");

        final List<String> before = everything();
        assertThat(close()).as(err).isZero();
        assertThat(everything()).isEqualTo(before);
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "''",
                "typo-option ssh-ed25519 AAAAGood",
                "ssh-ed25519 AAAABad ssh-ed25519 AAAAGood",
                "command=\"echo marker\" ssh-ed25519 AAAAGood",
                "from=\"192.0.2.7\" ssh-ed25519 AAAAGood",
                "expiry-time=\"20200101\" ssh-ed25519 AAAAGood",
                "cert-authority ssh-ed25519 AAAAGood",
                "# ssh-ed25519 AAAAGood",
                "ssh-ed25519 AAAABad",
                "ssh-dss AAAAGood",
                "ssh-rsa AAAASmall"
            })
    void withoutAKeyThatSimplyLogsInNothingIsChanged(final String line) throws Exception {
        write("home/root/.ssh/authorized_keys", line + "\n");

        assertRefused("no key that logs in without a condition");
    }

    @ParameterizedTest
    @CsvSource({
        "home/root/.ssh/authorized_keys,rw-rw----",
        "home/root/.ssh,rwx---rwx",
        "home/root,rwxrwx---"
    })
    void aKeyOthersCanWriteIsNone(final String path, final String mode) throws Exception {
        mode(path, mode);

        assertRefused("can be written by others");
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "PubkeyAuthentication no|PubkeyAuthentication",
                "AuthorizedKeysFile /nowhere/%u|AuthorizedKeysFile",
                "AuthenticationMethods publickey,password|AuthenticationMethods",
                "PermitRootLogin no|PermitRootLogin",
                "PermitRootLogin forced-commands-only|PermitRootLogin",
                "AllowUsers admin|AllowUsers",
                "AllowUsers root@192.0.2.0/24|AllowUsers",
                "DenyUsers ro*|DenyUsers",
                "DenyGroups root|DenyGroups",
                "RevokedKeys /etc/revoked|RevokedKeys",
                "PubkeyAcceptedAlgorithms rsa-sha2-512|no key that logs in"
            })
    void whereSshdWouldNotTakeTheKeyNothingIsChanged(final String setting, final String why)
            throws Exception {
        write("etc/ssh/sshd_config.d/10-own.conf", setting + "\n");

        assertRefused(why);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "PasswordAuthentication yes",
                "  kbdInteractiveAuthentication=yes",
                "GSSAPIAuthentication \"yes\"",
                "Include other.conf"
            })
    void aMatchBlockThatLetsSomebodyInWithoutAKeyIsNamed(final String setting) throws Exception {
        write("etc/ssh/sshd_config.d/20-own.conf", "Match User other\n" + setting + "\n");

        assertRefused(dir + "/etc/ssh/sshd_config.d/20-own.conf, line 2");
    }

    @Test
    void aMatchBlockByAddressIsRefusedWhereNoAddressIsKnown() throws Exception {
        write(
                "etc/ssh/sshd_config.d/20-own.conf",
                "Match Address 192.0.2.0/24\nX11Forwarding no\nPasswordAuthentication no\n");
        environment.remove("SSH_CONNECTION");
        assertRefused("line 1");

        environment.put("SSH_CONNECTION", "198.51.100.7 50000 192.0.2.9 22");
        assertThat(close()).as(err).isZero();
    }

    @Test
    void settingsReadBeforeTheFolderAreRefused() throws Exception {
        // As a main file that sets it itself, before it reads the folder.
        write("etc/ssh/sshd_config.d/00-a.conf", "PasswordAuthentication yes\n");

        assertRefused("passwordauthentication yes");
    }

    @Test
    void aRootLoginThatWasNarrowerStays() throws Exception {
        write("etc/ssh/sshd_config.d/10-own.conf", "PermitRootLogin without-password\n");

        assertThat(close()).as(err).isZero();

        assertThat(read("etc/ssh/sshd_config.d/00-porelo.conf")).doesNotContain("PermitRootLogin");
    }

    @Test
    void thePortsAreThoseSshdReallyHas() throws Exception {
        write(
                "listening",
                """
                LISTEN 0 128 [::]:2222 [::]:* users:(("sshd",pid=1,fd=3),("systemd",pid=1,fd=60))
                LISTEN 0 128 [::]:2200 [::]:* users:(("systemd",pid=1,fd=61))
                LISTEN 0 128 192.0.2.9:2200 0.0.0.0:* users:(("sshd",pid=7,fd=3))
                LISTEN 0 128 127.0.0.1:2201 0.0.0.0:* users:(("sshd",pid=7,fd=4))
                LISTEN 0 128 0.0.0.0:8080 0.0.0.0:* users:(("other",pid=70,fd=4))
                LISTEN 0 128 0.0.0.0:631 0.0.0.0:* users:(("systemd",pid=1,fd=9))
                """);
        write("socket", "[::]:2200 (Stream) [::]:2222 (Stream)\n");
        write("proc/7/environ", "");
        environment.put("SSH_CONNECTION", "2001:db8::1 50000 2001:db8::9 2222");

        assertThat(close()).as(err).isZero();

        assertThat(openToSsh())
                .map(String::strip)
                .containsExactly(
                        "meta nfproto ipv4 tcp dport 22 accept",
                        "meta nfproto ipv6 tcp dport 2200 accept",
                        "meta nfproto ipv6 tcp dport 2222 accept");
    }

    @Test
    void anAddressOfItsOwnStaysOneAndLoopbackIsNone() throws Exception {
        write(
                "listening",
                """
                LISTEN 0 128 192.0.2.9:22 0.0.0.0:* users:(("sshd",pid=7,fd=3))
                LISTEN 0 128 127.0.0.1:2201 0.0.0.0:* users:(("sshd",pid=7,fd=4))
                """);
        write("defaults", DEFAULTS.replace("0.0.0.0:22", "192.0.2.9:22"));

        assertThat(close()).as(err).isZero();

        assertThat(openToSsh())
                .map(String::strip)
                .containsExactly("ip daddr 192.0.2.9 tcp dport 22 accept");
    }

    @Test
    void aConnectionThroughAPortSshdIsNotSeenOnIsRefused() throws Exception {
        environment.put("SSH_CONNECTION", "198.51.100.7 50000 192.0.2.9 2222");

        assertRefused("port 2222");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "etc/ssh/sshd_config.d/00-porelo.conf",
                "etc/porelo/firewall.nft",
                "etc/systemd/system/porelo-firewall.service",
                "etc/systemd/system/nftables.service.d/porelo-firewall.conf",
                "table"
            })
    void whatHasOurNameWithoutOurLineIsNotOurs(final String path) throws Exception {
        Files.createDirectories(dir.resolve(path).getParent());
        write(path, "# somebody else's\n");

        assertRefused("is not this script's");
    }

    @Test
    void aKeySshdCannotReadAsTheAccountIsNone() throws Exception {
        environment.put("SUDO_UID", "1000");
        write("unreadable", "");

        assertRefused("cannot be read as 'anna'");

        Files.delete(dir.resolve("unreadable"));
        assertThat(close()).as(err).isZero();
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "-D $SSHD_OPTS|-D -o PasswordAuthentication=yes",
                "Environment=|Environment=SSHD_OPTS=-oPasswordAuthentication=yes",
                "Environment=|Environment=A=b \"SSHD_OPTS=-o PasswordAuthentication=yes\"",
                "/etc/default/ssh|/etc/other"
            })
    void anSshdNotYetStartedIsOnlyTakenAsTheSystemStartsIt(final String shipped, final String own)
            throws Exception {
        write("listening", "LISTEN 0 128 [::]:22 [::]:* users:((\"systemd\",pid=1,fd=60))\n");
        write("socket", "[::]:22 (Stream)\n");
        write("start", STARTED.replace(shipped, own).replace("@", dir.toString()));

        assertRefused("how sshd runs here");

        write("start", STARTED.replace("@", dir.toString()));
        assertThat(close()).as(err).isZero();
    }

    @Test
    void whereASecondClosingFailsTheFirstOneStays() throws Exception {
        assertThat(close()).as(err).isZero();
        final String file = "etc/ssh/sshd_config.d/00-porelo.conf";
        final String earlier = read(file) + "# one line more\n";
        write(file, earlier);
        write("reload-fails", "");

        assertThat(close()).isEqualTo(5);

        assertThat(read(file)).isEqualTo(earlier);
    }

    /** The record's line is what lets a run mend the firewall or take it away. */
    @Test
    void theRecordKeepsTheFirewallWhileAnythingOfItIsLeft() throws Exception {
        assertThat(close()).as(err).isZero();
        write("etc/passwd", "root:x:0:0::/root:/bin/sh\n");
        Files.delete(dir.resolve("etc/porelo/firewall.nft"));
        final String clean = "installed_names() { :; }; drop_lines_without_their_thing";

        assertThat(run(clean)).as(err).isZero();
        assertThat(read("record/added.jsonl")).contains("\"firewall\"");

        assertThat(run(clean + "; undo_closing firewall; " + clean)).as(err).isZero();
        assertThat(read("record/added.jsonl")).doesNotContain("\"firewall\"");
    }

    @Test
    void whereSshdDoesNotComeBackSshIsAsItWasAndTheFirewallUntouched() throws Exception {
        write("reload-fails", "");

        assertThat(close()).isEqualTo(5);

        assertThat(err).contains("SSH is as it was before");
        assertThat(dir.resolve("etc/ssh/sshd_config.d/00-porelo.conf")).doesNotExist();
        assertThat(read("called")).endsWith("systemctl restart ssh.service\n");
        assertThat(dir.resolve("table")).doesNotExist();
    }

    @ParameterizedTest
    @ValueSource(strings = {"table", "enabled", "etc/systemd/system/porelo-firewall.service"})
    void aSecondRunMendsWhatIsMissing(final String path) throws Exception {
        assertThat(close()).as(err).isZero();
        final byte[] was = Files.readAllBytes(dir.resolve(path));
        Files.delete(dir.resolve(path));

        assertThat(close()).as(err).isZero();

        assertThat(dir.resolve(path)).hasBinaryContent(was);
        assertThat(read("record/added.jsonl").lines()).hasSize(2);
    }

    @Test
    void settingsSshdHasNotReadYetAreReadByTheNextRun() throws Exception {
        assertThat(close()).as(err).isZero();
        // As a run that broke off between the file and the reload leaves it.
        write("run/porelo-setup.sshd-unread", "");
        Files.delete(dir.resolve("read-by-sshd"));

        assertThat(close()).as(err).isZero();

        assertThat(read("read-by-sshd")).contains("PasswordAuthentication no");
        assertThat(dir.resolve("run/porelo-setup.sshd-unread")).doesNotExist();
    }

    @Test
    void undoneOnlyWhatIsOursIsGone() throws Exception {
        write("etc/ssh/sshd_config.d/10-own.conf", "PasswordAuthentication yes\n");
        final List<String> before = everyFile("etc");
        assertThat(close()).as(err).isZero();

        assertThat(run("undo_closing firewall; undo_closing ssh")).as(err).isZero();

        assertThat(everyFile("etc")).isEqualTo(before);
        assertThat(dir.resolve("table")).doesNotExist();
        assertThat(dir.resolve("enabled")).doesNotExist();
        assertThat(read("read-by-sshd")).isEqualTo("PasswordAuthentication yes\n");
    }

    @Test
    void anUndoingThatBreaksOffCanBeRunAgain() throws Exception {
        assertThat(close()).as(err).isZero();
        write("reload-fails", "");

        assertThat(run("undo_closing ssh")).isEqualTo(5);

        // The record's line stands for this file; without it the next run would not undo.
        assertThat(dir.resolve("etc/ssh/sshd_config.d/00-porelo.conf")).exists();
    }

    @Test
    void sshIsOnlyOpenedWhileWhoStaysHasAKey() throws Exception {
        final String asked = "TAKEN=; every_staying_account_has_a_key || exit 9";
        assertThat(run(asked)).as(err).isZero();

        final String others = asked.replace("TAKEN=;", "TAKEN='service bert';");
        assertThat(run(others.replace(" bert", ""))).as(err).isZero();
        assertThat(run(others.replace("exit 9", "{ echo \"$KEEPS_CLOSED\" >&2; exit 9; }")))
                .isEqualTo(9);
        assertThat(err).contains("no key can log in as 'bert': ").doesNotContain("service");

        write("home/root/.ssh/authorized_keys", "");
        assertThat(run(asked)).isEqualTo(9);
    }

    @Test
    void sshdMayWriteItsSettingsInAnyCaseAndLeaveOutTheUnset() throws Exception {
        final Path sshd = dir.resolve("sshd");
        Files.move(sshd, dir.resolve("sshd-lower"));
        programAt(
                "sshd",
                "case \" $* \" in *' -ddd '* | *' -t '*) exec '"
                        + dir
                        + "/sshd-lower' \"$@\" ;; esac\n'"
                        + dir
                        + "/sshd-lower' \"$@\" | awk '$NF != \"none\" { $1 = toupper($1); print }'");

        assertThat(close()).as(err).isZero();

        assertThat(read("table")).contains("meta nfproto ipv4 tcp dport 22 accept");
    }

    /** Libvirt's own rules let these in too, which counts for nothing where this table drops. */
    @Test
    void virtualMachinesGetAnAddressAndNamesOfTheServerAndNothingMore() throws Exception {
        assertThat(close()).as(err).isZero();

        assertThat(read("table").lines().map(String::strip).filter(line -> line.contains("virbr")))
                .containsExactly(
                        "iifname \"virbr*\" udp dport { 53, 67 } accept",
                        "iifname \"virbr*\" tcp dport 53 accept");
    }

    @ParameterizedTest
    @CsvSource({"wg0, 65534, false", "tap0, 1, true", "ppp0, 512, false"})
    void whoCameThroughATunnelOfTheServerIsNotLockedOut(
            final String name, final int kind, final boolean made) throws Exception {
        network(name, kind);
        if (made) {
            write("net/" + name + "/tun_flags", "0x1002");
        }
        write("way", name);

        assertRefused("through '" + name + "', a tunnel that ends on this server");
    }

    @Test
    void aWayInThatCannotBeToldIsRefused() throws Exception {
        write("way", "gone0");

        assertRefused("through which network you came in");
    }

    @Test
    void shownNothingIsChanged() throws Exception {
        final List<String> before = everything();

        assertThat(run("SHOW=yes; refuse_unfit_server; close_server")).as(err).isZero();

        assertThat(everything()).isEqualTo(before);
        assertThat(read("out")).contains("PasswordAuthentication no", "policy drop;");
    }

    private int close() throws IOException, InterruptedException {
        return run("refuse_unfit_server; close_server");
    }

    private void assertRefused(final String why) throws IOException, InterruptedException {
        final List<String> before = everything();

        assertThat(close()).isEqualTo(5);

        assertThat(err).contains(why);
        assertThat(everything()).isEqualTo(before);
    }

    /**
     * Runs the script's functions, all but its last line, with every path of the machine in the
     * folder.
     */
    private int run(final String calls) throws IOException, InterruptedException {
        final String shipped =
                Files.readString(ROOT.resolve("dist/dist-setup/target/porelo-setup.sh"));
        assertThat(shipped).endsWith("\nmain \"$@\"\n");
        final String here =
                shipped.substring(0, shipped.length() - "main \"$@\"\n".length())
                        .replace("/etc/", dir + "/etc/")
                        .replace("/run/", dir + "/run/")
                        .replace("/var/lib/porelo", dir + "/record")
                        .replace("SSHD=/usr/sbin/sshd", "SSHD=" + dir + "/sshd")
                        .replace("PROCESSES=/proc", "PROCESSES=" + dir + "/proc")
                        .replace("NETWORKS=/sys/class/net", "NETWORKS=" + dir + "/net");
        write(
                "closing.sh",
                here
                        + "exec 3>&1\nCLOSE_SERVER=yes\nFAMILY=apt\nLISTS="
                        + dir
                        + "/run\nensure() { :; }\n"
                        + calls
                        + "\n");
        final ProcessBuilder builder =
                new ProcessBuilder(bin("sh").toString(), dir.resolve("closing.sh").toString())
                        .directory(dir.toFile())
                        .redirectOutput(dir.resolve("out").toFile())
                        .redirectError(dir.resolve("err").toFile());
        builder.environment().clear();
        builder.environment().put("PATH", dir.resolve("bin").toString());
        builder.environment().put("HOME", dir.resolve("home/root").toString());
        builder.environment().putAll(environment);
        final Process process = builder.start();
        assertThat(process.waitFor(60, TimeUnit.SECONDS)).as("the script ended").isTrue();
        err = read("err");
        assertThat(err).doesNotContain("outside: ", "not found");
        return process.exitValue();
    }

    /** All of the machine but what the test itself writes for a run. */
    private List<String> everything() throws IOException {
        final List<String> found = new ArrayList<>(everyFile("etc"));
        for (final String part : List.of("record", "run", "home")) {
            found.addAll(everyFile(part));
        }
        for (final String file : List.of("called", "table", "enabled", "read-by-sshd")) {
            found.add(file + ": " + (Files.exists(dir.resolve(file)) ? read(file) : "none"));
        }
        return found;
    }

    private List<String> everyFile(final String part) throws IOException {
        final List<String> found = new ArrayList<>();
        try (Stream<Path> files = Files.walk(dir.resolve(part))) {
            for (final Path file : files.sorted().toList()) {
                found.add(
                        dir.relativize(file)
                                + (Files.isRegularFile(file)
                                        ? ": " + Files.readString(file)
                                        : "/"));
            }
        }
        return found;
    }

    /** The rules for ports that hold for every network. */
    private Stream<String> openToSsh() throws IOException {
        return read("table")
                .lines()
                .filter(line -> line.contains("tcp dport") && !line.contains("iifname"));
    }

    private void network(final String name, final int kind) throws IOException {
        Files.createDirectories(dir.resolve("net").resolve(name));
        write("net/" + name + "/type", kind + "\n");
    }

    private Object uid() throws IOException {
        return Files.getAttribute(dir, "unix:uid");
    }

    private static Path found(final String program) {
        return Stream.of("/usr/bin", "/bin")
                .map(folder -> Path.of(folder, program))
                .filter(Files::isExecutable)
                .findFirst()
                .orElseThrow();
    }

    private Path bin(final String program) {
        return dir.resolve("bin").resolve(program);
    }

    private String read(final String path) throws IOException {
        return Files.readString(dir.resolve(path));
    }

    private void write(final String path, final String text) throws IOException {
        Files.writeString(dir.resolve(path), text);
    }

    private void program(final String name, final String body) throws IOException {
        Files.deleteIfExists(bin(name));
        programAt("bin/" + name, body);
    }

    private void programAt(final String path, final String body) throws IOException {
        write(path, "#!/bin/sh\n" + body + "\n");
        mode(path, "rwx------");
    }

    private void mode(final String path, final String mode) throws IOException {
        Files.setPosixFilePermissions(dir.resolve(path), PosixFilePermissions.fromString(mode));
    }
}
