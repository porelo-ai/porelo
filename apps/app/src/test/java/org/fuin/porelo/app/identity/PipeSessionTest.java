package org.fuin.porelo.app.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.fuin.porelo.app.RegistryCheckout;
import org.fuin.porelo.app.account.AccountConfig;
import org.fuin.porelo.app.account.KeePassXcPrograms;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.wire.HostSystem;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Harm: on Windows a key goes to a program that only got to the pipe first, or a password or a key
 * is left where somebody else reads it.
 */
class PipeSessionTest {

    private static final String PASSWORD = "pässword €";

    private static final byte[] KEY = "a private key".getBytes(StandardCharsets.UTF_8);

    @TempDir Path dir;

    private RegistryCheckout registry;

    private final AtomicInteger made = new AtomicInteger();

    /** Said to have opened each pipe; 0 for the program started. */
    private long stranger;

    @BeforeEach
    void checkout() throws Exception {
        registry = new RegistryCheckout(dir);
    }

    @AfterEach
    void tidyUp() throws Exception {
        registry.close();
    }

    /** A pipe of this system that a file system keeps: whoever starts it is its opener. */
    private final class Fifo implements PipeSession.Pipe {

        private final Path file;

        private final KeePassXcJavaStandIn standIn;

        Fifo(final KeePassXcJavaStandIn standIn) {
            this.standIn = standIn;
            this.file = dir.resolve("pipe-" + System.nanoTime());
            registry.runner.runOrFail(Command.of("mkfifo", file.toString()));
        }

        @Override
        public String name() {
            return file.toString();
        }

        @Override
        public long opener() {
            return stranger != 0 ? stranger : standIn.last().pid();
        }

        @Override
        public void give(final byte[] bytes) throws IOException {
            Files.write(file, bytes);
        }

        @Override
        public void close() throws IOException {
            Files.deleteIfExists(file);
        }
    }

    private Map<String, String> run(
            final KeePassXcJavaStandIn standIn,
            final @Nullable String typed,
            final PipeSession.Pipes pipes)
            throws IdentityChange.Refused {
        final PipeSession session =
                new PipeSession(
                        (prompt, limit) -> typed == null ? null : typed.toCharArray(),
                        pipes,
                        standIn::start);
        return session.run(
                registry.context(),
                new KeePassXcPrograms(
                        HostSystem.WINDOWS,
                        dir.resolve("keepassxc-cli.exe"),
                        dir.resolve("KeePassXC.exe"),
                        each -> null),
                () -> {
                    if (refusal != null) {
                        throw refusal;
                    }
                    made.incrementAndGet();
                    if (interrupts) {
                        Thread.currentThread().interrupt();
                    }
                    return KEY.clone();
                },
                "people.kdbx",
                "ssh/alice",
                Duration.ofSeconds(5));
    }

    /** Whether the person ends the run while the key is made. */
    private boolean interrupts;

    /** Why no key can be made, or {@code null}. */
    private IdentityChange.@Nullable Refused refusal;

    private Map<String, String> run(
            final KeePassXcJavaStandIn standIn, final @Nullable String typed)
            throws IdentityChange.Refused {
        return run(standIn, typed, room -> new Fifo(standIn));
    }

    @Test
    void thePasswordReachesEachCallAndTheKeyAndItsSettingsArriveAsTheyAre() throws Exception {
        final KeePassXcJavaStandIn standIn = new KeePassXcJavaStandIn(dir, "nothing");

        assertThat(run(standIn, PASSWORD))
                .isEqualTo(Map.of("add", "0", "key", "0", "settings", "0"));

        assertThat(standIn.calls())
                .containsExactly(
                        "add " + PASSWORD,
                        "attachment-import " + PASSWORD,
                        "attachment-import " + PASSWORD);
        assertThat(standIn.attachment("id_ed25519")).isEqualTo(KEY);
        assertThat(standIn.attachment("KeeAgent.settings")).isEqualTo(KeePassXcKey.settings());
        assertThat(standIn.started)
                .as("neither is in an argument or a variable")
                .allSatisfy(
                        command ->
                                assertThat(command.arguments() + " " + command.environment())
                                        .doesNotContain(PASSWORD)
                                        .doesNotContain("a private key"));
    }

    @Test
    void aProgramThatOpensThePipeFirstGetsNothingAndNoKeyIsMade() throws Exception {
        final KeePassXcJavaStandIn standIn = new KeePassXcJavaStandIn(dir, "nothing");
        stranger = 1;

        final Map<String, String> ended = run(standIn, PASSWORD);

        assertThat(made).as("the key is made for the program started alone").hasValue(0);
        assertThat(standIn.took("id_ed25519")).isFalse();
        assertThat(ended).containsEntry("rm", "Successfully recycled entry ssh/alice.");
        assertThat(ended.get("key")).isNotEqualTo("0");
        assertThat(ended).doesNotContainKey("settings");
    }

    @Test
    void withNoPasswordInTimeNothingIsStarted() throws Exception {
        final KeePassXcJavaStandIn standIn = new KeePassXcJavaStandIn(dir, "nothing");

        assertThat(run(standIn, null)).containsOnlyKeys("typed");

        assertThat(standIn.started).isEmpty();
        assertThat(made).hasValue(0);
    }

    @Test
    void aPipeThatFailsTakesTheEntryOutAgainAndNoFileIsWrittenInstead() throws Exception {
        final KeePassXcJavaStandIn standIn = new KeePassXcJavaStandIn(dir, "nothing");

        final Map<String, String> ended =
                run(
                        standIn,
                        PASSWORD,
                        room -> {
                            throw new IOException("Windows refused a pipe");
                        });

        assertThat(ended).containsEntry("add", "0").containsKey("rm");
        assertThat(ended.get("key")).isNotEqualTo("0");
        assertThat(standIn.calls()).isEqualTo(List.of("add " + PASSWORD, "rm " + PASSWORD));
        assertThat(made).hasValue(0);
    }

    /** Harm: an entry without a key stays in the database and no answer names it. */
    @Test
    void aKeyThatCannotBeMadeTakesTheEntryOutAgainAndIsRefusedInItsOwnWords() throws Exception {
        final KeePassXcJavaStandIn standIn = new KeePassXcJavaStandIn(dir, "nothing");
        refusal = new IdentityChange.Refused(65, null, "the note cannot be kept");

        assertThatThrownBy(() -> run(standIn, PASSWORD)).isSameAs(refusal);

        assertThat(standIn.calls()).startsWith("add " + PASSWORD).endsWith("rm " + PASSWORD);
        assertThat(standIn.took("id_ed25519")).isFalse();
    }

    /** Harm: an entry without a key stays in the database and no answer names it. */
    @Test
    void anEntryThatCouldNotBeTakenOutAgainIsNamedInTheRefusal() throws Exception {
        final KeePassXcJavaStandIn standIn = new KeePassXcJavaStandIn(dir, "rm");
        refusal = new IdentityChange.Refused(65, "note-lost", "the note cannot be kept");

        assertThatThrownBy(() -> run(standIn, PASSWORD))
                .isInstanceOfSatisfying(
                        IdentityChange.Refused.class,
                        refused -> {
                            assertThat(refused.code()).isEqualTo(65);
                            assertThat(refused.reason()).isEqualTo("note-lost");
                            assertThat(refused.words())
                                    .contains("the note cannot be kept", "remove ssh/alice");
                        });
    }

    /** Harm: Ctrl+C while the key goes in ends the removal too, and the half-made entry stays. */
    @Test
    void anInterruptDuringTheImportStillTakesTheEntryOut() throws Exception {
        final KeePassXcJavaStandIn standIn = new KeePassXcJavaStandIn(dir, "nothing");
        interrupts = true;

        final Map<String, String> ended = run(standIn, PASSWORD);

        assertThat(Thread.interrupted()).as("the interrupt is said again").isTrue();
        assertThat(ended).containsEntry("rm", "Successfully recycled entry ssh/alice.");
        assertThat(standIn.overlapped)
                .as("the import has ended before the entry is taken out")
                .isFalse();
    }

    /** Harm: a KeePassXC that stops reading holds Porelo, and the password in it, for good. */
    @Test
    void aPasswordLongerThanThePipeTakesNoLongerThanTheCallMay() throws Exception {
        final KeePassXcJavaStandIn standIn = new KeePassXcJavaStandIn(dir, "silent add");
        // A call may take 120 s, here a tenth of it.
        registry.account(
                AccountConfig.read(new StringReader("limits:\n  machines: 0.1\n"), "test"));
        final long since = System.nanoTime();

        final Map<String, String> ended = run(standIn, "x".repeat(300_000));

        assertThat(ended).isEqualTo(Map.of("add", "124"));
        assertThat(Duration.ofNanos(System.nanoTime() - since)).isLessThan(Duration.ofSeconds(25));
        assertThat(standIn.last().waitFor(5, TimeUnit.SECONDS)).as("it is ended").isTrue();
    }

    @Test
    void settingsThatAreRefusedTakeTheEntryOutAgain() throws Exception {
        final KeePassXcJavaStandIn standIn = new KeePassXcJavaStandIn(dir, "KeeAgent.settings");

        final Map<String, String> ended = run(standIn, PASSWORD);

        assertThat(ended).containsEntry("key", "0").containsEntry("settings", "1");
        assertThat(ended).containsEntry("rm", "Successfully recycled entry ssh/alice.");
    }
}
