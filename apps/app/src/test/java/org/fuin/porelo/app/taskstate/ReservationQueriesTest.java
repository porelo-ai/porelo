package org.fuin.porelo.app.taskstate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.kernel.TaskIdentity;
import org.fuin.porelo.app.taskstate.ClaimFile.Claim;
import org.fuin.porelo.app.taskstate.ClaimFile.Stage;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests for {@link ReservationQueries}: what the claims answer, and that only the answers a removal
 * acts on take the account name lock.
 */
class ReservationQueriesTest {

    private static final String RESERVED = "porelo-web-x";
    private static final String RETIRED = "porelo-web-y";
    private static final String OTHER = "porelo-api-z";

    @TempDir Path dir;

    private PoreloContext context;
    private ClaimFile claims;
    private final AtomicInteger locks = new AtomicInteger();

    @BeforeEach
    void claims() throws IOException {
        context =
                new PoreloContext(
                                new FakeCommandRunner(),
                                new PoreloPaths(
                                        new XdgPaths(
                                                dir.resolve("config"),
                                                dir.resolve("data"),
                                                dir.resolve("state"),
                                                dir.resolve("run"),
                                                dir),
                                        dir.resolve("bin")),
                                arguments -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
        claims = new ClaimFile(context.paths());
        claims.write(new Claim("web", "x", RESERVED, "a", Stage.RESERVED, "", 0, ""), false);
        claims.write(new Claim("web", "y", RETIRED, "b", Stage.RETIRED, "", 0, ""), false);
        claims.write(new Claim("api", "z", OTHER, "c", Stage.RETIRED, "", 0, ""), false);
    }

    /** Counts each time a query asks for the lock, and runs it as the lock would. */
    private <T> T counted(final TaskReservations.Operation<T> action) throws IOException {
        locks.incrementAndGet();
        return action.run();
    }

    private ReservationQueries queries() {
        return new ReservationQueries(
                context, claims, new StateScan(context.paths()), this::counted);
    }

    @Test
    void theQueriesThatRanWithoutTheLockStillDo() throws IOException {
        final ReservationQueries queries = queries();

        queries.protectedNames();
        queries.owner(RESERVED);
        queries.tasks("web");
        queries.retiredNames("web");
        queries.projects();
        queries.unmade(RESERVED);
        queries.unfinishedNames();
        queries.projectBusy("web");
        queries.projectBusy("web", Set.of(RESERVED));
        queries.goneStarts("web");
        queries.removed(RETIRED);
        queries.retired(RETIRED);

        assertThat(locks)
                .as("the lock asked for by a query that never took it, with no created start")
                .hasValue(0);
    }

    @Test
    void aCreatedStartIsJudgedGoneUnderTheLock() throws IOException {
        final String created = "porelo-web-w";
        claims.write(
                new Claim("web", "w", created, "d", Stage.CREATED, "0123456789ab", 0, ""), false);
        final ReservationQueries queries = queries();

        queries.goneStarts("web");
        assertThat(locks)
                .as("goneStarts asks goneId, under the lock, for a created start")
                .hasValue(1);
    }

    @Test
    void theQueriesARemovalActsOnTakeTheLockEachTime() throws IOException {
        final ReservationQueries queries = queries();

        queries.goneId(RESERVED);
        assertThat(locks).as("goneId").hasValue(1);
        queries.pendingRemoval(RESERVED);
        assertThat(locks).as("pendingRemoval").hasValue(2);
        queries.unmadeNamed("x");
        assertThat(locks).as("unmadeNamed").hasValue(3);
        queries.goneTasks();
        assertThat(locks)
                .as("goneTasks, and goneId again inside it for its one protected name")
                .hasValue(5);
    }

    @Test
    void theReadOnlyQueriesAnswerWhileAnotherThreadHoldsTheLock() throws Exception {
        final TaskReservations reservations = new TaskReservations(context);
        final CountDownLatch held = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        try (var threads = Executors.newFixedThreadPool(2)) {
            final Future<Boolean> holder =
                    threads.submit(
                            () ->
                                    reservations.locked(
                                            () -> {
                                                held.countDown();
                                                try {
                                                    return release.await(30, TimeUnit.SECONDS);
                                                } catch (InterruptedException ex) {
                                                    Thread.currentThread().interrupt();
                                                    return false;
                                                }
                                            }));
            try {
                assertThat(held.await(10, TimeUnit.SECONDS)).as("the lock is held").isTrue();
                final Future<Boolean> answered =
                        threads.submit(
                                () -> {
                                    assertThat(reservations.removed(RETIRED)).isTrue();
                                    assertThat(reservations.retired(RETIRED)).isTrue();
                                    assertThat(reservations.owner(RESERVED))
                                            .isEqualTo(new TaskReservations.Owner("web", "x"));
                                    assertThat(reservations.protectedNames())
                                            .containsExactly(RESERVED);
                                    assertThat(
                                                    TaskReservations.matches(
                                                            context.paths(),
                                                            new TaskIdentity(
                                                                    TaskIdentity.Format.ENCODED,
                                                                    "web",
                                                                    "x",
                                                                    RESERVED,
                                                                    "0123456789ab")))
                                            .isTrue();
                                    assertThat(
                                                    TaskReservations.historical(
                                                            context.paths(), RETIRED))
                                            .isEmpty();
                                    return reservations.holdsLock();
                                });
                assertThat(answered.get(10, TimeUnit.SECONDS))
                        .as("holdsLock inside the queries that run without the lock")
                        .isFalse();
            } finally {
                release.countDown();
            }
            assertThat(holder.get(10, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    void theRetiredNamesAreTheProjectsOwnSorted() throws IOException {
        claims.write(new Claim("web", "w", "porelo-web-a", "d", Stage.RETIRED, "", 0, ""), false);

        assertThat(queries().retiredNames("web")).containsExactly("porelo-web-a", RETIRED);
        assertThat(queries().removed(RESERVED)).as("a reserved claim is no removal").isFalse();
    }

    @Test
    void aReservedStartHoldsItsProjectAndNamesHowToRemoveIt() throws IOException {
        final ReservationQueries queries = queries();

        assertThat(queries.projectBusy("web"))
                .isEqualTo(
                        "task x has an unfinished start; retry it, or remove it with 'porelo task"
                                + " remove "
                                + RESERVED
                                + "'");
        assertThat(queries.projectBusy("web", Set.of(RESERVED))).isNull();
        assertThat(queries.projectBusy("api")).as("only retired claims").isNull();
        assertThat(queries.unfinishedNames()).containsExactly(RESERVED);
        assertThat(queries.goneStarts("web")).as("a reserved start is never gone").isEmpty();
    }

    @Test
    void anUnreadableClaimProtectsItsNameWithoutAnOwner() throws IOException {
        Files.writeString(claims.claim(RESERVED), "{");
        final ReservationQueries queries = queries();

        assertThat(queries.protectedNames()).containsExactly(RESERVED);
        assertThat(queries.owner(RESERVED)).isNull();
        assertThat(queries.tasks("web")).isEmpty();
        assertThat(queries.removed(RESERVED)).isFalse();
    }

    @Test
    void aStartWithNoContainerIsUnmadeAndNoNameIsGone() throws IOException {
        final ReservationQueries queries = queries();

        assertThat(queries.unmade(RESERVED)).isEqualTo(new TaskReservations.Owner("web", "x"));
        assertThat(queries.unmade(RETIRED)).isNull();
        assertThat(queries.unmadeNamed("x")).containsExactly(RESERVED);
        assertThat(queries.goneId(RESERVED)).as("a claim with no id").isNull();
        assertThat(queries.goneTasks()).isEmpty();
    }

    // Harm: a repository a task still pushes to is taken for nobody's and deleted.
    @Test
    void aTaskWorksOnTheRepositoryItsClaimNames() throws IOException {
        final String id = "0123456789ab";
        claim("porelo-web-made", Stage.CREATED, id, 0, "shop");
        claim("porelo-web-elsewhere", Stage.CREATED, id, 0, "docs");
        claim("porelo-web-ended", Stage.RESERVED, "", 0, "shop");
        claim("porelo-web-removed", Stage.RETIRED, id, 0, "shop");
        claim("porelo-web-begun", Stage.RESERVED, "", ProcessHandle.current().pid(), "shop");
        claim("porelo-web-unsaid", Stage.RESERVED, "", ProcessHandle.current().pid(), null);

        assertThat(queries().worksOn("web", "shop"))
                .as("made on it, begun on it, or begun and not said yet")
                .containsExactlyInAnyOrder(
                        "porelo-web-made", "porelo-web-begun", "porelo-web-unsaid");
        assertThat(queries().worksOn("api", "shop")).as("another project").isEmpty();
    }

    @Test
    void aClaimThatDoesNotReadAnswersNothingOfARepository() throws IOException {
        Files.writeString(claims.claim(RESERVED), "{");

        assertThatThrownBy(() -> queries().worksOn("web", "shop")).isInstanceOf(Exception.class);
    }

    private void claim(
            final String name,
            final Stage stage,
            final String id,
            final long pid,
            final String repository)
            throws IOException {
        final String started =
                pid == 0 ? "" : new org.fuin.porelo.core.process.ProcessStarts().of(pid);
        claims.write(
                new Claim(
                        "web",
                        name.substring("porelo-web-".length()),
                        name,
                        "a",
                        stage,
                        id,
                        pid,
                        started,
                        repository == null
                                ? null
                                : new ClaimFile.Branch(repository, "porelo/marker", ""),
                        "",
                        ""),
                false);
    }
}
