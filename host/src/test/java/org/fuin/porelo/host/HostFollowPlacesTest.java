package org.fuin.porelo.host;

import static org.assertj.core.api.Assertions.*;
import static org.fuin.porelo.host.HostJson.*;

import java.nio.file.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** A host for a number of people, and those it has no place for. */
class HostFollowPlacesTest {
    private static final String WAITING = "/etc/ssh/sshd_config.d/20-porelo-host-waiting.conf";
    private static final String BANNER = "/etc/porelo-host/waiting-banner";

    @TempDir Path directory;
    FollowFixture f;

    // The fixture's host holds alice, its host admin, and bob and charlie of project alpha.
    @BeforeEach
    void host() throws Exception {
        f = new FollowFixture(directory);
    }

    private void settings(String people) throws Exception {
        f.write("/etc/porelo-host/forge.conf", "host=build-host\naccount=\n" + people);
    }

    private void developer(String login, int key) {
        ((List<Object>) f.answer.get("persons")).add(FollowFixture.card(login, key));
        ((List<Object>) f.project().get("members"))
                .add(fields("login", login, "role", "developer", "locked", false));
    }

    private void hostAdmin(String login, int key) {
        ((List<Object>) f.answer.get("persons")).add(FollowFixture.card(login, key));
        ((List<Object>) f.answer.get("admins")).add(FollowFixture.admin(login, key));
    }

    private Map<String, Object> person(Map<String, ?> status, String login) {
        return array(status.get("persons")).stream()
                .map(HostJson::object)
                .filter(row -> login.equals(row.get("login")))
                .findFirst()
                .orElseThrow();
    }

    private String state(String login) {
        return string(person(new HostOrganization(f.host).status(), login).get("state"));
    }

    private static String waiting(String logins) {
        return "Match User " + logins + "\n    Banner /etc/porelo-host/waiting-banner\nMatch all\n";
    }

    private long ran(String... words) {
        return f.commands.stream()
                .filter(
                        argv ->
                                Path.of(argv.getFirst()).getFileName().toString().equals(words[0])
                                        && argv.subList(1, argv.size())
                                                .equals(List.of(words).subList(1, words.length)))
                .count();
    }

    // Harm: the bounds of the people on the host add up to more than the machine has.
    @Test
    void aFullHostMakesNoAccountForOnePersonMoreUntilTheNumberIsRaised() throws Exception {
        settings("people=3\n");
        developer("dave", 4);

        f.run();

        assertThat(f.accounts).as("the person the host has no place for").doesNotContainKey("dave");
        assertThat(f.commands)
                .as("nothing is run for a person without a place")
                .noneMatch(argv -> argv.contains("dave"));
        for (String made :
                List.of(
                        "/etc/ssh/authorized_keys/dave",
                        "/etc/porelo-host/people/dave.conf",
                        "/etc/tmpfiles.d/porelo-person-dave.conf",
                        "/run/porelo-host/people/dave")) {
            assertThat(f.path(made)).as("nothing is made of the person").doesNotExist();
        }
        assertThat(List.of(state("alice"), state("bob"), state("charlie")))
                .as("everybody with an account keeps it")
                .containsOnly("active");
        final String why =
                "this host is for 3 people and holds 3; raise the number in its inventory and run up";
        assertThat(person(new HostOrganization(f.host).status(), "dave"))
                .as("root's status says who waits and why")
                .containsEntry("state", "no-place")
                .containsEntry("why", why);
        assertThat(person(f.json(HostStatusView.PATH), "dave"))
                .as("a host admin reads the same without root")
                .containsEntry("state", "no-place")
                .containsEntry("why", why);
        assertThat(f.journal.toString().lines().filter(line -> line.contains(why)))
                .as("the pass says it once")
                .containsExactly("porelo-host: dave: " + why);

        settings("people=4\n");
        f.run();

        assertThat(f.accounts).as("the next follow with a place").containsKey("dave");
        assertThat(state("dave")).isEqualTo("active");
        assertThat(person(new HostOrganization(f.host).status(), "dave")).doesNotContainKey("why");
        assertThat(f.path(WAITING)).as("nobody waits any more").doesNotExist();
        assertThat(f.sshReads).isNull();
    }

    // Harm: one person too many once a lock ends, or somebody shut out by a full host.
    @Test
    void aLockedPersonKeepsTheirPlaceUntilTheyArePurged() throws Exception {
        settings("people=3\n");
        final var bob = ((List<Object>) f.project().get("members")).removeFirst();
        f.run();
        developer("dave", 4);
        f.run();
        assertThat(state("bob")).isEqualTo("locked");
        assertThat(state("dave")).as("the locked person counts").isEqualTo("no-place");

        ((List<Object>) f.project().get("members")).add(bob);
        f.run();
        assertThat(state("bob")).as("a lock ends on a full host too").isEqualTo("active");
        assertThat(state("dave")).isEqualTo("no-place");

        ((List<Object>) f.project().get("members")).remove(bob);
        f.run();
        f.now = f.now.plus(Duration.ofDays(7));
        f.run();
        assertThat(f.accounts).doesNotContainKey("bob");
        f.run();
        assertThat(state("dave")).as("the purged person's place is free").isEqualTo("active");
    }

    // Harm: a full host keeps out the one who can raise its number.
    @Test
    void aHostAdminTakesTheFreePlaceBeforeADeveloperWhoseLoginComesFirst() throws Exception {
        settings("people=4\n");
        developer("dave", 4);
        hostAdmin("zoe", 5);

        f.run();

        assertThat(state("zoe")).isEqualTo("active");
        assertThat(state("dave")).isEqualTo("no-place");
    }

    // Harm: two people who wait for one place both get it.
    @Test
    void oneFreePlaceGoesToOneOfTwoDevelopersTheFirstByLogin() throws Exception {
        settings("people=4\n");
        developer("erin", 5);
        developer("dave", 4);

        f.run();

        assertThat(state("dave")).isEqualTo("active");
        assertThat(state("erin")).isEqualTo("no-place");
    }

    // Harm: an update or a smaller machine takes people's work away.
    @Test
    void morePeopleThanTheNumberAllKeepTheirAccounts() throws Exception {
        f.run();
        final var before = Map.copyOf(f.accounts);
        settings("people=1\n");
        developer("dave", 4);
        f.commands.clear();

        f.run();

        assertThat(f.accounts).isEqualTo(before);
        assertThat(List.of(state("alice"), state("bob"), state("charlie"))).containsOnly("active");
        assertThat(f.commands)
                .as("nobody is locked, ended or removed")
                .noneMatch(
                        argv ->
                                argv.contains("--lock")
                                        || argv.contains("terminate-user")
                                        || argv.contains("--remove"));
        assertThat(state("dave")).isEqualTo("no-place");
    }

    // Harm: the bound falls away without anybody noticing.
    @ParameterizedTest
    @ValueSource(
            strings = {
                "",
                "people=\n",
                "people=0\n",
                "people=09\n",
                "people=-9\n",
                "people=+9\n",
                "people=9 \n",
                "people=9.0\n",
                "people=nine\n",
                "people=100000\n",
                "people=99999999999999999999999999\n",
                "people=9\npeople=9\n",
                "people=9\npeople=\n"
            })
    void withoutOneValidNumberNobodyNewIsAdmittedAndNobodyIsTouched(String lines) throws Exception {
        settings(lines);
        developer("dave", 4);

        f.run();

        assertThat(f.accounts).doesNotContainKey("dave");
        assertThat(person(new HostOrganization(f.host).status(), "dave").get("why"))
                .asString()
                .as("the reason names the line and who writes it")
                .contains("people=", "forge.conf", "up");
        assertThat(List.of(state("alice"), state("bob"), state("charlie"))).containsOnly("active");
    }

    // Harm: a host whose forge was removed with its settings, until its next up, takes anybody in
    // or shuts out those it holds.
    @Test
    void withoutTheSettingsFileAFollowSaysSoAndChangesNobody() throws Exception {
        settings("people=3\n");
        developer("dave", 4);
        f.run();
        final String key = f.read("/etc/ssh/authorized_keys/bob");
        final var accounts = Map.copyOf(f.accounts);
        final Path conf = f.path("/etc/porelo-host/forge.conf");
        Files.delete(conf);
        f.commands.clear();

        assertThatThrownBy(f::run)
                .isInstanceOf(HostRefusal.class)
                .hasMessageContaining(conf + " is missing");

        assertThat(f.commands).as("nothing is asked or changed").isEmpty();
        assertThat(f.accounts).as("nobody new, nobody gone").isEqualTo(accounts);
        assertThat(f.read("/etc/ssh/authorized_keys/bob"))
                .as("whoever has an account still logs in")
                .isEqualTo(key);
        assertThat(f.sshReads).as("who waits still reads why").isEqualTo(waiting("dave"));

        settings("people=3\n");
        f.run();
        assertThat(state("dave")).as("the number holds again").isEqualTo("no-place");
    }

    // Harm: sshd is changed for nothing, or shows the line to somebody it does not concern.
    @Test
    void sshdNamesExactlyThoseWhoWaitAndIsReloadedOnlyWhenTheyChange() throws Exception {
        settings("people=3\n");
        f.run();
        assertThat(ran("sshd", "-t")).as("sshd is left alone while nobody waits").isZero();
        assertThat(ran("systemctl", "reload", "ssh.service")).isZero();

        developer("erin", 5);
        developer("dave", 4);
        f.run();
        assertThat(f.read(WAITING)).isEqualTo(waiting("dave,erin"));
        assertThat(f.sshReads).as("what sshd has loaded").isEqualTo(waiting("dave,erin"));
        assertThat(f.read(BANNER))
                .isEqualTo(
                        "This Porelo host is full and has no account for you yet. Ask a host admin to raise the number of people it is for.\n");

        f.commands.clear();
        f.run();
        assertThat(ran("sshd", "-t")).as("the same people wait").isZero();
        assertThat(ran("systemctl", "reload", "ssh.service")).isZero();

        settings("people=4\n");
        f.run();
        assertThat(f.sshReads).isEqualTo(waiting("erin"));

        settings("people=5\n");
        f.commands.clear();
        f.run();
        assertThat(f.path(WAITING)).doesNotExist();
        assertThat(f.sshReads).as("sshd has forgotten the last of them").isNull();
        assertThat(ran("sshd", "-t")).as("checked after the removal too").isOne();
        assertThat(ran("systemctl", "reload", "ssh.service")).isOne();
    }

    // Harm: sshd loads settings it refuses, and nobody can log in any more.
    @Test
    void aFileSshdRefusesLeavesTheOldOneUnloadedAndEverybodyElseHandled() throws Exception {
        settings("people=3\n");
        developer("dave", 4);
        f.run();
        settings("people=4\n");
        developer("erin", 5);
        f.commands.clear();
        f.override =
                argv ->
                        argv.contains("-t")
                                ? new HostPrograms.Result(
                                        255, "", WAITING + " line 1: Bad configuration option\n")
                                : null;

        assertThatThrownBy(f::run)
                .isInstanceOf(HostRefusal.class)
                .hasMessageContaining("Bad configuration option");

        assertThat(f.read(WAITING)).as("the file sshd runs with").isEqualTo(waiting("dave"));
        assertThat(ran("systemctl", "reload", "ssh.service")).isZero();
        assertThat(state("dave")).as("a place is given all the same").isEqualTo("active");
        assertThat(person(f.json(HostStatusView.PATH), "erin"))
                .as("the follow went on to its end")
                .containsEntry("state", "no-place");

        f.override = argv -> null;
        f.run();
        assertThat(f.sshReads).isEqualTo(waiting("erin"));
    }

    // Harm: a file no sshd has checked stays behind and stops the next start of sshd.
    @Test
    void aFileLeftUncheckedByACrashIsCheckedFirstAndGoesWhenSshdRefusesIt() throws Exception {
        settings("people=3\n");
        developer("dave", 4);
        f.write(WAITING, waiting("dave"));
        f.override =
                argv ->
                        argv.contains("-t")
                                ? new HostPrograms.Result(255, "", "refused by the fixture\n")
                                : null;

        assertThatThrownBy(f::run).isInstanceOf(HostRefusal.class);

        assertThat(f.path(WAITING)).as("no checked file is known to go back to").doesNotExist();
        assertThat(ran("systemctl", "reload", "ssh.service")).isZero();

        f.override = argv -> null;
        f.write(WAITING, waiting("dave"));
        f.run();
        assertThat(f.sshReads).as("a right file on disk is loaded too").isEqualTo(waiting("dave"));
    }

    // Harm: the file on disk is taken for loaded, and sshd keeps the old line for good.
    @Test
    void aReloadThatFailsIsTriedAgainByTheNextFollow() throws Exception {
        settings("people=3\n");
        developer("dave", 4);
        f.override =
                argv ->
                        argv.contains("reload")
                                ? new HostPrograms.Result(1, "", "Job for ssh.service failed.\n")
                                : null;

        assertThatThrownBy(f::run)
                .isInstanceOf(HostRefusal.class)
                .hasMessageContaining("Job for ssh.service failed.");
        assertThat(f.sshReads).isNull();

        f.override = argv -> null;
        f.commands.clear();
        f.run();
        assertThat(f.sshReads).isEqualTo(waiting("dave"));
        assertThat(ran("sshd", "-t")).as("checked again before the reload").isOne();

        f.commands.clear();
        f.run();
        assertThat(ran("systemctl", "reload", "ssh.service")).as("loaded now").isZero();
    }

    // Harm: a follow starts an sshd its socket has not started, or fails on it at every pass.
    @Test
    void anSshdThatDoesNotRunNeedsNoReload() throws Exception {
        settings("people=3\n");
        developer("dave", 4);
        f.sshRunning = false;

        f.run();

        assertThat(f.read(WAITING)).isEqualTo(waiting("dave"));
        assertThat(ran("systemctl", "reload", "ssh.service")).isZero();
        f.commands.clear();
        f.run();
        assertThat(ran("sshd", "-t")).as("the next start reads the file").isZero();
    }
}
