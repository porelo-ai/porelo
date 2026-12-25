package org.fuin.porelo.legs;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class UnitPropertiesTest {

    @Test
    void takesOnlyTheServiceSectionsPropertiesAndLeavesOutHowItRuns() {
        final String unit =
                """
                [Unit]
                Description=Porelo daemon

                [Service]
                Type=simple
                ExecStart=/usr/bin/porelod
                Restart=on-failure
                RestartSec=2
                # NoNewPrivileges=yes
                ; ProtectHome=yes
                SuccessExitStatus=143
                NoNewPrivileges=yes

                [Install]
                WantedBy=default.target
                """;

        assertThat(UnitProperties.service(unit))
                .containsExactly("SuccessExitStatus=143", "NoNewPrivileges=yes");
    }

    @Test
    void aUnitWithoutAServiceSectionHasNoProperties() {
        assertThat(UnitProperties.service("[Unit]\nDescription=x\n")).isEmpty();
    }

    @Test
    void keepsAValueWithSpacesAndEqualsSignsWhole() {
        assertThat(UnitProperties.service("[Service]\nEnvironment=A=b c\n"))
                .containsExactly("Environment=A=b c");
    }

    @Test
    void readsTheDaemonsOwnUnitAsItIsShipped() throws IOException {
        // The unit this tree ships, two levels up: in the same tree as the leg, so read on every
        // build.
        final Path unit = Path.of("../../systemd/porelod.service");

        assertThat(UnitProperties.service(Files.readString(unit)))
                .as("the property that broke rootless podman must never come back unnoticed")
                .doesNotContain("NoNewPrivileges=yes")
                .contains("SuccessExitStatus=143");
    }

    // Harm: whoever stops the daemon's manager gives up while a program the daemon ran still holds
    // the stop. porelo-host waits 60 seconds beyond the manager's own timeout, and only that where
    // it cannot read the timeout.
    @Test
    void killsWhatIsLeftOfTheDaemonBeforeAHostsStopGivesUp() throws IOException {
        assertThat(
                        UnitProperties.service(
                                Files.readString(Path.of("../../systemd/porelod.service"))))
                .filteredOn(property -> property.startsWith("TimeoutStopSec="))
                .singleElement()
                .satisfies(
                        property ->
                                assertThat(
                                                Integer.parseInt(
                                                        property.substring(
                                                                "TimeoutStopSec=".length())))
                                        .as("seconds, and never 0, which is no limit")
                                        .isBetween(1, 59));
    }

    @Test
    void quotesEachPropertyWholeForTheOnePodmanCall() {
        assertThat(
                        Leg.underTheUnit(
                                java.util.List.of("SuccessExitStatus=143", "Environment=A=b c")))
                .isEqualTo(
                        "systemd-run --user --wait --pipe --collect --quiet -p 'SuccessExitStatus=143'"
                                + " -p 'Environment=A=b c' podman unshare true");
    }

    @Test
    void aUnitWithNoPropertiesStillMakesTheNamespace() {
        assertThat(Leg.underTheUnit(java.util.List.of()))
                .isEqualTo(
                        "systemd-run --user --wait --pipe --collect --quiet podman unshare true");
    }
}
