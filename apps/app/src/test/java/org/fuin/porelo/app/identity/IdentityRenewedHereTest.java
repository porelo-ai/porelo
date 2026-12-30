package org.fuin.porelo.app.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.ZoneOffset;
import org.fuin.porelo.app.RegistryCheckout;
import org.fuin.porelo.app.TestOrganization;
import org.fuin.porelo.app.account.IdentityStore;
import org.fuin.porelo.vault.PersonCard;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A card renewed on a machine without an organization. Harm guarded: a renewal under way puts an
 * older card over a newer one, or passes by an organization named meanwhile.
 */
class IdentityRenewedHereTest {

    @TempDir Path dir;

    @Test
    void nothingIsKeptOnceTheCardOrTheOrganizationChanged() throws Exception {
        try (RegistryCheckout registry = new RegistryCheckout(dir)) {
            final IdentityStore store = new IdentityStore(registry.context());
            final IdentityChange change = new IdentityChange(registry.context());
            final String first = card(registry, 5);
            final String newer = card(registry, 9);
            final String renewed = card(registry, 30);
            final PersonCard from = PersonCard.read(first, "the first");

            store.keep(newer);
            assertThatThrownBy(() -> change.keepRenewed(from, renewed, "r1"))
                    .isInstanceOf(IdentityChange.Refused.class);
            assertThat(Files.readString(store.cardFile())).isEqualTo(newer);

            store.keep(first);
            new TestOrganization(registry);
            assertThatThrownBy(() -> change.keepRenewed(from, renewed, "r1"))
                    .isInstanceOf(IdentityChange.Refused.class);
            assertThat(Files.readString(store.cardFile())).isEqualTo(first);

            Files.delete(registry.paths.xdg().config().resolve("organization.yml"));
            change.keepRenewed(from, renewed, "r1");
            assertThat(Files.readString(store.cardFile())).isEqualTo(renewed);
        }
    }

    private static String card(final RegistryCheckout registry, final int daysLeft) {
        final LocalDate today = LocalDate.now(ZoneOffset.UTC);
        return PersonCard.write(
                "alice",
                "Alice",
                "",
                registry.keys.get("alice"),
                today.minusDays(30),
                today.plusDays(daysLeft),
                null);
    }
}
