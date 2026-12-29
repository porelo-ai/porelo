package org.fuin.porelo.app.organization;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.fuin.porelo.organization.IdentitySource;
import org.junit.jupiter.api.Test;

/** The identity source a real read wraps, as the forge's directory is made only when asked. */
class OrgAccessIdentitiesTest {

    private final AtomicInteger opened = new AtomicInteger();

    private IdentitySource wrapped() {
        return OrgAccess.lazy(
                () -> {
                    opened.incrementAndGet();
                    return new IdentitySource() {
                        @Override
                        public Optional<Keys> keys(final String login) {
                            return Optional.empty();
                        }

                        @Override
                        public Optional<Boolean> owns(
                                final String organisation, final String login) {
                            return Optional.empty();
                        }

                        @Override
                        public Optional<String> cannotSay() {
                            return Optional.of("rate limited");
                        }
                    };
                });
    }

    @Test
    void theWrapperSaysWhyTheSourceCouldNotSay() {
        final IdentitySource identities = wrapped();

        identities.keys("alice");

        // Lost here, a person was never told the forge had rate limited the read.
        assertThat(identities.cannotSay()).contains("rate limited");
    }

    @Test
    void askingWhyBeforeAnyQuestionOpensNothing() {
        final IdentitySource identities = wrapped();

        assertThat(identities.cannotSay()).isEmpty();
        assertThat(opened).hasValue(0);
    }

    @Test
    void theDefaultIdentityIsUnshareableAndNamingALazyQuestionOpensNothing() {
        assertThat(wrapped().question()).isEmpty();
        final var available = new java.util.concurrent.atomic.AtomicBoolean(true);
        final IdentitySource source =
                OrgAccess.lazy(
                        () -> {
                            opened.incrementAndGet();
                            return wrapped();
                        },
                        () ->
                                available.get()
                                        ? Optional.of("adapter-api-credential-name")
                                        : Optional.empty());

        assertThat(source.question()).contains("adapter-api-credential-name");
        assertThat(opened).hasValue(0);
        available.set(false);
        assertThat(source.question()).isEmpty();
        assertThat(opened).hasValue(0);
    }

    @Test
    void aConfiguredButUnavailableCredentialCannotPublishAnAnonymousCheck() {
        final var named =
                Optional.of(
                        new org.fuin.porelo.app.account.ForgeServices.DirectoryQuestion(
                                "adapter-api-configured-name", "configured-token"));
        assertThat(OrgAccess.question(named, Optional.empty()))
                .contains("adapter-api-configured-name");
        assertThat(OrgAccess.question(named, Optional.of("configured-token")))
                .contains("adapter-api-configured-name");
        assertThat(OrgAccess.question(named, Optional.of("none"))).isEmpty();
        assertThat(OrgAccess.question(named, Optional.of("another-token"))).isEmpty();
        assertThat(OrgAccess.question(Optional.empty(), Optional.empty())).isEmpty();
    }
}
