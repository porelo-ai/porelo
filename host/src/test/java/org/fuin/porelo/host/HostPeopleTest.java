package org.fuin.porelo.host;

import static org.assertj.core.api.Assertions.*;
import static org.fuin.porelo.host.HostJson.*;

import java.io.*;
import java.math.BigInteger;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class HostPeopleTest {
    @TempDir Path directory;
    FollowFixture f;

    @BeforeEach
    void host() throws Exception {
        f = new FollowFixture(directory);
    }

    private HostReadFixture.Answer run(String... arguments) {
        return run(0, Map.of(), arguments);
    }

    private HostReadFixture.Answer run(
            long uid, Map<String, String> environment, String... arguments) {
        final var out = new StringWriter();
        final var err = new StringWriter();
        final int code =
                PoreloHost.run(
                        arguments,
                        environment,
                        () -> uid,
                        new PrintWriter(out, true),
                        new PrintWriter(err, true),
                        f.host,
                        ignored -> {
                            throw new AssertionError("Root maintenance has no sudo person");
                        },
                        new HostSweep(f.host),
                        f.runtime.until(f.clock, f.now.plusSeconds(300)),
                        InputStream.nullInputStream(),
                        f.clock);
        return new HostReadFixture.Answer(code, out.toString(), err.toString());
    }

    private HostReadFixture.Answer purge() {
        return run("person", "purge", "bob");
    }

    private void record(String login, String members, boolean locked, String day, boolean pending)
            throws Exception {
        f.write(
                "/etc/porelo-host/people/" + login + ".conf",
                members
                        + "locked="
                        + locked
                        + "\nssh="
                        + FollowFixture.key(2)
                        + "\nexpires=\n"
                        + (day == null ? "" : "locked_on=" + day + "\n")
                        + (pending ? "lock=pending\n" : ""));
    }

    private void due() throws Exception {
        record("bob", "", true, "2026-10-28", false);
        f.write(
                FollowFixture.ORG + "applied.json",
                write(
                        fields(
                                "commit",
                                "a".repeat(40),
                                "persons",
                                List.of(),
                                "projects",
                                List.of(),
                                "admins",
                                List.of(),
                                "revoked",
                                List.of())));
        f.write("/etc/ssh/authorized_keys/bob", FollowFixture.key(2) + "\n");
        for (String kind : List.of("subuid", "subgid")) {
            f.write("/etc/" + kind, "other:100000:65536\nbob:200000:65536\nbob:300000:65536\n");
            Files.setAttribute(f.path("/etc/" + kind), "unix:mode", 0600);
        }
    }

    private void refused(HostReadFixture.Answer answer, int code, String words) {
        assertThat(answer.code()).as(answer.err()).isEqualTo(code);
        assertThat(answer.err()).as("the refusal explains the failed boundary").contains(words);
        assertThat(answer.out()).as("a refusal claims no completed act").isEmpty();
        assertThat(f.accounts).as("the target account survives refusal").containsKey("bob");
        assertThat(f.path("/etc/porelo-host/people/bob.conf"))
                .as("retry state survives refusal")
                .exists();
    }

    /** A call with its program by name, as the host may name it by its path. */
    private static List<String> shortName(List<String> call) {
        final List<String> named = new ArrayList<>(call);
        named.set(0, Path.of(call.getFirst()).getFileName().toString());
        return named;
    }

    private void noTeardown() {
        assertThat(f.commands)
                .as("refusal must precede access removal or account execution")
                .allMatch(
                        argv -> Path.of(argv.getFirst()).getFileName().toString().equals("getent"));
    }

    // Harm: an upgrade must restore admitted people's return sockets and managers without admitting
    // anyone else.
    @Test
    void restoreRepairsOnlyAdmittedPeopleAndRestartsTheirManagers() throws Exception {
        record("bob", "member=alpha developer\n", true, null, false);
        record("charlie", "member=alpha developer\n", false, null, true);
        record("dora", "", false, null, false);
        for (String login : List.of("bob", "charlie", "dora")) {
            f.write("/run/porelo-host/people/" + login + "/kept", "the person's existing runtime");
            f.write("/etc/tmpfiles.d/porelo-person-" + login + ".conf", "the existing boot rule");
        }
        final var first = run("person", "restore-runtime");
        assertThat(first.code()).as(first.err()).isZero();
        assertThat(object(parse(first.out())))
                .as("only Alice's runtime is repaired")
                .containsEntry("changed", BigInteger.ONE);
        final Path alice = f.path("/run/porelo-host/people/alice");
        assertThat((int) Files.getAttribute(alice, "unix:mode") & 07777)
                .as("delivery is private")
                .isEqualTo(0700);
        assertThat(Files.readSymbolicLink(alice.resolve("porelod.sock")))
                .as("tunnels reach Alice's own daemon")
                .isEqualTo(
                        Path.of("/run/user/" + f.accounts.get("alice") + "/porelo/porelod.sock"));
        assertThat(f.commands.stream().filter(a -> a.contains("restart")).toList())
                .as("locked, pending and membership-free people have no manager restarted")
                .containsExactly(
                        List.of(
                                "systemctl",
                                "restart",
                                "user@" + f.accounts.get("alice") + ".service"));
        for (String login : List.of("bob", "charlie", "dora")) {
            assertThat(f.read("/run/porelo-host/people/" + login + "/kept"))
                    .as("unadmitted runtimes are not touched")
                    .isEqualTo("the person's existing runtime");
            assertThat(f.read("/etc/tmpfiles.d/porelo-person-" + login + ".conf"))
                    .as("unadmitted boot rules are not touched")
                    .isEqualTo("the existing boot rule");
        }
        assertThat(object(parse(run("person", "restore-runtime").out())))
                .as("file repair is idempotent")
                .containsEntry("changed", BigInteger.ZERO);
    }

    // Harm: root must preserve a person's existing daemon entry and restore a missing one without
    // following it.
    @ParameterizedTest
    @ValueSource(strings = {"missing", "file", "dangling"})
    void restorePreservesExistingPersonEntriesAndRepairsMissingLinks(String entry)
            throws Exception {
        assertThat(run("person", "restore-runtime").code())
                .as("initial runtime restoration")
                .isZero();
        final Path link = f.path("/run/porelo-host/people/alice/porelod.sock");
        Files.delete(link);
        if (entry.equals("file")) Files.writeString(link, "the person's own entry");
        if (entry.equals("dangling")) Files.createSymbolicLink(link, Path.of("nowhere"));
        final var answer = run("person", "restore-runtime");
        assertThat(answer.code()).as(answer.err()).isZero();
        assertThat(object(parse(answer.out())))
                .as("only a missing link changes files")
                .containsEntry(
                        "changed", entry.equals("missing") ? BigInteger.ONE : BigInteger.ZERO);
        if (entry.equals("file"))
            assertThat(Files.readString(link))
                    .as("root preserves user content")
                    .isEqualTo("the person's own entry");
        if (entry.equals("dangling"))
            assertThat(Files.readSymbolicLink(link))
                    .as("root preserves dangling entries")
                    .isEqualTo(Path.of("nowhere"));
    }

    // Harm: a safe but unusable boot-rule mode must not silently leave a person without runtime
    // restoration.
    @Test
    void restoreRepairsTheBootRuleMode() throws Exception {
        assertThat(run("person", "restore-runtime").code()).as("initial restoration").isZero();
        final Path rule = f.path("/etc/tmpfiles.d/porelo-person-alice.conf");
        Files.setAttribute(rule, "unix:mode", 0600);
        final var answer = run("person", "restore-runtime");
        assertThat(answer.code()).as(answer.err()).isZero();
        assertThat((int) Files.getAttribute(rule, "unix:mode") & 07777)
                .as("tmpfiles can read the rule")
                .isEqualTo(0644);
        assertThat(object(parse(answer.out())))
                .as("mode repair counts a changed person")
                .containsEntry("changed", BigInteger.ONE);
    }

    // Harm: root must refuse an unsafe boot rule before it creates a person-owned delivery
    // directory.
    @ParameterizedTest
    @ValueSource(strings = {"link", "directory", "writable"})
    void restoreRefusesUnsafeBootRulesBeforeCreatingRuntime(String damage) throws Exception {
        final Path rule = f.path("/etc/tmpfiles.d/porelo-person-alice.conf");
        f.write("/etc/tmpfiles.d/placeholder", "keep");
        if (damage.equals("link")) Files.createSymbolicLink(rule, f.path("/etc/subuid"));
        if (damage.equals("directory")) Files.createDirectory(rule);
        if (damage.equals("writable")) {
            Files.writeString(rule, "bad");
            Files.setAttribute(rule, "unix:mode", 0666);
        }
        final var answer = run("person", "restore-runtime");
        refused(answer, 73, "root's alone");
        assertThat(f.path("/run/porelo-host/people/alice"))
                .as("unsafe rule refuses before runtime writes")
                .doesNotExist();
        noTeardown();
    }

    // Harm: a missing or reassigned account must never receive a runtime or a manager restart.
    @ParameterizedTest
    @ValueSource(strings = {"missing", "root", "relative-home"})
    void restoreRefusesUnusableAccounts(String damage) {
        if (damage.equals("missing")) f.accounts.remove("alice");
        if (damage.equals("root")) f.accounts.put("alice", 0L);
        if (damage.equals("relative-home"))
            f.override =
                    argv ->
                            Path.of(argv.getFirst()).getFileName().toString().equals("getent")
                                            && argv.getLast().equals("alice")
                                    ? new HostPrograms.Result(
                                            0, "alice:x:1001:1001::relative:/bin/bash\n")
                                    : null;
        refused(run("person", "restore-runtime"), 69, "account");
        noTeardown();
    }

    // Harm: an untrusted delivery directory must never be accepted as the person's private return
    // channel.
    @Test
    void restoreRefusesAPublicDeliveryDirectory() throws Exception {
        assertThat(run("person", "restore-runtime").code()).as("initial restoration").isZero();
        Files.setAttribute(f.path("/run/porelo-host/people/alice"), "unix:mode", 0755);
        f.commands.clear();
        refused(run("person", "restore-runtime"), 73, "private directory");
        noTeardown();
    }

    // Harm: a manager restart failure must not be reported as successful recovery.
    @Test
    void restoreReportsAFailedManagerRestart() {
        f.override =
                argv ->
                        argv.contains("restart")
                                ? new HostPrograms.Result(1, "", "private child output")
                                : null;
        refused(run("person", "restore-runtime"), 69, "systemctl failed");
    }

    /** Exercises runtime creation with the kernel's actual inherited mask. */
    public static final class RuntimeChild {
        private RuntimeChild() {}

        /** Uses only the synthetic host below the supplied test directory. */
        public static void main(String[] arguments) throws Exception {
            final Path root = Path.of(arguments[0]);
            Files.createDirectory(root);
            Files.setAttribute(root, "unix:mode", 0700);
            final var fixture = new FollowFixture(root);
            final Path runtime = fixture.path("/run/porelo-host/people/alice");
            try {
                new HostPeople(fixture.context()).restoreRuntime();
                assertThat((int) Files.getAttribute(runtime, "unix:mode") & 07777)
                        .as("a restrictive caller mask cannot make the person's runtime unusable")
                        .isEqualTo(0700);
            } finally {
                if (Files.exists(runtime, LinkOption.NOFOLLOW_LINKS)) {
                    Files.setAttribute(runtime, "unix:mode", 0700);
                }
            }
        }
    }

    // Harm: a restrictive service umask must not leave an admitted person's return channel
    // unusable.
    @Test
    void restoreCreatesAUsableRuntimeUnderARestrictiveUmask() throws Exception {
        final var arguments =
                List.of(
                        "/bin/sh",
                        "-c",
                        "umask 0777; exec \"$@\" 2>&1",
                        "runtime-mask",
                        Path.of(System.getProperty("java.home"), "bin/java").toString(),
                        "-XX:-UsePerfData",
                        "-Djava.io.tmpdir=" + System.getProperty("java.io.tmpdir"),
                        "--enable-native-access=ALL-UNNAMED",
                        "-cp",
                        System.getProperty(
                                "surefire.test.class.path", System.getProperty("java.class.path")),
                        RuntimeChild.class.getName(),
                        directory.resolve("masked").toString());
        final var result =
                new HostPrograms(Duration.ofSeconds(30), 65536, Path::of)
                        .run(arguments, new byte[0], ProjectRuntime.SAFE_ENV);
        assertThat(result.exitCode())
                .as("runtime creation must work under the service's mask: " + result.output())
                .isZero();
    }

    // Harm: maintenance must require the real root uid before parsing or looking at host files.
    @ParameterizedTest
    @ValueSource(strings = {"purge", "restore-runtime"})
    void nonRootMaintenanceRefusesBeforeParsing(String verb) {
        final var answer = run(1000, Map.of(), "person", verb, "--bad-argument");
        refused(answer, 69, "runs only as root");
        assertThat(f.commands).as("non-root reaches no host boundary").isEmpty();
    }

    // Harm: a stale deadline cannot delete anyone who remains listed, including a locked project
    // member.
    @ParameterizedTest
    @ValueSource(strings = {"active", "locked", "admin", "record"})
    void aListedPersonIsNeverPurged(String listing) throws Exception {
        due();
        final Map<String, Object> state = f.applied();
        if (listing.equals("record"))
            record("bob", "member=alpha developer\n", true, "2026-10-28", false);
        else if (listing.equals("admin")) state.put("admins", List.of(fields("login", "bob")));
        else
            state.put(
                    "projects",
                    List.of(
                            fields(
                                    "project",
                                    "alpha",
                                    "members",
                                    List.of(
                                            fields(
                                                    "login",
                                                    "bob",
                                                    "locked",
                                                    listing.equals("locked"))))));
        f.write(FollowFixture.ORG + "applied.json", write(state));
        refused(purge(), 65, "listed");
        noTeardown();
        assertThat(f.path("/etc/ssh/authorized_keys/bob"))
                .as("membership refusal preserves access files")
                .exists();
    }

    // Harm: an active account or an unexpired grace period must never become an administrative
    // deletion shortcut.
    @ParameterizedTest
    @CsvSource({"false,2026-10-28", "true,2026-10-29", "true,2027-01-01", "true,none"})
    void unlockedOrNotYetDuePeopleAreRefused(boolean locked, String day) throws Exception {
        due();
        record("bob", "", locked, day.equals("none") ? null : day, false);
        refused(purge(), 65, locked ? "due" : "locked");
        noTeardown();
    }

    // Harm: missing or malformed organization membership cannot be treated as proof that a person
    // left.
    @ParameterizedTest
    @ValueSource(
            strings = {
                "missing",
                "projects",
                "members",
                "member",
                "admins",
                "admin",
                "refused-project"
            })
    void purgeRequiresACompleteMembershipInventory(String damage) throws Exception {
        due();
        final var state = f.applied();
        switch (damage) {
            case "projects" -> state.remove("projects");
            case "members" -> state.put("projects", List.of(fields("project", "alpha")));
            case "member" ->
                    state.put(
                            "projects",
                            List.of(
                                    fields(
                                            "project",
                                            "alpha",
                                            "members",
                                            List.of(fields("locked", true)))));
            case "admins" -> state.remove("admins");
            case "admin" -> state.put("admins", List.of(fields("key", "unknown")));
            case "refused-project" ->
                    state.put("project_refusals", fields("alpha", "invalid members"));
            default -> {}
        }
        if (damage.equals("missing")) Files.delete(f.path(FollowFixture.ORG + "applied.json"));
        else f.write(FollowFixture.ORG + "applied.json", write(state));
        refused(purge(), 65, "organization");
        noTeardown();
    }

    // Harm: a rejected project must not disappear from the follow's proof that somebody left every
    // project.
    @Test
    void anIncompleteProjectInventoryNeverRunsTheFollowPurge() throws Exception {
        due();
        final var state = f.applied();
        state.put("project_refusals", fields("alpha", "invalid members"));
        f.write(FollowFixture.ORG + "applied.json", write(state));
        assertThatThrownBy(() -> new FollowPeople(f.context()).memberships(object(state)))
                .as("a rejected project is not evidence of membership absence")
                .isInstanceOf(HostRefusal.class)
                .hasMessageContaining("organization");
        assertThat(f.accounts)
                .as("the follow keeps the account until membership can be judged")
                .containsKey("bob");
    }

    // Harm: root, system, unrecorded and path-like targets must never reach account removal.
    @ParameterizedTest
    @CsvSource({
        "root,65",
        "daemon,65",
        "outside,65",
        "unknown,65",
        "Alice,64",
        "../bob,64",
        "-bob,64",
        "porelo-bob,64"
    })
    void purgeRefusesTargetsOutsideThePeopleContract(String login, int code) throws Exception {
        due();
        f.accounts.put("daemon", 1L);
        f.accounts.put("outside", 1000L);
        final var answer = run("person", "purge", login);
        assertThat(answer.code()).as(answer.err()).isEqualTo(code);
        noTeardown();
    }

    // Harm: a reassigned service account must stay protected by the host's own UID_MIN.
    @Test
    void purgeUsesTheHostsMinimumUid() throws Exception {
        due();
        f.write("/etc/login.defs", "# local policy\nUID_MIN\t\t 2000\n");
        f.accounts.put("bob", 1500L);
        refused(purge(), 65, "system account");
        noTeardown();
    }

    // Harm: missing teardown dependencies must not leave a partly revoked person.
    @ParameterizedTest
    @ValueSource(
            strings = {
                "gpasswd",
                "loginctl",
                "usermod",
                "systemctl",
                "userdel",
                "pgrep",
                "kill",
                "rm",
                "runuser",
                "env"
            })
    void purgePreflightsItsRequiredPrograms(String program) throws Exception {
        due();
        f.missing.add(program);
        refused(purge(), 69, program);
        noTeardown();
        assertThat(f.path("/etc/ssh/authorized_keys/bob"))
                .as("dependency refusal precedes key removal")
                .exists();
    }

    // Harm: malformed ranges or untrusted subordinate-ID files must refuse before revocation or
    // deletion.
    @ParameterizedTest
    @ValueSource(
            strings = {"subuid-malformed", "subgid-malformed", "subuid-writable", "subgid-missing"})
    void purgeValidatesBothSubordinateIdInventoriesBeforeEffects(String damage) throws Exception {
        due();
        final String kind = damage.substring(0, 6);
        if (damage.endsWith("malformed")) f.write("/etc/" + kind, "bob:4294967294:2\n");
        if (damage.endsWith("writable"))
            Files.setAttribute(f.path("/etc/" + kind), "unix:mode", 0666);
        if (damage.endsWith("missing")) Files.delete(f.path("/etc/" + kind));
        refused(purge(), 69, kind);
        noTeardown();
    }

    // Harm: unsafe configuration must refuse before any root account operation.
    @ParameterizedTest
    @ValueSource(
            strings = {
                "missing-conf",
                "writable-conf",
                "linked-conf",
                "linked-person",
                "malformed-person"
            })
    void maintenanceRefusesUntrustedConfiguration(String damage) throws Exception {
        due();
        final Path conf = f.path("/etc/porelo-host/forge.conf");
        if (damage.equals("missing-conf")) Files.delete(conf);
        if (damage.equals("writable-conf")) Files.setAttribute(conf, "unix:mode", 0666);
        if (damage.equals("linked-conf")) {
            Files.delete(conf);
            Files.createSymbolicLink(conf, f.path("/etc/subuid"));
        }
        if (damage.equals("linked-person")) {
            Files.delete(f.path("/etc/porelo-host/people/bob.conf"));
            Files.createSymbolicLink(
                    f.path("/etc/porelo-host/people/bob.conf"), f.path("/etc/subuid"));
        }
        if (damage.equals("malformed-person"))
            f.write("/etc/porelo-host/people/bob.conf", "locked=maybe\n");
        final var answer = purge();
        assertThat(answer.code())
                .as(answer.err())
                .isEqualTo(damage.equals("malformed-person") ? 65 : 69);
        noTeardown();
    }

    // Harm: purge must stop tasks and clear the person's vault before deleting their account and
    // only their ranges.
    @Test
    void duePurgeClearsAsThePersonBeforeAccountAndRangeRemoval() throws Exception {
        due();
        final long bobUid = f.accounts.get("bob");
        final var answer = purge();
        assertThat(answer.code()).as(answer.err()).isZero();
        assertThat(object(parse(answer.out())))
                .as("purge reports the explicit target")
                .containsEntry("person", "bob")
                .containsEntry("purged", true);
        assertThat(f.accounts)
                .as("only Bob is deleted")
                .containsKeys("alice", "charlie")
                .doesNotContainKey("bob");
        assertThat(f.path("/etc/porelo-host/people/bob.conf"))
                .as("completed retry state is removed")
                .doesNotExist();
        assertThat(f.path("/etc/ssh/authorized_keys/bob"))
                .as("SSH access is removed")
                .doesNotExist();
        final var clear =
                f.commands.stream().filter(a -> a.contains("clear")).findFirst().orElseThrow();
        assertThat(clear)
                .as("vault cleanup runs as Bob from his account's runtime")
                .containsSequence("runuser", "-u", "bob", "--", "env", "-C", "/")
                .contains("HOME=/home/bob", "XDG_RUNTIME_DIR=/run/user/" + bobUid);
        final int clearing = f.commands.indexOf(clear);
        assertThat(f.commands.subList(0, clearing))
                .as("task stop precedes vault clear")
                .anyMatch(a -> a.contains("task") && a.contains("--all"));
        final int removing =
                f.commands.indexOf(
                        f.commands.stream()
                                .filter(a -> a.contains("rm"))
                                .findFirst()
                                .orElseThrow());
        assertThat(f.commands.get(removing - 5))
                .as("manager ends synchronously before the home goes")
                .contains("systemctl", "stop");
        assertThat(f.commands.get(removing - 4))
                .as("and is seen inactive before it")
                .contains("systemctl", "is-active");
        assertThat(f.commands.getLast())
                .as("userdel follows cleanup")
                .containsExactly("userdel", "--remove", "bob");
        for (String kind : List.of("subuid", "subgid")) {
            assertThat(f.read("/etc/" + kind))
                    .as("unrelated subordinate ranges stay")
                    .isEqualTo("other:100000:65536\n");
            assertThat((int) Files.getAttribute(f.path("/etc/" + kind), "unix:mode") & 07777)
                    .as("range file modes stay")
                    .isEqualTo(0600);
        }
        assertThat(new HostRecords(f.host).purged())
                .as("the login is permanently reserved")
                .containsExactly("bob");
    }

    // Harm: a purge brings the person's manager up while nothing holds their unattended starts.
    @Test
    void aPurgeHoldsThePersonsStartsBeforeTheirManagerStartsAndRefusesWithoutIt() throws Exception {
        due();
        f.holdFailing.add("bob");

        final var refused = purge();

        assertThat(refused.code()).as(refused.err()).isNotZero();
        assertThat(f.commands)
                .as("no manager is started for the stop")
                .noneMatch(a -> a.contains("start") && a.contains("systemctl"))
                .noneMatch(a -> a.contains("--all"));
        assertThat(f.accounts).as("the purge is tried again later").containsKey("bob");

        f.holdFailing.clear();
        f.commands.clear();
        final var purged = purge();

        assertThat(purged.code()).as(purged.err()).isZero();
        final List<Integer> starts = new ArrayList<>();
        for (int i = 0; i < f.commands.size(); i++) {
            if (f.commands.get(i).contains("systemctl") && f.commands.get(i).contains("start")) {
                starts.add(i);
            }
        }
        assertThat(starts).as("the lock's start for its task stop, then the purge's").hasSize(2);
        int stopped = starts.getFirst();
        while (!(f.commands.get(stopped).contains("systemctl")
                && f.commands.get(stopped).contains("stop"))) {
            stopped++;
        }
        assertThat(f.commands.subList(stopped, starts.getLast()))
                .as("after the lock stopped the manager, the purge holds again before its start")
                .anyMatch(a -> a.contains("hold-starts") && a.contains("bob"));
    }

    // Harm: a purge's manager, started for the task stop of a person without a session or linger,
    // is stopped by logind after its stop delay, so the stop times out and the purge stays pending;
    // and one whose cleanup fails leaves the person lingering.
    @Test
    void aPurgeKeepsTheManagerUpOnlyByLingerWhileItStopsTheTasks() throws Exception {
        due();
        final String unit = "user@" + f.accounts.get("bob") + ".service";

        final var answer = purge();

        assertThat(answer.code()).as(answer.err()).isZero();
        assertThat(f.commands.stream().map(HostPeopleTest::shortName).toList())
                .as("linger on before the manager starts, off before its stop")
                .containsSubsequence(
                        List.of("loginctl", "enable-linger", "bob"),
                        List.of("systemctl", "start", unit),
                        List.of("loginctl", "disable-linger", "bob"),
                        List.of("systemctl", "stop", unit));
        assertThat(f.linger).as("the purged person does not linger").doesNotContain("bob");
    }

    // Harm: userdel runs while the person's manager is still up, fails with processes left, and
    // the purge reports only userdel's exit; or it deletes the account under a running manager.
    @Test
    void aManagerStillActiveBeforeUserdelLeavesThePersonPendingWithoutUserdel() throws Exception {
        due();
        // Active only from the purge's own cleanup on: the lock step before it waits for its own
        // stop of the manager to settle, and a manager that never stops would fail that first.
        f.before =
                argv -> {
                    if (argv.contains("vault") && argv.contains("clear")) {
                        f.managersStayActive = true;
                    }
                };

        final var answer = purge();

        assertThat(answer.code()).as(answer.err()).isNotZero();
        assertThat(answer.err())
                .as("the refusal says why")
                .contains("the user manager of bob is still active after its stop");
        assertThat(f.commands.stream().map(HostPeopleTest::shortName).toList())
                .as("no userdel while the manager runs")
                .noneMatch(a -> a.getFirst().equals("userdel"));
        assertThat(f.commands.stream().filter(a -> a.contains("is-active")).count())
                .as("the wait is bounded")
                .isBetween(1L, 5L);
        assertThat(f.accounts).as("the account stays").containsKey("bob");
        assertThat(f.read("/etc/porelo-host/people/bob.conf"))
                .as("the purge stays pending")
                .contains("locked=true\n", "lock=pending\n");
        assertThat(f.linger).as("the person does not linger").doesNotContain("bob");
    }

    // Harm: an upgrade during a down brings a person's manager up with their starts going on.
    @Test
    void restoreDuringADownHoldsEachPersonBeforeTheirManagerRestarts() throws Exception {
        f.write(HostStarts.DOWN_FILE, "2026-11-04T00:00:00Z\n");
        Files.setAttribute(f.path(HostStarts.DOWN_FILE), "unix:mode", 0600);
        record("bob", "member=alpha developer\n", true, null, false);
        record("charlie", "", false, null, false);

        final var answer = run("person", "restore-runtime");

        assertThat(answer.code()).as(answer.err()).isZero();
        assertThat(f.holds).isEqualTo(Map.of("alice", List.of("down")));
        final String restart = "user@" + f.accounts.get("alice") + ".service";
        final int held =
                f.commands.indexOf(
                        f.commands.stream()
                                .filter(a -> a.contains("hold-starts") && a.contains("alice"))
                                .findFirst()
                                .orElseThrow());
        assertThat(held).isLessThan(f.commands.indexOf(List.of("systemctl", "restart", restart)));

        f.holds.clear();
        f.holdFailing.add("alice");
        f.commands.clear();
        final var refused = run("person", "restore-runtime");
        assertThat(refused.code()).as("a hold that fails refuses").isNotZero();
        assertThat(f.commands).doesNotContain(List.of("systemctl", "restart", restart));
    }

    // Harm: one person's failed hold keeps every other admitted person's manager down after an
    // upgrade, or passes in silence.
    @Test
    void restoreNamesAPersonWhoseHoldFailsAndRestartsTheOthers() throws Exception {
        f.write(HostStarts.DOWN_FILE, "2026-11-04T00:00:00Z\n");
        Files.setAttribute(f.path(HostStarts.DOWN_FILE), "unix:mode", 0600);
        record("bob", "member=alpha developer\n", false, null, false);
        record("charlie", "", false, null, false);
        f.holdFailing.add("alice");

        final var answer = run("person", "restore-runtime");

        assertThat(answer.code()).as("a person's failure ends non-zero").isNotZero();
        assertThat(answer.err()).contains("porelo-host: alice: ");
        assertThat(f.commands)
                .as("Alice's manager is left; Bob's restarts")
                .doesNotContain(
                        List.of(
                                "systemctl",
                                "restart",
                                "user@" + f.accounts.get("alice") + ".service"))
                .contains(
                        List.of(
                                "systemctl",
                                "restart",
                                "user@" + f.accounts.get("bob") + ".service"));
        assertThat(f.holds).isEqualTo(Map.of("bob", List.of("down")));
    }

    // Harm: an interrupted deletion must remain finishable without an account or the account-only
    // programs.
    @Test
    void purgeFinishesAnAlreadyAbsentAccount() throws Exception {
        due();
        f.accounts.remove("bob");
        f.missing.addAll(
                List.of(
                        "loginctl",
                        "usermod",
                        "systemctl",
                        "userdel",
                        "pgrep",
                        "kill",
                        "porelo",
                        "runuser",
                        "env"));
        final var answer = purge();
        assertThat(answer.code()).as(answer.err()).isZero();
        assertThat(f.path("/etc/porelo-host/people/bob.conf"))
                .as("remaining record is removed")
                .doesNotExist();
        assertThat(new HostRecords(f.host).purged())
                .as("the absent login remains reserved")
                .contains("bob");
        assertThat(f.commands)
                .as("no account-only command is needed")
                .allMatch(
                        a ->
                                Path.of(a.getFirst()).getFileName().toString().equals("getent")
                                        || a.contains("gpasswd"));
    }

    // Harm: podman's pause process stands in the caller's session, outlives the person's manager,
    // and userdel refuses the account for good.
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void whatThePersonLeftRunningOutsideTheirManagerIsEndedBeforeUserdel(final boolean ends)
            throws Exception {
        due();
        final long bob = f.accounts.get("bob");
        final var left = new java.util.concurrent.atomic.AtomicBoolean();
        f.override =
                argv -> {
                    if (argv.contains("vault") && argv.contains("clear")) {
                        left.set(true);
                    }
                    if (argv.getFirst().endsWith("pgrep") && left.get()) {
                        assertThat(argv).endsWith("-U", String.valueOf(bob));
                        return new HostPrograms.Result(0, "4711 catatonit\n");
                    }
                    if (argv.getFirst().endsWith("kill")) {
                        assertThat(argv).endsWith("-KILL", "4711");
                        left.set(!ends);
                        return new HostPrograms.Result(0, "");
                    }
                    if (argv.getFirst().endsWith("userdel") && left.get()) {
                        return new HostPrograms.Result(8, "");
                    }
                    return null;
                };

        final var answer = purge();

        if (ends) {
            assertThat(answer.code()).as(answer.err()).isZero();
            assertThat(f.accounts).doesNotContainKey("bob");
            return;
        }
        assertThat(answer.code()).as(answer.err()).isEqualTo(69);
        assertThat(answer.err())
                .contains("processes of bob did not end: 4711 catatonit; run the purge again");
        assertThat(f.commands).noneMatch(a -> a.getFirst().endsWith("userdel"));
        assertThat(f.accounts).containsKey("bob");
        assertThat(f.read("/etc/porelo-host/people/bob.conf"))
                .contains("locked=true\n", "lock=pending\n");
    }

    // Harm: files on a drive mounted in the person's home are deleted with the home.
    @ParameterizedTest
    @CsvSource({"/home/bob/disk,false", "/home/bob,false", "/home/bob/disk,true"})
    void aHomeWithSomethingMountedInItIsNotDeleted(final String at, final boolean meanwhile)
            throws Exception {
        due();
        final Path home = home();
        final String mount = "40 25 0:40 / " + at + " rw - ext4 /dev/y rw\n";
        if (meanwhile) {
            f.before =
                    argv -> {
                        if (argv.contains("vault") && argv.contains("clear")) {
                            try {
                                f.write("/proc/self/mountinfo", mount);
                            } catch (final java.io.IOException ex) {
                                throw new java.io.UncheckedIOException(ex);
                            }
                        }
                    };
        } else {
            f.write("/proc/self/mountinfo", mount);
        }

        final var answer = purge();

        assertThat(answer.code()).as(answer.err()).isEqualTo(65);
        assertThat(answer.err()).contains("mounted in the home of bob", ": " + at + "; ");
        assertThat(f.commands).noneMatch(a -> a.getFirst().endsWith("userdel"));
        assertThat(f.accounts).containsKey("bob");
        assertThat(home.resolve("disk/photo")).as("what is mounted is not emptied").exists();
        if (!meanwhile) {
            assertThat(f.commands).noneMatch(a -> a.contains("clear"));
        }

        f.before = argv -> {};
        f.write("/proc/self/mountinfo", "25 1 0:23 / / rw - ext4 /dev/x rw\n");
        final var again = purge();
        assertThat(again.code()).as(again.err()).isZero();
    }

    /** Bob's home with files of his, one of them in the folder {@code disk}. */
    private Path home() throws Exception {
        f.write("/home/bob/notes/plan", "a plan\n");
        f.write("/home/bob/disk/photo", "a photo\n");
        final Path home = f.path("/home/bob");
        final int bob = f.accounts.get("bob").intValue();
        f.project.files.owner(home, bob, bob);
        return home;
    }

    private void purged() {
        final var answer = purge();
        assertThat(answer.code()).as(answer.err()).isZero();
        assertThat(f.path("/home/bob")).as("the home is gone").doesNotExist();
        assertThat(f.accounts).as("and the account").doesNotContainKey("bob");
        assertThat(f.path("/etc/porelo-host/people/bob.conf")).as("and the record").doesNotExist();
    }

    // Harm: the account goes and its home stays, under a uid a later account can be given.
    @Test
    void aHomeThatCannotBeRemovedKeepsTheAccountAndTheRecordUntilItCan() throws Exception {
        due();
        final Path notes = home().resolve("notes");
        Files.setAttribute(notes, "unix:mode", 0500);
        try {
            refused(purge(), 69, "the home of bob cannot be removed: /home/bob");
            assertThat(notes.resolve("plan")).exists();
            assertThat(f.commands).noneMatch(a -> a.getFirst().endsWith("userdel"));
            assertThat(f.read("/etc/porelo-host/people/bob.conf"))
                    .contains("locked=true\n", "lock=pending\n");
            assertThat(new HostRecords(f.host).purged()).isEmpty();
        } finally {
            Files.setAttribute(notes, "unix:mode", 0700);
        }

        purged();
    }

    // Harm: a removal that is cut off, or leaves a folder mounted since the last look, counts as
    // done, and the account goes.
    @ParameterizedTest
    @ValueSource(strings = {"cut-off", "mounted-since"})
    void aRemovalThatDoesNotEndWellKeepsTheAccount(final String why) throws Exception {
        due();
        final Path home = home();
        if (why.equals("cut-off")) {
            f.before =
                    argv -> {
                        if (argv.getFirst().endsWith("rm")) {
                            throw new IOException("Host program exceeded its timeout");
                        }
                    };
        } else {
            f.override =
                    argv ->
                            argv.getFirst().endsWith("rm")
                                    ? new HostPrograms.Result(
                                            1,
                                            "",
                                            "rm: skipping 'disk', since it's on a different device\n")
                                    : null;
        }

        final var answer = purge();

        refused(answer, 69, "the home of bob cannot be removed: /home/bob");
        if (why.equals("mounted-since")) {
            assertThat(answer.err()).as("with what rm said").contains("on a different device");
        }
        assertThat(home.resolve("disk/photo")).exists();

        f.override = argv -> null;
        f.before = argv -> {};
        purged();
    }

    // Harm: a folder that is not the person's, or what a link names, is deleted in their name.
    @ParameterizedTest
    @ValueSource(strings = {"another-owner", "link", "file"})
    void aHomeThatIsNoFolderOfThePersonsIsNotRemoved(final String why) throws Exception {
        due();
        final Path home = f.path("/home/bob");
        final int bob = f.accounts.get("bob").intValue();
        switch (why) {
            case "another-owner" -> {
                home();
                f.project.files.owner(home, bob + 1, bob + 1);
            }
            case "link" -> {
                f.write("/home/other/photo", "a photo\n");
                Files.createSymbolicLink(home, f.path("/home/other"));
                f.project.files.owner(home, bob, bob);
            }
            default -> {
                f.write("/home/bob", "a file\n");
                f.project.files.owner(home, bob, bob);
            }
        }

        refused(
                purge(),
                65,
                why.equals("link")
                        ? "/home/bob is reached through a link"
                        : "/home/bob is not a folder of bob's own");

        assertThat(Files.exists(home, LinkOption.NOFOLLOW_LINKS)).isTrue();
        assertThat(f.commands)
                .noneMatch(a -> a.getFirst().endsWith("rm"))
                .noneMatch(a -> a.getFirst().endsWith("userdel"));
    }

    /** An account beside the fixture's, as the whole account list names it. */
    private HostPrograms.Result listedToo(
            final List<String> argv, final String login, final long uid, final String home) {
        if (argv.size() != 2 || !argv.getFirst().endsWith("getent")) {
            return null;
        }
        final var all = new StringBuilder();
        f.accounts.forEach(
                (name, id) -> all.append(name + ":x:" + id + ":1::/home/" + name + ":/bin/bash\n"));
        return new HostPrograms.Result(
                0, all + login + ":x:" + uid + ":1::" + home + ":/bin/bash\n");
    }

    // Harm: another account's files are deleted with the home of a person who is purged.
    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "link above | /home/bob is reached through a link",
                "same uid | carol has the same uid",
                "same home | it is the home of carol too",
                "home inside | the home of carol lies in it",
                "home around | it lies in the home of carol"
            })
    void aHomeThatIsNotThePersonsAloneIsNotRemoved(final String why, final String reason)
            throws Exception {
        due();
        final Path home = home();
        final long bob = f.accounts.get("bob");
        switch (why) {
            case "link above" -> {
                Files.move(f.path("/home"), f.path("/people"));
                Files.createSymbolicLink(f.path("/home"), f.path("/people"));
            }
            case "same uid" -> f.override = argv -> listedToo(argv, "carol", bob, "/srv/carol");
            case "same home" -> f.override = argv -> listedToo(argv, "carol", 4000, "/home/bob");
            case "home inside" ->
                    f.override = argv -> listedToo(argv, "carol", 4000, "/home/bob/disk");
            default -> f.override = argv -> listedToo(argv, "carol", 4000, "/home");
        }

        final var answer = purge();

        refused(answer, 65, reason);
        assertThat(answer.err()).contains("the home of bob", "nothing was changed");
        assertThat(home.resolve("disk/photo")).exists();
        noTeardown();
    }

    // Harm: as above, where the other account came while the person's tasks were stopped.
    @Test
    void aHomeThatIsSharedSinceTheFirstLookIsNotRemoved() throws Exception {
        due();
        final Path home = home();
        f.before =
                argv -> {
                    if (argv.contains("vault") && argv.contains("clear")) {
                        f.override = asked -> listedToo(asked, "carol", 4000, "/home/bob/disk");
                    }
                };

        refused(purge(), 65, "the home of carol lies in it");

        assertThat(home.resolve("disk/photo")).exists();
        assertThat(f.commands).noneMatch(a -> a.getFirst().endsWith("userdel"));

        f.before = argv -> {};
        f.override = argv -> null;
        purged();
    }

    // Harm: a home that shares nothing is never purged, as system accounts live in / or nowhere.
    @ParameterizedTest
    @ValueSource(strings = {"/", "", "/home/bobby"})
    void aHomeBesideThoseOfOtherAccountsIsRemoved(final String other) throws Exception {
        due();
        home();
        f.override = argv -> listedToo(argv, "carol", 4000, other);

        purged();
    }

    /** What the person's own porelo answers, which needs a home that is theirs. */
    private HostPrograms.Result atHome(final List<String> argv) {
        if (!argv.contains("bob") || !argv.contains("hold-starts") && !asks(argv)) {
            return null;
        }
        try {
            final var home = f.project.files.attributes(f.path("/home/bob"));
            if (((Number) home.get("uid")).longValue() == f.accounts.get("bob")) {
                return asks(argv) ? half : null;
            }
        } catch (final IOException ex) {
            // There is none.
        }
        return new HostPrograms.Result(1, "", "no home to write in");
    }

    // Harm: an account whose home is gone already can never be purged, since every purge first
    // asks its porelo, which then has no place to write.
    @Test
    void anAccountThatCannotBeDeletedIsDeletedByTheNextPurge() throws Exception {
        due();
        home();
        f.override =
                argv ->
                        argv.getFirst().endsWith("userdel")
                                ? new HostPrograms.Result(1, "", "cannot lock /etc/passwd")
                                : atHome(argv);

        refused(purge(), 69, "userdel failed (exit 1)");

        f.override = this::atHome;
        purged();
    }

    // Harm: as above, where the purge was killed after the home went, so nothing put it back.
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void anAccountWithoutAHomeIsPurged(final boolean serverTakenOff) throws Exception {
        if (serverTakenOff) {
            lastDays();
        } else {
            due();
        }
        assertThat(f.path("/home/bob")).doesNotExist();
        f.write("/home/other/photo", "a photo\n");
        f.override = this::atHome;

        final var answer = serverTakenOff ? purgeTakenOff("bob") : purge();

        assertThat(answer.code()).as(answer.err()).isZero();
        assertThat(f.path("/home/bob")).doesNotExist();
        assertThat(f.accounts).doesNotContainKey("bob");
        try (var left = Files.list(f.path("/home"))) {
            assertThat(left).as("nothing of the purge's own stays").hasSize(1);
        }
    }

    // Harm: the account goes on the word of a removal that left the home.
    @Test
    void aRemovalThatSaysItIsDoneWhileTheHomeStandsKeepsTheAccount() throws Exception {
        due();
        final Path home = home();
        f.override = argv -> argv.getFirst().endsWith("rm") ? new HostPrograms.Result(0, "") : null;

        refused(purge(), 69, "the home of bob cannot be removed: /home/bob");

        assertThat(home).isDirectory();
        assertThat(f.accounts).containsKey("bob");
    }

    // Harm: on a system whose userdel fails for a home it does not find, every purge breaks off.
    @Test
    void aUserdelThatFailsThoughTheAccountIsGoneEndsThePurge() throws Exception {
        due();
        home();
        f.override =
                argv -> {
                    if (argv.getFirst().endsWith("userdel")) {
                        f.accounts.remove("bob");
                        return new HostPrograms.Result(12, "", "the mailbox stays");
                    }
                    return null;
                };

        final var answer = purge();

        assertThat(answer.code()).as(answer.err()).isZero();
        assertThat(answer.err()).as("what it could not remove is said").contains("mailbox stays");
        assertThat(f.path("/etc/porelo-host/people/bob.conf")).doesNotExist();
    }

    // Harm: an optional missing Porelo must not skip manager stop or OS account deletion.
    @Test
    void purgeWithoutPoreloStillStopsTheManagerBeforeDeleting() throws Exception {
        due();
        final long bob = f.accounts.get("bob");
        f.missing.add("porelo");
        f.override =
                argv -> argv.contains("terminate-user") ? new HostPrograms.Result(1, "") : null;
        final var answer = purge();
        assertThat(answer.code()).as(answer.err()).isZero();
        assertThat(f.commands)
                .as("missing Porelo runs no person cleanup")
                .noneMatch(a -> a.contains("runuser"));
        assertThat(f.commands.get(f.commands.size() - 6))
                .as("manager stop remains mandatory")
                .contains("systemctl", "stop");
        assertThat(f.commands.get(f.commands.size() - 5))
                .as("and is seen inactive before userdel")
                .contains("systemctl", "is-active");
        assertThat(f.commands.get(f.commands.size() - 4))
                .as("and nothing of the person runs")
                .contains("-U", String.valueOf(bob));
        assertThat(f.commands.getLast())
                .as("logind's already-gone result does not block userdel")
                .containsExactly("userdel", "--remove", "bob");
    }

    // Harm: any failed destructive step must keep a retryable locked person instead of deleting
    // their remaining work.
    @ParameterizedTest
    @ValueSource(strings = {"matrix", "task", "clear", "userdel"})
    void failedPurgeKeepsTheAccountAndRecordAndCanRetry(String step) throws Exception {
        due();
        if (step.equals("matrix")) f.accounts.put("porelo-matrix", f.accounts.get("alice"));
        f.override =
                argv ->
                        (step.equals("matrix")
                                        ? argv.contains("expel")
                                        : step.equals("task")
                                                ? argv.contains("task") && argv.contains("--all")
                                                : argv.contains(step))
                                ? new HostPrograms.Result(1, "", "private failure bytes")
                                : null;
        refused(
                purge(),
                69,
                step.equals("matrix")
                        ? "expel"
                        : step.equals("clear")
                                ? "vault clear"
                                : step.equals("task") ? "runuser" : step);
        assertThat(f.read("/etc/porelo-host/people/bob.conf"))
                .as("retry intent remains durable")
                .contains("lock=pending");
        assertThat(f.commands)
                .as("a failed earlier step cannot reach account deletion")
                .noneMatch(a -> !step.equals("userdel") && a.contains("userdel"));
        if (step.equals("task"))
            assertThat(f.commands)
                    .as("a surviving task prevents vault cleanup")
                    .noneMatch(a -> a.contains("clear"));
        f.override = argv -> null;
        assertThat(purge().code())
                .as("retry completes after the failed dependency recovers")
                .isZero();
    }

    // Harm: a purge deleted a person whose vault clear kept something: a transport account on a
    // server a project file named, which no project file names any more, or a secret of their own.
    @ParameterizedTest
    @ValueSource(strings = {"transport", "vault", "mixed", "refused", "empty", "malformed"})
    void purgeAcceptsNoVaultClearThatKeptAnything(String kept) throws Exception {
        due();
        final var transport =
                fields(
                        "kind",
                        "conversation",
                        "status",
                        "NOT_REMOVED",
                        "transport",
                        "matrix",
                        "project",
                        "alpha");
        final var vault = fields("kind", "vault", "status", "NOT_REMOVED");
        final var items =
                switch (kept) {
                    case "transport", "refused" -> List.of(transport);
                    case "vault" -> List.of(vault);
                    case "mixed" -> List.of(transport, vault);
                    default -> List.of();
                };
        final String output =
                kept.equals("malformed")
                        ? "not-json"
                        : write(fields("refused", kept.equals("refused"), "items", items));
        f.override = argv -> argv.contains("clear") ? new HostPrograms.Result(1, output) : null;
        final var answer = purge();
        refused(answer, 69, "vault clear");
        assertThat(f.commands)
                .as("whatever was kept prevents deletion")
                .noneMatch(a -> a.contains("userdel"));
    }

    private static final String NOTHING_BLOCKS =
            "{\"v\":1,\"blocks\":[],\"lost\":[{\"kind\":\"vault\",\"account\":\"bob\"}],"
                    + "\"goes\":[],\"stays\":[],\"undo\":[]}\n";

    /** What the person's account answers when it is asked what blocks. */
    private HostPrograms.Result half = new HostPrograms.Result(0, NOTHING_BLOCKS);

    private static boolean asks(List<String> argv) {
        return argv.contains("--uninstall") && argv.contains("--json");
    }

    /** A server about to be taken off: one project, at its central forge, and Alice alone left. */
    private void lastDays() throws Exception {
        due();
        f.migrated();
        f.project.localCommits = f.project.centralCommits = "a".repeat(40) + "\n";
        record("bob", "", true, "2026-11-03", false);
        record("charlie", "", true, "2026-11-03", false);
        final var state = f.applied();
        state.put("admins", List.of(fields("login", "alice")));
        state.put("projects", List.of(fields("project", "alpha", "members", List.of())));
        f.write(FollowFixture.ORG + "applied.json", write(state));
        f.override = argv -> asks(argv) ? half : null;
    }

    private HostReadFixture.Answer purgeTakenOff(String login) {
        return run("person", "purge", login, "--server-taken-off");
    }

    /** The empty folder a locked account's podman needs to answer, for the question alone. */
    private static boolean lends(List<String> call) {
        return call.getLast().startsWith("user-runtime-dir@");
    }

    private static boolean changes(List<String> call) {
        return Set.of("usermod", "userdel", "loginctl", "systemctl", "gpasswd", "pkill")
                                .contains(Path.of(call.getFirst()).getFileName().toString())
                        && !lends(call)
                || call.contains("vault")
                || call.contains("--all") && call.contains("task")
                || call.contains("expel")
                || call.contains("hold-starts");
    }

    // Harm: taking a server off waits seven days for each person, or shortens the wait of a person
    // on a server that goes on.
    @Test
    void aServerTakenOffPurgesAPersonOneDayAfterTheirLastMembership() throws Exception {
        lastDays();
        refused(purge(), 65, "due");
        f.commands.clear();

        final var answer = purgeTakenOff("bob");

        assertThat(answer.code()).as(answer.err()).isZero();
        assertThat(f.accounts).containsKeys("alice", "charlie").doesNotContainKey("bob");
        assertThat(f.path("/etc/porelo-host/people/bob.conf")).doesNotExist();
        assertThat(f.read("/etc/subuid")).isEqualTo("other:100000:65536\n");
        assertThat(new HostRecords(f.host).purged()).containsExactly("bob");
        final var asked = f.commands.stream().filter(HostPeopleTest::asks).toList();
        assertThat(asked).as("the account is asked twice, as itself").hasSize(2);
        assertThat(asked).allSatisfy(a -> assertThat(a).containsSequence("runuser", "-u", "bob"));
        assertThat(f.commands.subList(0, f.commands.indexOf(asked.getFirst())))
                .as("a locked account is neither opened nor its manager started to ask it")
                .noneMatch(HostPeopleTest::changes);
        assertThat(f.commands.stream().filter(a -> lends(a) || asks(a)).limit(3).toList())
                .as("podman of a locked account answers only with its folder there")
                .satisfiesExactly(
                        start -> assertThat(lends(start) && start.contains("start")).isTrue(),
                        question -> assertThat(asks(question)).isTrue(),
                        stop -> assertThat(lends(stop) && stop.contains("stop")).isTrue());
    }

    // Harm: work, a membership or a running task is lost with a server that is taken off.
    @ParameterizedTest
    @CsvSource({
        "member,65,charlie is still a member",
        "locked-member,65,charlie is still a member",
        "listed,65,still lists members of alpha",
        "inventory,65,organization",
        "unlocked,65,must be locked",
        "main,65,not at central",
        "other-ref,65,alpha/code",
        "central-silent,65,cannot-say",
        "local-unreadable,69,invalid commit set",
        "task,65,must not be lost: task",
        "commits,65,must not be lost: commits",
        "unpushed,65,must not be lost: unpushed",
        "unknown-kind,65,must not be lost: unknown",
        "half-fails,69,did not say",
        "half-silent,69,did not say",
        "half-malformed,69,did not say",
        "half-without-blocks,69,did not say",
        "half-other-version,69,did not say",
        "half-fractional-version,69,did not say",
        "half-huge-version,69,did not say",
        "half-without-lost,69,did not say",
        "half-without-goes,69,did not say",
        "half-without-stays,69,did not say",
        "half-without-undo,69,did not say",
        "half-lost-no-array,69,did not say",
        "no-porelo,69,did not say"
    })
    void aServerTakenOffRefusesAPurgeThatWouldLoseSomething(String why, int code, String words)
            throws Exception {
        lastDays();
        switch (why) {
            case "member" -> record("charlie", "member=alpha developer\n", false, null, false);
            case "locked-member" ->
                    record("charlie", "member=alpha developer\n", true, "2026-11-03", true);
            case "listed" -> {
                final var state = f.applied();
                state.put(
                        "projects",
                        List.of(
                                fields(
                                        "project",
                                        "alpha",
                                        "members",
                                        List.of(fields("login", "charlie", "locked", true)))));
                f.write(FollowFixture.ORG + "applied.json", write(state));
            }
            case "inventory" -> {
                final var state = f.applied();
                state.put("project_refusals", fields("beta", "invalid members"));
                f.write(FollowFixture.ORG + "applied.json", write(state));
            }
            case "unlocked" -> record("bob", "", false, null, false);
            case "main" -> f.project.localMain = "b".repeat(40);
            case "other-ref" -> f.project.localCommits += "b".repeat(40) + "\n";
            case "central-silent" -> f.project.gitFailure = 1;
            case "local-unreadable" -> f.project.localCommits = "no commit\n";
            case "task", "commits", "unpushed", "unknown-kind" ->
                    half =
                            new HostPrograms.Result(
                                    0,
                                    "{\"v\":1,\"blocks\":[{\"kind\":\""
                                            + (why.equals("unknown-kind") ? "A b" : why)
                                            + "\",\"account\":\"bob\"}],\"lost\":[],\"goes\":[],"
                                            + "\"stays\":[],\"undo\":[]}\n");
            case "half-fails" -> half = new HostPrograms.Result(69, NOTHING_BLOCKS);
            case "half-silent" -> half = new HostPrograms.Result(0, "");
            case "half-malformed" -> half = new HostPrograms.Result(0, "ready\n");
            case "half-without-blocks" -> half = new HostPrograms.Result(0, "{\"v\":1}\n");
            case "half-other-version" -> half = said("\"v\":1", "\"v\":2");
            case "half-fractional-version" -> half = said("\"v\":1", "\"v\":1.5");
            case "half-huge-version" -> half = said("\"v\":1", "\"v\":18446744073709551617");
            case "half-without-lost" -> half = said("\"lost\"", "\"other\"");
            case "half-without-goes" -> half = said("\"goes\"", "\"other\"");
            case "half-without-stays" -> half = said("\"stays\"", "\"other\"");
            case "half-without-undo" -> half = said("\"undo\"", "\"other\"");
            case "half-lost-no-array" -> half = said("\"goes\":[]", "\"goes\":{}");
            case "no-porelo" -> f.missing.add("porelo");
            default -> throw new AssertionError(why);
        }
        final String before = f.read("/etc/porelo-host/people/bob.conf");

        refused(purgeTakenOff("bob"), code, words);

        assertThat(f.read("/etc/porelo-host/people/bob.conf")).isEqualTo(before);
        assertThat(f.commands).as("nothing is changed").noneMatch(HostPeopleTest::changes);
    }

    /** The answer that nothing blocks, with one part of it another. */
    private static HostPrograms.Result said(final String part, final String instead) {
        assertThat(NOTHING_BLOCKS).contains(part);
        return new HostPrograms.Result(0, NOTHING_BLOCKS.replace(part, instead));
    }

    // Harm: work a task wrote between the question and the lock is deleted with the home.
    @ParameterizedTest
    @CsvSource({"blocks,65,must not be lost: unpushed", "silent,69,did not say"})
    void aServerTakenOffAsksAgainOnceThePersonIsLockedAndTheirTasksStand(
            String then, int code, String words) throws Exception {
        lastDays();
        final HostPrograms.Result later =
                then.equals("silent")
                        ? new HostPrograms.Result(69, "")
                        : said(
                                "\"blocks\":[]",
                                "\"blocks\":[{\"kind\":\"unpushed\",\"account\":\"alice\"}]");
        f.override =
                argv -> {
                    if (argv.contains("task") && argv.contains("--all")) {
                        half = later;
                    }
                    return asks(argv) ? half : null;
                };

        final var refused = purgeTakenOff("alice");

        assertThat(refused.code()).as(refused.err()).isEqualTo(code);
        assertThat(refused.err()).contains(words).contains("the person stays locked");
        assertThat(f.accounts).containsKey("alice");
        assertThat(f.commands)
                .noneMatch(a -> a.contains("vault") && a.contains("clear"))
                .noneMatch(a -> a.getFirst().endsWith("userdel"));
        assertThat(f.read("/etc/porelo-host/people/alice.conf"))
                .contains("locked=true\n", "lock=pending\n");
        assertThat(f.commands.stream().map(HostPeopleTest::shortName).toList())
                .as("the account is shut again")
                .containsSubsequence(
                        List.of("usermod", "--expiredate", "", "alice"),
                        List.of("usermod", "--expiredate", "1", "alice"));

        half = new HostPrograms.Result(0, NOTHING_BLOCKS);
        f.override = argv -> asks(argv) ? half : null;
        final var again = purgeTakenOff("alice");
        assertThat(again.code()).as(again.err()).isZero();
        assertThat(f.accounts).doesNotContainKey("alice");
    }

    // Harm: the last administrator, whom nobody can lock, keeps a server from being taken off.
    @Test
    void aServerTakenOffPurgesItsHostAdministratorToo() throws Exception {
        lastDays();
        final var kept = run("person", "purge", "alice");
        assertThat(kept.code()).as(kept.err()).isEqualTo(65);
        assertThat(f.accounts).containsKey("alice");

        final var answer = purgeTakenOff("alice");

        assertThat(answer.code()).as(answer.err()).isZero();
        assertThat(f.accounts).containsKey("bob").doesNotContainKey("alice");
    }

    // Harm: a purge that broke off can never be finished, since the account that would answer is
    // gone or half cleared.
    @Test
    void anEarlyPurgeThatBrokeOffIsRunAgain() throws Exception {
        lastDays();
        f.override =
                argv ->
                        asks(argv)
                                ? half
                                : argv.getFirst().endsWith("userdel")
                                        ? new HostPrograms.Result(8, "")
                                        : null;
        refused(purgeTakenOff("bob"), 69, "userdel");

        f.override = argv -> asks(argv) ? new HostPrograms.Result(69, "") : null;
        f.accounts.remove("bob");
        final var answer = purgeTakenOff("bob");
        assertThat(answer.code()).as(answer.err()).isZero();
        assertThat(f.path("/etc/porelo-host/people/bob.conf")).doesNotExist();
    }
}
