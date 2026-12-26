package org.fuin.porelo.vault;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * Tests for {@link KernelKeyring}, against the real kernel.
 *
 * <p>A unique description per run, so a failing test cannot leave something behind that a later run
 * then reads back and passes on.
 */
class KernelKeyringTest {

    private final String description = "porelo-test-" + UUID.randomUUID();

    private final KernelKeyring keyring = new KernelKeyring(description);

    @AfterEach
    void tidyUp() {
        keyring.forget();
    }

    @Test
    void storesAndReadsBackAPassphrase() {

        assumeTrue(
                KernelKeyring.available(),
                "no kernel keyring here: libkeyutils is missing or the kernel refuses it");

        keyring.store("correct horse battery staple".toCharArray());

        assertThat(keyring.read())
                .hasValueSatisfying(
                        value ->
                                assertThat(value)
                                        .containsExactly(
                                                "correct horse battery staple".toCharArray()));
    }

    @Test
    void readsNothingBeforeAnythingIsStored() {

        assumeTrue(
                KernelKeyring.available(),
                "no kernel keyring here: libkeyutils is missing or the kernel refuses it");

        // The ordinary case before the first unlock: empty, not an error.
        assertThat(new KernelKeyring("porelo-never-stored-" + UUID.randomUUID()).read()).isEmpty();
    }

    @Test
    void forgettingRemovesIt() {

        assumeTrue(
                KernelKeyring.available(),
                "no kernel keyring here: libkeyutils is missing or the kernel refuses it");

        keyring.store("secret".toCharArray());
        assertThat(keyring.read()).isPresent();

        assertThat(keyring.forget()).isEqualTo(KernelKeyring.Forgotten.CLEARED);
        assertThat(keyring.read()).isEmpty();
    }

    @Test
    void forgettingSomethingThatIsNotThereIsNotAnError() {

        assumeTrue(
                KernelKeyring.available(),
                "no kernel keyring here: libkeyutils is missing or the kernel refuses it");

        assertThat(new KernelKeyring("porelo-absent-" + UUID.randomUUID()).forget())
                .isEqualTo(KernelKeyring.Forgotten.NOTHING_CACHED);
    }

    /** Harm: a secret whose store was refused stays readable, and nobody knows to remove it. */
    @Test
    void anEntryThatCannotBeRestrictedIsRemovedAgain() {
        assumeTrue(
                KernelKeyring.available(),
                "no kernel keyring here: libkeyutils is missing or the kernel refuses it");

        // Bits no permission has: the kernel makes the key and refuses only this second step.
        assertThatThrownBy(() -> keyring.store("secret".toCharArray(), null, 0x40404040))
                .isInstanceOf(VaultException.class)
                .hasMessageContaining("Cannot restrict the keyring entry");

        assertThat(keyring.forget())
                .as("the refused store left no entry")
                .isEqualTo(KernelKeyring.Forgotten.NOTHING_CACHED);
    }

    @Test
    void anEntryThatStaysAfterARefusedStoreIsNamed() {
        final VaultException cause = new VaultException("Cannot restrict the keyring entry");

        assertThat(KernelKeyring.withdrawn(cause, true)).as("nothing is left").isSameAs(cause);
        assertThat(KernelKeyring.withdrawn(cause, false))
                .as("something is left")
                .hasMessageContaining("could not be removed again")
                .hasCause(cause);
    }

    @Test
    void tellsAbsenceApartFromNotBeingAbleToTell() {
        // The search returns -1 for any reason at all, and treating that as "nothing was cached"
        // told an operator a passphrase was gone while it was still in the keyring. Absence, expiry
        // and revocation are answers; every other errno is not.
        assertThat(KernelKeyring.missing(126)).as("ENOKEY, nothing there").isTrue();
        assertThat(KernelKeyring.missing(127))
                .as("EKEYEXPIRED, and --for makes this ordinary")
                .isTrue();
        assertThat(KernelKeyring.missing(128))
                .as("EKEYREVOKED, as pam_keyinit does at logout")
                .isTrue();
        assertThat(KernelKeyring.missing(13))
                .as("EACCES settles nothing about the secret")
                .isFalse();
        assertThat(KernelKeyring.missing(12)).as("ENOMEM settles nothing either").isFalse();
        assertThat(KernelKeyring.missing(0)).as("no errno at all is not absence").isFalse();
    }

    @Test
    void findsWhatWasStoredEvenWithoutTheSessionLink() {
        // The key is added to the user keyring and was searched for in the session keyring, which
        // finds it only through a link - and pam_keyinit revokes a session keyring at logout, so a
        // process outliving its login searched a revoked keyring while the key sat in @u.
        assumeTrue(
                KernelKeyring.available(),
                "no kernel keyring here: libkeyutils is missing or the kernel refuses it");

        keyring.store("secret".toCharArray());
        // A new, empty session keyring for this process alone: the link store() made is gone, as
        // after a logout, and the operator's own session keyring is not touched.
        joinANewSessionKeyring();

        assertThat(keyring.read()).isPresent();
        assertThat(keyring.forget()).isEqualTo(KernelKeyring.Forgotten.CLEARED);
    }

    private static void joinANewSessionKeyring() {
        final Linker linker = Linker.nativeLinker();
        final SymbolLookup keyutils =
                SymbolLookup.libraryLookup("libkeyutils.so.1", Arena.global());
        final MethodHandle join =
                linker.downcallHandle(
                        keyutils.find("keyctl_join_session_keyring").orElseThrow(),
                        FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS));
        final int serial;
        try {
            serial = (int) join.invokeExact(MemorySegment.NULL);
        } catch (final Throwable ex) {
            throw new IllegalStateException("Could not join a new session keyring", ex);
        }
        assertThat(serial).as("the new session keyring's serial").isPositive();
    }

    @Test
    void replacingOverwritesTheOldValue() {

        assumeTrue(
                KernelKeyring.available(),
                "no kernel keyring here: libkeyutils is missing or the kernel refuses it");

        keyring.store("first".toCharArray());
        keyring.store("second".toCharArray());

        assertThat(keyring.read())
                .hasValueSatisfying(
                        value -> assertThat(value).containsExactly("second".toCharArray()));
    }

    @Test
    void survivesANonAsciiPassphrase() {

        assumeTrue(
                KernelKeyring.available(),
                "no kernel keyring here: libkeyutils is missing or the kernel refuses it");

        // The payload is bytes, so anything that is not encoded and decoded consistently comes back
        // as a passphrase that no longer opens the vault.
        final char[] passphrase = "Straße-\u00e9\u00e8-\u4f60\u597d".toCharArray();
        keyring.store(passphrase);

        assertThat(keyring.read())
                .hasValueSatisfying(value -> assertThat(value).containsExactly(passphrase));
    }

    @Test
    void worksAsAPassphraseTier() {

        assumeTrue(
                KernelKeyring.available(),
                "no kernel keyring here: libkeyutils is missing or the kernel refuses it");

        keyring.store("tiered".toCharArray());

        assertThat(KernelKeyring.source(description).passphrase()).isPresent();
        assertThat(KernelKeyring.source(description).name()).isEqualTo("kernel-keyring");
    }

    @Test
    void unlocksTheVaultItStoredThePassphraseFor(
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) {

        assumeTrue(
                KernelKeyring.available(),
                "no kernel keyring here: libkeyutils is missing or the kernel refuses it");

        // The point of the tier: unlock once per login rather than once per command.
        final VaultFile vault = new VaultFile(dir.resolve("vault.bin"));
        vault.write(java.util.Map.of("k", VaultEntry.of("v")), "typed once".toCharArray());
        keyring.store("typed once".toCharArray());

        final PassphraseTiers tiers = new PassphraseTiers(KernelKeyring.source(description));

        assertThat(vault.read(tiers.require())).containsEntry("k", VaultEntry.of("v"));
    }

    /** The shortest bound that is still there a moment after it was stored, whenever that is. */
    private static final int BOUND_SECONDS = 2;

    @Test
    void aBoundedPassphraseIsDiscardedByTheKernelItself() throws InterruptedException {

        // The whole point of a bound: nothing in Porelo has to remember to drop it, no timer runs,
        // and a process that dies leaves nothing behind that outlives its welcome. Measured against
        // the real kernel, because "we asked for a timeout" is not the same claim as "the
        // passphrase is gone".
        assumeTrue(
                KernelKeyring.available(),
                "no kernel keyring here: libkeyutils is missing or the kernel refuses it");

        // The kernel keeps the expiry in whole seconds of the clock, so a bound of n seconds lasts
        // from n-1 to n. Stored just before a second turns over and read just after it - the case a
        // slow run hit by chance - a key with a one-second bound is already gone, 30 ms later.
        while (System.currentTimeMillis() % 1000 < 980) {
            Thread.sleep(5);
        }
        keyring.store(
                "correct horse battery staple".toCharArray(), Duration.ofSeconds(BOUND_SECONDS));
        Thread.sleep(1000 - System.currentTimeMillis() % 1000 + 10);
        assertThat(keyring.read()).as("stored, before the bound runs out").isPresent();

        for (int i = 0; i < 60 && keyring.read().isPresent(); i++) {
            Thread.sleep(100);
        }

        assertThat(keyring.read()).as("after the bound ran out").isEmpty();
    }

    @Test
    void withoutABoundThePassphraseStays() throws InterruptedException {

        // The default is unchanged: one behaviour, kept until it is dropped or the session ends. A
        // bound that crept in as a default would start asking people for a passphrase they never
        // used to be asked for.
        assumeTrue(
                KernelKeyring.available(),
                "no kernel keyring here: libkeyutils is missing or the kernel refuses it");

        keyring.store("correct horse battery staple".toCharArray(), null);
        Thread.sleep(1200);

        assertThat(keyring.read()).isPresent();
    }

    @Test
    void encodesAPassphraseAsAStringWouldWithoutMakingOne() {
        final String passphrase = "correct horse \u00e4\u00f6\u00fc \u20ac \ud83d\udc0e";
        final byte[] bytes = KernelKeyring.utf8(passphrase.toCharArray());

        assertThat(bytes).isEqualTo(passphrase.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        assertThat(new String(KernelKeyring.chars(bytes))).isEqualTo(passphrase);
    }

    @Test
    void refusesAPassphraseUtf8CannotCarryRatherThanStoringAnotherOne() {
        // A String would have turned the lone surrogate into '?', and stored a passphrase nobody
        // typed.
        assertThatThrownBy(() -> KernelKeyring.utf8(new char[] {'a', '\ud83d', 'b'}))
                .isInstanceOf(VaultException.class)
                .hasMessageContaining("UTF-8");
    }

    @Test
    void aKeyringTheKernelRefusesIsNotAvailableAndSaysWhy() {

        // Measured 2026-10-19: under podman's default seccomp profile the library loads and every
        // call answers ENOSYS, so a keyring that only had to load was taken as usable and 19 test
        // classes ran against it instead of skipping.
        assertThat(KernelKeyring.reason(true, -1, 38))
                .as("refused by a seccomp profile")
                .contains("errno 38")
                .contains("seccomp");
        assertThat(KernelKeyring.reason(true, -1, 1)).as("not permitted").contains("errno 1");
        assertThat(KernelKeyring.reason(false, -1, 0))
                .as("no library")
                .isEqualTo("libkeyutils is not installed");
        assertThat(KernelKeyring.reason(true, -1, 126))
                .as("no such key: the kernel answered")
                .isEmpty();
        assertThat(KernelKeyring.reason(true, 123_456, 0)).as("a key").isEmpty();
    }
}
