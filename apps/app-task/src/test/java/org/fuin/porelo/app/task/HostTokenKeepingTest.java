package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.app.certify.TaskCertification;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/** Tests {@link HostTokenKeeping} alone, over fake ports. */
class HostTokenKeepingTest {

    private final List<String> seen = new ArrayList<>();

    private boolean hostPresent = true;

    private boolean uncertified = true;

    private final TaskCertification.Issued issued = IssuedFixture.issued();

    private String unkept = "";

    private String unsigned = "";

    private @Nullable IOException certificateFails;

    private @Nullable RuntimeException refusal;

    private HostTokenKeeping.Ports ports() {
        return new HostTokenKeeping.Ports() {
            @Override
            public void discarding(final boolean discarding) {
                seen.add("discarding " + discarding);
            }

            @Override
            public String keepSigning(final TaskCertification.Issued issued) {
                seen.add("signing");
                return unsigned;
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
            public void keepCertificate(final TaskCertification.Issued issued) throws IOException {
                seen.add("certificate");
                if (certificateFails != null) {
                    throw certificateFails;
                }
            }

            @Override
            public boolean startsUncertified(final StartNotices notices) {
                seen.add("uncertified asked");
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
        assertThat(seen)
                .containsExactly(
                        "discarding true", "uncertified asked", "token null", "discarding false");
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

        assertThat(seen).containsExactly("discarding true", "uncertified asked", "token null");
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

    private StepOutcome<HostTokensKept> keepIssued(final RecordedNotices notices) {
        return new HostTokenKeeping(ports())
                .run(new HostTokensToKeep(issued, true, false), notices);
    }

    @Test
    void anIssuedCertificateKeepsItsKeyThenAsksTheTokenForItThenKeepsTheCertificate() {
        final RecordedNotices notices = new RecordedNotices();

        final StepOutcome<HostTokensKept> outcome = keepIssued(notices);

        assertThat(outcome).isInstanceOf(StepOutcome.GoOn.class);
        assertThat(notices.lines).isEmpty();
        assertThat(seen)
                .containsExactly(
                        "discarding true",
                        "signing",
                        "token " + issued.certificate().line(),
                        "certificate",
                        "discarding false");
    }

    @Test
    void aKeyThatCouldNotBeKeptIsSaidAsTheSigningLineWhereNoTokenIsAsked() {
        unsigned = "the vault is closed";
        hostPresent = false;
        final RecordedNotices notices = new RecordedNotices();

        final StepOutcome<HostTokensKept> outcome = keepIssued(notices);

        assertThat(outcome).isInstanceOf(StepOutcome.GoOn.class);
        assertThat(notices.lines).containsExactly("signing   the vault is closed");
        assertThat(seen)
                .containsExactly("discarding true", "signing", "certificate", "discarding false");
    }

    @Test
    void aKeyNotKeptRefusesWhereTheHostMakesAForgeTokenAndLeavesTheStartDiscarded() {
        unsigned = "the vault is closed";
        final RecordedNotices notices = new RecordedNotices();

        assertThatThrownBy(() -> keepIssued(notices))
                .isInstanceOf(TaskCertification.Refused.class)
                .hasMessageContaining("only when the task's key is kept")
                .hasMessageContaining("the vault is closed");

        assertThat(seen).containsExactly("discarding true", "signing");
        assertThat(notices.lines).containsExactly("signing   the vault is closed");
    }

    @Test
    void aForgeTokenThatCouldNotBeKeptIsSaidAndTheCertificateIsStillKept() {
        unkept = "the host is away";
        final RecordedNotices notices = new RecordedNotices();

        final StepOutcome<HostTokensKept> outcome = keepIssued(notices);

        assertThat(outcome).isInstanceOf(StepOutcome.GoOn.class);
        assertThat(notices.lines).containsExactly("forge     the host is away");
        assertThat(seen).contains("certificate").last().isEqualTo("discarding false");
    }

    @Test
    void aCertificateRecordThatCouldNotBeKeptIsSaidAsATraceLineAndTheStartGoesOn() {
        certificateFails = new IOException("disk full");
        final RecordedNotices notices = new RecordedNotices();

        final StepOutcome<HostTokensKept> outcome = keepIssued(notices);

        assertThat(outcome).isInstanceOf(StepOutcome.GoOn.class);
        assertThat(notices.lines)
                .containsExactly("trace     the certificate is not kept: disk full");
        assertThat(seen).last().isEqualTo("discarding false");
    }

    @Test
    void aStartThatDoesNotGoOnUncertifiedAsksNoTokenAndIsAsked() {
        uncertified = false;

        final StepOutcome<HostTokensKept> outcome = keep(new RecordedNotices());

        assertThat(outcome).isInstanceOf(StepOutcome.GoOn.class);
        assertThat(seen)
                .containsExactly("discarding true", "uncertified asked", "discarding false");
    }

    @Test
    void aCertifiedStartNeverAsksWhetherItGoesOnUncertified() {
        keepIssued(new RecordedNotices());

        assertThat(seen).doesNotContain("uncertified asked");
    }
}
