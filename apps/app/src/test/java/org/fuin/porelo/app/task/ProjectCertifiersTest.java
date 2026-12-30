package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import org.fuin.porelo.app.PlacedFixture;
import org.fuin.porelo.app.RegistryCheckout;
import org.fuin.porelo.app.TestOrganization;
import org.fuin.porelo.app.account.IdentityStore;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.identity.IdentityOrganization;
import org.fuin.porelo.app.task.ProjectCertifiers.Answer;
import org.fuin.porelo.vault.PersonCard;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Whose keys certify a project's tasks, on a real store. Harm guarded: a person's own key certifies
 * a task of an organization's project, which then escapes the organization's judgment.
 */
class ProjectCertifiersTest {

    private static final String ADDRESS = "https://forge.example.org/acme/demo.git";

    @TempDir Path dir;

    private RegistryCheckout machine;

    private PoreloContext context;

    @BeforeEach
    void aCard() throws Exception {
        machine = new RegistryCheckout(dir);
        context = machine.context();
        card(30);
    }

    @AfterEach
    void close() throws Exception {
        machine.close();
    }

    private void card(final int daysLeft) throws IOException {
        final LocalDate today = LocalDate.now(ZoneOffset.UTC);
        new IdentityStore(context)
                .keep(
                        PersonCard.write(
                                "alice",
                                "Alice",
                                "",
                                machine.keys.get("alice"),
                                today.minusDays(60),
                                today.plusDays(daysLeft),
                                null));
    }

    private Answer without() {
        return new ProjectCertifiers(
                        context,
                        (machine, organization) -> {
                            throw new AssertionError("no organization is named");
                        },
                        () -> false)
                .certifying("demo");
    }

    private Answer with(final IdentityOrganization.Opener opener) {
        return new ProjectCertifiers(context, opener, () -> false).certifying("demo");
    }

    private static void nobody(final Answer answer, final boolean unsaid, final String why) {
        assertThat(answer)
                .isInstanceOfSatisfying(
                        Answer.Nobody.class,
                        said -> {
                            assertThat(said.unsaid()).isEqualTo(unsaid);
                            assertThat(said.why()).contains(why);
                            assertThat(said.keys()).isEmpty();
                        });
    }

    @Test
    void withoutAnOrganizationThePersonsCardCertifies() {
        assertThat(without()).isEqualTo(new Answer.Own(machine.key("alice")));
    }

    @Test
    void aCardThatIsMissingEndedUnsignedOrUnreadableCertifiesNothing() throws Exception {
        card(1);
        assertThat(without()).as("its last day").isInstanceOf(Answer.Own.class);
        card(0);
        nobody(without(), false, "porelo identity renew");

        card(30);
        final Path file = new IdentityStore(context).cardFile();
        final String text = Files.readString(file);
        Files.writeString(file, text.replace("Alice", "Mallory"));
        nobody(without(), false, "not signed as it must be");
        Files.writeString(file, "nothing of a card");
        nobody(without(), false, "does not read");
        Files.delete(file);
        nobody(without(), false, "porelo identity create");
    }

    @Test
    void aProjectPlacedWhileTheCardIsReadIsTheOrganizations() throws Exception {
        final Path revoked = context.paths().projects().revocations();
        Files.createDirectories(revoked.getParent());
        machine.runner.runOrFail(
                org.fuin.porelo.core.process.Command.of(
                        "ssh-keygen",
                        "-q",
                        "-k",
                        "-f",
                        revoked.toString(),
                        machine.keyFiles.get("hank") + ".pub"));
        final PoreloContext placing =
                new PoreloContext(
                        new org.fuin.porelo.core.process.CommandRunner() {
                            @Override
                            public org.fuin.porelo.core.process.CommandResult run(
                                    final org.fuin.porelo.core.process.Command command) {
                                try {
                                    PlacedFixture.record(
                                            context,
                                            "demo",
                                            PlacedFixture.key("bob", machine.key("bob")));
                                } catch (final IOException ex) {
                                    throw new java.io.UncheckedIOException(ex);
                                }
                                return machine.runner.run(command);
                            }
                        },
                        context.paths(),
                        args -> 0,
                        machine.environment());

        assertThat(
                        new ProjectCertifiers(placing, IdentityOrganization::real, () -> false)
                                .certifying("demo"))
                .isEqualTo(new Answer.Listed(List.of(machine.key("bob"))));
    }

    @Test
    void anOrganizationReadOnlyInPartLeavesNobody() throws Exception {
        final TestOrganization organization = new TestOrganization(machine);
        // The forge does not say who owns the organization, so the reading stops before that.
        machine.forge.owners.clear();
        nobody(with(organization.opener()), true, "your organization");
    }

    @Test
    void aRevokedKeyOfTheCardCertifiesNothing() throws Exception {
        final Path revoked = context.paths().projects().revocations();
        Files.createDirectories(revoked.getParent());
        machine.runner.runOrFail(
                org.fuin.porelo.core.process.Command.of(
                        "ssh-keygen",
                        "-q",
                        "-k",
                        "-f",
                        revoked.toString(),
                        machine.keyFiles.get("alice") + ".pub"));
        nobody(without(), false, "revoked");

        Files.writeString(revoked, "nothing of a list");
        nobody(without(), false, "cannot be said");
    }

    @Test
    void defaultNamesNoCertifierAsBefore() {
        assertThat(
                        new ProjectCertifiers(context, IdentityOrganization::real, () -> false)
                                .certifying("default"))
                .isEqualTo(new Answer.Listed(List.of()));
    }

    @Test
    void onAHostNobodyCertifiesAProjectOfNoOrganization() {
        nobody(
                new ProjectCertifiers(context, IdentityOrganization::real, () -> true)
                        .certifying("demo"),
                false,
                "this host");
    }

    @Test
    void aPlacedProjectIsJudgedByItsOwnKeysAlone() throws Exception {
        PlacedFixture.record(context, "demo", PlacedFixture.key("bob", machine.key("bob")));
        assertThat(without()).isEqualTo(new Answer.Listed(List.of(machine.key("bob"))));

        PlacedFixture.record(context, "demo");
        assertThat(without())
                .as("one that names no key is still the organization's")
                .isEqualTo(new Answer.Listed(List.of()));

        final Path listing = context.paths().projects().organizationProjects().resolve("demo.json");
        Files.writeString(listing, "nothing of a listing");
        nobody(without(), true, "cannot be said");

        Files.delete(listing);
        Files.createSymbolicLink(listing, dir.resolve("away"));
        nobody(without(), true, "cannot be said");
    }

    @Test
    void anOrganizationThatNamesTheProjectOrCannotSayLeavesNobody() throws Exception {
        final TestOrganization organization = new TestOrganization(machine);
        assertThat(with(organization.opener()))
                .as("read whole and fresh, and not named")
                .isInstanceOf(Answer.Own.class);

        organization.filed("michael");
        organization
                .writes()
                .addProject(
                        organization.change("michael", "michael", "add-demo"), "demo", "michael");
        organization
                .writes()
                .changeProjectRepository(
                        organization.change("michael", "michael", "address-demo"), "demo", ADDRESS);
        nobody(with(organization.opener()), true, "your organization's");
    }

    @Test
    void anOrganizationOutOfReachLeavesNobodyWhateverItLastSaid() throws Exception {
        final TestOrganization organization = new TestOrganization(machine);
        nobodyOnceOutOfReach(organization, true);
    }

    @Test
    void anOrganizationNeverReadLeavesNobody() throws Exception {
        final TestOrganization organization = new TestOrganization(machine);
        nobodyOnceOutOfReach(organization, false);
    }

    private void nobodyOnceOutOfReach(final TestOrganization organization, final boolean read)
            throws Exception {
        if (read) {
            assertThat(with(organization.opener())).isInstanceOf(Answer.Own.class);
        }
        organization.outOfReach();
        nobody(with(organization.opener()), true, "your organization");
    }

    @Test
    void aProjectPlacedWhileTheOrganizationIsReadIsTheOrganizations() throws Exception {
        final TestOrganization organization = new TestOrganization(machine);

        final Answer answer =
                with(
                        (account, asked) -> {
                            try {
                                PlacedFixture.record(
                                        context,
                                        "demo",
                                        PlacedFixture.key("bob", machine.key("bob")));
                            } catch (final IOException ex) {
                                throw new java.io.UncheckedIOException(ex);
                            }
                            return organization.opener().open(account, asked);
                        });

        assertThat(answer).isEqualTo(new Answer.Listed(List.of(machine.key("bob"))));
    }
}
