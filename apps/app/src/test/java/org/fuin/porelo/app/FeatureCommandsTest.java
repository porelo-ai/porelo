package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.core.feature.FeatureHold;
import org.fuin.porelo.core.feature.FeatureLocks;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

/**
 * {@code porelo feature holders}, {@code hold}, {@code take} and the hidden {@code keep}, on real
 * locks.
 */
class FeatureCommandsTest {

    @TempDir Path directory;

    private FeatureLocks locks;

    private final StringWriter out = new StringWriter();

    private final StringWriter err = new StringWriter();

    @BeforeEach
    void install() throws Exception {
        locks = FeatureLocks.at(directory);
        Files.createFile(directory.resolve("forge.lock"));
        Files.createDirectory(directory.resolve("forge.d"));
    }

    private int run(Object command, String... args) {
        final CommandLine line = new CommandLine(command);
        line.setOut(new PrintWriter(out));
        line.setErr(new PrintWriter(err));
        return line.execute(args);
    }

    private FeatureHold held(String why) throws Exception {
        return ((FeatureLocks.Held) locks.hold("forge", "porelod", why)).hold();
    }

    @Test
    void holdersNamesEachHolderAndWhy() throws Exception {
        try (FeatureHold hold = held("lends a forge token to one task")) {
            assertThat(run(new FeatureHoldersCommand(locks))).as(err.toString()).isZero();
        }
        assertThat(out.toString())
                .startsWith("forge: held by\n  porelod (")
                .contains("lends a forge token to one task");
    }

    @Test
    void holdersAsJsonIsTheContractsObject() throws Exception {
        try (FeatureHold hold = held("lends a forge token to one task")) {
            assertThat(run(new FeatureHoldersCommand(locks), "--json", "forge")).isZero();
        }
        final Map<String, Object> document = map(Json.parseExact(out.toString().strip()));
        assertThat(document).containsEntry("version", 1L);
        final Map<String, Object> forge =
                map(((java.util.List<?>) document.get("features")).getFirst());
        assertThat(forge).containsEntry("feature", "forge").containsEntry("installed", true);
        final Map<String, Object> holder =
                map(((java.util.List<?>) forge.get("holders")).getFirst());
        assertThat(holder.keySet())
                .containsExactly("holder", "user", "pid", "start", "since", "why");
        assertThat(holder).containsEntry("holder", "porelod");
    }

    private static Map<String, Object> map(Object json) {
        final Map<String, Object> map = new java.util.LinkedHashMap<>();
        ((Map<?, ?>) json).forEach((key, value) -> map.put((String) key, value));
        return map;
    }

    @Test
    void holdersOfAFeatureNotInstalledSaysSoAndAWrongNameIs64() {
        assertThat(run(new FeatureHoldersCommand(locks), "--json", "matrix")).isZero();
        assertThat(out.toString()).contains("\"installed\":false");
        assertThat(run(new FeatureHoldersCommand(locks), "Matrix")).isEqualTo(64);
    }

    @Test
    void holdRunsTheCommandWhileHoldingAndPassesItsStatusOn() {
        assertThat(
                        run(
                                new FeatureHoldCommand(locks),
                                "forge",
                                "--why",
                                "a test",
                                "--",
                                "echo",
                                "marker"))
                .as(err.toString())
                .isZero();
        assertThat(run(new FeatureHoldCommand(locks), "forge", "--why", "a test", "--", "false"))
                .isEqualTo(1);
        assertThat(directory.resolve("forge.d")).isEmptyDirectory();
    }

    @Test
    void holdRefusesWithoutRunningWhileTakenOutOrNotInstalled() throws Exception {
        try (AutoCloseable taken = ((FeatureLocks.Taken) locks.take("forge")).lock()) {
            assertThat(
                            run(
                                    new FeatureHoldCommand(locks),
                                    "forge",
                                    "--why",
                                    "a test",
                                    "--",
                                    "echo",
                                    "marker"))
                    .isEqualTo(75);
        }
        assertThat(err.toString()).contains("forge is being taken out");
        assertThat(
                        run(
                                new FeatureHoldCommand(locks),
                                "matrix",
                                "--why",
                                "a test",
                                "--",
                                "echo",
                                "marker"))
                .isEqualTo(69);
        assertThat(
                        run(
                                new FeatureHoldCommand(locks),
                                "forge",
                                "--why",
                                "two\nlines",
                                "--",
                                "echo",
                                "marker"))
                .isEqualTo(64);
    }

    @Test
    void takeIsRefusedToAnAccountThatIsNotRootAndPrintsTheHoldersWhenHeld() throws Exception {
        final String self = Long.toString(ProcessHandle.current().pid());
        assertThat(
                        run(
                                new FeatureTakeCommand(
                                        locks, (feature, pid, start, atMost) -> "0", () -> false),
                                "forge",
                                "--until-pid",
                                self))
                .isEqualTo(69);
        assertThat(err.toString()).contains("only root");
        assertThat(
                        run(
                                new FeatureTakeCommand(
                                        locks, (feature, pid, start, atMost) -> "0", () -> true),
                                "forge",
                                "--until-pid",
                                "0"))
                .isEqualTo(64);
        assertThat(
                        run(
                                new FeatureTakeCommand(
                                        locks, (feature, pid, start, atMost) -> "0", () -> true),
                                "forge",
                                "--until-pid",
                                self))
                .isZero();
        assertThat(
                        run(
                                new FeatureTakeCommand(
                                        locks,
                                        (feature, pid, start, atMost) ->
                                                "75\tporelod (alice, pid 7): lends a token",
                                        () -> true),
                                "forge",
                                "--until-pid",
                                self))
                .isEqualTo(75);
        assertThat(out.toString())
                .contains("forge is held")
                .contains("  porelod (alice, pid 7): lends a token");
        assertThat(
                        run(
                                new FeatureTakeCommand(
                                        locks, (feature, pid, start, atMost) -> "0", () -> true),
                                "matrix",
                                "--until-pid",
                                self))
                .as("no lock file: cannot check")
                .isEqualTo(69);
    }

    @Test
    void keepTakesNothingForAnAccountThatIsNotRoot() throws Exception {
        final ByteArrayOutputStream answer = new ByteArrayOutputStream();
        assertThat(
                        run(
                                new FeatureKeepCommand(
                                        locks,
                                        new PrintStream(answer, true, StandardCharsets.UTF_8),
                                        () -> false),
                                "forge",
                                "--until-pid",
                                "1",
                                "--until-start",
                                "0",
                                "--at-most",
                                "900"))
                .isZero();
        assertThat(answer.toString(StandardCharsets.UTF_8)).startsWith("69\tonly root");
        try (FeatureHold hold = held("is still holdable")) {
            assertThat(hold).as("no exclusive lock was left behind").isNotNull();
        }
    }

    @Test
    void keepAnswersHeldWithEveryHolder() throws Exception {
        final ByteArrayOutputStream answer = new ByteArrayOutputStream();
        try (FeatureHold hold = held("lends a forge token to one task")) {
            assertThat(
                            run(
                                    new FeatureKeepCommand(
                                            locks,
                                            new PrintStream(answer, true, StandardCharsets.UTF_8),
                                            () -> true),
                                    "forge",
                                    "--until-pid",
                                    "1",
                                    "--until-start",
                                    "0",
                                    "--at-most",
                                    "900"))
                    .isZero();
        }
        assertThat(answer.toString(StandardCharsets.UTF_8))
                .startsWith("75\tporelod (")
                .contains("lends a forge token to one task");
    }

    /** Starts a keeper of forge for this test's own process, and waits for its first line. */
    private Thread keeper(String atMost) throws Exception {
        final long self = ProcessHandle.current().pid();
        final long start = FeatureKeepCommand.startOf(self).orElseThrow();
        final ByteArrayOutputStream answer = new ByteArrayOutputStream();
        final Thread keeping =
                Thread.ofPlatform()
                        .start(
                                () ->
                                        run(
                                                new FeatureKeepCommand(
                                                        locks,
                                                        new PrintStream(
                                                                answer,
                                                                true,
                                                                StandardCharsets.UTF_8),
                                                        () -> true),
                                                "forge",
                                                "--until-pid",
                                                Long.toString(self),
                                                "--until-start",
                                                Long.toString(start),
                                                "--at-most",
                                                atMost));
        while (answer.size() == 0 && keeping.isAlive()) Thread.sleep(20);
        assertThat(answer.toString(StandardCharsets.UTF_8)).isEqualTo("0" + System.lineSeparator());
        assertThat(locks.takenOut("forge")).as("kept").isTrue();
        return keeping;
    }

    @Test
    void keepLetsGoWhenItsTimeRunsOutThoughTheNamedProcessRuns() throws Exception {
        final Thread keeping = keeper("1");
        keeping.join(5000);
        assertThat(keeping.isAlive()).isFalse();
        assertThat(locks.takenOut("forge")).isFalse();
    }

    @Test
    void keepLetsGoWhenTheLockFileIsGoneOrReplaced() throws Exception {
        final Thread keeping = keeper("900");
        Files.delete(directory.resolve("forge.lock"));
        Files.createFile(directory.resolve("forge.lock"));
        keeping.join(5000);
        assertThat(keeping.isAlive()).as("the removal finished: nothing to keep").isFalse();
    }

    @Test
    void giveBackEndsAKeptLockAtOnceAndIsQuietWhenNoneIsKept() throws Exception {
        assertThat(run(new FeatureGiveBackCommand(locks, () -> true), "forge"))
                .as("nothing kept: nothing to do")
                .isZero();
        final Thread keeping = keeper("900");
        assertThat(run(new FeatureGiveBackCommand(locks, () -> false), "forge"))
                .as("only root")
                .isEqualTo(69);
        assertThat(locks.takenOut("forge")).isTrue();
        assertThat(run(new FeatureGiveBackCommand(locks, () -> true), "Forge")).isEqualTo(64);
        assertThat(run(new FeatureGiveBackCommand(locks, () -> true), "forge")).isZero();
        keeping.join(5000);
        assertThat(keeping.isAlive()).isFalse();
        assertThat(locks.takenOut("forge")).isFalse();
        assertThat(locks.giveBackFile("forge")).as("asked once, then cleared").doesNotExist();
    }

    @Test
    void giveBackSaysSoWhenTheFeatureIsHeldByARemovalThatIsNoKeptLock() throws Exception {
        final var removal = (FeatureLocks.Taken) locks.take("forge");
        try (AutoCloseable held = removal.lock()) {
            assertThat(run(new FeatureGiveBackCommand(locks, () -> true), "forge")).isEqualTo(69);
            assertThat(err.toString()).contains("no kept lock");
        }
        assertThat(locks.giveBackFile("forge")).doesNotExist();
    }

    @Test
    void takeRefusesATimeOutsideItsRangeAndHandsItToTheKeeper() throws Exception {
        final String self = Long.toString(ProcessHandle.current().pid());
        final long[] given = new long[1];
        final FeatureTakeCommand.Keeper keeper =
                (feature, pid, start, atMost) -> {
                    given[0] = atMost;
                    return "0";
                };
        for (final String wrong : List.of("0", "86401"))
            assertThat(
                            run(
                                    new FeatureTakeCommand(locks, keeper, () -> true),
                                    "forge",
                                    "--until-pid",
                                    self,
                                    "--at-most",
                                    wrong))
                    .isEqualTo(64);
        assertThat(
                        run(
                                new FeatureTakeCommand(locks, keeper, () -> true),
                                "forge",
                                "--until-pid",
                                self))
                .isZero();
        assertThat(given[0]).as("the default").isEqualTo(900);
        assertThat(
                        run(
                                new FeatureTakeCommand(locks, keeper, () -> true),
                                "forge",
                                "--until-pid",
                                self,
                                "--at-most",
                                "3600"))
                .isZero();
        assertThat(given[0]).isEqualTo(3600);
    }

    @Test
    void keepTakesTheLockAndKeepsItUntilTheNamedProcessEnds() throws Exception {
        final Process named = new ProcessBuilder("sleep", "2").start();
        final long start = FeatureKeepCommand.startOf(named.pid()).orElseThrow();
        final ByteArrayOutputStream answer = new ByteArrayOutputStream();
        final Thread keeping =
                Thread.ofPlatform()
                        .start(
                                () ->
                                        run(
                                                new FeatureKeepCommand(
                                                        locks,
                                                        new PrintStream(
                                                                answer,
                                                                true,
                                                                StandardCharsets.UTF_8),
                                                        () -> true),
                                                "forge",
                                                "--until-pid",
                                                Long.toString(named.pid()),
                                                "--until-start",
                                                Long.toString(start),
                                                "--at-most",
                                                "900"));
        while (answer.size() == 0 && keeping.isAlive()) Thread.sleep(20);
        assertThat(answer.toString(StandardCharsets.UTF_8)).isEqualTo("0" + System.lineSeparator());
        assertThat(locks.hold("forge", "porelod", "a test"))
                .as("kept while the named process runs")
                .isInstanceOf(FeatureLocks.BeingTakenOut.class);
        named.waitFor();
        keeping.join(5000);
        assertThat(keeping.isAlive()).isFalse();
        final var after = locks.hold("forge", "porelod", "a test");
        assertThat(after).as("let go once it ended").isInstanceOf(FeatureLocks.Held.class);
        ((FeatureLocks.Held) after).hold().close();
    }
}
