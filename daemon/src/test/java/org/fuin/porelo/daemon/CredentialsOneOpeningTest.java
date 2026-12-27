package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.fuin.porelo.app.account.HostVaultAccess;
import org.fuin.porelo.app.account.VaultNames;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.contracts.daemon.vault.CredentialRecord;
import org.fuin.porelo.contracts.daemon.vault.CredentialsAnswer;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.vault.VaultEntry;
import org.fuin.porelo.vault.VaultException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * One list of the credentials opens the vault once. Harm: opening with a passphrase derives a key
 * for a fifth of a second and 64 MiB, so a list that opened it for every record kept windows
 * waiting.
 */
class CredentialsOneOpeningTest {

    /** What opens the test's vault; an invented one. */
    private static final byte[] SHARE = new byte[32];

    @TempDir Path dir;

    private final AtomicInteger openings = new AtomicInteger();

    private boolean open = true;

    private PoreloContext context() {
        final XdgPaths xdg = XdgPaths.of(name -> null, dir);
        return new PoreloContext(
                        new FakeCommandRunner(),
                        new PoreloPaths(xdg, dir.resolve("bin")),
                        args -> 0)
                .withHostVault(
                        new HostVaultAccess() {
                            @Override
                            public void keep(final byte[] share) {
                                throw new AssertionError("no share is handed over");
                            }

                            @Override
                            public boolean isOpen() {
                                return open;
                            }

                            @Override
                            public byte[] share() {
                                openings.incrementAndGet();
                                return SHARE.clone();
                            }

                            @Override
                            public boolean forget() {
                                throw new AssertionError("a list shuts nothing");
                            }
                        });
    }

    private static String record(final String id, final String source, final String location) {
        return "{\"id\":\"%s\",\"instance\":{\"adapter\":\"git\",\"address\":\"https://%s.example/\"},"
                        .formatted(id, id)
                + "\"holder\":{\"kind\":\"PERSON\"},\"kind\":\"token\",\"parameters\":{},\"carried\":[],"
                + "\"source\":\"%s\",".formatted(source)
                + (location == null ? "" : "\"location\":\"%s\",".formatted(location))
                + "\"confirmed\":false}";
    }

    private static void records(final PoreloContext context, final String... records)
            throws Exception {
        final Path file = context.paths().vault().credentialRegistry();
        Files.createDirectories(file.getParent());
        Files.writeString(file, "{\"credentials\":[" + String.join(",", records) + "]}");
        assertThat(context.credentialRegistry().all())
                .as("the records the test wrote")
                .hasSize(records.length);
    }

    private static Map<String, Boolean> present(final CredentialsAnswer answer) {
        final Map<String, Boolean> present = new LinkedHashMap<>();
        for (final CredentialRecord record : answer.records()) {
            present.put(record.id(), record.present());
        }
        return present;
    }

    @Test
    void aListOfSeveralRecordedCredentialsOpensTheVaultOnce() throws Exception {
        final PoreloContext context = context();
        records(
                context,
                record("one", "VAULT", null),
                record("two", "VAULT", null),
                record("three", "VAULT", null));
        final String held = context.credentialRegistry().all().getFirst().vaultName();
        context.vault()
                .write(
                        Map.of(
                                "example",
                                new VaultEntry("invented", "api-key"),
                                held,
                                new VaultEntry("invented", "token"),
                                VaultNames.GRANT_PREFIX + "example",
                                new VaultEntry("invented", "grant")),
                        SHARE);
        openings.set(0);

        final CredentialsAnswer answer = VaultMethods.listed(context);

        assertThat(openings).as("openings of the vault for one list").hasValue(1);
        assertThat(answer.readable()).as("the vault is open").isTrue();
        assertThat(answer.credentials())
                .as("the entries that are credentials")
                .singleElement()
                .satisfies(row -> assertThat(row.name()).isEqualTo("example"));
        assertThat(present(answer))
                .as("which record's value is there")
                .containsExactlyInAnyOrderEntriesOf(
                        Map.of("one", true, "two", false, "three", false));
    }

    @Test
    void aShutVaultIsNotOpenedAndHoldsNoRecordsValue() throws Exception {
        final PoreloContext context = context();
        final Path kept = Files.writeString(dir.resolve("kept"), "invented");
        records(
                context,
                record("one", "VAULT", null),
                record("two", "FILE", kept.toString()),
                record("three", "FILE", dir.resolve("absent").toString()),
                record("four", "ENVIRONMENT", "PORELO_TEST_NOT_SET"),
                record("five", "AGENT", "SHA256:invented"));
        context.vault().write(Map.of(), SHARE);
        openings.set(0);
        open = false;

        final CredentialsAnswer answer = VaultMethods.listed(context);

        assertThat(openings).as("openings of a shut vault").hasValue(0);
        assertThat(answer.readable()).as("a shut vault is said to be shut").isFalse();
        assertThat(present(answer))
                .as("a value outside the vault is still seen")
                .containsExactlyInAnyOrderEntriesOf(
                        Map.of(
                                "one", false, "two", true, "three", false, "four", false, "five",
                                false));
    }

    @Test
    void aDamagedVaultIsUnreadableAndRefusesARecordItWouldHold() throws Exception {
        final PoreloContext context = context();
        final Path kept = Files.writeString(dir.resolve("kept"), "invented");
        records(context, record("two", "FILE", kept.toString()));
        context.vault().write(Map.of("example", new VaultEntry("invented", "api-key")), SHARE);
        final byte[] file = Files.readAllBytes(context.vault().path());
        file[file.length - 1] ^= 1;
        Files.write(context.vault().path(), file);

        final CredentialsAnswer answer = VaultMethods.listed(context);
        assertThat(answer.readable()).as("a damaged vault is not an empty one").isFalse();
        assertThat(present(answer)).as("a file's value").containsEntry("two", true);

        records(context, record("one", "VAULT", null));
        assertThatThrownBy(() -> VaultMethods.listed(context))
                .as("whether a damaged vault holds a value is not answered with no")
                .isInstanceOf(VaultException.class)
                .hasMessageContaining("Cannot decrypt");
    }

    @Test
    void withoutAVaultTheListIsEmptyAndReadable() throws Exception {
        final PoreloContext context = context();

        final CredentialsAnswer answer = VaultMethods.listed(context);

        assertThat(answer.exists()).as("there is no vault").isFalse();
        assertThat(answer.readable()).as("nothing is there to unlock").isTrue();
        assertThat(answer.credentials()).as("nothing is held").isEmpty();
    }
}
