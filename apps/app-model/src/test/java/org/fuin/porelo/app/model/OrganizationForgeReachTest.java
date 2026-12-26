package org.fuin.porelo.app.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.account.NeedCredentials;
import org.fuin.porelo.app.account.OrganizationForge;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.core.credential.CredentialRefusal;
import org.fuin.porelo.core.credential.CredentialRegistry;
import org.fuin.porelo.organization.ForgeAddress;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Which adapter the organization's forge is asked through, and with which address. Harm guarded:
 * the organization's token handed to an adapter for another host or port, or to one of two that
 * answer for the forge, chosen by order.
 */
class OrganizationForgeReachTest {

    @TempDir Path dir;

    private static final ForgeAddress ORGANIZATION =
            ForgeAddress.of("git@forge.example:acme/organization.git");

    private PoreloContext context() {
        return new PoreloContext(
                new FakeCommandRunner(),
                new PoreloPaths(XdgPaths.of(name -> null, dir), dir.resolve("bin")),
                args -> 0);
    }

    private static Credential review(final String adapter, final String origin) {
        return new Credential(
                adapter + "-token",
                new Credential.Instance(adapter, origin, null),
                null,
                NeedCredentials.PERSON,
                null,
                "token",
                Map.of(),
                Map.of(),
                Credential.Source.VAULT,
                null,
                null,
                false);
    }

    private NeedCredentials needs(final Credential... credentials) {
        return new NeedCredentials(
                context(), () -> new CredentialRegistry(List.of(credentials)), List::of);
    }

    @Test
    void theAdapterOfTheForgesOwnInstanceIsAskedAtThatInstance() {
        final OrganizationAccess.ForgeReach reach =
                java.util.Objects.requireNonNull(
                        OrganizationAccess.reach(
                                needs(review("forge-a", "https://forge.example/")),
                                ORGANIZATION,
                                "marker"));

        assertThat(reach.adapter()).isEqualTo("forge-a");
        assertThat(reach.access().api()).isEqualTo("https://forge.example/");
        assertThat(reach.access().token()).isEqualTo("marker");
        assertThat(reach.toString()).as("never the token").doesNotContain("marker");
    }

    @Test
    void noTokenAsksNoAdapter() {
        assertThat(
                        OrganizationAccess.reach(
                                needs(review("forge-a", "https://forge.example/")),
                                ORGANIZATION,
                                null))
                .isNull();
    }

    @Test
    void anAdapterForAnotherHostOrPortNeverAnswersTheForge() {
        for (final String elsewhere :
                List.of("https://forge.example:8443/", "https://other.example/")) {
            assertThatThrownBy(
                            () ->
                                    OrganizationAccess.reach(
                                            needs(review("forge-a", elsewhere)),
                                            ORGANIZATION,
                                            "marker"))
                    .as("an adapter declared for %s", elsewhere)
                    .isInstanceOf(CredentialRefusal.class);
        }
    }

    @Test
    void twoAdaptersForTheForgeAreRefusedNeverChosenByOrder() {
        assertThatThrownBy(
                        () ->
                                OrganizationAccess.reach(
                                        needs(
                                                review("alpha", "https://forge.example/"),
                                                review("beta", "https://forge.example/")),
                                        ORGANIZATION,
                                        "marker"))
                .isInstanceOf(CredentialRefusal.class);
    }

    @Test
    void httpsOwnPortIsNoPortOfItsOwn() {
        final ForgeAddress https = ForgeAddress.of("https://forge.example:443/acme/org");
        assertThat(OrganizationForge.instance(https)).isEqualTo("https://forge.example/");
        assertThat(
                        java.util.Objects.requireNonNull(
                                        OrganizationAccess.reach(
                                                needs(review("forge-a", "https://forge.example/")),
                                                https,
                                                "marker"))
                                .adapter())
                .isEqualTo("forge-a");
    }

    @Test
    void anHttpsOrganizationWithAPortIsAskedAtThatPortAlone() {
        final ForgeAddress https = ForgeAddress.of("https://forge.example:8443/acme/organization");
        assertThat(OrganizationForge.instance(https)).isEqualTo("https://forge.example:8443/");
        assertThat(
                        java.util.Objects.requireNonNull(
                                        OrganizationAccess.reach(
                                                needs(
                                                        review(
                                                                "forge-a",
                                                                "https://forge.example:8443/")),
                                                https,
                                                "marker"))
                                .adapter())
                .isEqualTo("forge-a");
        assertThatThrownBy(
                        () ->
                                OrganizationAccess.reach(
                                        needs(review("forge-a", "https://forge.example/")),
                                        https,
                                        "marker"))
                .isInstanceOf(CredentialRefusal.class);
    }
}
