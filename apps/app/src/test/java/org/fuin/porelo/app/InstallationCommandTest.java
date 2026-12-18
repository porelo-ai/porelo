package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.fuin.porelo.app.model.MachineInstallation.Feature;
import org.junit.jupiter.api.Test;

/** One feature's line of {@code porelo installation}, as a person reads it. */
class InstallationCommandTest {

    @Test
    void whatStoodBeforePoreloIsSaidToBeAlreadyThere() {
        assertThat(line("installed", null, null, true, List.of()))
                .isEqualTo("kvm: installed (already on this machine)");
        assertThat(line("installed", null, null, false, List.of()))
                .as("set up by Porelo")
                .isEqualTo("kvm: installed");
    }

    @Test
    void aPartialFeatureNamesItsMissingPartsAndTheRunThatStopped() {
        assertThat(line("partial", null, null, false, List.of("its gate", "the group")))
                .isEqualTo("kvm: partial, missing: its gate, the group");
        assertThat(line("partial", "installing", null, false, List.of("its gate")))
                .isEqualTo("kvm: partial (stopped while installing), missing: its gate");
    }

    @Test
    void anUnreadFeatureSaysWhy() {
        assertThat(line("unread", null, "it did not answer", false, List.of()))
                .isEqualTo("kvm: unread: it did not answer");
    }

    private static String line(
            final String state,
            final String stopped,
            final String reason,
            final boolean before,
            final List<String> missing) {
        return InstallationCommand.line(
                new Feature("kvm", state, stopped, reason, before, missing, List.of()));
    }
}
