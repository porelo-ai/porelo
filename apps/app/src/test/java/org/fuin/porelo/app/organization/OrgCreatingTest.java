package org.fuin.porelo.app.organization;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.fuin.porelo.app.account.OrganizationAccess;
import org.fuin.porelo.app.account.OrganizationForge;
import org.fuin.porelo.organization.OrganizationQuestions.Refused;
import org.fuin.porelo.organization.OrganizationUnreachable;
import org.fuin.porelo.organization.OrganizationWrites;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/** Tests for {@link OrgCreating}, over a fake machine and store. */
class OrgCreatingTest {

    private static final String ADDRESS = "https://forge.example.org/acme/organization.git";

    private final List<String> calls = new ArrayList<>();

    private @Nullable String held;

    private @Nullable Refused refusing;

    private @Nullable IOException failing;

    private boolean token;

    private @Nullable Refused several;

    private @Nullable OrganizationForge opened;

    private @Nullable OrganizationForge settled;

    private final OrgCreating creating =
            new OrgCreating(
                    new OrgCreating.Parts() {
                        @Override
                        public Optional<OrganizationForge> held() {
                            return Optional.ofNullable(held)
                                    .map(at -> new OrganizationForge(at, null));
                        }

                        @Override
                        public OrganizationForge chosen(
                                final String address,
                                final @Nullable String named,
                                final @Nullable OrganizationForge held) {
                            calls.add("choose");
                            if (several != null) {
                                throw several;
                            }
                            return new OrganizationForge(
                                    address, named == null ? "forge-a" : named);
                        }

                        @Override
                        public String card() {
                            calls.add("card");
                            return "CARD";
                        }

                        @Override
                        public OrgCreating.Opened open(final OrganizationForge organization) {
                            opened = organization;
                            calls.add("open " + organization.repository());
                            return new OrgCreating.Opened() {
                                @Override
                                public OrganizationWrites.Acting acting() {
                                    return new OrganizationWrites.Acting("me", "key");
                                }

                                @Override
                                public OrganizationWrites.Written create(
                                        final OrganizationWrites.Change change, final String card)
                                        throws IOException {
                                    calls.add("create " + change.id() + " " + card);
                                    if (failing != null) {
                                        throw failing;
                                    }
                                    if (refusing != null) {
                                        throw refusing;
                                    }
                                    return new OrganizationWrites.Written("r1", change.id(), false);
                                }
                            };
                        }

                        @Override
                        public void settle(final OrganizationForge organization) {
                            settled = organization;
                            calls.add("settle " + organization.repository());
                        }

                        @Override
                        public boolean hasToken(final OrganizationForge organization) {
                            return token;
                        }

                        @Override
                        public boolean hasVault() {
                            return true;
                        }

                        @Override
                        public OrganizationAccess.TokenStep tokenStep(
                                final OrganizationForge organization) {
                            return new OrganizationAccess.TokenStep(true, "store-a-token");
                        }
                    });

    @Test
    void anEmptyMachineIsFilledAndThenSettled() throws IOException {
        final OrganizationWrites.Written written =
                creating.create(new OrgCreating.Request(ADDRESS, "first", false, null));

        assertThat(written.id()).isEqualTo("first");
        assertThat(calls)
                .containsExactly(
                        "choose",
                        "card",
                        "open " + ADDRESS,
                        "create first CARD",
                        "settle " + ADDRESS);
    }

    @Test
    void anotherOrganizationIsRefusedUnlessReplacingAndNothingIsWritten() {
        held = "https://forge.example.org/acme/other.git";

        assertThatThrownBy(
                        () -> creating.create(new OrgCreating.Request(ADDRESS, "x", false, null)))
                .isInstanceOfSatisfying(
                        Refused.class, ex -> assertThat(ex.reason()).isEqualTo(Refused.EXISTS));

        assertThat(calls).isEmpty();
    }

    @Test
    void replacingTakesTheOthersPlaceThroughCardOpenCreateAndSettleInThatOrder()
            throws IOException {
        held = "https://forge.example.org/acme/other.git";

        creating.create(new OrgCreating.Request(ADDRESS, "x", true, null));

        assertThat(calls)
                .containsExactly(
                        "choose", "card", "open " + ADDRESS, "create x CARD", "settle " + ADDRESS);
    }

    @Test
    void theSameAddressNeedsNoReplace() throws IOException {
        held = ADDRESS;

        creating.create(new OrgCreating.Request(ADDRESS, "x", false, null));

        assertThat(calls).filteredOn(call -> call.startsWith("settle")).hasSize(1);
    }

    @Test
    void anUnreachableStoreSaysToAskAgainWithTheIdAndIsNotSettled() {
        failing = new OrganizationUnreachable("down");

        assertThatThrownBy(
                        () ->
                                creating.create(
                                        new OrgCreating.Request(ADDRESS, "first", false, null)))
                .isInstanceOfSatisfying(
                        Refused.class,
                        ex -> {
                            assertThat(ex.reason()).isEqualTo(Refused.CANNOT_SAY);
                            assertThat(ex.getMessage()).contains("ask again with --id first");
                        });

        assertThat(calls).noneMatch(call -> call.startsWith("settle"));
    }

    @Test
    void aRefusalThatCannotSayKeepsTheRevisionWithOrWithoutAToken() {
        refusing = new Refused(Refused.CANNOT_SAY, "forge said", "rev1");

        assertThatThrownBy(
                        () -> creating.create(new OrgCreating.Request(ADDRESS, "x", false, null)))
                .isInstanceOfSatisfying(
                        Refused.class, ex -> assertThat(ex.revision()).isEqualTo("rev1"));

        token = true;

        assertThatThrownBy(
                        () -> creating.create(new OrgCreating.Request(ADDRESS, "x", false, null)))
                .isInstanceOfSatisfying(
                        Refused.class, ex -> assertThat(ex.revision()).isEqualTo("rev1"));
    }

    @Test
    void aForgeRefusalIsNotSettledAndWithoutATokenSaysWhatIsNeeded() {
        refusing = new Refused(Refused.CANNOT_SAY, "forge said", null);

        assertThatThrownBy(
                        () -> creating.create(new OrgCreating.Request(ADDRESS, "x", false, null)))
                .isInstanceOfSatisfying(
                        Refused.class, ex -> assertThat(ex.getMessage()).contains("takes a token"));

        assertThat(calls).noneMatch(call -> call.startsWith("settle"));
    }

    @Test
    void aForgeRefusalWithATokenKeepsTheForgesOwnWords() {
        refusing = new Refused(Refused.CANNOT_SAY, "forge said", null);
        token = true;

        assertThatThrownBy(
                        () -> creating.create(new OrgCreating.Request(ADDRESS, "x", false, null)))
                .isInstanceOfSatisfying(
                        Refused.class, ex -> assertThat(ex.getMessage()).isEqualTo("forge said"));
    }

    @Test
    void anIdThatIsNoIdIsRefusedAsUsageBeforeAnythingIsWritten() {
        assertThatThrownBy(
                        () ->
                                creating.create(
                                        new OrgCreating.Request(ADDRESS, "no good!", false, null)))
                .isInstanceOfSatisfying(
                        Refused.class, ex -> assertThat(ex.reason()).isEqualTo(Refused.USAGE));

        assertThat(calls).doesNotContain("settle " + ADDRESS);
    }

    // Harm: the repository is filled, and only then is the adapter found to be undecided, so the
    // machine is left without the organization it just made.
    @Test
    void severalAdaptersAreRefusedBeforeAnythingIsOpenedOrWritten() {
        several = new Refused("several fit", java.util.List.of("forge-a", "forge-b"));

        assertThatThrownBy(
                        () -> creating.create(new OrgCreating.Request(ADDRESS, "x", false, null)))
                .isSameAs(several);

        assertThat(calls).containsExactly("choose");
    }

    // Harm: the founding goes through one adapter and the settings name another.
    @Test
    void theAdapterChosenIsTheOneOpenedWithAndTheOneSettled() throws IOException {
        creating.create(new OrgCreating.Request(ADDRESS, "x", false, "forge-b"));

        assertThat(opened).isEqualTo(new OrganizationForge(ADDRESS, "forge-b"));
        assertThat(settled).isEqualTo(opened);
    }
}
