package org.fuin.porelo.hooks;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.fuin.porelo.wire.Sidecar;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Tests for {@link NftHook}: a stage it does not know is a container that would start without its
 * firewall.
 */
class NftHookTest {

    /** Stands in for a prepared ruleset. */
    private static final String RULES = "devices = { @INTERFACES@ }\n";

    /** The kernel's table of a namespace with one interface beside its loopback. */
    private static final String ONE_INTERFACE =
            "Inter-|   Receive  |  Transmit\n face |bytes |bytes\n    lo: 0 0\n  eth0: 0 0\n";

    private int execute(final Path dir, final String... arguments) throws Exception {
        final Path sidecar = dir.resolve("sidecar.json");
        new Sidecar(
                        Sidecar.VERSION,
                        "uc",
                        "guarded",
                        dir.resolve("ruleset.nft").toString(),
                        "/usr/bin/porelo",
                        dir.toString())
                .writeTo(sidecar);
        return execute(new NftHook(), dir, arguments);
    }

    private int execute(final NftHook hook, final Path dir, final String... arguments)
            throws Exception {
        Sidecar.recordId(dir, "abc123abc123");
        final String state =
                "{\"id\":\"abc123abc123\",\"pid\":4711,\"annotations\":{\""
                        + Sidecar.ANNOTATION
                        + "\":\""
                        + dir.resolve("sidecar.json")
                        + "\"}}";
        return hook.execute(
                arguments,
                new ByteArrayInputStream(state.getBytes(StandardCharsets.UTF_8)),
                new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "prestart", "createContainer"})
    void aStageItDoesNotLoadTheRulesetAtRefusesTheContainer(
            final String stage, @TempDir final Path dir) throws Exception {

        // Every stage but createRuntime was a successful nothing - also none at all - so a
        // descriptor without the stage, or with another, started the container with no ruleset.
        assertThat(stage.isEmpty() ? execute(dir) : execute(dir, stage))
                .as("only the ruleset stage may start the container")
                .isEqualTo(1);
    }

    @Test
    void anNftThatHangsIsStoppedAtTheHooksOwnLimitAndTheLogSaysSo(@TempDir final Path dir)
            throws Exception {

        // The runtime gives the hook 30 seconds and then kills it, which leaves no line saying why;
        // the hook's own limit is the one that has to hold first. The stand-in keeps its output
        // open as a hung nft does.
        Files.writeString(dir.resolve("ruleset.nft"), RULES);
        final Path sidecar = dir.resolve("sidecar.json");
        new Sidecar(
                        Sidecar.VERSION,
                        "uc",
                        "guarded",
                        dir.resolve("ruleset.nft").toString(),
                        "/usr/bin/porelo",
                        dir.toString())
                .writeTo(sidecar);
        Sidecar.recordId(dir, "abc123abc123");
        final String state =
                "{\"ociVersion\":\"1.0.2\",\"id\":\"abc123abc123\",\"status\":\"created\",\"pid\":4711,"
                        + "\"annotations\":{\""
                        + Sidecar.ANNOTATION
                        + "\":\""
                        + sidecar
                        + "\"}}";
        final NftHook hook =
                new NftHook(
                        pid -> List.of("sh", "-c", "exec sleep 60"),
                        Duration.ofSeconds(1),
                        pid -> ONE_INTERFACE,
                        pid -> "");

        final int exit =
                assertTimeoutPreemptively(
                        Duration.ofSeconds(20),
                        () ->
                                hook.execute(
                                        new String[] {"createRuntime"},
                                        new ByteArrayInputStream(
                                                state.getBytes(StandardCharsets.UTF_8)),
                                        new PrintStream(
                                                new ByteArrayOutputStream(),
                                                true,
                                                StandardCharsets.UTF_8)));

        assertThat(exit).as("the container is refused").isEqualTo(1);
        assertThat(Files.readString(dir.resolve("hooks.log")))
                .as("a timed out firewall must leave a diagnostic")
                .contains("createRuntime failed: ")
                .contains("timed out");
    }

    @Test
    void anUnsafeProgramRefusesTheContainerAndNamesThePath(@TempDir final Path dir)
            throws Exception {
        execute(dir, "poststop");
        Files.writeString(dir.resolve("ruleset.nft"), RULES);
        final NftHook hook =
                new NftHook(
                        pid ->
                                NftHook.command(
                                        pid,
                                        name -> {
                                            final String reason =
                                                    "Refusing /usr/sbin/"
                                                            + name
                                                            + ": not owned by root";
                                            throw new java.io.UncheckedIOException(
                                                    reason, new java.io.IOException(reason));
                                        }),
                        NftHook.LIMIT,
                        pid -> ONE_INTERFACE,
                        pid -> "");

        assertThat(execute(hook, dir, "createRuntime"))
                .as("a refused program must never leave a container running without its firewall")
                .isEqualTo(1);
        assertThat(Files.readString(dir.resolve("hooks.log")))
                .as("the operator needs the unsafe path and the reason for the refusal")
                .contains("createRuntime failed: Refusing /usr/sbin/nsenter: not owned by root");
    }

    /** A hook that keeps what it would load, in a namespace with these interfaces. */
    private int load(final Path dir, final String ruleset, final NftHook.Table interfaces)
            throws Exception {
        return load(dir, ruleset, interfaces, pid -> "");
    }

    /** As {@link #load(Path, String, NftHook.Table)}, with these routes. */
    private int load(
            final Path dir,
            final String ruleset,
            final NftHook.Table interfaces,
            final NftHook.Table addresses)
            throws Exception {
        execute(dir, "poststop");
        Files.writeString(dir.resolve("ruleset.nft"), ruleset);
        return execute(
                new NftHook(
                        pid -> List.of("sh", "-c", "cat > \"$1\"", "nft", dir + "/loaded"),
                        NftHook.LIMIT,
                        interfaces,
                        addresses),
                dir,
                "createRuntime");
    }

    @Test
    void theNetworksOwnAddressesAreRecordedOfThisRunAlone(@TempDir final Path dir)
            throws Exception {
        assertThat(
                        load(
                                dir,
                                RULES,
                                pid -> ONE_INTERFACE,
                                pid ->
                                        """
                                        Local:
                                          +-- 0.0.0.0/0 3 0 5
                                             |-- 10.0.0.0
                                                /24 link UNICAST
                                             |-- 10.0.0.53
                                                /32 host LOCAL
                                             |-- 10.0.0.255
                                                /32 link BROADCAST
                                        """))
                .isZero();
        assertThat(org.fuin.porelo.wire.OwnAddresses.read(dir)).containsExactly("10.0.0.53");

        assertThat(
                        load(
                                dir,
                                RULES,
                                pid -> ONE_INTERFACE,
                                pid -> {
                                    throw new java.io.IOException("no table");
                                }))
                .as("without them every asked resolver needs a count, which refuses no container")
                .isZero();
        assertThat(org.fuin.porelo.wire.OwnAddresses.read(dir))
                .as("an earlier run's say nothing about this one")
                .isEmpty();
    }

    @Test
    void theRulesAreLoadedOnEveryInterfaceButTheLoopbackAndTheNamesRecorded(@TempDir final Path dir)
            throws Exception {
        final java.util.concurrent.atomic.AtomicLong asked =
                new java.util.concurrent.atomic.AtomicLong();

        assertThat(
                        load(
                                dir,
                                RULES,
                                pid -> {
                                    asked.set(pid);
                                    return ONE_INTERFACE + "   wg0: 0 0\n";
                                }))
                .isZero();
        assertThat(asked).as("the container's own namespace").hasValue(4711);
        assertThat(dir.resolve("loaded")).hasContent("devices = { \"eth0\", \"wg0\" }");
        assertThat(dir.resolve("interfaces"))
                .as("what the start and a resume compare the loaded rules with")
                .hasContent("eth0\nwg0\n");
    }

    @Test
    void aNamespaceWithoutAUsableInterfaceRefusesTheContainerAndNothingIsLoaded(
            @TempDir final Path dir) throws Exception {
        final String loopback = "Inter-|\n face |\n    lo: 0 0\n";

        for (final String table : List.of(loopback, "", ONE_INTERFACE + "  a\"b: 0 0\n")) {
            assertThat(load(dir, RULES, pid -> table))
                    .as("rules on no interface, or not on every one, hold nothing: %s", table)
                    .isEqualTo(1);
            assertThat(dir.resolve("loaded")).doesNotExist();
        }
        assertThat(
                        load(
                                dir,
                                RULES,
                                pid -> {
                                    throw new java.io.IOException("no such process");
                                }))
                .as("a table that cannot be read")
                .isEqualTo(1);
        assertThat(dir.resolve("loaded")).doesNotExist();
        assertThat(Files.readString(dir.resolve("hooks.log")))
                .contains("no network interface but its loopback", "no such process");
    }

    @Test
    void aRulesetWithoutAPlaceForTheInterfacesRefusesTheContainer(@TempDir final Path dir)
            throws Exception {
        // One an earlier Porelo prepared: it would load, on another hook than the one compared.
        assertThat(load(dir, "table inet porelo {}\n", pid -> ONE_INTERFACE)).isEqualTo(1);
        assertThat(dir.resolve("loaded")).doesNotExist();
    }

    @Test
    void namesThatCannotBeRecordedRefuseTheContainerBeforeAnythingIsLoaded(@TempDir final Path dir)
            throws Exception {
        // A directory stands where the record goes.
        Files.createDirectories(dir.resolve("interfaces/x"));

        assertThat(load(dir, RULES, pid -> ONE_INTERFACE)).isEqualTo(1);
        assertThat(dir.resolve("loaded")).doesNotExist();
    }

    @Test
    void theInterfacesOfARunningProcessAreReadFromTheKernel() throws Exception {
        // The kernel gives the table's size as 0, so a read by size finds nothing.
        assertThat(NftHook.table(ProcessHandle.current().pid())).contains("lo:");
    }

    @Test
    void theRulesetCommandUsesCheckedAbsolutePrograms() {
        assertThat(NftHook.command(4711, name -> Path.of("/usr/sbin", name)))
                .as("PATH must not choose either program that loads the firewall")
                .containsExactly(
                        "/usr/sbin/nsenter",
                        "--target",
                        "4711",
                        "--net",
                        "/usr/sbin/nft",
                        "--file",
                        "-");
    }

    @Test
    void theHooksLimitIsBelowTheRuntimes() {
        assertThat(NftHook.LIMIT)
                .as("the hook must report before the runtime kills it")
                .isLessThan(Duration.ofSeconds(30));
    }

    @Test
    void poststopHasNothingToUnload(@TempDir final Path dir) throws Exception {

        assertThat(execute(dir, "poststop")).as("a stopped namespace needs no firewall").isZero();
    }

    @Test
    void rulesNotWrittenWholeRefuseTheContainerWhateverNftAnswers(@TempDir final Path dir)
            throws Exception {
        execute(dir, "poststop");
        // More than a pipe holds, to a program that reads none of it and ends well.
        Files.writeString(dir.resolve("ruleset.nft"), RULES + "# rule\n".repeat(100_000));
        final NftHook hook =
                new NftHook(
                        pid -> List.of("sh", "-c", "exec 0<&-; exit 0"),
                        NftHook.LIMIT,
                        pid -> ONE_INTERFACE,
                        pid -> "");

        assertThat(execute(hook, dir, "createRuntime"))
                .as("the namespace holds no rules, or a part of them")
                .isEqualTo(1);
        assertThat(Files.readString(dir.resolve("hooks.log")))
                .contains("could not be written to nft whole");
    }
}
