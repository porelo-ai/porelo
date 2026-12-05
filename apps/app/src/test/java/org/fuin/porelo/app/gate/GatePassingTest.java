package org.fuin.porelo.app.gate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/** Tests for {@link GatePassing}, over a fake gate. */
class GatePassingTest {

    private static final String INCOMING = org.fuin.porelo.gate.GitGate.INCOMING;

    private final List<String> calls = new ArrayList<>();

    private @Nullable String refusal;

    private boolean throwing;

    private GatePassing passing(final @Nullable String ref) {
        return new GatePassing(
                new GatePassing.Parts() {
                    @Override
                    public String refresh() {
                        calls.add("refresh");
                        return "behind";
                    }

                    @Override
                    public @Nullable String passOn(
                            final @Nullable String task, final String commit) {
                        calls.add("passOn " + task + " " + commit);
                        if (throwing) {
                            throw new IllegalStateException("upstream down");
                        }
                        return refusal;
                    }

                    @Override
                    public void recordLanded(
                            final String task, final String branch, final String commit) {
                        calls.add("landed " + task + " " + branch + " " + commit);
                    }
                },
                ref,
                "porelo/t1");
    }

    @Test
    void aPushTakenForATaskIsRecordedAsLandedWhereItWent() {
        final String refused = passing(INCOMING + "t1").passOn("abc");

        assertThat(refused).isNull();
        assertThat(calls).containsExactly("passOn t1 abc", "landed t1 porelo/t1 abc");
    }

    @Test
    void aPushTheUpstreamRefusedIsNotRecordedAsLanded() {
        refusal = "no";

        final String refused = passing(INCOMING + "t1").passOn("abc");

        assertThat(refused).isEqualTo("no");
        assertThat(calls).containsExactly("passOn t1 abc");
    }

    @Test
    void aPassOnThatThrowsLeavesNothingRecordedAsLanded() {
        throwing = true;

        assertThatThrownBy(() -> passing(INCOMING + "t1").passOn("abc"))
                .isInstanceOf(IllegalStateException.class);

        assertThat(calls).containsExactly("passOn t1 abc");
    }

    @Test
    void aGateWithoutATaskRefPassesOnAndKeepsNothing() {
        assertThat(passing(null).passOn("abc")).isNull();
        assertThat(passing("refs/heads/other").passOn("def")).isNull();

        assertThat(calls).containsExactly("passOn null abc", "passOn null def");
    }

    @Test
    void refreshingAsksTheGateAndAnswersWhatItSaid() {
        assertThat(passing(null).refresh()).isEqualTo("behind");
        assertThat(calls).containsExactly("refresh");
    }
}
