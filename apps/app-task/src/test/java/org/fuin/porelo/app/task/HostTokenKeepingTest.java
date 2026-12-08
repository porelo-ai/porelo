package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/** Tests {@link HostTokenKeeping} alone, over fake ports. */
class HostTokenKeepingTest {

    private final List<String> seen = new ArrayList<>();

    private boolean hostPresent = true;

    private boolean uncertified = true;

    private String unkept = "";

    private @Nullable RuntimeException refusal;

    private HostTokenKeeping.Ports ports() {
        return new HostTokenKeeping.Ports() {
            @Override
            public void discarding(final boolean discarding) {
                seen.add("discarding " + discarding);
            }

            @Override
            public String keepSigning(final TaskCertification.Issued issued) {
                throw new AssertionError("not issued");
            }

            @Override
            public boolean hostPresent() {
                return hostPresent;
            }

            @Override
            public String keepForgeToken(final @Nullable String certificate) {
                seen.add("token " + certificate);
                if (refusal != null) {
                    throw refusal;
                }
                return unkept;
            }

            @Override
            public void keepCertificate(final TaskCertification.Issued issued) {
                throw new AssertionError("not issued");
            }

            @Override
            public boolean startsUncertified(final StartNotices notices) {
                return uncertified;
            }
        };
    }

    private StepOutcome<HostTokensKept> keep(final RecordedNotices notices) {
        return new HostTokenKeeping(ports()).run(new HostTokensToKeep(null, true, false), notices);
    }

    @Test
    void aTokenThatCouldNotBeKeptIsSaidAndTheStartGoesOn() {
        unkept = "the vault is not reachable";
        final RecordedNotices notices = new RecordedNotices();

        final StepOutcome<HostTokensKept> outcome = keep(notices);

        assertThat(outcome).isInstanceOf(StepOutcome.GoOn.class);
        assertThat(notices.lines).containsExactly("forge     the vault is not reachable");
        assertThat(seen).containsExactly("discarding true", "token null", "discarding false");
    }

    @Test
    void aTokenThatIsKeptSaysNothing() {
        final RecordedNotices notices = new RecordedNotices();

        keep(notices);

        assertThat(notices.lines).isEmpty();
    }

    @Test
    void aHostThatRefusesLeavesTheStartDiscardedRatherThanKept() {
        refusal = new IllegalStateException("marker refused");

        assertThatThrownBy(() -> keep(new RecordedNotices())).isSameAs(refusal);

        assertThat(seen).containsExactly("discarding true", "token null");
    }

    @Test
    void aStartWithoutAHostPersonAsksNoToken() {
        hostPresent = false;

        keep(new RecordedNotices());

        assertThat(seen).containsExactly("discarding true", "discarding false");
    }

    @Test
    void aStartWithoutAnAgentAsksNoToken() {
        new HostTokenKeeping(ports())
                .run(new HostTokensToKeep(null, true, true), new RecordedNotices());

        assertThat(seen).containsExactly("discarding true", "discarding false");
    }
}
