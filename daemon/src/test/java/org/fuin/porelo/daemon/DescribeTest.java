package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.fuin.porelo.app.MachineReadiness;
import org.fuin.porelo.app.MachineReadiness.Footing;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.app.task.TaskControl;
import org.fuin.porelo.app.vault.Probe;
import org.fuin.porelo.contracts.base.Contract;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.contracts.daemon.taskcontrol.TaskControlContract;
import org.fuin.porelo.contracts.http.ContractRoutes;
import org.fuin.porelo.contracts.http.Handler;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.runtime.TestRuntimes;
import org.fuin.porelo.runtime.container.Guarantee;
import org.fuin.porelo.runtime.container.RuntimeFactory;
import org.fuin.porelo.shield.EgressEnforcement;
import org.fuin.porelo.testing.DaemonClient;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Tests that {@code Describe} names what this daemon offers and protects a task with, and never a
 * protection it did not read.
 */
class DescribeTest {

    private static final Duration DEADLINE = Duration.ofSeconds(10);

    @TempDir Path dir;

    /** Every footing answers OK, as on a machine with everything a task needs. */
    private static List<Probe> ok(final Footing footing) {
        return List.of(Probe.ok(footing.name(), "there"));
    }

    @Test
    void aGuaranteeTheRuntimeDoesNotKeepIsNotNamedAndNothingElseChanges() {
        final List<String> full = Offers.protections(context(), DescribeTest::ok, DEADLINE);
        final List<String> lacking =
                Offers.protections(
                        context(TestRuntimes.lacking(Guarantee.PROCESS_LIMIT)),
                        DescribeTest::ok,
                        DEADLINE);

        assertThat(full).as("over podman, every word").isEqualTo(Offers.words());
        assertThat(lacking).doesNotContain("process_limit");
        final List<String> rest = new ArrayList<>(full);
        rest.remove("process_limit");
        assertThat(lacking).as("nothing else changes").isEqualTo(rest);
    }

    @Test
    void withoutNftOrNsenterNoWordIsNamed() {
        // The hook that loads a task's firewall runs both and refuses the container without them
        // (NftHook): every start is refused there, as for podman, the hooks, pasta and OpenSSH.
        final List<String> with = Offers.protections(context(), readingEnforcement(), DEADLINE);
        runner.missing("nft");
        final List<String> withoutNft =
                Offers.protections(context(), readingEnforcement(), DEADLINE);
        runner = fixtures();
        runner.missing("nsenter");
        final List<String> withoutNsenter =
                Offers.protections(context(), readingEnforcement(), DEADLINE);

        assertThat(with).as("everything answers").isEqualTo(Offers.words());
        assertThat(withoutNft).isEmpty();
        assertThat(withoutNsenter).isEmpty();
    }

    @Test
    void aResolverThatCannotFillTheSetsLeavesOutTheBlockAlone() {
        // A dnsmasq without nftset refuses no start: its hook fails soft (SupervisorHook).
        runner = fixtures().answering("dnsmasq-of-the-test", "Compile time options: IPv6");

        final List<String> expected = new ArrayList<>(Offers.words());
        expected.remove(Offers.EGRESS_ENFORCED);
        assertThat(Offers.protections(context(), readingEnforcement(), DEADLINE))
                .isEqualTo(expected);
    }

    @ParameterizedTest
    @EnumSource(Footing.class)
    void aFootingThatIsNotOkLeavesOutTheWordsThatRestOnIt(final Footing failing) {
        for (final Probe.State state :
                List.of(Probe.State.DEGRADED, Probe.State.UNKNOWN, Probe.State.MISSING)) {
            final List<String> named =
                    Offers.protections(
                            context(),
                            footing ->
                                    footing == failing
                                            ? List.of(
                                                    Probe.ok("first", "there"),
                                                    new Probe("second", state, "less", "act"))
                                            : ok(footing),
                            DEADLINE);
            final List<String> expected = new ArrayList<>(Offers.words());
            switch (failing) {
                case PODMAN, HOOKS, PASTA, ROOTLESS_NETWORK, OPENSSH, ENFORCEMENT_PROGRAMS ->
                        expected.clear();
                case RESOLVER_SETS -> expected.remove(Offers.EGRESS_ENFORCED);
                case GIT -> expected.remove(Offers.GATE);
            }
            assertThat(named).as("%s %s", failing, state).isEqualTo(expected);
        }
    }

    @Test
    void aProbeThatCannotRunOrAnswersNothingIsNoYes() {
        assertThat(
                        Offers.protections(
                                context(),
                                footing -> {
                                    if (footing == Footing.GIT) {
                                        throw new IllegalStateException("could not run");
                                    }
                                    return footing == Footing.RESOLVER_SETS
                                            ? List.of()
                                            : ok(footing);
                                },
                                DEADLINE))
                .doesNotContain(Offers.GATE, Offers.EGRESS_ENFORCED)
                .contains(Offers.CREDENTIALS_OUTSIDE);
    }

    @Test
    void aRuntimeThatTellsNoProcessOfItsTasksNamesNothing() {
        // Every start is refused there, so nothing is kept for a task that runs here now.
        assertThat(
                        Offers.protections(
                                context(TestRuntimes.withoutProcesses()),
                                DescribeTest::ok,
                                DEADLINE))
                .isEmpty();
    }

    @Test
    void aProbePastTheDeadlineLeavesItsWordOutAndTheAnswerDoesNotWaitForIt() {
        final long started = System.nanoTime();
        final List<String> named =
                Offers.protections(
                        context(),
                        footing -> {
                            if (footing == Footing.GIT) {
                                try {
                                    Thread.sleep(Duration.ofSeconds(30));
                                } catch (final InterruptedException ex) {
                                    Thread.currentThread().interrupt();
                                }
                            }
                            return ok(footing);
                        },
                        Duration.ofMillis(300));
        final Duration took = Duration.ofNanos(System.nanoTime() - started);

        assertThat(took).isLessThan(Duration.ofSeconds(5));
        final List<String> expected = new ArrayList<>(Offers.words());
        expected.remove(Offers.GATE);
        assertThat(named).isEqualTo(expected);
    }

    @Test
    void aReadingIsAnsweredAgainForItsAgeAndReadAnewAfter() {
        final long[] now = {0};
        final int[] read = {0};
        final Offers.Kept kept =
                new Offers.Kept(
                        () -> now[0],
                        Duration.ofSeconds(30),
                        DEADLINE,
                        footing -> {
                            if (footing == Footing.PODMAN) {
                                read[0]++;
                            }
                            // By the clock: the footings are read side by side, in no order.
                            return now[0] > 0 && footing == Footing.GIT
                                    ? List.of(Probe.missing("git", "gone", "install git"))
                                    : ok(footing);
                        });

        final Set<Footing> first = kept.held();
        now[0] = Duration.ofSeconds(29).toNanos();
        final Set<Footing> again = kept.held();
        now[0] = Duration.ofSeconds(30).toNanos();
        final Set<Footing> anew = kept.held();

        assertThat(first).containsExactlyInAnyOrder(Footing.values());
        assertThat(again).as("within its age, not read again").isEqualTo(first);
        assertThat(anew).as("read anew once it is as old").doesNotContain(Footing.GIT);
        assertThat(read[0]).isEqualTo(2);
        assertThat(Offers.KEPT).as("the contract's 30 seconds").isEqualTo(Duration.ofSeconds(30));
        assertThat(described()).contains("answered again for 30 seconds");
    }

    @Test
    void aReadingCutByItsDeadlineAnswersThatCallOnlyAndTheNextReadsAgain() {
        final AtomicInteger read = new AtomicInteger();
        final Offers.Kept kept =
                new Offers.Kept(
                        () -> 0,
                        Duration.ofSeconds(30),
                        Duration.ofMillis(300),
                        footing -> {
                            if (footing == Footing.PODMAN && read.incrementAndGet() == 1) {
                                return ok(footing);
                            }
                            if (footing == Footing.RESOLVER_SETS && read.get() == 1) {
                                try {
                                    Thread.sleep(Duration.ofSeconds(30));
                                } catch (final InterruptedException ex) {
                                    Thread.currentThread().interrupt();
                                }
                            }
                            return ok(footing);
                        });

        final Set<Footing> cut = kept.held();
        final Set<Footing> again = eventually(kept, read, 2);

        assertThat(cut).doesNotContain(Footing.RESOLVER_SETS, Footing.GIT);
        assertThat(again).as("read again, in whole").containsExactlyInAnyOrder(Footing.values());
    }

    @Test
    void aProbeThatIgnoresItsInterruptStartsNoSecondReadingAndNoNextProbe() throws Exception {
        final AtomicInteger read = new AtomicInteger();
        final AtomicInteger next = new AtomicInteger();
        final CountDownLatch release = new CountDownLatch(1);
        final Offers.Kept kept =
                new Offers.Kept(
                        () -> 0,
                        Duration.ofSeconds(30),
                        Duration.ofMillis(300),
                        footing -> {
                            if (footing == Footing.PODMAN) {
                                read.incrementAndGet();
                            }
                            if (footing == Footing.GIT) {
                                next.incrementAndGet();
                            }
                            if (footing == Footing.RESOLVER_SETS && read.get() == 1) {
                                // Deaf to its interrupt, as a stuck external program can be.
                                boolean released = false;
                                while (!released) {
                                    try {
                                        released = release.await(1, TimeUnit.MINUTES);
                                    } catch (final InterruptedException ex) {
                                        // Ignored on purpose.
                                    }
                                }
                            }
                            return ok(footing);
                        });

        final Set<Footing> first = kept.held();
        final Set<Footing> second = kept.held();

        assertThat(first).doesNotContain(Footing.RESOLVER_SETS);
        assertThat(second)
                .as("the reading still running is not doubled; this call fails closed")
                .doesNotContain(Footing.RESOLVER_SETS, Footing.GIT);
        assertThat(read.get()).as("no second reading").isEqualTo(1);

        release.countDown();
        final Set<Footing> after = eventually(kept, read, 2);
        assertThat(after).containsExactlyInAnyOrder(Footing.values());
        assertThat(next.get())
                .as("the deaf reading started no probe after its deadline")
                .isEqualTo(1);
    }

    @Test
    void callsInParallelShareOneReading() throws Exception {
        final AtomicInteger read = new AtomicInteger();
        final Offers.Kept kept =
                new Offers.Kept(
                        () -> 0,
                        Duration.ofSeconds(30),
                        DEADLINE,
                        footing -> {
                            if (footing == Footing.PODMAN) {
                                read.incrementAndGet();
                                try {
                                    Thread.sleep(Duration.ofMillis(100));
                                } catch (final InterruptedException ex) {
                                    Thread.currentThread().interrupt();
                                }
                            }
                            return ok(footing);
                        });
        final List<java.util.concurrent.Future<Set<Footing>>> answers = new ArrayList<>();
        try (java.util.concurrent.ExecutorService callers =
                java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < 8; i++) {
                answers.add(callers.submit(kept::held));
            }
        }

        for (final java.util.concurrent.Future<Set<Footing>> answer : answers) {
            assertThat(answer.get()).containsExactlyInAnyOrder(Footing.values());
        }
        assertThat(read.get()).as("one reading for all of them").isEqualTo(1);
    }

    @Test
    void anInterruptedCallerAnswersNothingAndItsReadingIsNotKept() throws Exception {
        final AtomicInteger read = new AtomicInteger();
        final CountDownLatch entered = new CountDownLatch(1);
        final Offers.Kept kept =
                new Offers.Kept(
                        () -> 0,
                        Duration.ofSeconds(30),
                        DEADLINE,
                        footing -> {
                            if (footing == Footing.PODMAN) {
                                read.incrementAndGet();
                            }
                            if (footing == Footing.HOOKS && read.get() == 1) {
                                entered.countDown();
                                try {
                                    Thread.sleep(Duration.ofSeconds(30));
                                } catch (final InterruptedException ex) {
                                    Thread.currentThread().interrupt();
                                    throw new IllegalStateException("interrupted", ex);
                                }
                            }
                            return ok(footing);
                        });
        final java.util.concurrent.atomic.AtomicReference<Set<Footing>> answered =
                new java.util.concurrent.atomic.AtomicReference<>();
        final java.util.concurrent.atomic.AtomicBoolean stillInterrupted =
                new java.util.concurrent.atomic.AtomicBoolean();
        final Thread caller =
                Thread.ofVirtual()
                        .start(
                                () -> {
                                    answered.set(kept.held());
                                    stillInterrupted.set(Thread.currentThread().isInterrupted());
                                });
        assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
        caller.interrupt();
        caller.join(Duration.ofSeconds(10));

        assertThat(answered.get()).as("an interrupted call names nothing").isEmpty();
        assertThat(stillInterrupted.get()).as("its interrupt is kept").isTrue();
        assertThat(eventually(kept, read, 2))
                .as("the next call reads again")
                .containsExactlyInAnyOrder(Footing.values());
    }

    /** Asks until a reading of the given number has answered, for ten seconds at the most. */
    private static Set<Footing> eventually(
            final Offers.Kept kept, final AtomicInteger read, final int reading) {
        final long until = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        Set<Footing> held = kept.held();
        while (read.get() < reading && System.nanoTime() < until) {
            try {
                Thread.sleep(50);
            } catch (final InterruptedException ex) {
                Thread.currentThread().interrupt();
                break;
            }
            held = kept.held();
        }
        assertThat(read.get()).as("reading %d began", reading).isGreaterThanOrEqualTo(reading);
        return held;
    }

    @Test
    void theWordOfAGuaranteeIsItsNameInLowerCase() {
        final Map<Guarantee, String> words = new LinkedHashMap<>();
        words.put(Guarantee.KEEPS_WORK_OVER_STOP, "keeps_work_over_stop");
        words.put(Guarantee.NO_NEW_PRIVILEGES, "no_new_privileges");
        words.put(Guarantee.CAPABILITIES_DROPPED, "capabilities_dropped");
        words.put(Guarantee.PRIVATE_NETWORK, "private_network");
        words.put(Guarantee.REAPING_INIT, "reaping_init");
        words.put(Guarantee.MEMORY_LIMIT, "memory_limit");
        words.put(Guarantee.PROCESSOR_LIMIT, "processor_limit");
        words.put(Guarantee.PROCESS_LIMIT, "process_limit");

        assertThat(words.keySet()).as("every guarantee").containsExactly(Guarantee.values());
        words.forEach((guarantee, word) -> assertThat(Offers.word(guarantee)).isEqualTo(word));
        assertThat(Offers.words())
                .containsExactlyElementsOf(
                        concat(
                                words.values(),
                                List.of("egress_enforced", "credentials_outside", "gate")));
    }

    @Test
    void theContractsWordsAreExactlyTheGuaranteesAndPorelosOwnAndEachCanBeAnswered() {
        final List<String> described = new ArrayList<>();
        final Matcher entry =
                Pattern.compile("(?m)(?:^|\s)\"([a-z]+(?:_[a-z]+)*)\": ").matcher(described());
        while (entry.find()) {
            described.add(entry.group(1));
        }

        assertThat(described)
                .as("no stale, extra or repeated word, and none missing")
                .doesNotHaveDuplicates()
                .containsExactlyInAnyOrderElementsOf(Offers.words());
        assertThat(Offers.protections(context(), DescribeTest::ok, DEADLINE))
                .as("each word of the contract can be answered")
                .containsExactlyInAnyOrderElementsOf(described);
    }

    @Test
    void describeIsTheCoresAndNotOfferedToAnMcpClient() {
        assertThat(TaskControlContract.CONTRACT.function("TaskControl").calls())
                .contains("Describe");
        assertThat(McpMethods.NEVER).contains("Describe");
    }

    @Test
    void overTheDaemonsRegistrationEveryFunctionIsNamed() {
        assertThat(Offers.functions(registered()))
                .as("SignFor, which the person's socket does not carry, is not counted")
                .containsExactly(
                        "TaskControl",
                        "TaskFiles",
                        "TaskReports",
                        "TaskHistory",
                        "TaskCertificates",
                        "TaskCare",
                        "Projects",
                        "Egress",
                        "Vault",
                        "Gate",
                        "Agents",
                        "Messaging",
                        "Machine",
                        "Events");
    }

    @Test
    void aFunctionWithOneCallNotServedIsNotNamedAndNoOtherChanges() {
        final List<ContractRoutes> registered = registered();
        final List<String> all = Offers.functions(registered);

        for (final ContractRoutes lacking : registered) {
            final String call = lacking.routes().iterator().next().operation().call();
            final List<ContractRoutes> less =
                    registered.stream()
                            .map(each -> each == lacking ? without(each, call) : each)
                            .toList();
            final List<String> expected = new ArrayList<>(all);
            lacking.contract().functions().forEach(function -> expected.remove(function.name()));

            assertThat(Offers.functions(less)).as("without %s", call).isEqualTo(expected);
        }
    }

    /** A contract's routes without one call's. */
    private static ContractRoutes without(final ContractRoutes contract, final String call) {
        return new ContractRoutes() {
            @Override
            public Contract contract() {
                return contract.contract();
            }

            @Override
            public Collection<Route> routes() {
                return contract.routes().stream()
                        .filter(route -> !call.equals(route.operation().call()))
                        .toList();
            }

            @Override
            public Optional<Route> route(final String named) {
                return call.equals(named) ? Optional.empty() : contract.route(named);
            }

            @Override
            public ContractRoutes wrapped(final BiFunction<Route, Handler, Handler> around) {
                return without(contract.wrapped(around), call);
            }
        };
    }

    @Test
    void theDaemonAnswersDescribeOnThePersonsSocket() throws Exception {
        final Path socket = dir.resolve("person.sock");
        try (DaemonSocket server = PoreloDaemon.serving(context(), socket)) {
            Thread.ofVirtual().start(server);
            final Map<String, Object> answer;
            try (DaemonClient client = new DaemonClient(socket)) {
                answer = client.call("Describe", Map.of());
            }

            assertThat(answer).containsOnlyKeys("functions", "protections");
            assertThat(answer.get("functions")).isEqualTo(Offers.functions(registered()));
            // A test's account has no hooks registered, so no start would go on here.
            assertThat((List<?>) answer.get("protections")).isEmpty();
        }
    }

    @Test
    void describeNamesTheWordsItsProbesHold() {
        final Offers.Kept kept =
                new Offers.Kept(System::nanoTime, Offers.KEPT, DEADLINE, DescribeTest::ok);

        assertThat(
                        ContractCalls.document(Offers.answer(List.of(), context(), kept))
                                .get("protections"))
                .as("every word, as written")
                .isEqualTo(Offers.words());
    }

    private FakeCommandRunner runner = fixtures();

    /** A machine whose resolver fills the allow sets; podman is the in-memory runtime's. */
    private static FakeCommandRunner fixtures() {
        return new FakeCommandRunner()
                .answering("dnsmasq-of-the-test", "Compile time options: IPv6 nftset");
    }

    /** Reads the enforcement's footing by the real probes, every other one as OK. */
    private java.util.function.Function<Footing, List<Probe>> readingEnforcement() {
        final MachineReadiness readiness = new MachineReadiness(context());
        return footing ->
                footing == Footing.ENFORCEMENT_PROGRAMS || footing == Footing.RESOLVER_SETS
                        ? readiness.read(footing)
                        : ok(footing);
    }

    /** What the contract says of Describe, with every word it may answer. */
    private String described() {
        final String document =
                new String(
                        DaemonDocument.of(registered(), Callers.PERSON),
                        java.nio.charset.StandardCharsets.UTF_8);
        final List<String> found = new ArrayList<>();
        descriptions(Json.parse(document), found);
        assertThat(found).as("the one text that names the words").hasSize(1);
        return found.getFirst();
    }

    private static void descriptions(final @Nullable Object value, final List<String> found) {
        if (value instanceof final Map<?, ?> map) {
            map.forEach(
                    (name, member) -> {
                        if ("description".equals(name)
                                && member instanceof final String text
                                && text.contains("\"credentials_outside\": ")) {
                            found.add(text);
                        } else {
                            descriptions(member, found);
                        }
                    });
        } else if (value instanceof final List<?> list) {
            list.forEach(each -> descriptions(each, found));
        }
    }

    /** The contracts the person's socket serves. */
    private List<ContractRoutes> registered() {
        final DaemonContracts contracts = new DaemonContracts(DaemonContracts.Rules.NONE);
        final PoreloContext context = context();
        try (ReadingSweep sweep = new ReadingSweep(Duration.ofMinutes(1))) {
            PoreloDaemon.register(
                    contracts,
                    context,
                    TaskInventory.deriving(context),
                    new TaskControl(context),
                    org.fuin.porelo.app.vault.AgentSignInRuns.of(context),
                    sweep,
                    ReviewParts.of(context, new org.fuin.porelo.app.gate.HeldRuns()),
                    Callers.PERSON,
                    new org.fuin.porelo.app.agents.KnownAgents(context));
        }
        return contracts.routes();
    }

    private PoreloContext context() {
        return context(TestRuntimes.PODMAN);
    }

    private PoreloContext context(final RuntimeFactory runtimes) {
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_CONFIG_HOME" -> dir.resolve("config").toString();
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        return new PoreloContext(runner, new PoreloPaths(xdg, dir.resolve("bin")), arguments -> 0)
                .withRuntimes(runtimes)
                .withEnforcement(context -> requiring(nftNsenterAndResolver()));
    }

    /** What nftables in the task needs, its resolver asked as the test's runner answers. */
    private static List<EgressEnforcement.Requirement> nftNsenterAndResolver() {
        return List.of(
                new EgressEnforcement.Requirement.ResolverSets(
                        EgressEnforcement.Requirement.Need.BLOCK,
                        () -> List.of("dnsmasq-of-the-test", "--version")),
                new EgressEnforcement.Requirement.Program(
                        EgressEnforcement.Requirement.Need.BLOCK, "nft", "nft", "no ruleset"),
                new EgressEnforcement.Requirement.Program(
                        EgressEnforcement.Requirement.Need.CHANGE,
                        "nsenter",
                        "nsenter",
                        "no change"));
    }

    /** An enforcement that only says what it requires. */
    private static EgressEnforcement requiring(
            final List<EgressEnforcement.Requirement> requirements) {
        return (EgressEnforcement)
                java.lang.reflect.Proxy.newProxyInstance(
                        DescribeTest.class.getClassLoader(),
                        new Class<?>[] {EgressEnforcement.class},
                        (proxy, method, arguments) -> {
                            if ("requirements".equals(method.getName())) {
                                return requirements;
                            }
                            throw new UnsupportedOperationException(method.getName());
                        });
    }

    private static List<String> concat(
            final java.util.Collection<String> first, final List<String> second) {
        final List<String> all = new ArrayList<>(first);
        all.addAll(second);
        return all;
    }
}
