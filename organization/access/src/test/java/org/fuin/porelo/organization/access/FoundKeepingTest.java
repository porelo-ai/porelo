package org.fuin.porelo.organization.access;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.organization.IdentitySource;
import org.fuin.porelo.organization.OfflineOrganization;
import org.fuin.porelo.organization.Organization;
import org.fuin.porelo.organization.OrganizationQuestions.SigningKey;
import org.fuin.porelo.organization.OrganizationWrites;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * Harm guarded: a program that runs with no organization adapter, or picks one of two, so that a
 * second adapter on the class path decides where the credentials lent to it go.
 */
class FoundKeepingTest {

    @Test
    void the_one_adapter_is_the_one_found() {
        final OrganizationKeeping one = new First();

        assertThat(FoundKeeping.of(List.of(one)).keeping()).isSameAs(one);
    }

    @Test
    void none_is_refused() {
        final FoundKeeping found = FoundKeeping.of(List.of());

        assertThatThrownBy(found::keeping)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("no organization adapter");
    }

    @Test
    void two_are_refused_naming_both() {
        final FoundKeeping found = FoundKeeping.of(List.of(new First(), new Second()));

        assertThatThrownBy(found::keeping)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("2 organization adapters")
                .hasMessageContaining(First.class.getName())
                .hasMessageContaining(Second.class.getName());
        assertThatThrownBy(found::keeping)
                .as("asked again, refused again")
                .isInstanceOf(IllegalStateException.class);
    }

    /** One stand-in adapter. */
    static final class First extends StandIn {}

    /** Another. */
    static final class Second extends StandIn {}

    /** An adapter that opens nothing; only its class is asked. */
    abstract static class StandIn implements OrganizationKeeping {

        @Override
        public void requirePrograms(CommandRunner runner) {
            throw new UnsupportedOperationException();
        }

        @Override
        public KeptStore open(CommandRunner runner, String repository, FetchAccess access) {
            throw new UnsupportedOperationException();
        }

        @Override
        public KeptStore open(
                CommandRunner runner, String repository, FetchAccess access, Path state) {
            throw new UnsupportedOperationException();
        }

        @Override
        public OrganizationWrites writes(
                CommandRunner runner,
                String address,
                String organization,
                FetchAccess access,
                IdentitySource identities,
                CommitSigning signing) {
            throw new UnsupportedOperationException();
        }

        @Override
        public RepositoryState repositoryState(
                String address, CommandRunner runner, FetchAccess access) {
            throw new UnsupportedOperationException();
        }

        @Override
        public OfflineOrganization offline(KeptStore store, IdentitySource identities) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Proposals proposals(
                CommandRunner runner,
                String address,
                String organization,
                FetchAccess access,
                IdentitySource identities,
                CommitSigning signing,
                Proposals.Forge forge,
                Clock clock) {
            throw new UnsupportedOperationException();
        }

        @Override
        public ProjectFiles projectFiles(
                CommandRunner runner, FetchAccess access, CommitSigning signing, Path memory) {
            throw new UnsupportedOperationException();
        }

        @Override
        public ProjectFiles.Read standing(
                CommandRunner runner, Path repository, List<SigningKey> keys) {
            throw new UnsupportedOperationException();
        }

        @Override
        public String checkoutOrigin(CommandRunner runner, Path checkout) {
            throw new UnsupportedOperationException();
        }

        @Override
        public String checkoutMain(CommandRunner runner, Path checkout) {
            throw new UnsupportedOperationException();
        }

        @Override
        public RepositoryVerdict judgeStanding(
                Path repository,
                CommandRunner runner,
                String branch,
                String path,
                @Nullable String lastTaken,
                List<SigningKey> keys) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<Map<String, Object>> services(Organization.Card card) {
            throw new UnsupportedOperationException();
        }
    }
}
