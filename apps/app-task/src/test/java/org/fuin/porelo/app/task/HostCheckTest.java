package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.account.Offer;
import org.fuin.porelo.app.model.UpstreamProbe;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.wire.TaskMode;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/** Tests {@link HostCheck} alone, over fake ports. */
class HostCheckTest {

    private static final Offer ASKS = new Offer(Offer.Asker.NOBODY, false, false, null);

    private final List<String> seen = new ArrayList<>();

    private boolean allRepositories;

    private @Nullable String unmet;

    private boolean trusted;

    private @Nullable String unread;

    private Offer offer = Offer.NOBODY;

    private boolean gated = true;

    private UpstreamProbe.@Nullable Finding found;

    private UpstreamProbe.@Nullable Finding afterStoring;

    private UpstreamProbe.@Nullable Answer unreadable;

    private StepOutcome<NotRefused> run(final RecordedNotices notices) {
        final LaunchRequest request =
                AgentSideFixture.request(TaskMode.AGENT, Map.of(), allRepositories);
        return new HostCheck(
                        new HostCheck.Ports() {
                            @Override
                            public @Nullable String unknownHost(final LaunchRequest asked) {
                                seen.add("unknownHost");
                                return unmet;
                            }

                            @Override
                            public HostCheck.Trusted trustUnmet(
                                    final String host, final StartNotices notices) {
                                seen.add("trust " + host);
                                return new HostCheck.Trusted(trusted, unread);
                            }

                            @Override
                            public Offer offer() {
                                return offer;
                            }

                            @Override
                            public boolean gated() {
                                return gated;
                            }

                            @Override
                            public UpstreamProbe.@Nullable Finding upstreamFinding(
                                    final Project project) {
                                seen.add("upstream");
                                return found;
                            }

                            @Override
                            public UpstreamProbe.@Nullable Finding storeRefusedKey(
                                    final UpstreamProbe.Finding finding, final Project project) {
                                seen.add("store");
                                return afterStoring;
                            }

                            @Override
                            public void unreadableUpstream(final UpstreamProbe.Answer answer) {
                                unreadable = answer;
                            }
                        })
                .run(AgentSideFixture.settled(request, AgentSideFixture.project("")), notices);
    }

    private static UpstreamProbe.Answer answer(final String detail, final String fix) {
        return new UpstreamProbe.Answer(UpstreamProbe.Cause.KEY_REFUSED, detail, fix);
    }

    @Test
    void aKnownHostAndNoUpstreamTroubleGoOnSayingNothing() {
        final RecordedNotices notices = new RecordedNotices();

        assertThat(run(notices)).isEqualTo(new StepOutcome.GoOn<>(new NotRefused()));

        assertThat(notices.lines).isEmpty();
        assertThat(seen).containsExactly("unknownHost", "upstream");
    }

    @Test
    void aTaskThatReadsEveryRepositoryDoesNotAskForTheHost() {
        allRepositories = true;
        unmet = "never.example";

        assertThat(run(new RecordedNotices())).isInstanceOf(StepOutcome.GoOn.class);

        assertThat(seen).containsExactly("upstream");
    }

    @Test
    void aHostThePersonTrustsIsSaidAsTrustedAndTheStartGoesOn() {
        unmet = "git.example";
        trusted = true;
        final RecordedNotices notices = new RecordedNotices();

        assertThat(run(notices)).isInstanceOf(StepOutcome.GoOn.class);

        assertThat(notices.lines).containsExactly("trusted   git.example");
        assertThat(seen).startsWith("unknownHost", "trust git.example");
    }

    @Test
    void aHostNeverMetThatSomebodyCouldBeAskedAboutRefusesWithNoLineOfItsOwn() {
        unmet = "git.example";
        offer = ASKS;

        final StartResult.Refused refused = AgentSideFixture.refusal(run(new RecordedNotices()));

        assertThat(refused.reason()).isEqualTo(StartRefusal.HOST_NEVER_MET);
        assertThat(refused.detail()).isEmpty();
        assertThat(refused.nothingCreated()).isTrue();
        assertThat(seen).containsExactly("unknownHost", "trust git.example");
    }

    // Harm: the start stops at a host that cannot be reached, and nobody learns why.
    @Test
    void aHostOfWhichNoKeyWasReadRefusesWithTheReason() {
        unmet = "git.example";
        offer = ASKS;
        unread = "ssh-keyscan said: choose_kex: unsupported KEX method mlkem";

        assertThat(AgentSideFixture.refusal(run(new RecordedNotices())).detail())
                .containsExactly(
                        "this machine has never met git.example, where the repository is, and no"
                                + " key of it was read: ssh-keyscan said: choose_kex: unsupported"
                                + " KEX method mlkem");
    }

    @Test
    void aHostNeverMetThatNobodyIsAskedAboutRefusesNamingTheCommandThatShowsWhatItOffers() {
        unmet = "git.example";

        final StartResult.Refused refused = AgentSideFixture.refusal(run(new RecordedNotices()));

        assertThat(refused.reason()).isEqualTo(StartRefusal.HOST_NEVER_MET);
        assertThat(refused.detail())
                .containsExactly(
                        "this machine has never met git.example, where the repository is, so it"
                                + " stops rather than deciding for you. See what it offers with"
                                + " 'porelo credentials trust-host git.example', confirm one"
                                + " against what its owner publishes, and start again.");
        assertThat(refused.nothingCreated()).isTrue();
    }

    @Test
    void anUpstreamThatCannotBeReadRefusesWithItsAnswerAndKeepsTheAnswerForTheDaemon() {
        found =
                new UpstreamProbe.Finding(
                        answer("The host refused the key", "porelo fix"), true, null);
        afterStoring = found;

        final StartResult.Refused refused = AgentSideFixture.refusal(run(new RecordedNotices()));

        assertThat(refused.reason()).isEqualTo(StartRefusal.UPSTREAM_UNREADABLE);
        assertThat(refused.detail())
                .containsExactly("The host refused the key Then: 'porelo fix'.");
        assertThat(refused.nothingCreated()).isTrue();
        assertThat(unreadable).isSameAs(found.answer());
        assertThat(seen).containsExactly("unknownHost", "upstream", "store");
    }

    @Test
    void aRefusedKeyThatAPersonStoredGoesOnWithTheSecondReadsWarning() {
        found =
                new UpstreamProbe.Finding(
                        answer("The host refused the key", "porelo fix"), true, null);
        afterStoring = new UpstreamProbe.Finding(answer("The mirror is behind", ""), false, null);
        final RecordedNotices notices = new RecordedNotices();

        assertThat(run(notices)).isInstanceOf(StepOutcome.GoOn.class);

        assertThat(notices.lines)
                .containsExactly(
                        StartLines.PREFIX
                                + "The mirror is behind. This task starts from what the mirror"
                                + " holds, which may be behind, and approved work cannot go back"
                                + " until it is fixed.");
        assertThat(unreadable).isNull();
    }

    @Test
    void aTaskWithoutAGateReadsNoUpstream() {
        gated = false;

        assertThat(run(new RecordedNotices())).isInstanceOf(StepOutcome.GoOn.class);

        assertThat(seen).containsExactly("unknownHost");
    }
}
