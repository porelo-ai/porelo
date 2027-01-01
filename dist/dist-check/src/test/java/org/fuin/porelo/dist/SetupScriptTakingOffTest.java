package org.fuin.porelo.dist;

import static org.assertj.core.api.Assertions.assertThat;
import static org.fuin.porelo.dist.StoodInMachine.HEAD;
import static org.fuin.porelo.dist.StoodInMachine.packageLine;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Takes Porelo off a machine stood in for by a folder. Harm guarded: this deletes accounts, homes
 * and packages as root, so whatever the answer did not name, or nobody could say, has to stay.
 */
class SetupScriptTakingOffTest {

    @TempDir private Path folder;

    private StoodInMachine machine;

    @BeforeEach
    void aFreshMachine() throws IOException {
        machine = new StoodInMachine(folder);
    }

    @Test
    void afterwardsTheMachineIsAsBefore() throws Exception {
        final Map<String, String> before = state();
        machine.run("--user", "anna");
        assertThat(state()).as("the setup changed something").isNotEqualTo(before);

        assertThat(machine.run("--take-off")).as(machine.err()).isZero();

        assertThat(state()).isEqualTo(before);
        assertThat(machine.resolve("home/anna")).doesNotExist();
        assertThat(machine.recordFile()).as("nothing is left to name").doesNotExist();
        assertThat(machine.resolve("record/added.lock")).as("another run may hold it").exists();
    }

    @Test
    void theAnswerNamesEverythingAndChangesNothing() throws Exception {
        machine.run("--user", "anna");
        final Map<String, String> before = state();

        assertThat(machine.run("--take-off", "--show")).as(machine.err()).isZero();

        assertThat(state()).isEqualTo(before);
        assertThat(machine.out().lines()).as("one line alone").hasSize(1);
        assertThat(machine.out())
                .startsWith("{\"v\":1,\"blocks\":[],\"lost\":[")
                .contains(
                        "\"lost\":[{\"kind\":\"vault\",\"account\":\"anna\"},"
                                + "{\"kind\":\"account\",\"name\":\"anna\"}]",
                        "\"goes\":[{\"kind\":\"linger\",\"account\":\"anna\"},"
                                + "{\"kind\":\"subids\",\"account\":\"anna\"},",
                        "{\"kind\":\"package\",\"name\":\"libpodman\"}",
                        "{\"kind\":\"package\",\"name\":\"porelo\"}",
                        "{\"kind\":\"source\"}",
                        "{\"kind\":\"package\",\"name\":\"curl\",\"why\":\"before\"}")
                .endsWith("\"undo\":[]}\n");
        final String first = machine.out();
        machine.run("--take-off", "--show");
        assertThat(machine.out()).as("one state gives one line").isEqualTo(first);
    }

    @Test
    void anAccountThatStoodBeforeKeepsItsHome() throws Exception {
        lingeringZoe();
        machine.run("--user", "zoe");

        assertThat(machine.run("--take-off")).as(machine.err()).isZero();

        assertThat(machine.out())
                .contains(
                        "\"lost\":[{\"kind\":\"vault\",\"account\":\"zoe\"}]",
                        "{\"kind\":\"linger\",\"account\":\"zoe\",\"why\":\"before\"}");
        assertThat(machine.resolve("home/zoe/own.txt")).hasContent("mine");
        assertThat(machine.resolve("home/zoe/.local/share/porelo")).doesNotExist();
        assertThat(machine.resolve("linger/zoe")).exists();
        assertThat(machine.resolve("etc/subuid")).as("the range was Porelo's").isEmptyFile();
        assertThat(machine.called()).doesNotContain("userdel");
    }

    @Test
    void anotherAccountThatUsesPoreloBlocksAllButTheOneAskedFor() throws Exception {
        machine.run("--user", "anna");
        machine.run("--user", "bert");
        final Map<String, String> before = state();

        assertThat(machine.run("--take-off")).isEqualTo(7);
        assertThat(machine.out())
                .contains(
                        "\"blocks\":[{\"kind\":\"used\",\"account\":\"anna\"},"
                                + "{\"kind\":\"used\",\"account\":\"bert\"}]");
        assertThat(state()).isEqualTo(before);

        assertThat(machine.run("--take-off", "--only-account", "anna")).as(machine.err()).isZero();
        assertThat(machine.resolve("home/anna")).doesNotExist();
        assertThat(machine.resolve("home/bert/.local/share/porelo")).exists();
        assertThat(machine.resolve("linger/bert")).exists();
        assertThat(Files.readAllLines(machine.resolve("packages"))).contains("porelo", "podman");
        assertThat(machine.record())
                .noneMatch(line -> line.contains("anna"))
                .anyMatch(line -> line.contains("bert"))
                .contains(packageLine("podman"));

        assertThat(machine.run("--take-off")).as("the last one is no other").isZero();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "",
                "{ \"v\":1,\"blocks\":[],\"lost\":[],\"goes\":[],\"stays\":[],\"undo\":[]}\n",
                "{\"v\":1,\"blocks\":[],\"lost\":[],\"goes\":[],\"stays\":[]}\n",
                "{\"v\":1,\"blocks\":[],\"lost\":[],\"goes\":[],\"stays\":[],\"undo\":[]}\nmore\n",
                "{\"v\":1,\"blocks\":[],\"lost\":[],\"goes\":[],\"stays\":[],\"undo\":[]}",
                "{\"v\":1,\"blocks\":[],\"lost\":[{\"kind\":\"vault\",\"account\":\"bert\"}],\"goes\":[],\"stays\":[],\"undo\":[]}\n",
                "{\"v\":1,\"blocks\":[],\"lost\":[{\"kind\":\"vault\"}],\"goes\":[],\"stays\":[],\"undo\":[]}\n",
                "{\"v\":1,\"blocks\":[],\"lost\":[{\"kind\":\"vault\",\"account\":\"anna\",\"name\":\"$(x)\"}],\"goes\":[],\"stays\":[],\"undo\":[]}\n",
                "{\"v\":1,\"blocks\":[{\"kind\":\"unpushed\",\"account\":\"anna\",\"count\":00}],\"lost\":[],\"goes\":[],\"stays\":[],\"undo\":[]}\n",
                "{\"v\":1,\"blocks\":[],\"lost\":[{\"kind\":\"vault\",\"account\":\"anna\",\"account\":\"bert\"}],\"goes\":[],\"stays\":[],\"undo\":[]}\n"
            })
    void anAccountThatAnswersInAnotherFormBlocks(final String said) throws Exception {
        machine.run("--user", "anna");
        machine.write("said-anna", said);

        blocksWith("{\"kind\":\"unanswered\",\"part\":\"account:anna\"}");
    }

    @Test
    void anAccountThatFailsToAnswerBlocks() throws Exception {
        machine.run("--user", "anna");
        machine.write("fails-anna", "");

        blocksWith("{\"kind\":\"unanswered\",\"part\":\"account:anna\"}");
    }

    @Test
    void whatAnAccountSaysBlocks() throws Exception {
        machine.run("--user", "anna");
        final String task = "{\"kind\":\"task\",\"account\":\"anna\",\"name\":\"fix-7\"}";
        final String commits =
                "{\"kind\":\"commits\",\"account\":\"anna\",\"project\":\"shop\",\"task\":\"a\",\"count\":3}";
        machine.write("said-anna", answer("\"blocks\":[" + task + "," + commits + "]"));

        blocksWith(task + "," + commits);
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "etc/passwd|carl:x:1002:1002::@/home/anna/work:/bin/sh",
                "etc/passwd|carl:x:1002:1002::@/home/anna:/bin/sh",
                "etc/passwd|carl:x:1001:1001::@/home/carl:/bin/sh",
                "mounts|40 1 0:1 / @/home/anna/disk rw - ext4 /dev/x rw",
                "mounts|40 1 0:1 / @/home/anna rw - ext4 /dev/x rw"
            })
    void aHomeThatIsNotTheAccountsAloneBlocks(final String file, final String line)
            throws Exception {
        machine.run("--user", "anna");
        append(file, line.replace("@", folder.toString()) + "\n");

        blocksWith("{\"kind\":\"unanswered\",\"part\":\"account:anna\"}");
    }

    @Test
    void anAccountMadeAnewUnderTheNameIsNotPorelos() throws Exception {
        machine.run("--user", "anna");
        machine.write(
                "etc/passwd",
                "root:x:0:0::/root:/bin/sh\nanna:x:2000:2000::" + folder + "/home/anna:/bin/sh\n");

        assertThat(machine.run("--take-off")).as(machine.err()).isZero();

        assertThat(machine.out()).doesNotContain("\"kind\":\"account\"");
        assertThat(machine.resolve("home/anna")).exists();
        assertThat(machine.called()).doesNotContain("userdel");
    }

    @Test
    void aSessionOfTheAccountThatGoesBlocks() throws Exception {
        machine.run("--user", "anna");
        machine.write("cgroup", "0::/user.slice/user-1001.slice/session-3.scope\n");

        blocksWith("{\"kind\":\"session\",\"account\":\"anna\"}");
    }

    @Test
    void anotherAnswerThanTheOneShownStopsIt() throws Exception {
        machine.run("--user", "anna");
        machine.run("--take-off", "--show");
        final String digest = digest(machine.out().strip());
        machine.write(
                "said-anna", answer("\"lost\":[{\"kind\":\"projects\",\"account\":\"anna\"}]"));
        final Map<String, String> before = state();

        assertThat(machine.run("--take-off", "--shown", digest)).isEqualTo(8);
        assertThat(machine.out()).contains("{\"kind\":\"projects\",\"account\":\"anna\"}");
        assertThat(state()).isEqualTo(before);

        Files.delete(machine.resolve("said-anna"));
        assertThat(machine.run("--take-off", "--shown", digest)).as(machine.err()).isZero();
    }

    @Test
    void aPackageSomethingElseNeedsStays() throws Exception {
        machine.run("--user", "anna");
        append("packages", "keeps-podman\n");
        machine.write("protected", "acl\n");

        assertThat(machine.run("--take-off")).as(machine.err()).isZero();

        assertThat(machine.out())
                .contains("{\"kind\":\"package\",\"name\":\"podman\",\"why\":\"used\"}")
                .doesNotContain("{\"kind\":\"package\",\"name\":\"podman\"}");
        assertThat(Files.readAllLines(machine.resolve("packages")))
                .contains("podman", "keeps-podman", "acl")
                .doesNotContain("porelo", "crun");
        assertThat(machine.record()).containsExactly(packageLine("podman"), packageLine("acl"));
    }

    @Test
    void withoutARecordOnlyWhatIsCertainlyPorelosGoes() throws Exception {
        machine.run("--user", "anna");
        Files.delete(machine.recordFile());

        assertThat(machine.run("--take-off")).as(machine.err()).isZero();

        assertThat(machine.out())
                .contains(
                        "{\"kind\":\"package\",\"name\":\"porelo\"}",
                        "{\"kind\":\"package\",\"name\":\"podman\",\"why\":\"unrecorded\"}",
                        "{\"kind\":\"linger\",\"account\":\"anna\",\"why\":\"unrecorded\"}",
                        "{\"kind\":\"subids\",\"account\":\"anna\",\"why\":\"unrecorded\"}");
        assertThat(Files.readAllLines(machine.resolve("packages")))
                .contains("podman")
                .doesNotContain("porelo");
        assertThat(machine.resolve("home/anna")).exists();
    }

    @Test
    void aMachineWithPoreloHostAsksItAndTakesItOffFirst() throws Exception {
        machine.run("--user", "anna");
        Files.createDirectory(machine.resolve("host"));
        blocksWith("{\"kind\":\"unanswered\",\"part\":\"porelo-host\"}");

        host(answer("\"goes\":[{\"kind\":\"feature\",\"name\":\"chat\"}]"), 0);
        assertThat(machine.run("--take-off")).as(machine.err()).isZero();

        assertThat(machine.out()).contains("{\"kind\":\"feature\",\"name\":\"chat\"}");
        assertThat(machine.called().lines().filter(l -> l.matches("(host|userdel|anna: ).*")))
                .containsExactly(
                        "anna: porelo setup --uninstall --json",
                        "host take-off --show",
                        "anna: porelo setup --uninstall --json",
                        "host take-off",
                        "anna: porelo setup --uninstall",
                        "userdel --remove anna");
    }

    /** Harm: whoever has used Porelo and has the chat on can never take Porelo off. */
    @Test
    void aServicesAccountIsNoOtherUserButAnotherPersonIs() throws Exception {
        machine.run("--user", "anna");
        lingeringZoe();
        Files.createDirectory(machine.resolve("host"));
        host(answer("\"goes\":[{\"kind\":\"feature\",\"name\":\"chat\"}]"), 0);
        final String used = "{\"kind\":\"used\",\"account\":\"";
        machine.run("--take-off", "--show");
        assertThat(machine.out()).contains(used + "anna", used + "zoe");

        machine.write("host-accounts/zoe", "1000\n");
        machine.run("--take-off", "--show");
        assertThat(machine.out()).contains("\"blocks\":[]");

        machine.run("--user", "bert");
        machine.run("--take-off", "--show");
        assertThat(machine.out())
                .contains(used + "anna", used + "bert")
                .doesNotContain(used + "zoe");
    }

    @Test
    void whatAnAccountWasGivenGoesWithTheAccountPoreloHostTakesOff() throws Exception {
        machine.run("--user", "anna");
        lingeringZoe();
        Files.createDirectory(machine.resolve("host"));
        host(answer("\"goes\":[{\"kind\":\"feature\",\"name\":\"chat\"}]"), 0);
        final String linger = "{\"kind\":\"linger\",\"account\":\"zoe\"";
        machine.run("--take-off", "--show");
        assertThat(machine.out()).contains(linger);

        machine.write("host-accounts/zoe", "1002\n");
        machine.run("--take-off", "--show");
        assertThat(machine.out()).as("another account had the name").contains(linger);

        machine.write("host-accounts/zoe", "1000\n");
        machine.run("--take-off", "--show");
        assertThat(machine.out()).doesNotContain(linger);

        host(
                answer(
                        "\"stays\":[{\"kind\":\"account\",\"name\":\"zoe\",\"why\":\"unrecorded\"}]"),
                0);
        machine.run("--take-off", "--show");
        assertThat(machine.out()).as("porelo-host says it stays").contains(linger);
    }

    @ParameterizedTest
    @CsvSource({"75,75", "7,7", "1,5"})
    void howPoreloHostEndedIsPassedOn(final int ended, final int expected) throws Exception {
        machine.run("--user", "anna");
        Files.createDirectory(machine.resolve("host"));
        host(answer("\"goes\":[]"), ended);
        final Map<String, String> before = state();

        assertThat(machine.run("--take-off")).isEqualTo(expected);

        assertThat(state()).isEqualTo(before);
        assertThat(machine.called()).doesNotContain("porelo setup --uninstall\n");
    }

    @Test
    void forOneAccountPoreloHostIsOnlyAskedWhatHoldsThatOneBack() throws Exception {
        machine.run("--user", "anna");
        machine.run("--user", "bert");
        Files.createDirectory(machine.resolve("host"));
        host(answer("\"blocks\":[{\"kind\":\"membership\",\"account\":\"bert\"}]"), 0);

        assertThat(machine.run("--take-off", "--only-account", "bert")).isEqualTo(7);
        assertThat(machine.run("--take-off", "--only-account", "anna")).as(machine.err()).isZero();

        assertThat(machine.called()).doesNotContain("host take-off\n");
    }

    @ParameterizedTest
    @CsvSource({"7,7", "1,5"})
    void anAccountsHalfThatRefusesOrBreaksOffCanBeRunAgain(final int ended, final int expected)
            throws Exception {
        machine.run("--user", "anna");
        machine.write("ends-anna", String.valueOf(ended));

        assertThat(machine.run("--take-off")).isEqualTo(expected);
        assertThat(machine.called()).doesNotContain("userdel", "purge");

        Files.delete(machine.resolve("ends-anna"));
        assertThat(machine.run("--take-off")).as(machine.err()).isZero();
    }

    /** Harm: a vault with tokens stays behind though its person was told that it is gone. */
    @ParameterizedTest
    @ValueSource(
            strings = {
                ".local/share/porelo/vault.bin",
                ".local/state/porelo/node",
                ".config/porelo/config.yml",
                ".config/systemd/user/default.target.wants/porelod.service"
            })
    void anAccountThatSaysItIsDoneAndLeftSomethingStopsIt(final String left) throws Exception {
        lingeringZoe();
        machine.run("--user", "zoe");
        final String real = Files.readString(machine.resolve("porelo"));
        machine.programAt("porelo", "case \"$*\" in *--json) ;; *) exit 0 ;; esac\n" + real);
        machine.write("home/zoe/" + left, "x");

        assertThat(machine.run("--take-off")).isEqualTo(5);

        assertThat(machine.err()).contains("still there: ", "only partly taken off");
        assertThat(machine.called()).doesNotContain("purge");
        assertThat(machine.resolve("linger/zoe")).exists();
    }

    @Test
    void aRunThatBrokeOffAtThePackagesIsRunAgain() throws Exception {
        final Map<String, String> before = state();
        machine.run("--user", "anna");
        machine.write("purge-fails", "");
        machine.write("usr/share/porelo/setup/porelo-setup.sh", "the script");

        assertThat(machine.run("--take-off")).isEqualTo(5);
        assertThat(machine.err()).contains("only partly taken off", packageLine("podman"));
        assertThat(machine.resolve("usr/share/porelo/setup/porelo-setup.sh"))
                .as("whoever tries again finds the script, though its package went")
                .hasContent("the script");
        assertThat(machine.resolve("porelo.list")).as("the source goes before").doesNotExist();

        Files.delete(machine.resolve("purge-fails"));
        assertThat(machine.run("--take-off")).as(machine.err()).isZero();
        assertThat(state()).isEqualTo(before);
    }

    @Test
    void whatCannotBeUndoneStopsBeforeAnyChange() throws Exception {
        machine.run("--user", "anna");
        final Map<String, String> before = state();

        assertThat(machine.run("--take-off", "--undo", "ssh")).isEqualTo(5);

        assertThat(machine.err()).contains("'ssh' cannot be undone now");
        assertThat(state()).isEqualTo(before);
    }

    @Test
    void theClosingIsNotUndoneWhileOneAccountIsTakenOff() throws Exception {
        machine.run("--user", "anna");
        final Map<String, String> before = state();

        assertThat(machine.run("--take-off", "--only-account", "anna", "--undo", "firewall"))
                .isEqualTo(2);

        assertThat(machine.err()).contains("--undo concerns the whole machine");
        assertThat(state()).isEqualTo(before);
    }

    @Test
    void aRecordThatCannotBeTrustedTakesNothingOff() throws Exception {
        machine.run("--user", "anna");
        append("record/added.jsonl", HEAD + "\"package\", \"name\":\"bash\"}\n");
        final Map<String, String> before = state();

        assertThat(machine.run("--take-off", "--show")).isEqualTo(5);
        assertThat(machine.run("--take-off")).isEqualTo(5);

        assertThat(state()).isEqualTo(before);
    }

    @Test
    void aHomeIsNotTakenForItsAccountsAloneWhileNobodyCanBeListed() throws Exception {
        machine.run("--user", "anna");
        machine.program(
                "getent",
                "[ $# -gt 1 ] || exit 2\nexec awk -F: -v n=\"$2\" '$1 == n || $3 == n { print; f = 1 } END { exit !f }' '"
                        + folder
                        + "/etc/passwd'\n");

        blocksWith("{\"kind\":\"unanswered\",\"part\":\"account:anna\"}");
    }

    @Test
    void whatPoreloHostWroteDownIsItsOwnToTakeOff() throws Exception {
        machine.run("--user", "anna");
        machine.run("--user", "bert");
        Files.createDirectory(machine.resolve("host"));
        host(answer("\"goes\":[]"), 0);
        final String record = Files.readString(machine.recordFile());
        machine.write(
                "record/added.jsonl",
                record.lines()
                        .map(
                                line ->
                                        line.contains("\"anna\"")
                                                ? line.replace("porelo-setup", "porelo-host")
                                                : line)
                        .collect(Collectors.joining("\n", "", "\n")));

        assertThat(machine.run("--take-off", "--only-account", "anna")).as(machine.err()).isZero();

        assertThat(machine.out())
                .contains(
                        "\"lost\":[{\"kind\":\"vault\",\"account\":\"anna\"}]",
                        "{\"kind\":\"account\",\"name\":\"anna\",\"why\":\"used\"}",
                        "{\"kind\":\"linger\",\"account\":\"anna\",\"why\":\"used\"}",
                        "{\"kind\":\"subids\",\"account\":\"anna\",\"why\":\"used\"}");
        assertThat(machine.resolve("home/anna")).exists();
        assertThat(machine.resolve("linger/anna")).exists();
        assertThat(machine.called()).doesNotContain("userdel");
    }

    /** Harm: files on a drive mounted in the home meanwhile are deleted with the home. */
    @Test
    void aMountThatAppearsMeanwhileKeepsTheHomeWholeAndIsNamed() throws Exception {
        machine.run("--user", "anna");
        final Path own = folder.resolve("home/anna/own");
        Files.writeString(own, "mine");
        final String disk = folder + "/home/anna/disk";
        machine.program(
                "systemctl",
                "case \"$*\" in \"stop user@\"*) echo '40 1 0:1 / %s rw - ext4 /dev/x rw' > '%s/mounts' ;; esac\n"
                        .formatted(disk, folder));

        assertThat(machine.run("--take-off")).isEqualTo(5);

        assertThat(machine.err()).contains("this is mounted there: " + disk);
        assertThat(machine.called()).doesNotContain("userdel");
        assertThat(own).as("nothing in it is deleted").exists();
    }

    /**
     * Harm: the second try says that Porelo was taken off, and the account's files still lie there.
     */
    @Test
    void aHomeThatCannotBeEmptiedKeepsItsAccountUntilItCan() throws Exception {
        machine.run("--user", "anna");
        // As the real one: the account goes first, and a home it cannot delete stays.
        machine.program(
                "userdel",
                "echo \"userdel $*\" >> '%1$s/called'\nsed -i '/^anna:/d' '%1$s/etc/passwd'\nrm -r '%1$s/home/anna' || exit 12\n"
                        .formatted(folder));
        final Path kept = Files.createDirectories(machine.resolve("home/anna/kept"));
        Files.writeString(kept.resolve("file"), "mine");
        kept.toFile().setWritable(false);

        assertThat(machine.run("--take-off")).isEqualTo(5);

        assertThat(machine.err()).contains("/home/anna cannot be removed; the account anna stays");
        assertThat(machine.called()).doesNotContain("userdel", "purge");
        assertThat(machine.run("--take-off", "--show")).as(machine.err()).isZero();
        assertThat(machine.out()).contains("{\"kind\":\"account\",\"name\":\"anna\"}");
        // The stood-in program takes it away again.
        Files.createDirectories(machine.resolve("home/anna/.local/share/porelo"));
        assertThat(machine.run("--take-off")).as("while it stands").isEqualTo(5);
        assertThat(machine.err()).contains("/home/anna cannot be removed");

        kept.toFile().setWritable(true);
        Files.createDirectories(machine.resolve("home/anna/.local/share/porelo"));
        assertThat(machine.run("--take-off")).as(machine.err()).isZero();
        assertThat(machine.called()).contains("userdel --remove anna");
        assertThat(machine.resolve("home/anna")).doesNotExist();
    }

    // Harm: podman's process in the caller's own session keeps an account from ever being taken
    // off.
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void whatRunsOutsideTheAccountsSliceIsEndedByItsNumber(final boolean ends) throws Exception {
        machine.run("--user", "anna");
        // Above every number a system gives, so that none of this machine's is ever meant.
        process(4194901, "1001\t1001\t1001\t1001");
        process(4194902, "1002\t1002\t1002\t1002");
        process(4194903, "0\t0\t0\t0");
        machine.program(
                "sleep",
                ends
                        ? "! grep -q 'kill -KILL 4194901' '%1$s/called' || rm -rf '%1$s/processes/4194901'\n"
                                .formatted(folder)
                        : "exit 0\n");
        machine.program("systemctl", "echo \"systemctl $*\" >> '" + folder + "/called'\n");

        assertThat(machine.run("--take-off")).as(machine.err()).isEqualTo(ends ? 0 : 5);

        assertThat(machine.called())
                .containsSubsequence(
                        "systemctl kill --signal=KILL user-1001.slice", "kill -KILL 4194901\n")
                .doesNotContain("4194902", "4194903");
        if (ends) {
            assertThat(machine.called()).contains("userdel --remove anna");
            assertThat(machine.resolve("home/anna")).doesNotExist();
        } else {
            assertThat(machine.err()).contains("processes of anna still run");
            assertThat(machine.called()).doesNotContain("userdel");
            assertThat(machine.resolve("home/anna")).exists();
        }
    }

    private void process(final int number, final String uids) throws IOException {
        Files.createDirectories(machine.resolve("processes/" + number));
        machine.write(
                "processes/" + number + "/status",
                "Name:\tx\nState:\tS (sleeping)\nPid:\t" + number + "\nUid:\t" + uids + "\n");
    }

    @Test
    void anAccountNobodyIsSignedInToIsLentWhatItNeedsToAnswerAndToStopItsDaemon() throws Exception {
        machine.run("--user", "anna");
        machine.program("systemctl", "echo \"systemctl $*\" >> '" + folder + "/called'\n");

        assertThat(machine.run("--take-off", "--show")).as(machine.err()).isZero();
        assertThat(aboutAnna())
                .as("a question starts nothing of the account")
                .containsExactly(
                        "systemctl start user-runtime-dir@1001.service",
                        "anna: porelo setup --uninstall --json",
                        "systemctl stop user-runtime-dir@1001.service");

        machine.write("called", "");
        assertThat(machine.run("--take-off")).as(machine.err()).isZero();
        assertThat(aboutAnna())
                .containsSubsequence(
                        "systemctl start user@1001.service",
                        "anna: porelo setup --uninstall",
                        "systemctl stop user@1001.service");
    }

    @Test
    void anAccountSomebodyIsSignedInToKeepsWhatRuns() throws Exception {
        machine.run("--user", "anna");
        machine.write("run-user/1001/bus", "");
        machine.program("systemctl", "echo \"systemctl $*\" >> '" + folder + "/called'\n");

        assertThat(machine.run("--take-off", "--show")).as(machine.err()).isZero();

        assertThat(aboutAnna()).containsExactly("anna: porelo setup --uninstall --json");
    }

    /**
     * Harm: a person is told that Porelo is half gone, and looks for damage where nothing happened.
     */
    @ParameterizedTest
    @CsvSource({"1,true", "'',false", "99999999,false"})
    void anAccountThatCannotBeStartedWasNotChanged(final String ends, final boolean expired)
            throws Exception {
        machine.run("--user", "anna");
        machine.write("etc/shadow", "anna:!:20000:0:99999:7::" + ends + ":\n");
        nothingOfAnAccountStarts();
        final Map<String, String> before = state();

        assertThat(machine.run("--take-off")).as(machine.err()).isEqualTo(5);

        assertThat(machine.err())
                .contains("marker: refused", "Nothing was changed.")
                .doesNotContain("partly taken off");
        assertThat(machine.err().contains("whose login has expired"))
                .as("the expiry is named, in:%n%s", machine.err())
                .isEqualTo(expired);
        assertThat(state()).isEqualTo(before);
        assertThat(machine.called()).doesNotContain("porelo setup --uninstall\n");
    }

    /** Harm: what porelo-host set up is gone, and the run says that nothing was changed. */
    @Test
    void anAccountThatCannotBeStartedAfterPoreloHostsPartLeavesItPartlyTakenOff() throws Exception {
        machine.run("--user", "anna");
        machine.write("etc/shadow", "anna:!:20000:0:99999:7::1:\n");
        Files.createDirectory(machine.resolve("host"));
        host(answer("\"goes\":[{\"kind\":\"feature\",\"name\":\"chat\"}]"), 0);
        nothingOfAnAccountStarts();

        assertThat(machine.run("--take-off")).as(machine.err()).isEqualTo(5);

        assertThat(machine.err())
                .contains("whose login has expired", "only partly taken off")
                .doesNotContain("Nothing was changed");
    }

    /** As systemd does for an account whose login has expired; a question needs no login. */
    private void nothingOfAnAccountStarts() throws IOException {
        machine.program(
                "systemctl",
                "case \"$*\" in 'start user@'*) echo 'marker: refused' >&2; exit 1 ;; esac\n");
    }

    @Test
    void anAccountWhoseDaemonJustStartedIsNamed() throws Exception {
        machine.write("linger/zoe", "");
        Files.createDirectories(machine.resolve("home/zoe/.local/state/porelo"));

        assertThat(machine.run("--take-off", "--show")).as(machine.err()).isZero();

        assertThat(machine.out()).contains("{\"kind\":\"vault\",\"account\":\"zoe\"}");
    }

    private List<String> aboutAnna() throws IOException {
        return machine.called()
                .lines()
                .filter(l -> l.startsWith("anna: ") || l.matches("systemctl (start|stop) user.*"))
                .toList();
    }

    @Test
    void aSourceFileThatIsNotPorelosStays() throws Exception {
        machine.write("porelo.list", "deb https://builds.example.org/apt stable main\n");
        machine.write("porelo.repo", "[porelo]\nbaseurl=https://builds.example.org/rpm\n");
        machine.run("--user", "anna");
        machine.write("porelo.list", "deb https://builds.example.org/apt stable main\n");

        assertThat(machine.run("--take-off")).as(machine.err()).isZero();

        assertThat(machine.out()).contains("{\"kind\":\"source\",\"why\":\"before\"}");
        assertThat(machine.resolve("porelo.list")).exists();
        assertThat(machine.resolve("porelo.repo")).as("another system's file").exists();
        assertThat(machine.resolve("porelo.gpg")).doesNotExist();
    }

    @Test
    void onlyThePackagesTheAnswerNamedGo() throws Exception {
        machine.run("--user", "anna");
        append("packages", "keeps-podman\n");
        // What needs podman goes with the account's half, after the answer was made.
        machine.write("said-anna", answer("\"goes\":[]"));
        machine.program(
                "loginctl",
                "sed -i /^keeps-podman/d '"
                        + folder
                        + "/packages'\n[ \"$1\" != disable-linger ] || rm '"
                        + folder
                        + "/linger/anna'\n");

        assertThat(machine.run("--take-off")).as(machine.err()).isZero();

        assertThat(machine.out())
                .contains("{\"kind\":\"package\",\"name\":\"podman\",\"why\":\"used\"}");
        assertThat(Files.readAllLines(machine.resolve("packages")))
                .contains("podman")
                .doesNotContain("keeps-podman", "crun");
        assertThat(machine.record()).containsExactly(packageLine("podman"));
    }

    @Test
    void aListOfPackagesThatCannotBeReadStopsAndKeepsTheRecord() throws Exception {
        machine.run("--user", "anna");
        final Map<String, String> before = state();
        machine.program("dpkg-query", "exit 2\n");

        assertThat(machine.run("--take-off")).isEqualTo(5);
        assertThat(machine.err()).contains("what is installed cannot be listed");
        assertThat(state()).isEqualTo(before);

        assertThat(machine.run("--user", "bert")).isEqualTo(5);
        assertThat(state()).isEqualTo(before);
    }

    @Test
    void aRunThatBrokeOffAfterAnAccountsHalfFinishesIt() throws Exception {
        lingeringZoe();
        Files.delete(machine.resolve("linger/zoe"));
        machine.run("--user", "zoe");
        final String real = Files.readString(machine.resolve("bin/loginctl"));
        machine.program("loginctl", "exit 1\n");
        assertThat(machine.run("--take-off")).isEqualTo(5);
        assertThat(machine.resolve("home/zoe/.local/share/porelo")).doesNotExist();
        machine.write("bin/loginctl", real);
        machine.write("said-zoe", answer("\"lost\":[]"));
        Files.createDirectories(machine.resolve("home/zoe/.config"));
        machine.programAt("porelo", "[ \"$3\" != --json ] || cat '" + folder + "/said-zoe'\n");

        assertThat(machine.run("--take-off")).as(machine.err()).isZero();

        assertThat(machine.resolve("linger/zoe")).doesNotExist();
        assertThat(machine.resolve("etc/subuid")).isEmptyFile();
        assertThat(machine.recordFile()).doesNotExist();
    }

    /** Harm: a lost connection takes the script away while half of the packages still stand. */
    @ParameterizedTest
    @CsvSource({"HUP,129", "INT,130", "PIPE,141", "TERM,143"})
    void aRunEndedFromOutsideAmongThePackagesLeavesTheScript(final String by, final int ended)
            throws Exception {
        final Map<String, String> before = state();
        machine.run("--user", "anna");
        machine.write("usr/share/porelo/setup/porelo-setup.sh", "the script");
        machine.write("purge-ends-by", by);
        machine.write("purge-fails", "");

        assertThat(machine.run("--take-off")).as(machine.err()).isEqualTo(ended);
        assertThat(machine.resolve("usr/share/porelo/setup/porelo-setup.sh"))
                .hasContent("the script");
        assertThat(machine.recordFile()).exists();

        Files.delete(machine.resolve("purge-ends-by"));
        Files.delete(machine.resolve("purge-fails"));
        assertThat(machine.run("--take-off")).as(machine.err()).isZero();
        assertThat(state()).isEqualTo(before);
        assertThat(machine.resolve("usr/share/porelo")).doesNotExist();
    }

    @Test
    void aRunThatGetsThroughTakesTheScriptItPutBackAway() throws Exception {
        machine.run("--user", "anna");
        machine.write("packages", "podman\n");
        machine.write("usr/share/porelo/setup/porelo-setup.sh", "the script");

        assertThat(machine.run("--take-off")).as(machine.err()).isZero();

        assertThat(machine.resolve("usr/share/porelo")).doesNotExist();
    }

    @Test
    void aPackageTwoPartsNameStandsOnceWithTheReasonOfTheOneThatKnows() throws Exception {
        machine.run("--user", "anna");
        final String before = "{\"kind\":\"package\",\"name\":\"curl\",\"why\":\"before\"}";
        machine.run("--take-off", "--show");
        assertThat(machine.out()).contains(before);
        Files.createDirectory(machine.resolve("host"));
        host(answer("\"stays\":[" + before.replace("before", "unrecorded") + "]"), 0);

        machine.run("--take-off", "--show");

        assertThat(machine.out()).containsOnlyOnce("\"name\":\"curl\"").contains(before);
    }

    @Test
    void podmansFolderOfAnAccountThatStoodBeforeStaysAndIsNamed() throws Exception {
        lingeringZoe();
        machine.run("--user", "zoe");
        machine.write("home/zoe/.local/share/containers/storage/db.sql", "x");

        assertThat(machine.run("--take-off")).as(machine.err()).isZero();

        assertThat(machine.out())
                .contains("{\"kind\":\"containers\",\"account\":\"zoe\",\"why\":\"unrecorded\"}");
        assertThat(machine.resolve("home/zoe/.local/share/containers/storage/db.sql")).exists();
    }

    @Test
    void whatElseAnAccountNamesIsPassedOn() throws Exception {
        machine.run("--user", "anna");
        final String hook = "{\"kind\":\"hook\",\"name\":\"nft\",\"account\":\"anna\"}";
        machine.write("said-anna", answer("\"goes\":[" + hook + "]"));

        assertThat(machine.run("--take-off", "--show")).as(machine.err()).isZero();

        assertThat(machine.out()).contains("\"goes\":[" + hook + ",");
    }

    @Test
    void aFirewallThatStaysKeepsItsProgram() throws Exception {
        machine.run("--user", "anna");
        machine.write("firewall.nft", "");
        append("packages", "nftables\n");
        append(
                "record/added.jsonl",
                packageLine("nftables")
                        + "\n"
                        + HEAD
                        + "\"firewall\",\"path\":\""
                        + folder
                        + "/firewall.nft\",\"unit\":\"porelo-firewall.service\"}\n");

        assertThat(machine.run("--take-off", "--show")).as(machine.err()).isZero();

        assertThat(machine.out())
                .contains(
                        "{\"kind\":\"package\",\"name\":\"nftables\",\"why\":\"used\"}",
                        "\"undo\":[\"firewall\"]")
                .doesNotContain("{\"kind\":\"package\",\"name\":\"nftables\"}");
    }

    @Test
    void aRefusedTakingOffLeavesEvenAStaleLine() throws Exception {
        machine.run("--user", "anna");
        append("record/added.jsonl", packageLine("gone-long-ago") + "\n");
        machine.write("fails-anna", "");

        blocksWith("{\"kind\":\"unanswered\",\"part\":\"account:anna\"}");
        assertThat(machine.record()).contains(packageLine("gone-long-ago"));
    }

    private void blocksWith(final String entries) throws Exception {
        final Map<String, String> before = state();

        assertThat(machine.run("--take-off")).as(machine.err()).isEqualTo(7);

        assertThat(machine.out()).contains("\"blocks\":[" + entries + "]");
        assertThat(state()).isEqualTo(before);
        assertThat(machine.called()).doesNotContain("porelo setup --uninstall\n", "userdel");
    }

    /** What a taking off could change, by its path. */
    private Map<String, String> state() throws IOException {
        final Map<String, String> found = new TreeMap<>();
        for (final String file :
                new String[] {"etc/passwd", "etc/subuid", "etc/subgid", "packages"}) {
            found.put(file, Files.readString(machine.resolve(file)));
        }
        if (Files.exists(machine.recordFile())) {
            found.put("record", Files.readString(machine.recordFile()));
        }
        for (final String files : new String[] {"linger", "home", "porelo.list", "porelo.gpg"}) {
            if (Files.exists(machine.resolve(files))) {
                try (Stream<Path> all = Files.walk(machine.resolve(files))) {
                    for (final Path path :
                            all.filter(path -> !path.equals(machine.resolve("home"))).toList()) {
                        found.put(
                                path.toString(),
                                Files.isRegularFile(path) ? Files.readString(path) : "");
                    }
                }
            }
        }
        return found;
    }

    private void lingeringZoe() throws IOException {
        Files.createDirectories(machine.resolve("home/zoe/.local/share/porelo"));
        machine.write("home/zoe/own.txt", "mine");
        machine.write("linger/zoe", "");
    }

    private void host(final String said, final int ended) throws IOException {
        machine.write("host-said", said);
        machine.programAt(
                "installation",
                "echo \"host $*\" >> '"
                        + folder
                        + "/called'\ncase \"$*\" in *--show*) cat '"
                        + folder
                        + "/host-said' ;; *) exit "
                        + ended
                        + " ;; esac\n");
    }

    /** An answer with this list and four empty ones. */
    private static String answer(final String list) {
        final StringBuilder answer = new StringBuilder("{\"v\":1");
        for (final String name : new String[] {"blocks", "lost", "goes", "stays", "undo"}) {
            answer.append(',')
                    .append(list.startsWith("\"" + name + "\"") ? list : "\"" + name + "\":[]");
        }
        return answer.append("}\n").toString();
    }

    private static String digest(final String text) throws Exception {
        return HexFormat.of()
                .formatHex(
                        MessageDigest.getInstance("SHA-256")
                                .digest(text.getBytes(StandardCharsets.UTF_8)));
    }

    private void append(final String path, final String text) throws IOException {
        Files.writeString(machine.resolve(path), text, StandardOpenOption.APPEND);
    }
}
