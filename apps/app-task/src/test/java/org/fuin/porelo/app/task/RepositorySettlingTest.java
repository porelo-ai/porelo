package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.StringReader;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.app.account.Offer;
import org.fuin.porelo.app.account.OrganizationProjects;
import org.fuin.porelo.app.model.DefaultNamed;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.ProjectException;
import org.fuin.porelo.core.project.Repository;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/** Tests {@link RepositorySettling} alone, over a hand-built input and fake ports. */
class RepositorySettlingTest {

    private static final Project PROJECT =
            ProjectReader.read(
                    new StringReader(
                            """
                            project:
                              name: "uc"
                              security_class: "guarded"
                            image:
                              from: "ubuntu:24.04"
                            """),
                    "test");

    private static final Repository APP = new Repository("app", null, "");

    private static LaunchRequest requestOf(final boolean dryRun) {
        return LaunchRequest.builder()
                .task("t")
                .projectFile(Path.of("porelo.yml"))
                .agentName(null)
                .providerName(null)
                .credentialType(null)
                .tokenHours(1)
                .upstream(null)
                .noGate(false)
                .dryRun(dryRun)
                .clearance("deny")
                .keep(true)
                .minutes(60)
                .build();
    }

    private static ProjectRead input(final boolean dryRun) {
        return new ProjectRead(requestOf(dryRun), PROJECT, Path.of("porelo.yml"), "");
    }

    /** What the fakes saw, in order. */
    private final List<String> seen = new ArrayList<>();

    private final LaunchUndo undo = new LaunchUndo();

    private boolean hostPresent;

    private boolean centralUpToDate;

    private boolean placedFails;

    private @Nullable StartRefusal credential;

    private @Nullable ProjectException unknownRepository;

    private boolean dryRun;

    private final Reservation reserving = new Reservation();

    private final class Reservation implements RepositorySettling.Reserving {

        /** Whether the claim drew a key from a stock, which reserves the task's name itself. */
        private boolean drew;

        /** The repository the claim drew for, or {@code null} before it. */
        private @Nullable Repository drewFor;

        @Override
        public boolean claimAndDraw(final Project project, final Repository repository) {
            seen.add("claim");
            drewFor = repository;
            return drew;
        }

        @Override
        public void reserve(final Project project) {
            seen.add("reserve");
        }

        @Override
        public void release() {
            seen.add("release");
        }
    }

    private RepositorySettling.Ports ports() {
        return new RepositorySettling.Ports() {
            @Override
            public Repository chosenRepository(final Project project) {
                if (unknownRepository != null) {
                    throw unknownRepository;
                }
                seen.add("chosen");
                return APP;
            }

            @Override
            public boolean hostPresent() {
                return hostPresent;
            }

            @Override
            public boolean centralUpToDate() {
                return centralUpToDate;
            }

            @Override
            public OrganizationProjects.@Nullable Placed placed(final String name)
                    throws IOException {
                seen.add("placed");
                if (placedFails) {
                    throw new IOException("marker");
                }
                return null;
            }

            @Override
            public CentralFreshness.Follow follow() {
                return () -> 0;
            }

            @Override
            public DefaultNamed.@Nullable Named namedIn(final String repository) {
                return null;
            }

            @Override
            public Offer leaving() {
                return Offer.NOBODY;
            }

            @Override
            public void leaveDefault(final String repository) {}

            @Override
            public boolean namedInDefaultSaid() {
                return true;
            }

            @Override
            public void namedInDefaultSaying() {}

            @Override
            public @Nullable StartRefusal credentialRefusal(
                    final Project project, final Path file, final Repository repository) {
                seen.add("credentials");
                return credential;
            }

            @Override
            public void remember(final String name, final Path file) {
                seen.add("remember " + name);
            }

            @Override
            public LaunchRequest request() {
                return requestOf(dryRun);
            }
        };
    }

    private StepOutcome<RepositorySettled> settle(final boolean dry) throws IOException {
        dryRun = dry;
        return new RepositorySettling(ports(), reserving, undo).run(input(dry), new Notices());
    }

    private static StartResult.Refused refusal(final StepOutcome<RepositorySettled> outcome) {
        assertThat(outcome).isInstanceOf(StepOutcome.Refused.class);
        return ((StepOutcome.Refused<RepositorySettled>) outcome).refusal();
    }

    // Harm: a draw judged by another repository than the one the start works on would hand out a
    // key released elsewhere.
    @Test
    void theDrawIsForTheRepositorySettledHereAndADryRunDrawsNothing() throws IOException {
        settle(false);

        assertThat(reserving.drewFor)
                .as("the settled repository goes with the draw")
                .isEqualTo(APP);

        reserving.drewFor = null;
        settle(true);

        assertThat(reserving.drewFor).as("a dry run draws nothing").isNull();
    }

    @Test
    void aRepositoryNotInTheProjectRefusesBeforeAnythingIsReserved() throws IOException {
        unknownRepository = new ProjectException("no repository 'x'; there are: app");

        final StartResult.Refused refused = refusal(settle(false));

        assertThat(refused.reason()).isEqualTo(StartRefusal.WRONG_USE);
        assertThat(refused.detail()).containsExactly("no repository 'x'; there are: app");
        assertThat(refused.nothingCreated()).isFalse();
        assertThat(seen).isEmpty();
        undo.run();
        assertThat(seen).isEmpty();
    }

    @Test
    void aHostCopyThatCannotBeReadRefusesAsBehindCentralBeforeAnythingIsReserved()
            throws IOException {
        hostPresent = true;
        centralUpToDate = false;
        placedFails = true;

        final StartResult.Refused refused = refusal(settle(false));

        assertThat(refused.reason()).isEqualTo(StartRefusal.CENTRAL_BEHIND);
        assertThat(refused.detail())
                .containsExactly("this host's record of uc does not read: marker");
        assertThat(refused.nothingCreated()).isFalse();
        assertThat(seen).containsExactly("chosen", "placed");
        undo.run();
        assertThat(seen).containsExactly("chosen", "placed");
    }

    @Test
    void aHostThatDoesNotCarryTheProjectHasNoCopyToBeBehindAndTheStartGoesOn() throws IOException {
        hostPresent = true;
        centralUpToDate = false;

        assertThat(settle(false)).isInstanceOf(StepOutcome.GoOn.class);
        assertThat(seen).startsWith("chosen", "placed", "claim", "reserve");
    }

    @Test
    void aHostCopyIsNotCheckedWhenTheStateIsTakenAsNewest() throws IOException {
        hostPresent = true;
        centralUpToDate = true;

        settle(false);

        assertThat(seen).doesNotContain("placed");
    }

    @Test
    void aDrawThatReservedTheNameIsNotReservedAgainAndTheUndoReleasesIt() throws IOException {
        reserving.drew = true;
        credential = StartRefusal.WRONG_USE;

        refusal(settle(false));

        assertThat(seen)
                .as("a stock key's name is reserved by its draw, before the key is taken")
                .containsExactly("chosen", "claim", "credentials");
        undo.run();
        assertThat(seen).containsExactly("chosen", "claim", "credentials", "release");
    }

    @Test
    void aCredentialNotReadyRefusesAfterTheReservationAndTheUndoReleasesIt() throws IOException {
        credential = StartRefusal.WRONG_USE;

        final StartResult.Refused refused = refusal(settle(false));

        assertThat(refused.reason()).isEqualTo(StartRefusal.WRONG_USE);
        assertThat(refused.detail()).isEmpty();
        assertThat(seen).containsExactly("chosen", "claim", "reserve", "credentials");

        undo.run();

        assertThat(seen).containsExactly("chosen", "claim", "reserve", "credentials", "release");
    }

    @Test
    void aSettingsRefusalOfTheCredentialCheckIsAnswerAndTheUndoReleasesIt() throws IOException {
        final var refusing =
                new RepositorySettling(
                        new DelegatingPorts(ports()) {
                            @Override
                            public @Nullable StartRefusal credentialRefusal(
                                    final Project project,
                                    final Path file,
                                    final Repository repository) {
                                throw new ProjectException("bad settings");
                            }
                        },
                        reserving,
                        undo);

        final StepOutcome<RepositorySettled> outcome = refusing.run(input(false), new Notices());

        final StartResult.Refused refused = refusal(outcome);
        assertThat(refused.reason()).isEqualTo(StartRefusal.SETTINGS_REFUSED);
        assertThat(refused.detail()).containsExactly("bad settings");
        undo.run();
        assertThat(seen).endsWith("release");
    }

    @Test
    void aStartThatGoesOnKeepsTheReservationUntilTheUndoRunsAndRemembersTheProject()
            throws IOException {
        final StepOutcome<RepositorySettled> outcome = settle(false);

        assertThat(outcome).isInstanceOf(StepOutcome.GoOn.class);
        final RepositorySettled settled = ((StepOutcome.GoOn<RepositorySettled>) outcome).value();
        assertThat(settled.repository()).isEqualTo(APP);
        assertThat(seen)
                .containsExactly("chosen", "claim", "reserve", "credentials", "remember uc");
        undo.run();
        assertThat(seen).endsWith("release");
    }

    @Test
    void aDryRunReservesNothingChecksNoCredentialAndRemembersNothing() throws IOException {
        final StepOutcome<RepositorySettled> outcome = settle(true);

        assertThat(outcome).isInstanceOf(StepOutcome.GoOn.class);
        assertThat(seen).containsExactly("chosen");
        undo.run();
        assertThat(seen).containsExactly("chosen");
    }

    @Test
    void aReservationThatFailsStillLeavesTheClaimToBeReleasedAndTheExceptionPropagates() {
        final RepositorySettling failing =
                new RepositorySettling(
                        ports(),
                        new RepositorySettling.Reserving() {
                            @Override
                            public boolean claimAndDraw(
                                    final Project project, final Repository repository) {
                                seen.add("claim");
                                return false;
                            }

                            @Override
                            public void reserve(final Project project) {
                                throw new IllegalStateException("taken");
                            }

                            @Override
                            public void release() {
                                seen.add("release");
                            }
                        },
                        undo);

        assertThatThrownBy(() -> failing.run(input(false), new Notices()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("taken");
        undo.run();

        assertThat(seen).containsExactly("chosen", "claim", "release");
    }

    @Test
    void anUndoRunTwiceReleasesTheReservationOnce() throws IOException {
        settle(false);

        undo.run();
        undo.run();

        assertThat(seen.stream().filter("release"::equals)).hasSize(1);
    }

    /** Forwards every port to another, for a test that changes one. */
    private static class DelegatingPorts implements RepositorySettling.Ports {

        private final RepositorySettling.Ports to;

        DelegatingPorts(final RepositorySettling.Ports to) {
            this.to = to;
        }

        @Override
        public Repository chosenRepository(final Project project) {
            return to.chosenRepository(project);
        }

        @Override
        public boolean hostPresent() {
            return to.hostPresent();
        }

        @Override
        public boolean centralUpToDate() {
            return to.centralUpToDate();
        }

        @Override
        public OrganizationProjects.@Nullable Placed placed(final String name) throws IOException {
            return to.placed(name);
        }

        @Override
        public CentralFreshness.Follow follow() {
            return to.follow();
        }

        @Override
        public DefaultNamed.@Nullable Named namedIn(final String repository) {
            return to.namedIn(repository);
        }

        @Override
        public Offer leaving() {
            return to.leaving();
        }

        @Override
        public void leaveDefault(final String repository) {
            to.leaveDefault(repository);
        }

        @Override
        public boolean namedInDefaultSaid() {
            return to.namedInDefaultSaid();
        }

        @Override
        public void namedInDefaultSaying() {
            to.namedInDefaultSaying();
        }

        @Override
        public @Nullable StartRefusal credentialRefusal(
                final Project project, final Path file, final Repository repository) {
            return to.credentialRefusal(project, file, repository);
        }

        @Override
        public void remember(final String name, final Path file) {
            to.remember(name, file);
        }

        @Override
        public LaunchRequest request() {
            return to.request();
        }
    }

    private static final class Notices implements StartNotices {

        final List<String> lines = new ArrayList<>();

        @Override
        public void notice(final Notice notice) {
            lines.add(notice.text());
        }

        @Override
        public void ended(final StartResult result) {}
    }
}
