package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.fuin.porelo.app.agents.KnownAgents;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.telemetry.Span;
import org.fuin.porelo.telemetry.TelemetryInMemory;
import org.fuin.porelo.testing.DaemonClient;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.testing.RecordedHere;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The daemon's Agents answer starts an agent only when its program is new or changed, so that a
 * window asking again is answered in milliseconds, and never answers an agent that changed as it
 * was.
 */
@SuppressWarnings("unchecked")
class KnownAgentsTest {

    @TempDir Path dir;

    private PoreloContext context;

    private Path packaged;

    @BeforeEach
    void machine() throws Exception {
        machine("polling=0.1");
    }

    /** The machine under the factors given: a polling factor of 0.1 makes the window a second. */
    private void machine(final String factors) throws Exception {
        packaged = dir.resolve("packaged");
        final XdgPaths xdg =
                XdgPaths.of(
                        variable ->
                                switch (variable) {
                                    case "XDG_CONFIG_HOME" -> dir.resolve("config").toString();
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        // The shorter way to the agents' sockets, so they fit the Unix limit wherever the
        // checkout lies.
        context =
                new PoreloContext(
                                new FakeCommandRunner(),
                                new PoreloPaths(
                                        new XdgPaths(
                                                xdg.config(),
                                                xdg.data(),
                                                xdg.state(),
                                                org.fuin.porelo.app.testsupport.SocketPaths
                                                        .shortest(xdg.runtime()),
                                                xdg.home()),
                                        dir.resolve("bin"),
                                        dir.resolve("hooks"),
                                        packaged),
                                arguments -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN)
                        .withLimits(org.fuin.porelo.wire.LimitFactors.parse(factors));
        Files.createDirectories(context.paths().xdg().runtime());
    }

    private interface Calls {
        void with(DaemonClient client) throws Exception;
    }

    private void serving(final Calls calls) throws Exception {
        try (DaemonSocket server = PoreloDaemon.serving(context, dir.resolve("porelod.sock"))) {
            Thread.ofVirtual().start(server);
            try (DaemonClient client = new DaemonClient(server.socket())) {
                calls.with(client);
            }
        }
    }

    private interface Known {
        void with(KnownAgents known, DaemonClient client) throws Exception;
    }

    /** Serves with a holder the test sees, closed after it. */
    private void serving(final Known calls) throws Exception {
        try (KnownAgents known = new KnownAgents(context);
                DaemonSocket server =
                        PoreloDaemon.servingKnown(context, dir.resolve("porelod.sock"), known)) {
            Thread.ofVirtual().start(server);
            try (DaemonClient client = new DaemonClient(server.socket())) {
                calls.with(known, client);
            } finally {
                known.close();
                known.reading().get(1, TimeUnit.MINUTES);
            }
        }
    }

    /** Waits until a held start began, which a scan or a reading made. */
    private void began(final String name) throws Exception {
        final long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (serves(name) == 0) {
            assertThat(System.nanoTime()).as("%s began its start", name).isLessThan(until);
            Thread.sleep(20);
        }
    }

    private Path definition(final String name) {
        return context.paths().xdg().data().resolve("adapters").resolve(name + ".yaml");
    }

    private static Map<String, Object> agents(final DaemonClient client) throws Exception {
        return client.call("Agents", Map.of());
    }

    private static List<String> names(final Map<String, Object> reply) {
        return ((List<Map<String, Object>>) reply.get("agents"))
                .stream().map(agent -> (String) agent.get("name")).toList();
    }

    private long serves(final String name) throws Exception {
        return CountedAgent.count(context, name, "serve");
    }

    @Test
    void aSecondCallStartsNoAgentAndAnswersTheSame() throws Exception {
        // Prevents every call starting each agent anew, which kept a window waiting seconds.
        CountedAgent.installed(context, "counted", false);
        serving(
                client -> {
                    final Map<String, Object> first = agents(client);
                    final Map<String, Object> second = agents(client);

                    assertThat(serves("counted"))
                            .as("started once, by the first call")
                            .isEqualTo(1);
                    assertThat(second).as("the same answer").isEqualTo(first);
                    assertThat(names(second)).containsExactly("counted");
                });
    }

    @Test
    void aTouchedProgramIsStartedAgain() throws Exception {
        // Prevents a program updated in place being answered as the one that ran before.
        final Path program = CountedAgent.installed(context, "counted", false);
        serving(
                client -> {
                    agents(client);
                    Files.setLastModifiedTime(
                            program,
                            FileTime.fromMillis(
                                    Files.getLastModifiedTime(program).toMillis() + 2_000));
                    agents(client);

                    assertThat(serves("counted")).as("started again for its change").isEqualTo(2);
                });
    }

    @Test
    void aProgramReplacedBySameSizeAndTimeIsStartedAgain() throws Exception {
        // Prevents a package that replaced the program with one of the same size and time, as a
        // reproducible build makes, being answered as the old one.
        final Path program = CountedAgent.installed(context, "counted", false);
        serving(
                client -> {
                    agents(client);
                    final FileTime time = Files.getLastModifiedTime(program);
                    final Object file = Files.readAttributes(program, "unix:ino").get("ino");
                    final Path replacement = program.resolveSibling("adapter.new");
                    Files.copy(program, replacement);
                    Files.setPosixFilePermissions(
                            replacement, PosixFilePermissions.fromString("rwx------"));
                    Files.setLastModifiedTime(replacement, time);
                    Files.move(replacement, program, StandardCopyOption.REPLACE_EXISTING);
                    assertThat(Files.getLastModifiedTime(program)).isEqualTo(time);
                    assertThat(Files.readAttributes(program, "unix:ino").get("ino"))
                            .as("another file")
                            .isNotEqualTo(file);
                    agents(client);

                    assertThat(serves("counted"))
                            .as("the replaced file is another program, started")
                            .isEqualTo(2);
                });
    }

    @Test
    void anAgentInstalledSinceIsInTheNextAnswer() throws Exception {
        // Prevents an agent installed while the daemon runs being missing until a restart.
        CountedAgent.installed(context, "counted", false);
        serving(
                client -> {
                    assertThat(names(agents(client))).containsExactly("counted");
                    CountedAgent.installed(context, "added", false);

                    assertThat(names(agents(client))).containsExactly("added", "counted");
                    assertThat(serves("counted")).as("the unchanged one is not").isEqualTo(1);
                });
    }

    @Test
    void anAgentRemovedSinceIsNotInTheNextAnswer() throws Exception {
        // Prevents a removed agent being offered to a start that would fail on it.
        CountedAgent.installed(context, "counted", false);
        final Path gone = CountedAgent.installed(context, "gone", false);
        serving(
                client -> {
                    assertThat(names(agents(client))).containsExactly("counted", "gone");
                    Files.delete(gone);

                    assertThat(names(agents(client))).containsExactly("counted");
                });
    }

    @Test
    void tenConcurrentCallsOnAFreshDaemonStartTheAgentOnce() throws Exception {
        // Prevents a window's burst of calls at its start starting every agent once per call.
        CountedAgent.installed(context, "counted", false);
        serving(
                client -> {
                    final ExecutorService pool = Executors.newFixedThreadPool(10);
                    try {
                        final List<Callable<Map<String, Object>>> calls = new ArrayList<>();
                        for (int i = 0; i < 10; i++) {
                            calls.add(
                                    () -> {
                                        try (DaemonClient own =
                                                new DaemonClient(dir.resolve("porelod.sock"))) {
                                            return agents(own);
                                        }
                                    });
                        }
                        for (final Future<Map<String, Object>> answer : pool.invokeAll(calls)) {
                            assertThat(names(answer.get(1, TimeUnit.MINUTES)))
                                    .containsExactly("counted");
                        }
                    } finally {
                        pool.shutdownNow();
                    }

                    assertThat(serves("counted")).as("started once for all ten").isEqualTo(1);
                });
    }

    @Test
    void aRefusedAgentStaysRefusedAndIsAskedAgainOnlyOnceItsProgramChanged() throws Exception {
        // Prevents an agent that will not start being started, and failing, on every call.
        final Path program = CountedAgent.installed(context, "counted", false);
        final Path refuse =
                context.paths().xdg().data().resolve("adapters").resolve("counted.yaml.refuse");
        Files.writeString(refuse, "");
        serving(
                client -> {
                    final Map<String, Object> refused = agents(client);
                    final Map<String, Object> again = agents(client);

                    assertThat((Map<String, Object>) refused.get("failures"))
                            .containsKey("counted");
                    assertThat(again.get("failures")).isEqualTo(refused.get("failures"));
                    assertThat(serves("counted")).as("asked once").isEqualTo(1);

                    Files.delete(refuse);
                    Files.setLastModifiedTime(
                            program,
                            FileTime.fromMillis(
                                    Files.getLastModifiedTime(program).toMillis() + 2_000));
                    final Map<String, Object> changed = agents(client);
                    assertThat(names(changed)).containsExactly("counted");
                    assertThat((Map<String, Object>) changed.get("failures")).isEmpty();
                });
    }

    @Test
    void readingsInABurstAreOneAfterTheWindowAndASignInShowsAfterItAndOneCall() throws Exception {
        // Prevents a window polling Agents restarting every agent once per poll, and a sign-in
        // made meanwhile never showing.
        machine("polling=0.5");
        CountedAgent.installed(context, "counted", true);
        serving(
                (known, client) -> {
                    assertThat(found(agents(client))).isEqualTo("NOT_SIGNED_IN");
                    known.reading().get(1, TimeUnit.MINUTES);
                    assertThat(serves("counted")).as("the scan and the first reading").isEqualTo(2);
                    Files.writeString(Path.of(definition("counted") + ".finds"), "SIGNED_IN");

                    for (int call = 0; call < 5; call++) {
                        assertThat(found(agents(client)))
                                .as("as the reading before found it")
                                .isEqualTo("NOT_SIGNED_IN");
                    }
                    assertThat(serves("counted"))
                            .as(
                                    "an agent with a directory of its own: no call within the window"
                                            + " starts it")
                            .isEqualTo(2);
                    known.reading().get(1, TimeUnit.MINUTES);
                    assertThat(serves("counted"))
                            .as("one reading after the window, for the five calls")
                            .isEqualTo(3);

                    final Map<String, Object> after = agents(client);
                    assertThat(found(after)).isEqualTo("SIGNED_IN");
                    assertThat(
                                    ((List<Map<String, Object>>) after.get("agents"))
                                            .getFirst()
                                            .get("foundProvider"))
                            .isEqualTo("alpha");
                });
    }

    @Test
    void aDescribeThatTimedOutIsAskedAgainByTheNextCall() throws Exception {
        // Prevents an agent that was slow once being answered as refused until its program
        // changes. Asked of the holder alone: the daemon's other parts describe adapters too.
        CountedAgent.installed(context, "counted", false);
        Files.writeString(Path.of(definition("counted") + ".hang-once"), "");
        try (KnownAgents known = new KnownAgents(context)) {
            assertThat(known.current().failures()).containsKey("counted");
            assertThat(CountedAgent.count(context, "counted", "describe")).isEqualTo(1);

            final KnownAgents.Snapshot again = known.current();
            assertThat(again.agents())
                    .extracting(KnownAgents.Agent::name)
                    .containsExactly("counted");
            assertThat(again.failures()).isEmpty();
        }
    }

    @Test
    void aNameTwoProgramsSayIsTheFirstOnesAndTheOtherIsRefusedAsTheCommandLineHasIt()
            throws Exception {
        // Prevents two entries of one name, which a window keys by name, and the daemon and the
        // command line naming different winners.
        for (final String name : List.of("first", "second")) {
            CountedAgent.installed(context, name, false);
            Files.writeString(Path.of(definition(name) + ".serve-as"), "shared");
        }
        serving(
                client -> {
                    final Map<String, Object> reply = agents(client);

                    assertThat(names(reply)).containsExactly("shared");
                    assertThat(
                                    ((List<Map<String, Object>>) reply.get("agents"))
                                            .getFirst()
                                            .get("from"))
                            .isEqualTo(
                                    definition("first").resolveSibling("first/adapter").toString());
                    assertThat((Map<String, Object>) reply.get("failures"))
                            .containsOnlyKeys("second");
                    try (org.fuin.porelo.agent.api.InstalledAgents installed = context.agents()) {
                        assertThat(installed.names()).containsExactly("shared");
                        assertThat(installed.require("shared").executable().toString())
                                .endsWith("first/adapter");
                        assertThat(installed.failures()).isEqualTo(reply.get("failures"));
                    }
                });
    }

    @Test
    void aProgramRewrittenInPlaceWithItsSizeAndTimeRestoredIsStartedAgain() throws Exception {
        // Prevents a copy that keeps the time (cp -p) over the same file being answered as the
        // program that ran before.
        final Path program = CountedAgent.installed(context, "counted", false);
        serving(
                client -> {
                    agents(client);
                    final FileTime time = Files.getLastModifiedTime(program);
                    final Object file = Files.readAttributes(program, "unix:ino").get("ino");
                    Files.writeString(program, CountedAgent.program(definition("counted"), "b"));
                    Files.setLastModifiedTime(program, time);
                    assertThat(Files.readAttributes(program, "unix:ino").get("ino"))
                            .as("the same file")
                            .isEqualTo(file);
                    assertThat(Files.size(program))
                            .isEqualTo(CountedAgent.program(definition("counted"), "a").length());
                    agents(client);

                    assertThat(serves("counted")).as("rewritten, started again").isEqualTo(2);
                });
    }

    @Test
    void aModeChangeIsStartedAgain() throws Exception {
        // Prevents a program made runnable or refused by its mode being answered as it was.
        final Path program = CountedAgent.installed(context, "counted", false);
        serving(
                client -> {
                    agents(client);
                    Files.setPosixFilePermissions(
                            program, PosixFilePermissions.fromString("rwxr-x---"));
                    agents(client);

                    assertThat(serves("counted")).isEqualTo(2);
                });
    }

    @Test
    void anAccountsCopyShadowsThePackagedOneWhileItIsThere() throws Exception {
        // Prevents the packaged agent answered after the person installed their own, or theirs
        // after they removed it.
        CountedAgent.installed(context, packaged, "counted", false);
        serving(
                client -> {
                    final Path packagedProgram = packaged.resolve("counted").resolve("adapter");
                    Map<String, Object> reply = agents(client);
                    assertThat(from(reply)).isEqualTo(packagedProgram.toString());
                    assertThat(reply.get("shadowed")).isEqualTo(List.of());

                    final Path own = CountedAgent.installed(context, "counted", false);
                    reply = agents(client);
                    assertThat(from(reply)).isEqualTo(own.toString());
                    assertThat(reply.get("shadowed"))
                            .isEqualTo(
                                    List.of(
                                            Map.of(
                                                    "path",
                                                    packagedProgram.toString(),
                                                    "usedInstead",
                                                    own.toString())));

                    Files.delete(own);
                    Files.delete(own.getParent());
                    reply = agents(client);
                    assertThat(from(reply)).isEqualTo(packagedProgram.toString());
                    assertThat(reply.get("shadowed")).isEqualTo(List.of());
                });
    }

    @Test
    void aChangeLandingDuringAScanIsSeenByTheCallThatWaitedForIt() throws Exception {
        // Prevents a call that waited for a scan answering a program changed while it ran as it
        // was.
        final Path alpha = CountedAgent.installed(context, "alpha", false);
        CountedAgent.installed(context, "beta", false);
        Files.writeString(Path.of(definition("beta") + ".gate"), "");
        final ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            serving(
                    client -> {
                        final Future<Map<String, Object>> first = pool.submit(() -> call());
                        // The scan looked at the programs and holds in beta's start.
                        began("beta");
                        Files.setLastModifiedTime(
                                alpha,
                                FileTime.fromMillis(
                                        Files.getLastModifiedTime(alpha).toMillis() + 2_000));
                        final Future<Map<String, Object>> waited = pool.submit(() -> call());
                        Thread.sleep(500);
                        Files.writeString(Path.of(definition("beta") + ".go"), "");

                        assertThat(names(first.get(1, TimeUnit.MINUTES)))
                                .containsExactly("alpha", "beta");
                        assertThat(names(waited.get(1, TimeUnit.MINUTES)))
                                .containsExactly("alpha", "beta");
                        assertThat(serves("alpha")).as("started again for its change").isEqualTo(2);
                        assertThat(serves("beta")).as("not changed").isEqualTo(1);
                    });
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void aReadingThatEndedDuringAScanIsKept() throws Exception {
        // Prevents a scan putting back what an agent found before a reading that ran beside it.
        CountedAgent.installed(context, "alpha", true);
        final ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            serving(
                    (known, client) -> {
                        assertThat(found(agents(client))).isEqualTo("NOT_SIGNED_IN");
                        known.reading().get(1, TimeUnit.MINUTES);
                        Files.writeString(Path.of(definition("alpha") + ".finds"), "SIGNED_IN");
                        CountedAgent.installed(context, "beta", false);
                        Files.writeString(Path.of(definition("beta") + ".gate"), "");

                        final Future<Map<String, Object>> scanning = pool.submit(() -> call());
                        began("beta");
                        known.readAgain();
                        known.reading().get(1, TimeUnit.MINUTES);
                        Files.writeString(Path.of(definition("beta") + ".go"), "");

                        final Map<String, Object> reply = scanning.get(1, TimeUnit.MINUTES);
                        assertThat(names(reply)).containsExactly("alpha", "beta");
                        assertThat(found(reply))
                                .as("what the reading found, not what the scan began from")
                                .isEqualTo("SIGNED_IN");
                    });
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void aReadingIsInNoCallersTraceSinceItServesLaterCallersToo() throws Exception {
        // Harm: the programs a later caller had started are shown as steps of the first one's call.
        machine("polling=0.1");
        CountedAgent.installed(context, "counted", true);
        try (KnownAgents known = new KnownAgents(context);
                RecordedHere recorded = new RecordedHere()) {
            known.current();
            final int before = recorded.spans().size();
            final String asking;
            try (Span span = recorded.span()) {
                asking = String.valueOf(span.trace()).split("-")[1];
                known.readAgain();
            }
            known.reading().get(1, TimeUnit.MINUTES);

            assertThat(serves("counted")).as("the scan and the reading").isEqualTo(2);
            assertThat(recorded.spans().stream().skip(before))
                    .filteredOn(span -> !span.name().equals("work"))
                    .as("the reading's calls to the agent")
                    .isNotEmpty()
                    .extracting(TelemetryInMemory.FinishedSpan::traceId)
                    .doesNotContain(asking);
        }
    }

    @Test
    void aFillStartsEachAgentOnceAndTheFirstCallStartsNone() throws Exception {
        // Prevents the first call after the daemon's start waiting for every agent.
        CountedAgent.installed(context, "counted", false);
        serving(
                (known, client) -> {
                    known.fill().get(1, TimeUnit.MINUTES);
                    assertThat(serves("counted")).as("started by the fill").isEqualTo(1);

                    assertThat(names(agents(client))).containsExactly("counted");
                    assertThat(serves("counted")).as("not by the call").isEqualTo(1);
                });
    }

    @Test
    void aFillThatFailsSaysSoOnceAndTheFirstCallReadsAgain() throws Exception {
        // Prevents a daemon whose start could not read the agents saying nothing about it.
        Files.createDirectories(context.paths().xdg().data());
        Files.writeString(context.paths().xdg().data().resolve("adapters"), "not a directory");
        final List<String> said = new java.util.concurrent.CopyOnWriteArrayList<>();
        try (KnownAgents known = new KnownAgents(context, said::add)) {
            known.fill().get(1, TimeUnit.MINUTES);

            assertThat(said).singleElement().asString().contains("could not be read at the start");
            org.assertj.core.api.Assertions.assertThatThrownBy(known::current)
                    .as("the call reads again, and fails loud")
                    .isInstanceOf(RuntimeException.class);
            assertThat(said).hasSize(1);
        }
    }

    @Test
    void signInsAreAnsweredFromTheAgentsKnownWithoutStartingThem() throws Exception {
        // Prevents a batch start's sign-in question starting every agent.
        CountedAgent.installed(context, "counted", false);
        serving(
                client -> {
                    agents(client);
                    final Map<String, Object> signIns = client.call("AgentSignIns", Map.of());

                    assertThat((List<Map<String, Object>>) signIns.get("signIns"))
                            .singleElement()
                            .satisfies(row -> assertThat(row).containsEntry("agent", "counted"));
                    assertThat(serves("counted")).isEqualTo(1);
                });
    }

    @Test
    void aClosedHolderEndsItsWaitingReadingAndStartsNothing() throws Exception {
        // Prevents a stopping daemon leaving a reading that starts agents after it.
        machine("polling=1");
        CountedAgent.installed(context, "counted", true);
        serving(
                (known, client) -> {
                    agents(client);
                    known.reading().get(1, TimeUnit.MINUTES);
                    agents(client);
                    assertThat(known.reading()).as("waits ten seconds for its window").isNotDone();

                    known.close();
                    known.reading().get(2, TimeUnit.SECONDS);
                    known.readAgain();
                    assertThat(known.reading()).as("none after the close").isDone();
                    assertThat(serves("counted")).as("the scan and the first reading").isEqualTo(2);
                });
    }

    private Map<String, Object> call() throws Exception {
        try (DaemonClient own = new DaemonClient(dir.resolve("porelod.sock"))) {
            return agents(own);
        }
    }

    private static String from(final Map<String, Object> reply) {
        return (String) ((List<Map<String, Object>>) reply.get("agents")).getFirst().get("from");
    }

    private static String found(final Map<String, Object> reply) {
        return (String) ((List<Map<String, Object>>) reply.get("agents")).getFirst().get("found");
    }
}
