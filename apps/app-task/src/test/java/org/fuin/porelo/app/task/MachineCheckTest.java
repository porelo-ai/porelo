package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Path;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.fuin.porelo.app.base.PastaFloor;
import org.fuin.porelo.runtime.HookInstaller;
import org.fuin.porelo.runtime.container.Guarantee;
import org.junit.jupiter.api.Test;

/** Tests {@link MachineCheck} alone, over a machine that answers as the test says. */
class MachineCheckTest {

    private Set<Guarantee> guarantees = EnumSet.allOf(Guarantee.class);

    private Optional<String> podman = Optional.empty();

    private OpenSshFloor.Found openSsh = new OpenSshFloor.Enough("10.2p1");

    private PastaFloor.Found pasta = new PastaFloor.Enough("pasta knows --map-host-loopback");

    private Optional<String> hostNetwork = Optional.empty();

    private final Hooks hooks = new Hooks();

    /** Hook registration that answers as the test says and writes nothing. */
    private static final class Hooks extends HookInstaller {

        Registration first = Registration.ACTIVE;

        Registration afterInstall = Registration.ACTIVE;

        boolean installed;

        boolean installFails;

        Hooks() {
            super(Path.of("hooks"), Path.of("bin"));
        }

        @Override
        public Registration registration() {
            return installed ? afterInstall : first;
        }

        @Override
        public List<Path> install() throws IOException {
            if (installFails) {
                throw new IOException("disk marker");
            }
            installed = true;
            return List.of(Path.of("a"), Path.of("b"));
        }

        @Override
        public List<String> effectiveHooksDirectories() {
            return List.of("/elsewhere");
        }

        @Override
        public List<Path> outdated() {
            return List.of(Path.of("old.json"));
        }
    }

    private StepOutcome<MachineAccepted> check(final RecordedNotices notices) {
        return new MachineCheck(
                        new MachineCheck.Ports() {
                            @Override
                            public Set<Guarantee> guarantees() {
                                return guarantees;
                            }

                            @Override
                            public Optional<String> unsupportedPodman() {
                                return podman;
                            }

                            @Override
                            public OpenSshFloor.Found openSsh() {
                                return openSsh;
                            }

                            @Override
                            public PastaFloor.Found pasta() {
                                return pasta;
                            }

                            @Override
                            public Optional<String> hostNetwork() {
                                return hostNetwork;
                            }

                            @Override
                            public HookInstaller hooks() {
                                return hooks;
                            }
                        })
                .run(
                        new Requested(
                                LaunchRequest.builder()
                                        .task("t")
                                        .projectFile(Path.of("porelo.yml"))
                                        .agentName(null)
                                        .providerName(null)
                                        .credentialType(null)
                                        .tokenHours(1)
                                        .upstream(null)
                                        .noGate(false)
                                        .dryRun(false)
                                        .clearance("deny")
                                        .keep(true)
                                        .minutes(60)
                                        .build()),
                        notices);
    }

    private static StartResult.Refused refusal(final StepOutcome<MachineAccepted> outcome) {
        assertThat(outcome).isInstanceOf(StepOutcome.Refused.class);
        return ((StepOutcome.Refused<MachineAccepted>) outcome).refusal();
    }

    @Test
    void aMachineAtEveryFloorWithActiveHooksIsAcceptedAndSaysNothing() {
        final RecordedNotices notices = new RecordedNotices();

        assertThat(check(notices)).isInstanceOf(StepOutcome.GoOn.class);
        assertThat(notices.lines).isEmpty();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(Guarantee.class)
    void aRuntimeWithoutOneGuaranteeRefusesFirstNamesItAndWritesNoHooks(final Guarantee lacking) {
        guarantees = EnumSet.complementOf(EnumSet.of(lacking));
        podman = Optional.of("podman marker");
        hooks.first = HookInstaller.Registration.MISSING;
        final RecordedNotices notices = new RecordedNotices();

        final StartResult.Refused refused = refusal(check(notices));

        assertThat(refused.reason()).isEqualTo(StartRefusal.MACHINE_UNSUPPORTED);
        assertThat(refused.detail())
                .as("the line naming what is missing, before podman's floor")
                .containsExactly(RuntimeGuarantees.MISSING + RuntimeGuarantees.named(lacking));
        assertThat(hooks.installed).as("no hooks written into the configuration").isFalse();
        assertThat(notices.lines).isEmpty();
    }

    @Test
    void aRuntimeWithoutSeveralGuaranteesNamesEachInOneLine() {
        guarantees =
                EnumSet.complementOf(
                        EnumSet.of(Guarantee.KEEPS_WORK_OVER_STOP, Guarantee.PROCESS_LIMIT));

        final StartResult.Refused refused = refusal(check(new RecordedNotices()));

        assertThat(refused.detail())
                .containsExactly(
                        "this machine's container runtime does not give every task what Porelo"
                                + " counts on: its work kept over a stop, a process limit");
    }

    @Test
    void everyGuaranteeHasANameOfItsOwn() {
        assertThat(
                        java.util.Arrays.stream(Guarantee.values())
                                .map(RuntimeGuarantees::named)
                                .distinct())
                .hasSize(Guarantee.values().length);
    }

    @Test
    void aPodmanBelowTheFloorRefusesWithItsTextBeforeAnythingIsMade() {
        podman = Optional.of("podman marker");

        final StartResult.Refused refused = refusal(check(new RecordedNotices()));

        assertThat(refused.reason()).isEqualTo(StartRefusal.MACHINE_UNSUPPORTED);
        assertThat(refused.detail()).containsExactly("podman marker");
        assertThat(refused.nothingCreated()).isFalse();
    }

    @Test
    void anOpenSshBelowTheFloorRefusesWithItsSentence() {
        final OpenSshFloor.TooOld old = new OpenSshFloor.TooOld("8.8p1");
        openSsh = old;

        final StartResult.Refused refused = refusal(check(new RecordedNotices()));

        assertThat(refused.reason()).isEqualTo(StartRefusal.MACHINE_UNSUPPORTED);
        assertThat(refused.detail()).containsExactly(old.refusal());
    }

    @Test
    void anOpenSshThatCannotBeReadRefusesNothing() {
        openSsh = new OpenSshFloor.Unread("no ssh");

        assertThat(check(new RecordedNotices())).isInstanceOf(StepOutcome.GoOn.class);
    }

    @Test
    void pastaWithoutTheOptionRefusesWithItsSentenceBeforeHooksAreWritten() {
        final PastaFloor.TooOld old =
                new PastaFloor.TooOld(
                        "pasta lacks --map-host-loopback; install the distribution's current passt"
                                + " package");
        pasta = old;
        hooks.first = HookInstaller.Registration.MISSING;

        final StartResult.Refused refused = refusal(check(new RecordedNotices()));

        assertThat(refused.reason()).isEqualTo(StartRefusal.MACHINE_UNSUPPORTED);
        assertThat(refused.detail()).containsExactly(old.refusal());
        assertThat(hooks.installed).isFalse();
    }

    @Test
    void pastaWhoseHelpCannotBeReadRefusesNothing() {
        pasta = new PastaFloor.Unread("no help");

        assertThat(check(new RecordedNotices())).isInstanceOf(StepOutcome.GoOn.class);
    }

    @Test
    void aHostATaskCouldNotReachRefusesWithItsSentenceBeforeHooksAreWritten() {
        hostNetwork = Optional.of("network marker");
        hooks.first = HookInstaller.Registration.MISSING;

        final StartResult.Refused refused = refusal(check(new RecordedNotices()));

        assertThat(refused.reason()).isEqualTo(StartRefusal.MACHINE_UNSUPPORTED);
        assertThat(refused.detail()).containsExactly("network marker");
        assertThat(hooks.installed).isFalse();
    }

    @Test
    void missingHooksAreRegisteredSaidAndTheMachineIsAccepted() {
        hooks.first = HookInstaller.Registration.MISSING;
        final RecordedNotices notices = new RecordedNotices();

        assertThat(check(notices)).isInstanceOf(StepOutcome.GoOn.class);
        assertThat(notices.lines).containsExactly("hooks     registered with podman, 2 files");
    }

    @Test
    void staleHooksAreBroughtUpToDateAndSaidAsSuch() {
        hooks.first = HookInstaller.Registration.STALE;
        final RecordedNotices notices = new RecordedNotices();

        assertThat(check(notices)).isInstanceOf(StepOutcome.GoOn.class);
        assertThat(notices.lines).containsExactly("hooks     brought up to date, 2 files");
    }

    @Test
    void hooksThatCannotBeWrittenRefuseWithTheCauseAndTheWayOut() {
        hooks.first = HookInstaller.Registration.MISSING;
        hooks.installFails = true;
        final RecordedNotices notices = new RecordedNotices();

        final StartResult.Refused refused = refusal(check(notices));

        assertThat(refused.reason()).isEqualTo(StartRefusal.MACHINE_UNSUPPORTED);
        assertThat(refused.detail()).isEmpty();
        assertThat(refused.nothingCreated()).isFalse();
        assertThat(notices.lines)
                .singleElement()
                .asString()
                .contains(
                        "the hooks could not be registered with podman: disk marker - try 'porelo"
                                + " setup'");
    }

    @Test
    void hooksAnotherDropInShadowsAreRefusedAndTheirRefusalIsSaidOnce() {
        hooks.first = HookInstaller.Registration.SHADOWED;
        final RecordedNotices notices = new RecordedNotices();

        final StartResult.Refused refused = refusal(check(notices));

        assertThat(refused.reason()).isEqualTo(StartRefusal.MACHINE_UNSUPPORTED);
        assertThat(refused.detail()).isEmpty();
        assertThat(notices.lines)
                .hasSize(1)
                .first()
                .asString()
                .contains("another containers.conf.d drop-in points hooks_dir at [/elsewhere]");
    }

    @Test
    void danglingAndStaleDescriptorsEachKeepTheirOwnRefusalText() {
        final MachineCheck check =
                new MachineCheck(
                        new MachineCheck.Ports() {
                            @Override
                            public Set<Guarantee> guarantees() {
                                return guarantees;
                            }

                            @Override
                            public Optional<String> unsupportedPodman() {
                                return Optional.empty();
                            }

                            @Override
                            public OpenSshFloor.Found openSsh() {
                                return new OpenSshFloor.Enough("10.2p1");
                            }

                            @Override
                            public PastaFloor.Found pasta() {
                                return pasta;
                            }

                            @Override
                            public Optional<String> hostNetwork() {
                                return hostNetwork;
                            }

                            @Override
                            public HookInstaller hooks() {
                                return hooks;
                            }
                        });
        hooks.first = HookInstaller.Registration.DANGLING;
        assertThat(check.hooksRefusal(new RecordedNotices()).detail())
                .containsExactly(
                        "the hook descriptors name binaries that are not installed, run 'porelo"
                                + " setup' again");

        hooks.first = HookInstaller.Registration.STALE;
        hooks.afterInstall = HookInstaller.Registration.STALE;
        assertThat(check.hooksRefusal(new RecordedNotices()).detail())
                .containsExactly(
                        "the installed hook files are from a different version of Porelo, run"
                                + " 'porelo setup' again - [old.json]");
    }
}
