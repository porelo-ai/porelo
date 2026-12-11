package org.fuin.porelo.host;

import static org.assertj.core.api.Assertions.*;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

/**
 * Pins {@code porelo-host starts hold} and {@code starts release}: whose starts a down holds, that
 * its release leaves a locked person's own reason, and that one person's failure is named without
 * keeping the others from being held.
 */
class HostStartsTest {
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
                            throw new AssertionError("The starts commands have no sudo person");
                        },
                        new HostSweep(f.host),
                        f.runtime.until(f.clock, f.now.plusSeconds(300)),
                        InputStream.nullInputStream(),
                        f.clock);
        return new HostReadFixture.Answer(code, out.toString(), err.toString());
    }

    private void record(String login, String members, boolean locked, boolean pending)
            throws Exception {
        f.write(
                "/etc/porelo-host/people/" + login + ".conf",
                members
                        + "locked="
                        + locked
                        + "\nssh="
                        + FollowFixture.key(2)
                        + "\nexpires=\n"
                        + (pending ? "lock=pending\n" : ""));
    }

    private List<List<String>> holdSteps() {
        return f.commands.stream()
                .filter(argv -> argv.contains("hold-starts") || argv.contains("release-starts"))
                .toList();
    }

    // Harm: a person's agent starts unattended while the host is down, or a locked person's
    // manager is brought up by a step that needs none.
    @Test
    void aHoldSetsDownForEveryPersonButAFinishedLockAndASecondRunIsSilent() throws Exception {
        record("bob", "", true, false);
        record("charlie", "member=alpha developer\n", true, true);
        record("dora", "", false, false);
        f.accounts.put("dora", 4242L);
        f.holds.put("bob", List.of("lock"));

        final var first = run("starts", "hold");

        assertThat(first.code()).as(first.err()).isZero();
        assertThat(first.out())
                .as("admitted, pending and membership-free persons are held, each named once")
                .isEqualTo("held: alice\nheld: charlie\nheld: dora\n");
        assertThat(f.holds)
                .as("a finished lock keeps its own reason and gains none")
                .containsEntry("alice", List.of("down"))
                .containsEntry("bob", List.of("lock"))
                .containsEntry("charlie", List.of("down"))
                .containsEntry("dora", List.of("down"));
        assertThat(holdSteps())
                .as("each step runs as the person's own account")
                .allSatisfy(argv -> assertThat(argv).containsSequence("runuser", "-u"))
                .noneMatch(argv -> argv.contains("bob"));
        assertThat(f.path(HostStarts.DOWN_FILE)).as("the down is recorded host-wide").exists();
        assertThat((int) Files.getAttribute(f.path(HostStarts.LOCK_FILE), "unix:mode") & 07777)
                .as("the one lock is root's private file")
                .isEqualTo(0600);

        final var second = run("starts", "hold");

        assertThat(second.code()).as(second.err()).isZero();
        assertThat(second.out()).as("an identical second run changes nobody").isEmpty();
        assertThat(second.err()).isEmpty();
    }

    // Harm: the end of a down lets a locked person's starts go.
    @Test
    void aReleaseTakesTheDownFromEveryoneAndLeavesALockedPersonsLock() throws Exception {
        run("starts", "hold");
        // Bob is locked during the down: his hold gains its own reason.
        record("bob", "", true, false);
        f.holds.put("bob", List.of("lock", "down"));

        final var first = run("starts", "release");

        assertThat(first.code()).as(first.err()).isZero();
        assertThat(first.out()).isEqualTo("released: alice\nreleased: bob\nreleased: charlie\n");
        assertThat(f.holds)
                .as("only the locked person's own reason is left")
                .isEqualTo(Map.of("bob", List.of("lock")));
        assertThat(f.path(HostStarts.DOWN_FILE)).as("the host-wide down is cleared").doesNotExist();

        final var second = run("starts", "release");

        assertThat(second.code()).as(second.err()).isZero();
        assertThat(second.out()).as("an identical second run changes nobody").isEmpty();
        assertThat(f.holds).isEqualTo(Map.of("bob", List.of("lock")));
    }

    // Harm: one account's failure keeps the others' starts going, or passes in silence.
    @Test
    void aPersonWhoseHoldFailsIsNamedAndTheOthersAreHeld() throws Exception {
        f.holdFailing.add("bob");

        final var answer = run("starts", "hold");

        assertThat(answer.code()).as("a failure for one person ends non-zero").isEqualTo(1);
        assertThat(answer.err().lines().toList())
                .as("one line, naming the person")
                .singleElement()
                .asString()
                .startsWith("porelo-host: starts hold: bob: ");
        assertThat(answer.out()).isEqualTo("held: alice\nheld: charlie\n");
        assertThat(f.holds).containsOnlyKeys("alice", "charlie");
        assertThat(f.path(HostStarts.DOWN_FILE))
                .as("the down stands, so a person admitted during it is held too")
                .exists();
    }

    // Harm: a person reaches the host's hold of everyone through sudo.
    @Test
    void theStartsCommandsAreRootsAloneAndNeverThroughSudo() {
        final var sudo = run(0, Map.of("SUDO_USER", "bob"), "starts", "release");
        final var person = run(1000, Map.of(), "starts", "release");

        assertThat(sudo.code()).as(sudo.err()).isNotZero();
        assertThat(person.code()).as(person.err()).isEqualTo(69);
        assertThat(holdSteps()).as("neither reaches any account").isEmpty();
    }

    private void remove() {
        f.answer.put("projects", List.of());
        f.next("b");
    }

    private void readmit(Map<String, Object> project) {
        f.answer.put("projects", List.of(project));
        f.next("c");
    }

    private boolean locked(String login) {
        return new HostRecords(f.host).read().get(login).locked();
    }

    // Harm: a locked person stays held after they are admitted again, or is marked admitted
    // while the host still holds them.
    @Test
    void anAdmissionTakesTheLockBeforeTheRecordSaysAdmitted() throws Exception {
        final var project = f.project();
        f.run();
        remove();
        f.run();
        assertThat(f.holds)
                .as("the lock held the members it locked")
                .containsEntry("bob", List.of("lock"));
        final List<Boolean> lockedAtTheLift = new ArrayList<>();
        f.before =
                argv -> {
                    if (argv.contains("release-starts") && argv.contains("bob")) {
                        lockedAtTheLift.add(locked("bob"));
                    }
                };
        readmit(project);

        f.run();

        assertThat(locked("bob")).isFalse();
        assertThat(lockedAtTheLift)
                .as("lifted while the record still said locked")
                .containsExactly(true);
        assertThat(f.holds)
                .as("nothing holds the persons admitted again")
                .doesNotContainKeys("bob", "charlie");
    }

    // Harm: a person held at a down, locked during it and admitted after it stays held, or the
    // release lets a locked person go.
    @Test
    void aPersonHeldAtTheDownLockedBeforeTheReleaseAndAdmittedAfterItIsNotHeld() throws Exception {
        final var project = f.project();
        f.run();
        assertThat(run("starts", "hold").code()).isZero();
        remove();
        f.run();
        assertThat(f.holds.get("bob")).containsExactly("lock", "down");

        assertThat(run("starts", "release").code()).isZero();
        assertThat(f.holds.get("bob")).as("the release leaves the lock").containsExactly("lock");
        readmit(project);
        f.run();

        assertThat(f.holds).doesNotContainKey("bob");
    }

    // Harm: an admission during a down lets the person's starts go before the host is up.
    @Test
    void anAdmissionDuringADownTakesTheLockAndKeepsTheDown() throws Exception {
        final var project = f.project();
        f.run();
        remove();
        f.run();
        assertThat(run("starts", "hold").code()).isZero();
        assertThat(f.holds.get("bob"))
                .as("a finished lock is left to its own reason")
                .containsExactly("lock");
        readmit(project);

        f.run();

        assertThat(locked("bob")).isFalse();
        assertThat(f.holds.get("bob")).containsExactly("down");
        assertThat(f.commands)
                .as("one write swaps them")
                .anySatisfy(
                        argv ->
                                assertThat(argv)
                                        .contains("bob")
                                        .containsSequence(
                                                "release-starts", "lock", "--hold", "down"));
    }

    // Harm: an admission whose lift failed leaves the record admitted while the hold says locked,
    // or the person admitted without anything having been lifted.
    @Test
    void anAdmissionWhoseLiftFailsLeavesThePersonLockedForTheNextFollow() throws Exception {
        final var project = f.project();
        f.run();
        remove();
        f.run();
        readmit(project);
        f.holdFailing.add("bob");

        catchThrowable(() -> f.run());

        assertThat(locked("bob")).as("the record stays locked").isTrue();
        assertThat(locked("charlie")).as("another person is admitted all the same").isFalse();

        f.holdFailing.clear();
        f.next("d");
        f.run();
        assertThat(locked("bob")).as("the next follow admits").isFalse();
        assertThat(f.holds).doesNotContainKey("bob");
    }

    // Harm: a person admitted while the host is down has their starts go before it is up.
    @Test
    void aPersonNewlyAdmittedDuringADownIsHeld() throws Exception {
        f.run();
        assertThat(run("starts", "hold").code()).isZero();
        final var dora = FollowFixture.project("beta");
        dora.put(
                "members",
                List.of(HostJson.fields("login", "dora", "role", "developer", "locked", false)));
        ((List<Object>) f.answer.get("persons")).add(FollowFixture.card("dora", 4));
        f.answer.put("projects", List.of(f.project(), dora));
        f.next("e");

        f.run();

        assertThat(f.accounts).containsKey("dora");
        assertThat(f.holds.get("dora")).containsExactly("down");
        final int held =
                f.commands.indexOf(
                        f.commands.stream()
                                .filter(a -> a.contains("hold-starts") && a.contains("dora"))
                                .findFirst()
                                .orElseThrow());
        final int linger = f.commands.indexOf(List.of("loginctl", "enable-linger", "dora"));
        assertThat(held).as("held before lingering brings the manager up").isLessThan(linger);
    }

    // Harm: a down waits on a slow admission, and the host goes down with nobody held.
    @Test
    void aHoldDoesNotWaitOnAnAdmissionsSlowStepsBetweenItsHolds() throws Exception {
        f.run();
        final var beta = FollowFixture.project("beta");
        beta.put(
                "members",
                List.of(HostJson.fields("login", "dora", "role", "developer", "locked", false)));
        ((List<Object>) f.answer.get("persons")).add(FollowFixture.card("dora", 4));
        f.answer.put("projects", List.of(f.project(), beta));
        f.next("e");
        final var lingering = new java.util.concurrent.CountDownLatch(1);
        final var release = new java.util.concurrent.CountDownLatch(1);
        f.before =
                argv -> {
                    if (argv.contains("enable-linger") && argv.contains("dora")) {
                        lingering.countDown();
                        try {
                            release.await();
                        } catch (InterruptedException ex) {
                            Thread.currentThread().interrupt();
                        }
                    }
                };
        final Thread admission =
                Thread.ofPlatform()
                        .start(
                                () -> {
                                    try {
                                        f.run();
                                    } catch (Exception ex) {
                                        // The admission's own result is not what this pins.
                                    }
                                });
        try {
            assertThat(lingering.await(60, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            final long start = System.nanoTime();

            final var held = run("starts", "hold");

            assertThat(held.code()).as(held.err()).isZero();
            assertThat((System.nanoTime() - start) / 1_000_000_000L)
                    .as("not held up by the admission")
                    .isLessThan(5);
        } finally {
            release.countDown();
            admission.join(60_000);
        }
        assertThat(f.holds.get("dora"))
                .as("the admission finds the down at its record")
                .containsExactly("down");
    }

    // Harm: a down's hold waits forever on another run of the host's program.
    @Test
    void aHoldWhoseLockIsTakenEndsWithinItsDeadlineAndChangesNobody() throws Exception {
        final var taken = new java.util.concurrent.CountDownLatch(1);
        final var done = new java.util.concurrent.CountDownLatch(1);
        final Thread other =
                Thread.ofPlatform()
                        .start(
                                () -> {
                                    try {
                                        new HostStarts(f.host, f.runtime, f.clock)
                                                .serialized(
                                                        () -> {
                                                            taken.countDown();
                                                            try {
                                                                done.await();
                                                            } catch (InterruptedException ex) {
                                                                Thread.currentThread().interrupt();
                                                            }
                                                            return Boolean.TRUE;
                                                        });
                                    } catch (IOException ex) {
                                        taken.countDown();
                                    }
                                });
        try {
            assertThat(taken.await(30, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            final long start = System.nanoTime();

            final var held = run("starts", "hold");

            assertThat(held.code()).isEqualTo(1);
            assertThat(held.err()).contains("porelo-host: starts hold: the host's starts lock");
            assertThat(held.out()).isEmpty();
            assertThat((System.nanoTime() - start) / 1_000_000_000L).isLessThan(30);
        } finally {
            done.countDown();
            other.join(30_000);
        }
        assertThat(f.holds).as("nobody's hold changed").isEmpty();
        assertThat(f.path(HostStarts.DOWN_FILE)).doesNotExist();
    }
}
