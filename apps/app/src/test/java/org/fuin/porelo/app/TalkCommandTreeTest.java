package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import org.fuin.porelo.app.testsupport.NoAccount;
import org.junit.jupiter.api.Test;

/**
 * The {@code talk} commands a person's words are parsed by: one plan runs on one host, so no
 * machine is let into another's conversation or taken out of it.
 */
class TalkCommandTreeTest {

    @Test
    void talkLetsNoMachineInAndTakesNoneOut() {
        assertThat(
                        PoreloCli.commandLine(NoAccount.context())
                                .getSubcommands()
                                .get("talk")
                                .getSubcommands())
                .doesNotContainKeys("admit", "dismiss")
                .containsKeys("say", "log", "peers");
    }
}
