package org.fuin.porelo.app.base;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.RealAccount;
import org.junit.jupiter.api.Test;

/**
 * Tests for {@link PoreloContext#UNSET}, the context every command holds until it is given one: a
 * command used without its context refuses at its first use, in a test's JVM and in the binary
 * alike.
 */
class UnsetContextTest {

    private static final String REFUSAL =
            "A test reached the real account through PoreloContext.real(): its paths: give it the"
                    + " test's context (setContext or PoreloFactory). Nothing real was read or"
                    + " written.";

    /** A command as every one is written: its context waits for the one it is given. */
    private static final class Command implements PoreloFactory.ContextAware {

        private PoreloContext context = PoreloContext.UNSET;

        @Override
        public void setContext(final PoreloContext context) {
            this.context = context;
        }

        PoreloPaths run() {
            return context.paths();
        }
    }

    @Test
    void aCommandUsedWithoutItsContextRefusesWithTheRefusalLine() {
        assertThatThrownBy(() -> new Command().run())
                .as("the first use of a context that was never given")
                .isInstanceOf(RealAccount.Refused.class)
                .hasMessage(REFUSAL);
    }

    @Test
    void aCopyOfTheUnsetContextRefusesToo() {
        assertThatThrownBy(() -> PoreloContext.UNSET.recognizingTasks().paths())
                .as("a wither keeps the refusal")
                .isInstanceOf(RealAccount.Refused.class)
                .hasMessage(REFUSAL);
    }

    @Test
    void theUnsetContextGivesNoAccountsLimitsInSilence() {
        assertThatThrownBy(() -> PoreloContext.UNSET.limits())
                .as("a default would pass for the account's own")
                .isInstanceOf(RealAccount.Refused.class)
                .hasMessageContaining("its account settings");
    }

    @Test
    void theRealContextOfATestsJvmIsTheUnsetOne() {
        assertThat(RealAccount.refused())
                .as("the build sets %s for this JVM", RealAccount.REFUSED)
                .isTrue();
        assertThat(PoreloContext.real())
                .as("one refusing context, not one built on each call")
                .isSameAs(PoreloContext.UNSET);
    }
}
