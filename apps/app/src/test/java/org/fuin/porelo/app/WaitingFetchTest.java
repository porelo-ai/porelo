package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import org.fuin.porelo.app.gate.WaitingFetch;
import org.junit.jupiter.api.Test;

/**
 * Tests for {@link WaitingFetch}: one line a person pastes into their own clone, which reads and
 * runs nothing.
 */
class WaitingFetchTest {

    @Test
    void bringsTheWaitingRefIntoARemoteBranchOfThePersonsOwnClone() {

        final String line =
                WaitingFetch.of(
                        Path.of("/home/work/.local/share/porelo/mirrors/acme/backend.git"),
                        "fix-login");

        assertThat(line)
                .startsWith("git fetch ssh://" + System.getProperty("user.name") + "@")
                .contains("/home/work/.local/share/porelo/mirrors/acme/backend.git ")
                .endsWith(" refs/porelo/incoming/fix-login:refs/remotes/porelo/fix-login");
    }

    @Test
    void bringsRescuedWorkFromWhereTheGateKeepsIt() {
        // Harm: the line for rescued work named a ref no gate holds, so nobody could read it.

        assertThat(WaitingFetch.of(Path.of("/m/backend.git"), "fix-rescued"))
                .endsWith(" refs/porelo/rescued/fix:refs/remotes/porelo/fix-rescued");
    }

    @Test
    void theAdviceSaysToReadItAndNotToRunIt() {

        assertThat(WaitingFetch.ADVICE).contains("safe mode").contains("Do not build it");
    }
}
