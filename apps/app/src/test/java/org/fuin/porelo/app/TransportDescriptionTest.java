package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import org.fuin.porelo.wire.adapter.AdapterRefused;
import org.junit.jupiter.api.Test;

/** A transport is read from its describe, and one Porelo does not understand is refused by name. */
class TransportDescriptionTest {

    private static final Path ADAPTER =
            Path.of("/usr/libexec/porelo/transports/porelo-message-transport-room");

    private static String described(final String functions, final String own) {
        return "{\"adapter\":\"room\",\"services\":[{\"name\":\"transport\",\"contract\":\"Transport\","
                + "\"version\":1,\"functions\":"
                + functions
                + ",\"credentialKinds\":[\"token\"]}],"
                + own
                + "\"scheme\":\"room\"}";
    }

    @Test
    void aDescribeNamingNoServiceIsRefusedNamingTheProgram() {
        // Harm: the old shape grants polling and attestation to a program that never said what it
        // is.
        assertThatThrownBy(
                        () ->
                                TransportDescription.read(
                                        ADAPTER,
                                        "{\"scheme\":\"room\",\"poll\":true,\"attests\":[\"owner\"]}"))
                .isInstanceOf(AdapterRefused.class)
                .hasMessageContaining("porelo-message-transport-room");
        assertThatThrownBy(
                        () ->
                                TransportDescription.read(
                                        ADAPTER,
                                        "{\"adapter\":\"room\",\"services\":[],\"scheme\":\"room\"}"))
                .isInstanceOf(AdapterRefused.class)
                .hasMessageContaining("names no service");
    }

    @Test
    void anUnknownContractVersionIsRefusedAsUnknown() {
        // Harm: a transport of another version is driven with verbs it may not take.
        assertThatThrownBy(
                        () ->
                                TransportDescription.read(
                                        ADAPTER,
                                        described("[\"send\"]", "")
                                                .replace("\"version\":1", "\"version\":2")))
                .isInstanceOfSatisfying(
                        AdapterRefused.class,
                        refused ->
                                assertThat(refused.reason())
                                        .isEqualTo(AdapterRefused.Reason.VERSION_UNKNOWN));
    }

    @Test
    void aTransportWithoutSendIsRefusedAsLackingIt() {
        assertThatThrownBy(() -> TransportDescription.read(ADAPTER, described("[\"poll\"]", "")))
                .isInstanceOfSatisfying(
                        AdapterRefused.class,
                        refused ->
                                assertThat(refused.reason())
                                        .isEqualTo(AdapterRefused.Reason.LACKS_FUNCTION));
    }

    @Test
    void aTransportAnnouncingWhatItsFunctionsLeaveOutIsRefused() {
        // Harm: a transport saying it polls, with no poll function, is polled with a verb it never
        // named.
        assertThatThrownBy(
                        () ->
                                TransportDescription.read(
                                        ADAPTER, described("[\"send\"]", "\"poll\":true,")))
                .isInstanceOf(AdapterRefused.class)
                .hasMessageContaining("poll");
        assertThatThrownBy(
                        () ->
                                TransportDescription.read(
                                        ADAPTER,
                                        described("[\"send\"]", "\"lifecycle\":[\"setup\"],")))
                .isInstanceOf(AdapterRefused.class)
                .hasMessageContaining("setup");
    }

    @Test
    void aFunctionLeftOutIsNeverOfferedAndIsNamedWhenNeeded() {
        final TransportDescription read =
                TransportDescription.read(ADAPTER, described("[\"send\"]", ""));

        assertThat(read.offers("setup")).isFalse();
        assertThatThrownBy(() -> read.requireServes("join"))
                .isInstanceOf(org.fuin.porelo.wire.adapter.FunctionNotSupported.class)
                .hasMessageContaining("join")
                .hasMessageContaining("room");
        read.requireServes("send");
    }

    @Test
    void aDescribeCallingItselfByAnotherNameThanItsFilesIsRefused() {
        // Harm: a program placed as one transport describes itself as another and is driven as it.
        assertThatThrownBy(
                        () ->
                                TransportDescription.read(
                                        ADAPTER,
                                        described("[\"send\"]", "")
                                                .replace("\"room\"", "\"matrix\"")
                                                .replace(
                                                        "\"scheme\":\"matrix\"",
                                                        "\"scheme\":\"room\"")))
                .isInstanceOf(AdapterRefused.class)
                .hasMessageContaining("matrix")
                .hasMessageContaining("room");
    }

    @Test
    void aRefusalIsShownPrintableAndBoundedWhateverTheProgramCalledItself() {
        // Harm: a program's own words steer the terminal showing the refusal, or fill the log.
        final AdapterRefused refused =
                new AdapterRefused(
                        AdapterRefused.Reason.DESCRIBE_MALFORMED,
                        "calls itself \u001b]0;pwned\u0007" + "x".repeat(5000));

        final String shown = TransportDescription.shown(refused);

        assertThat(shown).doesNotContain("\u001b").doesNotContain("\u0007").hasSizeLessThan(600);
    }
}
