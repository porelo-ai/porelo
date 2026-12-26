package org.fuin.porelo.app.certify;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.fuin.porelo.vault.SshCertificate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/** A release has one bounded spelling, and unreadable data can never mean an absent release. */
class KeyReleaseTest {
    private static final String OWN =
            "v1:cmVsZWFzZS83:am9iIOKAnENDTkcgN-KAnQ:own:porelo,porelo-tools";
    private static final String PROJECT = "v1:cmVsZWFzZS83:am9iIOKAnENDTkcgN-KAnQ:project:porelo";

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void writesAndReadsTheAgreedExamplesCharacterForCharacter(final boolean projectReads) {
        final String expected = projectReads ? PROJECT : OWN;
        final KeyRelease release =
                new KeyRelease(
                        "release/7",
                        "job “CCNG 7”",
                        projectReads ? List.of("porelo") : List.of("porelo", "porelo-tools"),
                        projectReads);

        assertThat(release.value()).isEqualTo(expected);
        assertThat(KeyRelease.read(expected)).isEqualTo(release);
        assertThat(KeyRelease.of(certificate(sshString(expected)))).contains(release);
    }

    @Test
    void sortsRepositoriesAndKeepsAnImmutableCopy() {
        final List<String> names = new ArrayList<>(List.of("porelo-tools", "porelo"));
        final KeyRelease release = new KeyRelease("release/7", "job “CCNG 7”", names, false);
        names.clear();

        assertThat(release.value()).isEqualTo(OWN);
        assertThat(release.repositories()).containsExactly("porelo", "porelo-tools");
        assertThatThrownBy(() -> release.repositories().add("another"))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void acceptsEmptyWorkAndProjectReadsWithoutRepositories() {
        final KeyRelease release = new KeyRelease("release/7", "", List.of(), true);

        assertThat(release.value()).isEqualTo("v1:cmVsZWFzZS83::project:");
        assertThat(KeyRelease.read(release.value())).isEqualTo(release);
        assertThat(KeyRelease.of(certificate(sshString(release.value())))).contains(release);
    }

    @ParameterizedTest
    @ValueSource(strings = {"é", "😀"})
    void countsWorkInUnicodeCodePoints(final String character) {
        final KeyRelease release = new KeyRelease("p", character.repeat(300), List.of("a"), false);

        assertThat(KeyRelease.read(release.value())).isEqualTo(release);
        assertThat(KeyRelease.of(certificate(sshString(release.value())))).contains(release);
        assertThatThrownBy(() -> new KeyRelease("p", character.repeat(301), List.of("a"), false))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("release: work is longer than 300 code points");
        assertThatThrownBy(() -> KeyRelease.read(value("p", character.repeat(301), "own", "a")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("release: work is longer than 300 code points");
    }

    @ParameterizedTest
    @ValueSource(
            ints = {
                0, 0x1f, 0x7f, 0x85, 0x200b, 0x202e, 0xd800, 0xdc00, 0xe000, 0xf0000, 0x378,
                0x10ffff, 0x2028, 0x2029
            })
    void refusesEveryForbiddenWorkCategory(final int codePoint) {
        final String work = "work" + Character.toString(codePoint);

        assertThatThrownBy(() -> new KeyRelease("p", work, List.of("a"), false))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("release: work holds a forbidden character");
        if (Character.getType(codePoint) != Character.SURROGATE) {
            assertThatThrownBy(() -> KeyRelease.read(value("p", work, "own", "a")))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("release: work holds a forbidden character");
        }
    }

    @Test
    void keepsTheStocksPurposeRuleUnchanged() {
        assertThat(KeyRelease.purposeRefusal("")).isEqualTo("is empty");
        assertThat(KeyRelease.purposeRefusal("😀".repeat(200))).isNull();
        assertThat(KeyRelease.purposeRefusal("😀".repeat(201)))
                .isEqualTo("is longer than 200 characters");
        assertThat(KeyRelease.purposeRefusal("a\nb")).isEqualTo("holds a control character");
        assertThat(KeyRelease.purposeRefusal("\uD800")).isEqualTo("holds an unpaired surrogate");
        final String purpose = " an opaque: purpose/with $ signs \u200b\ue000 ";
        final KeyRelease release = new KeyRelease(purpose, "", List.of("a"), false);
        assertThat(KeyRelease.read(release.value()).purpose()).isEqualTo(purpose);
        final KeyRelease longest = new KeyRelease("😀".repeat(200), "", List.of("a"), false);
        assertThat(KeyRelease.read(longest.value())).isEqualTo(longest);
    }

    @Test
    void writesAndReadsTheWholeValueAtItsBound() {
        final List<String> names = new ArrayList<>();
        int room = KeyRelease.VALUE_MOST - "v1:cA::own:".length();
        while (room > 64) {
            final String prefix = "r" + names.size();
            names.add(prefix + "x".repeat(63 - prefix.length()));
            room -= 64;
        }
        if (room == 64) {
            names.add("y".repeat(62));
            room = 1;
        }
        names.add("z".repeat(room));
        final KeyRelease release = new KeyRelease("p", "", names, false);

        assertThat(release.value()).hasSize(2048);
        assertThat(KeyRelease.read(release.value())).isEqualTo(release);
        assertThat(KeyRelease.of(certificate(sshString(release.value())))).contains(release);
        assertThatThrownBy(() -> KeyRelease.read(release.value() + "a"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("release: value is longer than 2048 ASCII characters");
        assertThatThrownBy(() -> new KeyRelease("pp", "", names, false))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("release: value is longer than 2048 ASCII characters");
    }

    static Stream<Arguments> unreadableValues() {
        return Stream.of(
                Arguments.of("", "value must have exactly five parts"),
                Arguments.of("v1:cA::own", "value must have exactly five parts"),
                Arguments.of("v1:cA::own:a:", "value must have exactly five parts"),
                Arguments.of("v2:cA::own:a", "version is not supported"),
                Arguments.of("v1:cA::Own:a", "reads must be own or project"),
                Arguments.of("v1:cA:::a", "reads must be own or project"),
                Arguments.of(value("", "", "own", "a"), "purpose is empty"),
                Arguments.of(
                        value("p".repeat(201), "", "own", "a"),
                        "purpose is longer than 200 characters"),
                Arguments.of(value("p\nx", "", "own", "a"), "purpose holds a control character"),
                Arguments.of("v1:!::own:a", "purpose is not base64url without padding"),
                Arguments.of("v1:cA==::own:a", "purpose is not base64url without padding"),
                Arguments.of("v1:cB::own:a", "value is not canonical"),
                Arguments.of("v1:cA:eB:own:a", "value is not canonical"),
                Arguments.of("v1:cA:eA==:own:a", "work is not base64url without padding"),
                Arguments.of("v1:cA:+w:own:a", "work is not base64url without padding"),
                Arguments.of("v1:cA:/w:own:a", "work is not base64url without padding"),
                Arguments.of("v1:cA:A:own:a", "work is not base64url without padding"),
                Arguments.of("v1:wA::own:a", "purpose is not UTF-8"),
                Arguments.of("v1:cA:ww:own:a", "work is not UTF-8"),
                Arguments.of("v1:cA:wK8:own:a", "work is not UTF-8"),
                Arguments.of("v1:cA:7aCA:own:a", "work is not UTF-8"),
                Arguments.of(
                        value("p", "x".repeat(301), "own", "a"),
                        "work is longer than 300 code points"),
                Arguments.of(
                        value("p", "line\nbreak", "own", "a"), "work holds a forbidden character"),
                Arguments.of(
                        value("p", "hidden\u200b", "own", "a"), "work holds a forbidden character"),
                Arguments.of("v1:cA::own:z,a", "value is not canonical"),
                Arguments.of("v1:cA::own:a,a", "a repository is named twice"),
                Arguments.of("v1:cA::own:", "own reads need a repository"),
                Arguments.of("v1:cA::project:a,", "a repository name is not valid"),
                Arguments.of("v1:cA::own:,a", "a repository name is not valid"),
                Arguments.of("v1:cA::own:a,,b", "a repository name is not valid"),
                Arguments.of("v1:cA::own:../a", "a repository name is not valid"),
                Arguments.of("v1:cA::own:Upper", "a repository name is not valid"),
                Arguments.of("v1:cA::own:a_b", "a repository name is not valid"),
                Arguments.of("v1:cA::own:" + "a".repeat(64), "a repository name is not valid"),
                Arguments.of("v1:cA::own:é", "value is not printable ASCII"),
                Arguments.of("v1:cA::own:a\n", "value is not printable ASCII"),
                Arguments.of("!".repeat(2049), "value is longer than 2048 ASCII characters"));
    }

    @ParameterizedTest
    @MethodSource("unreadableValues")
    void refusesUnreadableValuesWithoutQuotingAnyInput(final String value, final String rule) {
        assertThatThrownBy(() -> KeyRelease.read(value))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("release: " + rule)
                .hasNoCause();
        assertThatThrownBy(() -> KeyRelease.of(certificate(sshString(value))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("release: " + rule)
                .hasNoCause();
    }

    static Stream<byte[]> malformedSshStrings() {
        final byte[] framed = sshString(OWN);
        return Stream.of(
                new byte[0],
                new byte[] {0, 0, 0},
                new byte[] {-1, -1, -1, -1},
                new byte[] {0, 0, 0, 1},
                new byte[] {0, 0, 0, 0},
                Arrays.copyOf(framed, framed.length - 1),
                Arrays.copyOf(framed, framed.length + 1),
                ByteBuffer.allocate(framed.length + 4).put(framed).putInt(0).array(),
                OWN.getBytes(StandardCharsets.US_ASCII));
    }

    @ParameterizedTest
    @MethodSource("malformedSshStrings")
    void refusesAnythingOtherThanOneSshString(final byte[] bytes) {
        assertThatThrownBy(() -> KeyRelease.of(certificate(bytes)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageStartingWith("release: ")
                .hasNoCause();
    }

    @Test
    void absenceIsTheOnlyWayToAnswerEmpty() {
        assertThat(KeyRelease.of(certificate(Map.of()))).isEmpty();
        assertThat(KeyRelease.of(certificate(Map.of("another", "")))).isEmpty();
        assertThatThrownBy(() -> KeyRelease.of(certificate(Map.of(KeyRelease.EXTENSION, "!"))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("release: extension data is not base64");
    }

    @Test
    void theWriterRefusesDuplicateInvalidAndMissingRepositories() {
        assertThatThrownBy(() -> new KeyRelease("p", "", List.of("a", "a"), false))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("release: a repository is named twice");
        assertThatThrownBy(() -> new KeyRelease("p", "", List.of("../a"), true))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("release: a repository name is not valid");
        assertThatThrownBy(() -> new KeyRelease("p", "", List.of(), false))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("release: own reads need a repository");
    }

    private static String value(
            final String purpose, final String work, final String reads, final String names) {
        return "v1:" + encoded(purpose) + ":" + encoded(work) + ":" + reads + ":" + names;
    }

    private static String encoded(final String text) {
        return Base64.getUrlEncoder()
                .withoutPadding()
                .encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }

    private static byte[] sshString(final String value) {
        final byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        return ByteBuffer.allocate(4 + bytes.length).putInt(bytes.length).put(bytes).array();
    }

    private static SshCertificate certificate(final byte[] data) {
        return certificate(Map.of(KeyRelease.EXTENSION, Base64.getEncoder().encodeToString(data)));
    }

    private static SshCertificate certificate(final Map<String, String> extensions) {
        return new SshCertificate(
                new byte[0], "", "", List.of(), Instant.EPOCH, Instant.MAX, "", extensions);
    }
}
