package org.fuin.porelo.app.base;

import static org.assertj.core.api.Assertions.assertThat;

import org.fuin.porelo.app.account.AccountContext;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/** Tests for {@link PoreloFactory}: a command it makes is handed the program's context. */
class PoreloFactoryTest {

    /** A command that takes the whole context. */
    static final class Whole implements PoreloFactory.ContextAware {

        private @Nullable PoreloContext given;

        @Override
        public void setContext(final PoreloContext context) {
            given = context;
        }
    }

    /** A command that takes the account's part of it alone. */
    static final class Part implements AccountContext.Aware {

        private @Nullable AccountContext given;

        @Override
        public void setContext(final AccountContext context) {
            given = context;
        }
    }

    private final PoreloFactory factory = new PoreloFactory(PoreloContext.UNSET);

    @Test
    void aCommandIsHandedTheContext() throws Exception {
        assertThat(factory.create(Whole.class).given).isSameAs(PoreloContext.UNSET);
    }

    @Test
    void aCommandThatTakesTheAccountsPartIsHandedTheSameContext() throws Exception {
        assertThat(factory.create(Part.class).given)
                .as("a command left without it fails at its first use")
                .isSameAs(PoreloContext.UNSET);
    }
}
