package org.fuin.porelo.app.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.fuin.porelo.vault.VaultEntry;
import org.fuin.porelo.vault.VaultException;
import org.fuin.porelo.vault.VaultFile;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** One check decrypts the vault once, and never answers from what the vault held before. */
class VaultReadingTest {

    @TempDir Path dir;

    private final byte[] share = new byte[32];

    private final AtomicInteger opened = new AtomicInteger();

    private boolean withdrawn;

    private final VaultFile.Opener opener =
            VaultFile.Opener.keptShare(
                    () -> {
                        if (withdrawn) {
                            throw new VaultException("locked");
                        }
                        return share.clone();
                    });

    private VaultFile vault;

    @BeforeEach
    void aVaultWithOneEntry() {
        vault =
                new VaultFile(dir.resolve("vault.bin")) {
                    @Override
                    public Map<String, VaultEntry> read(final Opener with) {
                        opened.incrementAndGet();
                        return super.read(with);
                    }
                };
        vault.write(Map.of("first", VaultEntry.of("marker")), share);
    }

    @Test
    void oneCheckOpensItOnceAndTheNextOneAnew() {
        for (int check = 1; check <= 2; check++) {
            VaultReading.once(
                    () -> {
                        for (int caller = 0; caller < 3; caller++) {
                            assertThat(names()).containsExactly("first");
                        }
                        return VaultReading.once(this::names);
                    });
            assertThat(opened).hasValue(check);
        }
    }

    @Test
    void withoutACheckEveryCallerOpensIt() {
        names();
        names();

        assertThat(opened).hasValue(2);
    }

    // Harm: a person signs in, and the start still says the credential is missing.
    @Test
    void whatIsStoredDuringACheckIsReadAtTheNextQuestion() {
        VaultReading.once(
                () -> {
                    names();
                    vault.update(
                            VaultFile.Opener.share(share.clone()),
                            before -> {
                                final Map<String, VaultEntry> after =
                                        new java.util.LinkedHashMap<>(before);
                                after.put("second", VaultEntry.of("marker"));
                                return after;
                            });
                    return assertThat(names()).containsExactlyInAnyOrder("first", "second");
                });
    }

    @Test
    void aCheckToldSoReadsItAgain() {
        VaultReading.once(
                () -> {
                    names();
                    VaultReading.again();
                    return names();
                });

        assertThat(opened).hasValue(2);
    }

    // Harm: what one opener decrypted is handed to a caller who cannot open the vault.
    @Test
    void anotherOpenerIsAnsweredOnlyWhenItOpensTheVault() {
        final byte[] other = share.clone();
        other[0]++;
        VaultReading.once(
                () -> {
                    names();
                    for (final VaultFile.Opener wrong :
                            java.util.List.of(
                                    VaultFile.Opener.share(other),
                                    VaultFile.Opener.passphrase("wrong".toCharArray()))) {
                        assertThatThrownBy(() -> VaultReading.entries(vault, wrong))
                                .isInstanceOf(VaultException.class);
                    }
                    return assertThat(names()).containsExactly("first");
                });
    }

    // Harm: a vault locked during a check still gives out its credentials.
    @Test
    void aKeptShareThatWasWithdrawnIsAnsweredNoMore() {
        VaultReading.once(
                () -> {
                    names();
                    withdrawn = true;
                    return assertThatThrownBy(this::names)
                            .isInstanceOf(VaultException.class)
                            .hasMessage("locked");
                });
        assertThat(opened).hasValue(1);
    }

    private java.util.Set<String> names() {
        return VaultReading.entries(vault, opener).keySet();
    }
}
