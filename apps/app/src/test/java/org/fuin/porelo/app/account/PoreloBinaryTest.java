package org.fuin.porelo.app.account;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class PoreloBinaryTest {

    @AfterEach
    void forget() {
        System.clearProperty(PoreloBinary.NAMED);
    }

    @Test
    void aNamedProgramIsTheOneStarted() {
        System.setProperty(PoreloBinary.NAMED, "/build/target/porelo");

        assertThat(PoreloBinary.path()).isEqualTo("/build/target/porelo");
    }

    @Test
    void withNothingNamedATestsJvmStartsNoPoreloOfThePersons() {
        // The stand-in every test is given names its own program.
        System.clearProperty(PoreloBinary.NAMED);

        // A test's JVM is 'java', with no 'porelo' beside it; a real run's fallback here, the one
        // on the path, would run the installed release on the person's account.
        assertThat(java.nio.file.Path.of(PoreloBinary.path()))
                .as("the program a test falls back to does not exist")
                .isAbsolute()
                .doesNotExist();
    }

    @Test
    void aProgramAnswersItsOwnHelperUnderWhateverNameItIsInstalled() {
        assertThat(PoreloBinary.itself(Path.of("/usr/bin/porelo"))).isEqualTo("/usr/bin/porelo");
        assertThat(PoreloBinary.itself(Path.of("/usr/bin/porelo-client")))
                .as("no porelo need be installed beside it or on the path")
                .isEqualTo("/usr/bin/porelo-client");
    }

    @Test
    void theDaemonNamesThePoreloBesideItAndNeverOneOnThePath() {
        assertThat(PoreloBinary.itself(Path.of("/nowhere/bin/porelod")))
                .as("a missing one is git's to report, not a reason to run another")
                .isEqualTo("/nowhere/bin/porelo");
    }
}
