package org.fuin.porelo.gate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

/** The pkt-line framing of a push request. */
class PktLineTest extends GitGateFixture {

    @Test
    void readsTheRefsAPushWouldUpdateAndRefusesWhatItCannotRead() {
        final String commands =
                pkt(
                                "0".repeat(40)
                                        + " "
                                        + "a".repeat(40)
                                        + " refs/porelo/incoming/t\0report-status\n")
                        + pkt("b".repeat(40) + " " + "c".repeat(40) + " refs/heads/main\n")
                        + "0000PACK";

        assertThat(PktLine.updatedRefs(commands.getBytes(java.nio.charset.StandardCharsets.UTF_8)))
                .containsExactly("refs/porelo/incoming/t", "refs/heads/main");
        assertThatThrownBy(
                        () ->
                                PktLine.updatedRefs(
                                        "00".getBytes(java.nio.charset.StandardCharsets.UTF_8)))
                .isInstanceOf(GateException.class);
        assertThatThrownBy(
                        () ->
                                PktLine.updatedRefs(
                                        (pkt("push-cert\0x\n") + "0000")
                                                .getBytes(java.nio.charset.StandardCharsets.UTF_8)))
                .isInstanceOf(GateException.class);
    }

    @Test
    void aPacketCarriesItsOwnLengthInFourHexDigits() {
        assertThat(PktLine.packetLine("abc\n"))
                .isEqualTo("0008abc\n".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        assertThat(
                        PktLine.packetLines(
                                "0008abc\n0000".getBytes(java.nio.charset.StandardCharsets.UTF_8)))
                .hasSize(1);
    }

    @Test
    void aCommandIsThreeFieldsOfWhichTwoAreObjectNames() {
        final String line =
                GitHttpServer.ZERO
                        + " "
                        + "1".repeat(40)
                        + " refs/porelo/incoming/t\0report-status\n";
        final byte[] request =
                (pkt(line) + "0000").getBytes(java.nio.charset.StandardCharsets.UTF_8);

        assertThat(PktLine.commands(request))
                .singleElement()
                .isEqualTo(
                        new String[] {
                            GitHttpServer.ZERO, "1".repeat(40), "refs/porelo/incoming/t"
                        });
        assertThat(PktLine.capabilities(request)).containsExactly("report-status");
    }
}
