package org.fuin.porelo.testing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import org.fuin.porelo.vault.KernelKeyring;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Prevents leaked caches from exhausting the account's key quota or erasing earlier keys.
 *
 * <p>The guard's source is shared by every module that registers it; its test runs here alone, in
 * the module of the keyring it watches.
 */
class KeyringLeakGuardTest {

    /** The modules whose tests the guard watches, each registering it by autodetection. */
    private static final List<String> GUARDED = List.of("apps/app", "host", "vault");

    @TempDir Path dir;

    @Test
    void onlyNewUserKeysForVaultsAreForgottenAndEveryLeakIsNamed() throws IOException {
        final Path keys = dir.resolve("keys");
        final String earlier = line("user", vaultPrefix() + "earlier");
        Files.writeString(keys, earlier);
        final List<String> forgotten = new ArrayList<>();
        final KeyringLeakGuard guard =
                new KeyringLeakGuard(keys, () -> true, forgetting(forgotten));
        final ExtensionContext context = context();
        guard.beforeEach(context);
        Files.writeString(
                keys,
                earlier
                        + line("user", vaultPrefix() + "first")
                        + line("user", vaultPrefix() + "second")
                        + line("keyring", vaultPrefix() + "not-a-user-key")
                        + line("user", "another-application")
                        + line("user", "porelo:vault:real-account")
                        + line("user", "porelo-test-other-jvm:vault:another-test")
                        + line("user", "other:" + vaultPrefix() + "not-a-prefix"));

        assertThatThrownBy(() -> guard.afterEach(context))
                .as("a test that leaks fails and names each cache it left")
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("left the kernel keyring key " + vaultPrefix() + "first")
                .hasMessageContaining("left the kernel keyring key " + vaultPrefix() + "second");
        assertThat(forgotten)
                .as("the exact reference set excludes earlier keys, other types and other prefixes")
                .containsExactlyInAnyOrder(vaultPrefix() + "first", vaultPrefix() + "second");
    }

    @Test
    void aTestThatForgetsItsKeyPassesAndKeepsEarlierKeys() throws IOException {
        final Path keys = dir.resolve("keys");
        final String earlier = line("user", vaultPrefix() + "earlier");
        Files.writeString(keys, earlier);
        final List<String> forgotten = new ArrayList<>();
        final KeyringLeakGuard guard =
                new KeyringLeakGuard(keys, () -> true, forgetting(forgotten));
        final ExtensionContext context = context();
        guard.beforeEach(context);
        Files.writeString(keys, earlier + line("user", vaultPrefix() + "temporary"));
        Files.writeString(keys, earlier);

        assertThatCode(() -> guard.afterEach(context))
                .as("a cache already forgotten is not a leak")
                .doesNotThrowAnyException();
        assertThat(forgotten).as("the earlier cache belongs to the account").isEmpty();
    }

    // The kernel lists an unlinked key until its garbage collector runs: a key the test forgot
    // still stands in the listing, and forgetting it again finds nothing cached. Reached by the
    // mutation that drops the guard's `continue` for NOTHING_CACHED.
    @Test
    void aKeyStillListedButNoLongerCachedIsNoLeak() throws IOException {
        final Path keys = dir.resolve("keys");
        Files.writeString(keys, "");
        final List<String> forgotten = new ArrayList<>();
        final KeyringLeakGuard guard =
                new KeyringLeakGuard(
                        keys,
                        () -> true,
                        description -> {
                            forgotten.add(description);
                            return KernelKeyring.Forgotten.NOTHING_CACHED;
                        });
        final ExtensionContext context = context();
        guard.beforeEach(context);
        Files.writeString(keys, line("user", vaultPrefix() + "unlinked"));

        assertThatCode(() -> guard.afterEach(context))
                .as("a key whose cache is already gone")
                .doesNotThrowAnyException();
        assertThat(forgotten)
                .as("the guard still asked to forget it")
                .containsExactly(vaultPrefix() + "unlinked");
    }

    /**
     * Where the guard cannot tell what a test left, it reports nothing and forgets nothing, so an
     * account's own keys are never erased. Each set-up is reached by its own mutation of the guard:
     *
     * <ul>
     *   <li>{@code unavailable}: dropping the {@code available} checks in {@code beforeEach} and
     *       {@code afterEach};
     *   <li>{@code unreadable-before}: reading an unreadable listing as an empty one, which makes
     *       every key listed afterwards look new;
     *   <li>{@code unreadable-after}: dropping {@code afterEach}'s return on an unreadable listing.
     * </ul>
     */
    @ParameterizedTest
    @ValueSource(strings = {"unavailable", "unreadable-before", "unreadable-after"})
    void whereTheGuardCannotTellWhatATestLeftItLeavesKeysAlone(final String setUp)
            throws IOException {
        final Path keys = dir.resolve("keys");
        if (!setUp.equals("unreadable-before")) {
            Files.writeString(keys, "");
        }
        final List<String> forgotten = new ArrayList<>();
        final KeyringLeakGuard guard =
                new KeyringLeakGuard(
                        keys, () -> !setUp.equals("unavailable"), forgetting(forgotten));
        final ExtensionContext context = context();
        guard.beforeEach(context);
        if (setUp.equals("unreadable-after")) {
            Files.delete(keys);
        } else {
            Files.writeString(keys, line("user", vaultPrefix() + "account-own"));
        }

        assertThatCode(() -> guard.afterEach(context))
                .as("no key can be attributed to the test (%s)", setUp)
                .doesNotThrowAnyException();
        assertThat(forgotten).as("no key is erased (%s)", setUp).isEmpty();
    }

    @Test
    void aRealLeakedKeyFailsTheTestAndIsNoLongerCached() throws IOException {
        requireKeyring();
        final String description = vaultPrefix() + UUID.randomUUID();
        final KernelKeyring keyring = new KernelKeyring(description);
        final KeyringLeakGuard guard = new KeyringLeakGuard();
        final ExtensionContext context = context();
        guard.beforeEach(context);
        try {
            keyring.store("guard fixture".toCharArray());
            assertThat(Files.readAllLines(Path.of("/proc/keys")))
                    .as("the real kernel exposes the stored key to the guard")
                    .anyMatch(line -> line.contains(" " + description + ": "));

            assertThatThrownBy(() -> guard.afterEach(context))
                    .as("a real leaked passphrase must fail the test")
                    .isInstanceOf(AssertionError.class)
                    .hasMessageContaining("left the kernel keyring key " + description);
            assertThat(keyring.read()).as("the guard forgot the leaked passphrase").isEmpty();
        } finally {
            keyring.forget();
        }
    }

    @Test
    void everyModuleItWatchesRegistersItByAutodetection() throws IOException {
        for (final String module : GUARDED) {
            final Path resources = Path.of("..", module, "src", "test", "resources");
            assertThat(
                            Files.readAllLines(
                                    resources.resolve(
                                            "META-INF/services/"
                                                    + "org.junit.jupiter.api.extension.Extension")))
                    .as("the extensions %s registers", module)
                    .contains(KeyringLeakGuard.class.getName());
            assertThat(Files.readAllLines(resources.resolve("junit-platform.properties")))
                    .as("%s's JUnit settings", module)
                    .contains("junit.jupiter.extensions.autodetection.enabled=true");
            assertThat(Files.readString(Path.of("..", module, "pom.xml")))
                    .as("%s compiles the guard's source", module)
                    .contains("/testing/src/keyring-test/java</source>");
        }
    }

    private static void requireKeyring() {
        assumeTrue(KernelKeyring.available(), KernelKeyring.unavailable());
        assumeTrue(Files.isReadable(Path.of("/proc/keys")), "/proc/keys is unreadable");
    }

    private static String vaultPrefix() {
        return System.getProperty(
                        "porelo.keyring.prefix", "porelo-test-" + ProcessHandle.current().pid())
                + ":vault:";
    }

    private static String line(String type, String description) {
        return "1234abcd I--Q--- 1 perm 3f2f0000 1000 1000 " + type + " " + description + ": 6\n";
    }

    private static Function<String, KernelKeyring.Forgotten> forgetting(List<String> forgotten) {
        return description -> {
            forgotten.add(description);
            return KernelKeyring.Forgotten.CLEARED;
        };
    }

    private static ExtensionContext context() {
        final Map<Object, Object> values = new HashMap<>();
        final ExtensionContext.Store store =
                (ExtensionContext.Store)
                        Proxy.newProxyInstance(
                                ExtensionContext.Store.class.getClassLoader(),
                                new Class<?>[] {ExtensionContext.Store.class},
                                (proxy, method, args) ->
                                        switch (method.getName()) {
                                            case "put" -> values.put(args[0], args[1]);
                                            case "get" -> values.get(args[0]);
                                            case "remove" -> values.remove(args[0]);
                                            default ->
                                                    throw new UnsupportedOperationException(
                                                            method.getName());
                                        });
        return (ExtensionContext)
                Proxy.newProxyInstance(
                        ExtensionContext.class.getClassLoader(),
                        new Class<?>[] {ExtensionContext.class},
                        (proxy, method, args) -> {
                            if (method.getName().equals("getStore")) {
                                return store;
                            }
                            throw new UnsupportedOperationException(method.getName());
                        });
    }
}
