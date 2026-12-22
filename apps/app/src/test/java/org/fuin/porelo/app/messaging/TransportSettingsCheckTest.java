package org.fuin.porelo.app.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.feature.Features;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/** Pins refusal words at the pure validation boundary, with no transport installed or run. */
class TransportSettingsCheckTest {
    @TempDir Path dir;

    private PoreloContext context(boolean vault) throws Exception {
        final PoreloContext context =
                new PoreloContext(
                                new TransportTestRunner(),
                                new PoreloPaths(XdgPaths.of(name -> null, dir), dir.resolve("bin")),
                                arguments -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
        if (vault) {
            Files.createDirectories(context.vault().path().getParent());
            context.vault().write(Map.of(), "settings test passphrase".toCharArray());
        }
        return context;
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void aWriteNeedsAVaultThatCanKeepTheAnswer(boolean exists) throws Exception {
        final TransportSettingsCheck checks = checks(context(exists));

        assertRefused(
                () -> checks.writable("chat"),
                0,
                exists
                        ? "the vault is locked, and what the chat transport hands back has to be"
                                + " kept in it; 'porelo vault unlock' at the machine"
                        : "there is no vault, and what the chat transport hands back has to be kept"
                                + " in one; 'porelo vault init' at the machine");
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void aReadNeedsTheSecretsTheVaultKeeps(boolean exists) throws Exception {
        final TransportSettingsCheck checks = checks(context(exists));

        assertRefused(
                () -> checks.readable("chat"),
                0,
                exists
                        ? "the vault is locked, and the chat transport needs the secrets it keeps;"
                                + " 'porelo vault unlock' at the machine"
                        : "there is no vault, and the chat transport needs the secrets it keeps;"
                                + " 'porelo vault init' at the machine");
    }

    @Test
    void anUnofferedVerbIsRefusedBeforeItCanRun() throws Exception {
        final TransportSettingsCheck checks = checks(context(false));
        assertRefused(
                () -> checks.offered("chat", "admit", TransportDescription.UNKNOWN),
                69,
                "the chat transport does not offer admit");
    }

    @Test
    void anAbsentTransportKeepsItsExactRefusal() {
        assertRefused(
                () -> TransportSettingsCheck.installed("chat", null),
                0,
                "no transport for 'chat' is installed");
    }

    @Test
    void lendingFromAShutVaultKeepsItsDistinctRefusal() throws Exception {
        final TransportSettingsCheck checks = checks(context(true));
        final TransportDescription described =
                new TransportDescription(
                        false,
                        List.of(),
                        "",
                        List.of("setup"),
                        List.of(TransportInput.INPUT),
                        "",
                        Map.of("PORELO_CHAT_REGISTER", List.of("setup")));

        assertThat(TransportSettingsCheck.borrows("chat", described, "setup"))
                .containsExactly("PORELO_CHAT_REGISTER");
        assertThat(TransportSettingsCheck.borrows("chat", described, "join")).isEmpty();
        assertThat(TransportSettingsCheck.borrows("other", described, "setup")).isEmpty();
        assertThatThrownBy(() -> checks.lendable("chat", "setup", described))
                .isInstanceOfSatisfying(
                        TransportLifecycle.Refused.class,
                        refused -> {
                            assertThat(refused.code()).isEqualTo(77);
                            assertThat(refused.vaultShut()).isTrue();
                            assertThat(refused.getMessage())
                                    .isEqualTo(
                                            "the vault is shut, and the chat transport borrows from"
                                                    + " it what it needs to setup; 'porelo vault"
                                                    + " unlock' at the machine");
                        });
    }

    static Stream<Arguments> invalidSettings() {
        return Stream.of(
                Arguments.of(
                        Map.of("feature", "Not A Feature"),
                        "the chat transport's settings answer gives 'feature' a value that is no"
                                + " feature's name, "
                                + Features.NAME.pattern()),
                Arguments.of(
                        Map.of("instance", ""),
                        "the chat transport's instance is not a text of 1 to 128 characters without"
                                + " control characters"),
                Arguments.of(
                        Map.of("instance", "x".repeat(129)),
                        "the chat transport's instance is not a text of 1 to 128 characters without"
                                + " control characters"),
                Arguments.of(
                        Map.of("instance", "bad\ninstance"),
                        "the chat transport's instance is not a text of 1 to 128 characters without"
                                + " control characters"),
                Arguments.of(
                        Map.of("person", "not an address"),
                        "the chat transport's person is no instance"),
                Arguments.of(
                        Map.of("feature", 7711),
                        "the chat transport's settings answer gives 'feature' a value that is no"
                                + " feature's name, "
                                + Features.NAME.pattern()),
                Arguments.of(
                        Map.of("instance", 7711),
                        "the chat transport's instance is not a text of 1 to 128 characters without"
                                + " control characters"),
                Arguments.of(Map.of("person", 7711), "the chat transport's person is no instance"));
    }

    @ParameterizedTest
    @MethodSource("invalidSettings")
    void anInvalidSettingsValueKeepsItsExactRefusal(Map<String, Object> answer, String message)
            throws Exception {
        final TransportSettingsCheck checks = checks(context(false));
        assertRefused(() -> checks.settings("chat", answer, Map.of(), null), 70, message);
    }

    // Harm: a warning or a refusal that is no list was passed over, so settings the transport
    // refused were taken.
    @ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"refused", "warnings"})
    void aListOfWordsOfAWrongTypeRefusesTheSettingsByItsName(String member) throws Exception {
        final TransportSettingsCheck checks = checks(context(false));

        for (final Object value : List.of("zz-1", List.of("a word", 7711))) {
            assertRefused(
                    () -> checks.settings("chat", Map.of(member, value), Map.of(), null),
                    70,
                    "the chat transport's settings answer gives "
                            + member
                            + (value instanceof List<?> ? "[1]" : "")
                            + " a value of a wrong type");
        }
    }

    @Test
    void lendingRequiresAnObjectAndOnlyDeclaredCredentialsAtValidInstances() throws Exception {
        final TransportSettingsCheck checks = checks(context(false));
        assertRefused(
                () -> checks.lentInstances("chat", List.of(), Set.of()),
                70,
                "the chat transport's lent is not an object");
        for (final Map<String, String> lent :
                List.of(
                        Map.of("UNDECLARED", "https://chat.example"),
                        Map.of("PORELO_CHAT_REGISTER", "not an address"))) {
            assertRefused(
                    () -> checks.lentInstances("chat", lent, Set.of("PORELO_CHAT_REGISTER")),
                    70,
                    "the chat transport names no instance it may be lent at for a credential it did"
                            + " not describe");
        }
    }

    @Test
    void refusedSettingsNameNoAccountPersonFeatureOrBorrowedInstance() throws Exception {
        final TransportSettingsCheck checks = checks(context(false));
        final var checked =
                checks.settings(
                        "chat",
                        Map.of(
                                "refused",
                                List.of("cannot use these settings"),
                                "warnings",
                                List.of("missing locally"),
                                "instance",
                                "",
                                "feature",
                                "Not A Feature",
                                "person",
                                "not an address"),
                        Map.of("PORELO_CHAT_REGISTER", "https://chat.example"),
                        "chat.example");

        assertThat(checked.refused()).containsExactly("cannot use these settings");
        assertThat(checked.warnings()).containsExactly("missing locally");
        assertThat(checked.lent()).isEmpty();
        assertThat(checked.person()).isNull();
        assertThat(checked.account()).isNull();
        assertThat(checked.feature()).isNull();
    }

    private static void assertRefused(
            org.assertj.core.api.ThrowableAssert.ThrowingCallable check, int code, String message) {
        assertThatThrownBy(check)
                .isInstanceOfSatisfying(
                        TransportLifecycle.Refused.class,
                        refused -> {
                            assertThat(refused.code()).isEqualTo(code);
                            assertThat(refused.getMessage()).isEqualTo(message);
                        });
    }

    private static TransportSettingsCheck checks(final PoreloContext context) {
        return new TransportSettingsCheck(TransportLifecycle.Parts.of(context));
    }
}
