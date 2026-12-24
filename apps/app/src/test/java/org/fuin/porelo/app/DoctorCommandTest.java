package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.AccountConfig;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.mailbox.Mailbox;
import org.fuin.porelo.app.messaging.TransportTestRunner;
import org.fuin.porelo.app.vault.Probe;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.AppArmorProfile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

/**
 * Tests for {@link DoctorCommand}, mostly about which binaries it says are in use.
 *
 * <p>The packaged locations are injected: read from the machine, these would pass or fail depending
 * on whether Porelo happens to be installed on it.
 */
class DoctorCommandTest {

    private final StringWriter out = new StringWriter();

    /**
     * An agent name that is not a real one - no name of a real agent may appear outside agents/.
     */
    private static final String AGENT = "example";

    private PoreloContext context(Path dir, Path hooks, Path packagedHooks, Path packagedAgents) {
        final XdgPaths xdg = home(dir);
        return new PoreloContext(
                        new TransportTestRunner(),
                        new PoreloPaths(xdg, hooks, packagedHooks, packagedAgents),
                        arguments -> 0)
                .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
    }

    private String doctor(PoreloContext context) {
        final CommandLine cmd = PoreloCli.commandLine(context);
        cmd.setOut(new PrintWriter(out));
        cmd.setErr(new PrintWriter(new StringWriter()));
        cmd.execute("doctor");
        return out.toString();
    }

    /**
     * A home whose runtime folder lies in it too: the account's own holds the socket of whatever
     * daemon runs on the machine, and a doctor asks it.
     */
    private static XdgPaths home(final Path dir) {
        return XdgPaths.of(
                name -> name.equals("XDG_RUNTIME_DIR") ? dir.resolve("run").toString() : null, dir);
    }

    private static List<Probe> quickProbes() {
        return List.of(
                Probe.ok("podman", "installed"),
                Probe.ok("git", "installed"),
                Probe.ok("private files", "private"),
                Probe.ok("forges", "readable"),
                Probe.ok("holds", "none"),
                Probe.ok("keepassxc", "installed"));
    }

    private CommandLine reporting(
            final Path dir, final List<Probe> quick, final Supplier<Probe> proof) {
        final DoctorCommand doctor =
                new DoctorCommand() {
                    @Override
                    void quick(final Consumer<Probe> finished) {
                        quick.forEach(finished);
                    }

                    @Override
                    Probe proof() {
                        return proof.get();
                    }
                };
        doctor.setContext(
                context(dir, dir.resolve("bin"), dir.resolve("libexec"), dir.resolve("agents")));
        final CommandLine command = new CommandLine(doctor);
        // A pipe can buffer output: only an explicit flush makes the progress visible.
        command.setOut(new PrintWriter(new BufferedWriter(out)));
        command.setErr(new PrintWriter(new StringWriter()));
        return command;
    }

    private static Probe blockedProof(final CountDownLatch started, final CountDownLatch release) {
        blocked("the proof", started, release);
        return Probe.missing("network block", "a port was reached", "check the block");
    }

    private static void blocked(
            final String what, final CountDownLatch started, final CountDownLatch release) {
        started.countDown();
        try {
            if (!release.await(10, TimeUnit.SECONDS)) {
                throw new IllegalStateException("the test did not release " + what);
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(what + " was interrupted", ex);
        }
    }

    @Test
    void flushesAnEarlierQuickFindingBeforeALaterQuickProbeEnds(@TempDir final Path dir)
            throws Exception {
        final CountDownLatch started = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final FakeCommandRunner runner =
                new FakeCommandRunner() {
                    @Override
                    public CommandResult run(final Command command) {
                        if (command.arguments().equals(List.of("git", "--version"))) {
                            blocked("the git probe", started, release);
                        }
                        return super.run(command);
                    }
                };
        final DoctorCommand doctor =
                new DoctorCommand() {
                    @Override
                    Probe proof() {
                        return Probe.missing(
                                "network block", "a port was reached", "check the block");
                    }
                };
        doctor.setContext(
                new PoreloContext(
                                runner,
                                new PoreloPaths(
                                        home(dir),
                                        dir.resolve("bin"),
                                        dir.resolve("libexec-hooks"),
                                        dir.resolve("agents")),
                                arguments -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN));
        final CommandLine command = new CommandLine(doctor);
        command.setOut(new PrintWriter(new BufferedWriter(out)));
        command.setErr(new PrintWriter(new StringWriter()));

        try (var executing = Executors.newSingleThreadExecutor()) {
            final var result = executing.submit(() -> command.execute("--color=never"));
            try {
                assertThat(started.await(5, TimeUnit.SECONDS)).as("the git probe started").isTrue();
                assertThat(out.toString())
                        .contains("\npodman              ")
                        .doesNotContain("\ngit                 ", "proving:");
                assertThat(result.isDone()).as("the later quick probe is still blocked").isFalse();
            } finally {
                release.countDown();
            }
            assertThat(result.get(5, TimeUnit.SECONDS)).isEqualTo(69);
        }
        assertThat(out.toString())
                .containsSubsequence(
                        "\npodman              ",
                        "\ngit                 ",
                        "network block       proving: starting a throwaway task",
                        "network block       MISSING - a port was reached");
    }

    @Test
    void flushesEveryQuickFindingAndTheProvingLineBeforeTheProofFinishes(@TempDir final Path dir)
            throws Exception {
        final CountDownLatch started = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final CommandLine command =
                reporting(dir, quickProbes(), () -> blockedProof(started, release));

        try (var executing = Executors.newSingleThreadExecutor()) {
            final var result = executing.submit(() -> command.execute("--color=never"));
            try {
                assertThat(started.await(5, TimeUnit.SECONDS)).as("the proof started").isTrue();
                assertThat(out.toString())
                        .containsSubsequence(
                                "podman              installed",
                                "git                 installed",
                                "private files       private",
                                "forges              readable",
                                "holds               none",
                                "keepassxc           installed",
                                "network block       proving: starting a throwaway task")
                        .doesNotContain("a port was reached");
                assertThat(result.isDone()).as("the proof still waits for the latch").isFalse();
            } finally {
                release.countDown();
            }
            assertThat(result.get(5, TimeUnit.SECONDS))
                    .as("a missing proof fails an otherwise healthy report")
                    .isEqualTo(69);
        }
        assertThat(out.toString())
                .containsSubsequence(
                        "proving: starting a throwaway task",
                        "network block       MISSING - a port was reached",
                        "                    -> check the block");
    }

    @Test
    void jsonWaitsForTheProofAndKeepsTheOriginalFindingOrder(@TempDir final Path dir)
            throws Exception {
        final CountDownLatch started = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final CommandLine command =
                reporting(dir, quickProbes(), () -> blockedProof(started, release));

        try (var executing = Executors.newSingleThreadExecutor()) {
            final var result = executing.submit(() -> command.execute("--json"));
            try {
                assertThat(started.await(5, TimeUnit.SECONDS)).as("the proof started").isTrue();
                assertThat(out.toString()).as("JSON has no partial report").isEmpty();
                assertThat(result.isDone()).isFalse();
            } finally {
                release.countDown();
            }
            assertThat(result.get(5, TimeUnit.SECONDS)).isEqualTo(69);
        }
        final String json = out.toString();
        assertThat(json).hasLineCount(1).doesNotContain("proving:");
        final Object parsed = org.fuin.porelo.contracts.base.Json.parse(json);
        assertThat(parsed).isInstanceOf(java.util.Map.class);
        final java.util.Map<?, ?> report = (java.util.Map<?, ?>) parsed;
        assertThat(report.get("findings"))
                .isEqualTo(
                        org.fuin.porelo.contracts.base.Json.parse(
                                """
                                [
                                  {"check":"podman","state":"OK","detail":"installed","remedy":null},
                                  {"check":"git","state":"OK","detail":"installed","remedy":null},
                                  {"check":"network block","state":"MISSING","detail":"a port was reached","remedy":"check the block"},
                                  {"check":"private files","state":"OK","detail":"private","remedy":null},
                                  {"check":"forges","state":"OK","detail":"readable","remedy":null},
                                  {"check":"holds","state":"OK","detail":"none","remedy":null},
                                  {"check":"keepassxc","state":"OK","detail":"installed","remedy":null}
                                ]
                                """));
    }

    @Test
    void aMissingQuickFindingStillFailsAfterASuccessfulProof(@TempDir final Path dir) {
        final List<Probe> quick = new java.util.ArrayList<>(quickProbes());
        quick.set(1, Probe.missing("git", "absent", "install git"));
        final CommandLine command = reporting(dir, quick, () -> Probe.ok("network block", "held"));

        assertThat(command.execute("--color=never")).isEqualTo(69);
        assertThat(out.toString())
                .contains(
                        "git                 MISSING - absent",
                        "                    -> install git",
                        "network block       held");
    }

    @Test
    void namesUnrecognizedTransportStateWithItsRemovalAndIsReadyOnlyOnceItIsGone(
            @TempDir final Path dir) throws IOException {
        final PoreloContext context =
                context(dir, dir.resolve("bin"), dir.resolve("libexec"), dir.resolve("agents"));
        final Path old =
                context.paths().xdg().state().resolve("transport/scheme/addresses/web.json");
        Files.createDirectories(old.getParent());
        Files.writeString(old, "{\"porelo-web-y\":\"a\"}");
        final String said = "unrecognized " + old + ": rm -r '" + old + "'";

        final Probe found = MachineReadiness.unrecognizedState(context.paths());
        assertThat(found.state()).isEqualTo(Probe.State.MISSING);
        assertThat(found.detail()).isEqualTo(said);
        final DoctorCommand machine = new DoctorCommand();
        machine.setContext(context);
        assertThat(machine.probes()).as("the doctor asks it").contains(found);

        final List<Probe> quick = new java.util.ArrayList<>(quickProbes());
        quick.add(found);
        assertThat(
                        reporting(dir, quick, () -> Probe.ok("network block", "held"))
                                .execute("--color=never"))
                .isEqualTo(69);
        assertThat(out.toString()).contains("unrecognized state  MISSING - " + said);
        out.getBuffer().setLength(0);
        assertThat(reporting(dir, quick, () -> Probe.ok("network block", "held")).execute("--json"))
                .isEqualTo(69);
        final java.util.Map<?, ?> report =
                (java.util.Map<?, ?>) org.fuin.porelo.contracts.base.Json.parse(out.toString());
        assertThat(List.<Object>copyOf((List<?>) report.get("findings")))
                .contains(
                        java.util.Map.of(
                                "check",
                                "unrecognized state",
                                "state",
                                "MISSING",
                                "detail",
                                said,
                                "remedy",
                                java.util.Objects.requireNonNull(found.action())));
        assertThat(old)
                .as("nothing is read through, moved or rewritten")
                .hasContent("{\"porelo-web-y\":\"a\"}");

        // What the command named does.
        Files.delete(old);
        final Probe after = MachineReadiness.unrecognizedState(context.paths());
        assertThat(after.state()).isEqualTo(Probe.State.OK);
        quick.set(quick.size() - 1, after);
        quick.add(Probe.ok("network block", "held"));
        assertThat(DoctorCommand.exit(quick, true)).isZero();
    }

    private static Path unrecognized(final PoreloContext context, final String file)
            throws IOException {
        final Path old =
                context.paths().xdg().state().resolve("transport/scheme/enrolled").resolve(file);
        Files.createDirectories(old.getParent());
        return Files.writeString(old, "{}");
    }

    @Test
    void namesATransportDirectoryThatCannotBeReadWithoutACommand(@TempDir final Path dir)
            throws IOException {
        final PoreloContext context =
                context(dir, dir.resolve("bin"), dir.resolve("libexec"), dir.resolve("agents"));
        final Path project =
                Files.createDirectories(
                        context.paths().xdg().state().resolve("transport/scheme/addresses/web"));
        Files.writeString(project.resolve("plan-1.json"), "{}");
        assertThat(project.toFile().setReadable(false)).isTrue();
        try {
            // An account that reads everything, as root does, cannot show this.
            org.junit.jupiter.api.Assumptions.assumeFalse(Files.isReadable(project));
            final Probe found = MachineReadiness.unrecognizedState(context.paths());

            assertThat(found.state()).isEqualTo(Probe.State.MISSING);
            assertThat(found.detail())
                    .isEqualTo("unreadable " + project + ": see that this account can read it");
            assertThat(DoctorCommand.exit(List.of(found), true)).isEqualTo(69);
        } finally {
            assertThat(project.toFile().setReadable(true)).isTrue();
        }
    }

    @Test
    void aQuoteInAPathIsQuotedInItsRemovalCommand(@TempDir final Path dir) throws IOException {
        final PoreloContext context =
                context(dir, dir.resolve("bin"), dir.resolve("libexec"), dir.resolve("agents"));
        final Path old = unrecognized(context, "it's.json");

        assertThat(MachineReadiness.unrecognizedState(context.paths()).detail())
                .isEqualTo(
                        "unrecognized "
                                + old
                                + ": rm -r '"
                                + old.toString().replace("'", "'\\''")
                                + "'");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"one\nline.json", "a\u202eb.json"})
    void aPathThatCannotBeShownAsItIsGetsNoCommandToCopy(final String file, @TempDir final Path dir)
            throws IOException {
        final PoreloContext context =
                context(dir, dir.resolve("bin"), dir.resolve("libexec"), dir.resolve("agents"));
        final Path old = unrecognized(context, file);

        assertThat(MachineReadiness.unrecognizedState(context.paths()).detail())
                .doesNotContain("rm -r", "\n", "\u202e")
                .startsWith("unrecognized " + old.getParent() + "/")
                .endsWith(
                        ": its name holds a character that cannot be shown, so remove it by hand");
    }

    /**
     * Writes an executable agent binary.
     *
     * @param directory Where to write it.
     * @return The file.
     * @throws IOException If it cannot be written.
     */
    private static Path agent(Path directory) throws IOException {
        final Path file = org.fuin.porelo.testing.Adapters.file(directory, AGENT);
        Files.writeString(file, AgentFixture.describing(AGENT));
        assertThat(file.toFile().setExecutable(true)).isTrue();
        return file;
    }

    @Test
    void reportsTheDaemonsHardeningRatherThanItsOwnProcesss(@TempDir Path dir) {
        // Its own process holds no secret and nothing hardens it, so "dumpable true" there was a
        // finding about nothing; the daemon is the process that holds the vault's secrets.
        final String said =
                doctor(
                        context(
                                dir,
                                dir.resolve("bin"),
                                dir.resolve("libexec"),
                                dir.resolve("agents")));

        assertThat(said).contains("daemon dumpable").doesNotContain("\ndumpable ");
        assertThat(said).doesNotContain("no new privileges");
    }

    @Test
    void everyFailureNamesTheOneThingToDoAboutIt(@TempDir Path dir) {

        // The rule this report lives or dies by, checked over the whole list rather than trusted
        // per line. Nothing is faked here, so which probes fail depends on the machine - what is
        // asserted is that whichever ones do, they say what to do.
        final DoctorCommand doctor = new DoctorCommand();
        doctor.setContext(
                context(
                        dir,
                        dir.resolve("bin"),
                        dir.resolve("libexec-hooks"),
                        dir.resolve("agents")));

        assertThat(doctor.probes())
                .isNotEmpty()
                .allSatisfy(
                        probe -> assertThat(probe.healthy() || !probe.action().isBlank()).isTrue());
    }

    @Test
    void namesAMissingVaultAsAStateOfItsOwnAndAPresentOneAsThere(@TempDir Path dir)
            throws java.io.IOException {

        // A machine just prepared has none, and an empty credential list cannot tell that from a
        // shut vault.
        final PoreloContext context =
                context(
                        dir,
                        dir.resolve("bin"),
                        dir.resolve("libexec-hooks"),
                        dir.resolve("agents"));
        final java.util.function.Function<PoreloContext, Probe> vault =
                each ->
                        MachineReadiness.probesFor(each).stream()
                                .filter(probe -> "vault".equals(probe.name()))
                                .findFirst()
                                .orElseThrow();

        assertThat(vault.apply(context).state()).isEqualTo(Probe.State.DEGRADED);
        assertThat(vault.apply(context).detail()).contains("there is no vault here yet");
        assertThat(vault.apply(context).action()).contains("porelo setup").contains("ssh -t");

        java.nio.file.Files.createDirectories(context.vault().path().getParent());
        java.nio.file.Files.writeString(context.vault().path(), "found, not read");
        assertThat(vault.apply(context).state()).isEqualTo(Probe.State.OK);
    }

    @Test
    void saysHowManyMessagesWaitForTheVaultPassphraseOnlyWhileTheVaultIsShutAndSomethingWaits(
            @TempDir Path dir) throws java.io.IOException {
        final PoreloContext context =
                context(
                        dir,
                        dir.resolve("bin"),
                        dir.resolve("libexec-hooks"),
                        dir.resolve("agents"));
        final java.util.function.Supplier<java.util.List<Probe>> waiting =
                () ->
                        MachineReadiness.probesFor(context).stream()
                                .filter(probe -> "messages waiting".equals(probe.name()))
                                .toList();
        final Path outbox =
                context.paths().messaging().mailbox("porelo-demo-1").resolve("box/outbox/new");
        Files.createDirectories(outbox);
        Files.writeString(outbox.resolve("m1.json"), "{}");
        Files.writeString(outbox.resolve("m2.json"), "{}");

        assertThat(waiting.get()).as("no vault, so nothing waits for it").isEmpty();

        Files.createDirectories(context.vault().path().getParent());
        context.vault().write(java.util.Map.of(), "fixture passphrase".toCharArray());
        assertThat(waiting.get())
                .as("shut vault and two messages waiting")
                .singleElement()
                .satisfies(
                        probe -> {
                            assertThat(probe.detail())
                                    .contains("2 message")
                                    .contains("Vault-Passphrase");
                            assertThat(probe.action()).contains("porelo vault unlock");
                        });

        Files.delete(outbox.resolve("m1.json"));
        Files.delete(outbox.resolve("m2.json"));
        assertThat(waiting.get()).as("shut vault and nothing waiting").isEmpty();

        Files.writeString(outbox.resolve("m3.json"), "{}");
        final PoreloContext open = context.asking(prompt -> "fixture passphrase".toCharArray());
        assertThat(open.openerAsking(false, new PrintWriter(java.io.Writer.nullWriter())))
                .as("the fixture opens its vault")
                .isPresent();
        assertThat(MachineReadiness.probesFor(open))
                .as("an open vault holds nothing back")
                .noneMatch(probe -> "messages waiting".equals(probe.name()));
    }

    @Test
    void countsASignedMessageThatArrivedAndSaysUnknownWhenTheMailboxesCannotBeCounted(
            @TempDir Path dir) throws java.io.IOException {
        final PoreloContext context =
                context(
                        dir,
                        dir.resolve("bin"),
                        dir.resolve("libexec-hooks"),
                        dir.resolve("agents"));
        Files.createDirectories(context.vault().path().getParent());
        context.vault().write(java.util.Map.of(), "fixture passphrase".toCharArray());
        final Path root = context.paths().messaging().mailbox("porelo-demo-1");
        final Path inbound = new Mailbox(root).inbound();
        Files.createDirectories(inbound);
        Files.writeString(inbound.resolve("a.json"), "{}");
        Files.writeString(inbound.resolve("a.json.sig"), "sig");
        Files.writeString(inbound.resolve("b.json"), "{}");
        Files.writeString(inbound.resolve("b.json.person"), "somebody");

        assertThat(DoctorCommand.messagesWaiting(context))
                .as("one signed arrival waits, a person's words do not")
                .satisfies(probe -> assertThat(probe.detail()).contains("1 message"));

        final Path outbox = root.resolve("box/outbox/new");
        Files.createDirectories(outbox);
        final java.util.Set<java.nio.file.attribute.PosixFilePermission> none = java.util.Set.of();
        Files.setPosixFilePermissions(outbox, none);
        try {
            assertThat(DoctorCommand.messagesWaiting(context))
                    .as("an unreadable mailbox is said, not left out")
                    .satisfies(
                            probe -> {
                                assertThat(probe.state()).isEqualTo(Probe.State.UNKNOWN);
                                assertThat(probe.detail())
                                        .contains("cannot be counted: AccessDeniedException");
                            });
        } finally {
            Files.setPosixFilePermissions(
                    outbox, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        }
    }

    @Test
    void refusesAProbeThatFailsWithNothingToDoAboutIt() {

        // Enforced in the type, because the line somebody forgets is the line an operator is
        // reading at their worst moment.
        assertThatThrownBy(() -> new Probe("nft", Probe.State.MISSING, "not installed", null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("names no next action");
    }

    @Test
    void theNftsetLineSaysWhetherTheHooksDnsmasqIsMissingRefusedOrUnableToRun(@TempDir Path dir) {

        // The hooks take dnsmasq only from the fixed directories: the doctor judges that one, and
        // says which of three things is wrong, each with its own remedy.
        final FakeCommandRunner runner = new TransportTestRunner();
        final DoctorCommand doctor = new DoctorCommand();
        doctor.setContext(
                new PoreloContext(
                                runner,
                                new PoreloPaths(home(dir), dir.resolve("bin")),
                                arguments -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN));
        final java.util.function.Function<
                        java.io.IOException, java.util.function.Supplier<List<String>>>
                refusing =
                        cause ->
                                () -> {
                                    throw new java.io.UncheckedIOException(
                                            cause.getMessage(), cause);
                                };

        final Probe missing =
                doctor.nftSetSupport(
                        refusing.apply(
                                new org.fuin.porelo.wire.SystemProgram.Missing(
                                        "dnsmasq", List.of(Path.of("/usr/sbin")))));
        final Probe refused =
                doctor.nftSetSupport(
                        refusing.apply(
                                new java.io.IOException(
                                        "Refusing /usr/sbin/dnsmasq: writable by group or"
                                                + " others")));
        runner.answering("/usr/sbin/dnsmasq --version", "Compile time options: IPv6 nftset\n");
        final Probe found = doctor.nftSetSupport(() -> List.of("/usr/sbin/dnsmasq", "--version"));

        assertThat(missing.detail()).as("missing").contains("no dnsmasq in /usr/sbin");
        assertThat(missing.action()).contains("install a dnsmasq");
        assertThat(refused.detail())
                .as("refused, not reported as missing")
                .contains("the hooks refuse this dnsmasq")
                .contains("writable by group or others");
        assertThat(refused.action()).contains("root's own");
        assertThat(found.state()).as("the fixed path is the one asked").isEqualTo(Probe.State.OK);
        assertThat(runner.invocations())
                .anyMatch(command -> command.describe().startsWith("/usr/sbin/dnsmasq --version"));
    }

    @Test
    void probesEveryExternalDependencyByName(@TempDir Path dir) {

        // Each of these fails somewhere far from itself: no ruleset, no mirror, no cached
        // passphrase, a name that resolves and then does not connect.
        final DoctorCommand doctor = new DoctorCommand();
        doctor.setContext(
                context(
                        dir,
                        dir.resolve("bin"),
                        dir.resolve("libexec-hooks"),
                        dir.resolve("agents")));

        assertThat(doctor.probes())
                .extracting(Probe::name)
                .contains(
                        "podman",
                        "hooks registered",
                        "rootless network",
                        "dnsmasq nftset",
                        "nft",
                        "git",
                        "nsenter",
                        "keyring",
                        "selinux policy",
                        "apparmor profile",
                        "transports",
                        "message filter");
    }

    @Test
    void theBlocksRequirementsShowTheSameLinesInTheSamePlacesWithAndWithoutNft(@TempDir Path dir) {
        // The check knows no program of the block: it renders what the enforcement requires, and
        // a machine reads exactly what it read when the two programs were spelled here.
        final FakeCommandRunner healthy =
                new FakeCommandRunner()
                        .answering("nft --version", "nftables v1.1.3 (Commodore Bullwinkle #4)\n")
                        .answering("nsenter --version", "nsenter from util-linux 2.41\n");
        final List<Probe> found = probesOn(healthy, dir.resolve("healthy"));

        assertThat(found)
                .extracting(Probe::name)
                .containsSubsequence("dnsmasq nftset", "nft", "git")
                .containsSubsequence("nsenter", "keyring");
        final List<String> names = found.stream().map(Probe::name).toList();
        assertThat(names.indexOf("nft")).isEqualTo(names.indexOf("dnsmasq nftset") + 1);
        assertThat(names.indexOf("git")).isEqualTo(names.indexOf("nft") + 1);
        assertThat(names.indexOf("keyring")).isEqualTo(names.indexOf("nsenter") + 1);
        assertThat(named(found, "nft"))
                .isEqualTo(Probe.ok("nft", "nftables v1.1.3 (Commodore Bullwinkle #4)"));
        assertThat(named(found, "nsenter")).isEqualTo(Probe.ok("nsenter", "from util-linux 2.41"));

        final List<Probe> without =
                probesOn(new FakeCommandRunner().missing("nft"), dir.resolve("without"));

        assertThat(named(without, "nft"))
                .isEqualTo(
                        Probe.missing(
                                "nft",
                                "not installed, so a container comes up with no firewall ruleset",
                                "install nft"));
        assertThat(DoctorCommand.exit(without, true))
                .as("a machine without nft is not ready")
                .isEqualTo(69);

        final List<Probe> noNsenter =
                probesOn(new FakeCommandRunner().missing("nsenter"), dir.resolve("no-nsenter"));

        assertThat(named(noNsenter, "nsenter"))
                .isEqualTo(
                        Probe.missing(
                                "nsenter",
                                "not installed, so nothing can enter a container's network"
                                        + " namespace, so a clearance decision cannot be applied to a"
                                        + " running task",
                                "install nsenter"));
        assertThat(DoctorCommand.exit(noNsenter, true))
                .as("a machine without nsenter is not ready")
                .isEqualTo(69);
    }

    private List<Probe> probesOn(final FakeCommandRunner runner, final Path dir) {
        final DoctorCommand doctor = new DoctorCommand();
        doctor.setContext(
                new PoreloContext(
                                runner,
                                new PoreloPaths(
                                        home(dir),
                                        dir.resolve("bin"),
                                        dir.resolve("libexec-hooks"),
                                        dir.resolve("agents")),
                                arguments -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN));
        return doctor.probes();
    }

    private static Probe named(final List<Probe> probes, final String name) {
        return probes.stream().filter(probe -> probe.name().equals(name)).findFirst().orElseThrow();
    }

    /**
     * A machine with no transport carries no message anywhere. That is a state worth reporting
     * rather than a fault: nothing is broken, and nothing will arrive either.
     */
    @Test
    void saysWhenNoTransportIsInstalled(@TempDir Path dir) {

        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        final DoctorCommand doctor = new DoctorCommand();
        doctor.setContext(
                new PoreloContext(
                                new TransportTestRunner(),
                                new PoreloPaths(xdg, dir.resolve("bin")),
                                arguments -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN));

        assertThat(doctor.probes())
                .filteredOn(probe -> "transports".equals(probe.name()))
                .singleElement()
                .satisfies(
                        probe -> {
                            assertThat(probe.state()).isEqualTo(Probe.State.DEGRADED);
                            assertThat(probe.detail()).contains("none installed");
                        });
    }

    /**
     * Its own line, because the two silences are different: with no transport a message reaches no
     * peer, and with no filter nothing is sent at all. A machine with every transport installed and
     * no filter is mute, and a list of green lines must not read as ready.
     */
    @Test
    void saysWhenNoMessageFilterIsInstalled(@TempDir Path dir) {

        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        final DoctorCommand doctor = new DoctorCommand();
        doctor.setContext(
                new PoreloContext(
                                new TransportTestRunner(),
                                new PoreloPaths(xdg, dir.resolve("bin")),
                                arguments -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN));

        assertThat(doctor.probes())
                .filteredOn(probe -> "message filter".equals(probe.name()))
                .singleElement()
                .satisfies(
                        probe -> {
                            assertThat(probe.state()).isEqualTo(Probe.State.DEGRADED);
                            assertThat(probe.detail())
                                    .contains("no message filter is installed")
                                    .contains("nothing a task writes ever leaves");
                            assertThat(probe.action()).contains("service filter");
                        });
    }

    /**
     * An adapter that is installed and does not answer is worse than one that is absent: a peer
     * configured against it looks configured.
     */
    @Test
    void saysWhenAnInstalledTransportDoesNotAnswer(@TempDir Path dir) throws java.io.IOException {

        final java.nio.file.Path transports =
                dir.resolve("data").resolve("porelo").resolve("adapters");
        java.nio.file.Files.createDirectories(transports);
        final java.nio.file.Path adapter =
                org.fuin.porelo.testing.Adapters.file(transports, "local");
        java.nio.file.Files.writeString(adapter, TransportFixture.standIn(adapter) + "exit 3\n");
        java.nio.file.Files.setPosixFilePermissions(
                adapter, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        final DoctorCommand doctor = new DoctorCommand();
        doctor.setContext(
                new PoreloContext(
                                new TransportTestRunner().failing("describe", 3, "no"),
                                new PoreloPaths(xdg, dir.resolve("bin")),
                                arguments -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN));

        assertThat(doctor.probes())
                .filteredOn(probe -> "transports".equals(probe.name()))
                .singleElement()
                .satisfies(
                        probe -> {
                            assertThat(probe.state()).isEqualTo(Probe.State.DEGRADED);
                            assertThat(probe.detail()).contains("local did not answer");
                        });
    }

    /**
     * The transport listing is doctor's: each transport's services from its describe, and one the
     * reader refuses by name.
     */
    @Test
    void showsEachTransportsServiceAndNamesOneItRefuses(@TempDir Path dir)
            throws java.io.IOException {
        final java.nio.file.Path transports = dir.resolve("data/porelo/adapters");
        java.nio.file.Files.createDirectories(transports);
        for (final String transport : java.util.List.of("local", "old")) {
            final java.nio.file.Path adapter =
                    org.fuin.porelo.testing.Adapters.file(transports, transport);
            java.nio.file.Files.writeString(adapter, TransportFixture.standIn(adapter) + "");
            java.nio.file.Files.setPosixFilePermissions(
                    adapter, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        }
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        final DoctorCommand doctor = new DoctorCommand();
        doctor.setContext(
                new PoreloContext(
                                new TransportTestRunner()
                                        .answering(
                                                "local/adapter "
                                                        + TransportTestRunner.HANDED
                                                        + " describe",
                                                "{"
                                                        + TransportFixture.SERVICES
                                                        + "\"scheme\":\"local\"}")
                                        .answering(
                                                "old/adapter "
                                                        + TransportTestRunner.HANDED
                                                        + " describe",
                                                "{\"scheme\":\"old\",\"poll\":true}"),
                                new PoreloPaths(xdg, dir.resolve("bin")),
                                arguments -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN));

        assertThat(doctor.probes())
                .filteredOn(probe -> "transports".equals(probe.name()))
                .singleElement()
                .satisfies(
                        probe -> {
                            assertThat(probe.state()).isEqualTo(Probe.State.DEGRADED);
                            assertThat(probe.detail())
                                    .as("the service, its contract, version and functions")
                                    .contains("local: transport Transport 1.0 (send, poll");
                            assertThat(probe.detail())
                                    .as("a describe naming no service is refused, by name")
                                    .contains("old is refused")
                                    .contains("adapters/old/adapter");
                            assertThat(probe.detail())
                                    .as("the text starts with what it says, not a separator")
                                    .doesNotStartWith(";");
                        });
    }

    @Test
    void aRefusedTransportsWordsAreMadePlainAndBoundedAndItsSecretsStillShow(@TempDir Path dir)
            throws java.io.IOException {
        // Harm: a program's own name steers the terminal or fills the line, and a refused program
        // that takes its secrets in its environment was not named as doing so.
        final java.nio.file.Path transports = dir.resolve("data/porelo/adapters");
        java.nio.file.Files.createDirectories(transports);
        final java.nio.file.Path adapter = org.fuin.porelo.testing.Adapters.file(transports, "old");
        java.nio.file.Files.writeString(adapter, TransportFixture.standIn(adapter) + "");
        java.nio.file.Files.setPosixFilePermissions(
                adapter, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        final DoctorCommand doctor = new DoctorCommand();
        doctor.setContext(
                new PoreloContext(
                                new TransportTestRunner()
                                        .answering(
                                                "old/adapter "
                                                        + TransportTestRunner.HANDED
                                                        + " describe",
                                                "{\"adapter\":\"\u001b]0;x\u0007"
                                                        + "y".repeat(4000)
                                                        + "\",\"scheme\":\"old\"}"),
                                new PoreloPaths(xdg, dir.resolve("bin")),
                                arguments -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN));

        assertThat(doctor.probes())
                .filteredOn(probe -> "transports".equals(probe.name()))
                .singleElement()
                .satisfies(
                        probe -> {
                            assertThat(probe.detail())
                                    .contains("old is refused")
                                    .doesNotContain("\u001b")
                                    .doesNotContain("\u0007")
                                    .hasSizeLessThan(1500);
                        });
    }

    /**
     * A transport handed its secrets in its environment is named, until every published transport
     * takes them on its input: another process of the account reads them there.
     */
    @Test
    void namesATransportThatTakesItsSecretsInItsEnvironment(@TempDir Path dir)
            throws java.io.IOException {
        final java.nio.file.Path transports = dir.resolve("data/porelo/adapters");
        java.nio.file.Files.createDirectories(transports);
        for (final String transport : java.util.List.of("local", "room", "plain", "broken")) {
            final java.nio.file.Path adapter =
                    org.fuin.porelo.testing.Adapters.file(transports, transport);
            java.nio.file.Files.writeString(adapter, TransportFixture.standIn(adapter) + "");
            java.nio.file.Files.setPosixFilePermissions(
                    adapter, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        }
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        final DoctorCommand doctor = new DoctorCommand();
        doctor.setContext(
                new PoreloContext(
                                new TransportTestRunner()
                                        .answering(
                                                "local/adapter "
                                                        + TransportTestRunner.HANDED
                                                        + " describe",
                                                "{"
                                                        + TransportFixture.SERVICES
                                                        + "\"scheme\":\"local\",\"conversations\":true,\"lifecycle\":[\"setup\"]}")
                                        .answering(
                                                "room/adapter "
                                                        + TransportTestRunner.HANDED
                                                        + " describe",
                                                "{"
                                                        + TransportFixture.SERVICES
                                                        + "\"scheme\":\"room\",\"conversations\":true,\"lifecycle\":[\"setup\"],"
                                                        + "\"secrets\":\"input\"}")
                                        .answering(
                                                "plain/adapter "
                                                        + TransportTestRunner.HANDED
                                                        + " describe",
                                                "{"
                                                        + TransportFixture.SERVICES
                                                        + "\"scheme\":\"plain\"}")
                                        .failing(
                                                "broken/adapter "
                                                        + TransportTestRunner.HANDED
                                                        + " describe",
                                                3,
                                                "no"),
                                new PoreloPaths(xdg, dir.resolve("bin")),
                                arguments -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN));

        assertThat(doctor.probes())
                .filteredOn(probe -> "transports".equals(probe.name()))
                .singleElement()
                .satisfies(
                        probe -> {
                            assertThat(probe.state())
                                    .as("degraded by the one that did not answer, not by this")
                                    .isEqualTo(Probe.State.DEGRADED);
                            assertThat(probe.detail())
                                    .as("said beside a transport that did not answer, too")
                                    .contains("local takes its secrets in its environment")
                                    .doesNotContain("room takes")
                                    .as("one that keeps no conversation is handed no secret")
                                    .doesNotContain("plain takes");
                        });
    }

    /** Named while every transport answers too, and then only said, not degraded. */
    @Test
    void namesAnOldTransportAndStaysOkWhenEveryTransportAnswers(@TempDir Path dir)
            throws java.io.IOException {
        final java.nio.file.Path transports = dir.resolve("data/porelo/adapters");
        java.nio.file.Files.createDirectories(transports);
        for (final String transport : java.util.List.of("local", "room")) {
            final java.nio.file.Path adapter =
                    org.fuin.porelo.testing.Adapters.file(transports, transport);
            java.nio.file.Files.writeString(adapter, TransportFixture.standIn(adapter) + "");
            java.nio.file.Files.setPosixFilePermissions(
                    adapter, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        }
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        final DoctorCommand doctor = new DoctorCommand();
        doctor.setContext(
                new PoreloContext(
                                new TransportTestRunner()
                                        .answering(
                                                "local/adapter "
                                                        + TransportTestRunner.HANDED
                                                        + " describe",
                                                "{"
                                                        + TransportFixture.SERVICES
                                                        + "\"scheme\":\"local\",\"conversations\":true,\"lifecycle\":[\"setup\"]}")
                                        .answering(
                                                "room/adapter "
                                                        + TransportTestRunner.HANDED
                                                        + " describe",
                                                "{"
                                                        + TransportFixture.SERVICES
                                                        + "\"scheme\":\"room\",\"conversations\":true,\"lifecycle\":[\"setup\"],"
                                                        + "\"secrets\":\"input\"}"),
                                new PoreloPaths(xdg, dir.resolve("bin")),
                                arguments -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN));

        assertThat(doctor.probes())
                .filteredOn(probe -> "transports".equals(probe.name()))
                .singleElement()
                .satisfies(
                        probe -> {
                            assertThat(probe.state())
                                    .as("an accepted risk until every transport has moved")
                                    .isEqualTo(Probe.State.OK);
                            assertThat(probe.detail())
                                    .contains("local takes its secrets in its environment")
                                    .doesNotContain("room takes");
                        });
    }

    @Test
    void asksATransportWithTheEnvironmentEveryHelperGets(@TempDir Path dir) throws Exception {

        // The same chosen environment the message area starts it with: nothing of the caller's that
        // steers a helper, and a UTF-8 locale where the caller had none.
        final java.nio.file.Path transports = dir.resolve("data/porelo/adapters");
        java.nio.file.Files.createDirectories(transports);
        final java.nio.file.Path adapter =
                org.fuin.porelo.testing.Adapters.file(transports, "local");
        java.nio.file.Files.writeString(adapter, TransportFixture.standIn(adapter) + "exit 0\n");
        java.nio.file.Files.setPosixFilePermissions(
                adapter, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        final FakeCommandRunner runner = new TransportTestRunner();
        final DoctorCommand doctor = new DoctorCommand();
        doctor.setContext(
                new PoreloContext(runner, new PoreloPaths(xdg, dir.resolve("bin")), arguments -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN)
                        .withAccount(
                                AccountConfig.read(
                                        new java.io.StringReader("limits:\n  machines: 3\n"),
                                        "t")));

        doctor.probes();

        assertThat(runner.invocations())
                .filteredOn(command -> command.arguments().contains("describe"))
                .as("asked for itself, and for 'default', which names no transport of its own")
                .hasSize(2)
                .allSatisfy(
                        command -> {
                            assertThat(command.inheritsEnvironment())
                                    .as("nothing of the caller's is inherited")
                                    .isFalse();
                            assertThat(command.environment())
                                    .as("only what passes, with a locale")
                                    .containsKey("LANG")
                                    .doesNotContainKey("CLAUDECODE");
                        });
        assertThat(runner.invocations())
                .filteredOn(command -> command.arguments().contains("describe"))
                .filteredOn(command -> command.arguments().getFirst().equals(adapter.toString()))
                .as("the transport itself is asked once, from the chosen environment")
                .singleElement()
                .satisfies(
                        command -> {
                            assertThat(command.arguments())
                                    .as("handed the account's factors before the verb")
                                    .containsExactly(
                                            adapter.toString(),
                                            "--limits",
                                            "services=1.0,machines=3.0,polling=1.0,retries=1.0",
                                            "describe");
                            assertThat(command.inheritsEnvironment())
                                    .as("nothing of the caller's is inherited")
                                    .isFalse();
                            assertThat(command.environment())
                                    .as("only what passes, with a locale")
                                    .containsKey("LANG")
                                    .doesNotContainKey("CLAUDECODE");
                        });
    }

    @Test
    void aBackendThatCannotMapTheHostsLoopbackIsMissingWithThePackageToInstall(@TempDir Path dir) {

        // Harm: a machine that refuses every start is called ready.
        final FakeCommandRunner runner =
                new TransportTestRunner().answering("RootlessNetworkCmd", "slirp4netns\n");
        final XdgPaths xdg = home(dir);
        final DoctorCommand doctor = new DoctorCommand();
        doctor.setContext(
                new PoreloContext(runner, new PoreloPaths(xdg, dir.resolve("bin")), arguments -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN));

        assertThat(doctor.probes())
                .filteredOn(probe -> "rootless network".equals(probe.name()))
                .singleElement()
                .satisfies(
                        probe -> {
                            assertThat(probe.state()).isEqualTo(Probe.State.MISSING);
                            assertThat(probe.detail()).contains("slirp4netns", "refused");
                            assertThat(probe.action())
                                    .contains("package passt")
                                    .doesNotContain("accept");
                        });
    }

    @Test
    void namesWhereTheHooksAndAgentsComeFrom(@TempDir Path dir) throws IOException {

        final Path hooks = Files.createDirectory(dir.resolve("bin"));
        final Path packagedAgents = Files.createDirectory(dir.resolve("libexec-agents"));

        final String report =
                doctor(context(dir, hooks, dir.resolve("libexec-hooks"), packagedAgents));

        assertThat(report).contains("hooks    " + hooks);
        assertThat(report).contains("agents   " + dir.resolve(".local/share/porelo/adapters"));
        assertThat(report).contains("agents   " + packagedAgents);
    }

    @Test
    void saysNothingAboutShadowingOnAPlainInstall(@TempDir Path dir) throws IOException {

        // A line that is always printed is a line nobody reads.
        final Path packaged = Files.createDirectory(dir.resolve("libexec-hooks"));
        Files.writeString(packaged.resolve("porelo-hook-nft"), "");

        final String report =
                doctor(
                        context(
                                dir,
                                packaged,
                                packaged,
                                Files.createDirectory(dir.resolve("agents"))));

        assertThat(report).doesNotContain("not used");
    }

    @Test
    void namesThePackagedHooksALocalBuildHides(@TempDir Path dir) throws IOException {

        final Path own = Files.createDirectory(dir.resolve("bin"));
        final Path packaged = Files.createDirectory(dir.resolve("libexec-hooks"));
        Files.writeString(own.resolve("porelo-hook-nft"), "");
        Files.writeString(packaged.resolve("porelo-hook-nft"), "");

        final String report =
                doctor(context(dir, own, packaged, Files.createDirectory(dir.resolve("agents"))));

        // Both halves: an operator told only that a copy is unused goes looking for the one that is
        // used.
        assertThat(report).contains("not used " + packaged);
        assertThat(report).contains("hidden by " + own);
    }

    @Test
    void namesThePackagedAgentALocalBuildHides(@TempDir Path dir) throws IOException {

        // Found on a real machine: yesterday's build in the data directory, and nothing said so.
        agent(dir.resolve(".local/share/porelo/adapters"));
        final Path packagedAgents = dir.resolve("libexec-agents");
        final Path theirs = agent(packagedAgents);

        final String report =
                doctor(
                        context(
                                dir,
                                dir.resolve("bin"),
                                dir.resolve("libexec-hooks"),
                                packagedAgents));

        assertThat(report).contains("not used " + theirs);
        assertThat(report)
                .contains(
                        "hidden by " + dir.resolve(".local/share/porelo/adapters").resolve(AGENT));
    }

    @Test
    void namesAProgramLeftInAnOldDirectoryWithTheCommandThatMovesIt(@TempDir Path dir)
            throws IOException {

        // Not found and not used: the doctor says where it belongs and moves nothing.
        final Path old = dir.resolve(".local/share/porelo/agents");
        Files.createDirectories(old);
        final Path left = Files.createFile(old.resolve("porelo-agent-" + AGENT));
        assertThat(left.toFile().setExecutable(true)).isTrue();
        final Path target = dir.resolve(".local/share/porelo/adapters").resolve(AGENT);

        final String report =
                doctor(
                        context(
                                dir,
                                dir.resolve("bin"),
                                dir.resolve("libexec-hooks"),
                                dir.resolve("libexec-adapters")));

        assertThat(report).contains("not used " + left);
        assertThat(report).contains("mkdir -p -m 755 '" + target + "'");
        assertThat(report).contains("mv '" + left + "' '" + target.resolve("adapter") + "'");
        assertThat(left).as("nothing is moved").exists();
        assertThat(target).doesNotExist();
    }

    @Test
    void listsAnAdapterWhoseDescribeFailsWithItsRefusal(@TempDir Path dir) throws IOException {

        final Path broken =
                org.fuin.porelo.testing.Adapters.install(
                        dir.resolve(".local/share/porelo/adapters"),
                        "broken",
                        "#!/bin/sh\necho not a describe\n");

        final String report =
                doctor(
                        context(
                                dir,
                                dir.resolve("bin"),
                                dir.resolve("libexec-hooks"),
                                dir.resolve("libexec-adapters")));

        assertThat(report).contains("not taken " + broken);
    }

    @Test
    void namesAnAdapterWhoseDirectoryIsNamedOtherwiseThanItDescribesItself(@TempDir Path dir)
            throws IOException {

        final Path other =
                org.fuin.porelo.testing.Adapters.install(
                        dir.resolve(".local/share/porelo/adapters"),
                        "other",
                        "#!/bin/sh\ncat <<'EOF'\n{\"adapter\":\"named\",\"services\":[]}\nEOF\n");

        final String report =
                doctor(
                        context(
                                dir,
                                dir.resolve("bin"),
                                dir.resolve("libexec-hooks"),
                                dir.resolve("libexec-adapters")));

        assertThat(report).contains("not taken " + other).contains("'named'").contains("'other'");
    }

    @Test
    void namesAnAdapterWhoseServiceNamesAContractVersionPoreloDoesNotSpeak(@TempDir Path dir)
            throws IOException {

        // Only asking each known service shows this: the describe itself parses and is named
        // right.
        final Path future =
                org.fuin.porelo.testing.Adapters.install(
                        dir.resolve(".local/share/porelo/adapters"),
                        "future",
                        "#!/bin/sh\n"
                                + "cat <<'EOF'\n"
                                + "{\"adapter\":\"future\",\"services\":[{\"name\":\"agent\","
                                + "\"contract\":\"Agent\",\"version\":\"99.0\",\"functions\":[\"definition\"],\"credentialKinds\":[\"api-key\"]}]}\n"
                                + "EOF\n");

        final String report =
                doctor(
                        context(
                                dir,
                                dir.resolve("bin"),
                                dir.resolve("libexec-hooks"),
                                dir.resolve("libexec-adapters")));

        assertThat(report).contains("not taken " + future).contains("99");
    }

    @Test
    void namesAnAdapterDirectoryThatCannotBeListedAndGoesOn(@TempDir Path dir) throws IOException {

        final Path root = dir.resolve(".local/share/porelo/adapters");
        Files.createDirectories(root.getParent());
        Files.writeString(root, "a file where the directory belongs");

        final String report =
                doctor(
                        context(
                                dir,
                                dir.resolve("bin"),
                                dir.resolve("libexec-hooks"),
                                dir.resolve("libexec-adapters")));

        assertThat(report).contains("not taken " + root).contains("cannot be listed");
    }

    @Test
    void namesAnAdapterTheAccountHasThatIsNotExecutable(@TempDir Path dir) throws IOException {

        final Path file =
                org.fuin.porelo.testing.Adapters.install(
                        dir.resolve(".local/share/porelo/adapters"), "quiet", "#!/bin/sh\n");
        Files.setPosixFilePermissions(
                file, java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));

        final String report =
                doctor(
                        context(
                                dir,
                                dir.resolve("bin"),
                                dir.resolve("libexec-hooks"),
                                dir.resolve("libexec-adapters")));

        assertThat(report).contains("not taken " + file).contains("not executable");
    }

    @Test
    void needsNoAppArmorProfileWhereAppArmorDoesNotRun() {
        final Probe probe = DoctorCommand.appArmor(AppArmorProfile.State.NOT_NEEDED, "");

        assertThat(probe.name()).isEqualTo("apparmor profile");
        assertThat(probe.state()).isEqualTo(Probe.State.OK);
        assertThat(probe.detail()).contains("not needed").contains("AppArmor");
    }

    @Test
    void namesTheInstallLineWhereTheTaskProfileIsMissing() {

        // A task runs as before there, so the machine stays ready: the line says what is not held.
        final Probe probe = DoctorCommand.appArmor(AppArmorProfile.State.MISSING, "unconfined");

        assertThat(probe.state()).isEqualTo(Probe.State.DEGRADED);
        assertThat(probe.detail()).contains("porelo-task").contains("not loaded");
        assertThat(probe.action()).isEqualTo(AppArmorProfile.INSTALL);
        assertThat(MachineReadiness.ready(java.util.List.of(probe))).isTrue();
    }

    @Test
    void saysTheLockIsAbsentOnAKernelThatDoesNotMediateUnixSockets() {

        // Seen to fail: 'installed' where the kernel would not hold the rule.
        final Probe probe =
                DoctorCommand.appArmor(AppArmorProfile.State.ABSENT_ON_KERNEL, "porelo");

        assertThat(probe.state()).isEqualTo(Probe.State.DEGRADED);
        assertThat(probe.detail()).contains("absent on this kernel").doesNotContain("installed");
    }

    @Test
    void saysSoWhenThisBinaryIsNotInTheHostProfile() {
        final Probe probe = DoctorCommand.appArmor(AppArmorProfile.State.OUTSIDE, "unconfined");

        assertThat(probe.state()).isEqualTo(Probe.State.DEGRADED);
        assertThat(probe.detail())
                .as("an account binary has no profile under enforced stacking")
                .contains("no profile: unconfined", "lock is not held");
    }

    @Test
    void saysTheLockIsNotHeldForAnAccountInstall() {
        final Probe probe =
                DoctorCommand.appArmor(AppArmorProfile.State.OUTSIDE, "porelo//&unconfined");

        assertThat(probe.state())
                .as("tasks still work without the second lock")
                .isEqualTo(Probe.State.DEGRADED);
        assertThat(probe.detail())
                .as("the report must not promise socket protection here")
                .startsWith("loaded")
                .contains(
                        "lock is not held",
                        "account install",
                        "developer's build",
                        "porelo//&unconfined");
        assertThat(probe.action())
                .as("loading an already loaded profile cannot fix self-entry")
                .contains("machine-wide");
        assertThat(MachineReadiness.ready(java.util.List.of(probe)))
                .as("lack of the optional lock must not prevent tasks")
                .isTrue();
    }

    @Test
    void callsTheProfileInstalledOnlyWhenEverythingHolds() {
        final Probe probe = DoctorCommand.appArmor(AppArmorProfile.State.INSTALLED, "porelo");

        assertThat(probe.state()).isEqualTo(Probe.State.OK);
        assertThat(probe.detail())
                .as("keep the status word while stating where the lock holds")
                .startsWith("installed")
                .contains("plain porelo", "lock holds here", "machine-wide")
                .as("a plain label can also result from legacy account self-entry")
                .doesNotContain("for the machine-wide install");
    }

    @Test
    void doesNotMistakeAnUnreadableLabelForNoProfile() {
        final Probe probe = DoctorCommand.appArmor(AppArmorProfile.State.OUTSIDE, "");

        assertThat(probe.detail())
                .as("failure to read cannot prove an unconfined process")
                .contains("label could not be read", "lock is not held")
                .doesNotContain("no profile", "for this account install");
    }
}
