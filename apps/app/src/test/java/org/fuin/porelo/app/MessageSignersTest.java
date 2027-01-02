package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.mailbox.Mailbox;
import org.fuin.porelo.app.messaging.HostKinds;
import org.fuin.porelo.app.messaging.HostPerson;
import org.fuin.porelo.app.messaging.MessageDelivery;
import org.fuin.porelo.app.messaging.MessageIntake;
import org.fuin.porelo.app.messaging.MessageSigners;
import org.fuin.porelo.app.messaging.MessageWatch;
import org.fuin.porelo.app.messaging.TaskCertificateRecords;
import org.fuin.porelo.app.model.TaskSecrets;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.vault.KernelKeyring;
import org.fuin.porelo.vault.PersonCard;
import org.fuin.porelo.vault.SigningKey;
import org.fuin.porelo.vault.SshSignature;
import org.fuin.porelo.vault.VaultEntry;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests for {@link MessageSigners}: a message is believed from a task key whose certificate one of
 * the receiving project's certifiers issued, valid when it arrives here, and from nothing else.
 */
class MessageSignersTest {

    @TempDir Path dir;

    @Test
    void anUnavailableHostRecordIsATracedRefusal() throws Exception {
        final CertifiedTaskKeys keys = new CertifiedTaskKeys(dir);
        final SigningKey task = keys.task("p", "build");
        final PoreloContext context = context();
        final HostPerson host =
                new HostPerson(
                        context,
                        dir.resolve("absent-program"),
                        HostKinds.record(dir.resolve("configured-host"), "host").getParent(),
                        HostKinds.AS_ROOTS);
        final TaskCertificateRecords records = new TaskCertificateRecords(context);
        final MessageSigners signers =
                new MessageSigners(
                        () -> task,
                        fingerprint -> records.certificate(fingerprint, host),
                        "p",
                        java.util.List::of);
        final var traced = signers.trace(task.keyBlob(), Instant.now());
        assertThat(traced.refusal()).contains("/usr/sbin/porelo-host", "install");
        assertThat(signers.certified(task.keyBlob()))
                .as("the record walk refuses the same unavailable host")
                .isFalse();
    }

    @Test
    void aHostWhoseKindCannotBeReadIsATracedRefusalNamingWhy() throws Exception {
        final CertifiedTaskKeys keys = new CertifiedTaskKeys(dir);
        final SigningKey task = keys.task("p", "build");
        final PoreloContext context = context();
        final HostPerson host =
                new HostPerson(
                        context,
                        dir.resolve("absent-program"),
                        HostKinds.record(dir.resolve("configured-host"), "server").getParent(),
                        HostKinds.AS_ROOTS);
        final TaskCertificateRecords records = new TaskCertificateRecords(context);
        final MessageSigners signers =
                new MessageSigners(
                        () -> task,
                        fingerprint -> records.certificate(fingerprint, host),
                        "p",
                        java.util.List::of);
        assertThat(signers.trace(task.keyBlob(), Instant.now()).refusal())
                .contains(
                        "whether this machine is a host cannot be said",
                        "host.yml: installation server is neither local nor host");
        assertThat(signers.certified(task.keyBlob())).isFalse();
    }

    private Mailbox mailbox() throws IOException {
        final Mailbox mailbox = new Mailbox(dir.resolve("mail").resolve("porelo-p-review"));
        mailbox.create();
        return mailbox;
    }

    private static void arrive(final Mailbox mailbox, final SigningKey key, final String id)
            throws IOException {
        arrive(mailbox, key, id, "{\"messageId\":\"" + id + "\"}");
    }

    private static void arrive(
            final Mailbox mailbox, final SigningKey key, final String id, final String json)
            throws IOException {
        Files.writeString(mailbox.inbound().resolve(id + ".json"), json);
        Files.writeString(
                mailbox.inbound().resolve(id + ".json.sig"),
                SshSignature.sign(
                        key, json.getBytes(StandardCharsets.UTF_8), MessageIntake.NAMESPACE));
    }

    @Test
    void aMessageByATaskKeyAProjectCertifierCertifiedIsDeliveredAsThatTask() throws IOException {
        final CertifiedTaskKeys keys = new CertifiedTaskKeys(dir);
        final SigningKey build = keys.task("p", "build");
        final Mailbox mailbox = mailbox();
        arrive(mailbox, build, "m-1");

        final MessageDelivery.Outcome outcome =
                new MessageDelivery().deliver(mailbox, keys.signers("p", keys.task("p", "review")));

        assertThat(outcome.held()).isEmpty();
        assertThat(outcome.delivered())
                .singleElement()
                .satisfies(delivered -> assertThat(delivered.peer()).isEqualTo("build"));
    }

    @Test
    void aMessageByATaskKeyAnotherKeyCertifiedIsHeldNamingTheKey() throws IOException {
        // Its certificate is kept here, as any task's on this machine is; who issued it is what
        // decides.
        final CertifiedTaskKeys keys = new CertifiedTaskKeys(dir);
        final CertifiedTaskKeys stranger = new CertifiedTaskKeys(dir);
        final SigningKey intruder = stranger.task("p", "build");
        final Mailbox mailbox = mailbox();
        arrive(mailbox, intruder, "m-1");

        final MessageDelivery.Outcome outcome =
                new MessageDelivery()
                        .deliver(mailbox, keys.signers("p", keys.task("p", "review"), stranger));

        assertThat(outcome.delivered()).isEmpty();
        assertThat(outcome.held())
                .singleElement()
                .satisfies(
                        held ->
                                assertThat(held.reason())
                                        .contains(
                                                PersonCard.fingerprint(
                                                        PersonCard.keyLine(intruder)))
                                        .contains("no certifier of p"));
        assertThat(mailbox.hold().resolve("m-1.json")).exists();
    }

    @Test
    void aMessageByAKeyWhoseCertificateIsKeptNowhereIsHeldNamingTheKey() throws IOException {
        final CertifiedTaskKeys keys = new CertifiedTaskKeys(dir);
        final SigningKey uncertified = SigningKey.generate("uncertified");
        final Mailbox mailbox = mailbox();
        arrive(mailbox, uncertified, "m-1");

        final MessageDelivery.Outcome outcome =
                new MessageDelivery().deliver(mailbox, keys.signers("p", keys.task("p", "review")));

        assertThat(outcome.delivered()).isEmpty();
        assertThat(outcome.held())
                .singleElement()
                .satisfies(
                        held ->
                                assertThat(held.reason())
                                        .contains(
                                                PersonCard.fingerprint(
                                                        PersonCard.keyLine(uncertified)))
                                        .contains("no certificate is kept"));
    }

    @Test
    void aMessageArrivingAfterItsCertificateEndedIsHeldWhateverItSays() throws IOException {
        // The certificate held when the message was written; what counts is when it arrives here,
        // by this machine's clock.
        final CertifiedTaskKeys keys = new CertifiedTaskKeys(dir);
        final SigningKey build = keys.task("p", "build", "-1d:+1d");
        final Mailbox mailbox = mailbox();
        arrive(mailbox, build, "m-1");
        final Instant later = keys.certificate(build).validBefore().plus(Duration.ofMinutes(1));

        final MessageDelivery.Outcome outcome =
                new MessageDelivery(Clock.fixed(later, ZoneOffset.UTC))
                        .deliver(mailbox, keys.signers("p", keys.task("p", "review")));

        assertThat(outcome.delivered()).isEmpty();
        assertThat(outcome.held())
                .singleElement()
                .satisfies(
                        held ->
                                assertThat(held.reason())
                                        .contains(PersonCard.fingerprint(PersonCard.keyLine(build)))
                                        .contains(keys.certificate(build).validBefore().toString())
                                        .contains("it arrived at " + later));
    }

    @Test
    void aTaskOfAnotherProjectIsItsWholePrincipalNeverAPeerNamedLikeIt() throws IOException {
        // Named 'reviewer', a task of another project would otherwise pass as the peer this project
        // lists by that name, and with that peer's trust.
        final CertifiedTaskKeys keys = new CertifiedTaskKeys(dir);
        final SigningKey other = keys.task("other", "reviewer");
        final Mailbox mailbox = mailbox();
        arrive(mailbox, other, "m-1");

        final MessageDelivery.Outcome outcome =
                new MessageDelivery().deliver(mailbox, keys.signers("p", keys.task("p", "review")));

        assertThat(outcome.delivered())
                .singleElement()
                .satisfies(
                        delivered -> assertThat(delivered.peer()).isEqualTo("task:other:reviewer"));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(
            strings = {
                "task:p:*",
                "task::build",
                "task:p:people",
                "task:p:person",
                "task:p:task:other:build"
            })
    void aCertificateForNoOneTaskIsHeldWhoeverIssuedIt(final String principal) throws IOException {
        // A pattern, a missing project, a reserved peer or a nested principal would pass one key
        // off as another sender: as the room's people, say, or as a task of another project.
        final CertifiedTaskKeys keys = new CertifiedTaskKeys(dir);
        final SigningKey odd = keys.certifiedFor(principal);
        final Mailbox mailbox = mailbox();
        arrive(mailbox, odd, "m-1");

        final MessageDelivery.Outcome outcome =
                new MessageDelivery().deliver(mailbox, keys.signers("p", keys.task("p", "review")));

        assertThat(outcome.delivered()).as("delivered as " + principal).isEmpty();
        assertThat(outcome.held())
                .singleElement()
                .satisfies(held -> assertThat(held.reason()).contains("certified for no one task"));
    }

    @Test
    void aMessageNamingAnotherSenderThanItsKeyIsHeld() throws IOException {
        // The agent reads the sender from the message's metadata, which the sending task wrote.
        final CertifiedTaskKeys keys = new CertifiedTaskKeys(dir);
        final SigningKey build = keys.task("p", "build");
        final Mailbox mailbox = mailbox();
        arrive(
                mailbox,
                build,
                "m-1",
                "{\"messageId\":\"m-1\",\"role\":\"ROLE_AGENT\","
                        + "\"metadata\":{\"from\":\"alice\",\"to\":\"review\"}}");
        arrive(
                mailbox,
                build,
                "m-2",
                "{\"messageId\":\"m-2\",\"role\":\"ROLE_AGENT\","
                        + "\"metadata\":{\"from\":\"build\",\"to\":\"review\"}}");

        final MessageDelivery.Outcome outcome =
                new MessageDelivery().deliver(mailbox, keys.signers("p", keys.task("p", "review")));

        assertThat(outcome.held())
                .as("one that says another task or a person wrote it")
                .singleElement()
                .satisfies(
                        held -> {
                            assertThat(held.message()).isEqualTo("m-1.json");
                            assertThat(held.reason()).contains("alice").contains("build");
                        });
        assertThat(mailbox.inboxNew().resolve("m-1.json")).doesNotExist();
        assertThat(outcome.delivered())
                .as("one that names its own sender")
                .singleElement()
                .satisfies(delivered -> assertThat(delivered.message()).isEqualTo("m-2.json"));
    }

    @Test
    void aMessageWhoseSenderIsJsonNullNamesNobodyAndIsDelivered() throws IOException {
        // A serializer writes a field that was never set as null; held, a task's every message
        // would be.
        final CertifiedTaskKeys keys = new CertifiedTaskKeys(dir);
        final SigningKey build = keys.task("p", "build");
        final Mailbox mailbox = mailbox();
        arrive(
                mailbox,
                build,
                "m-1",
                "{\"messageId\":\"m-1\",\"role\":\"ROLE_AGENT\","
                        + "\"metadata\":{\"from\":null,\"to\":\"review\"}}");

        final MessageDelivery.Outcome outcome =
                new MessageDelivery().deliver(mailbox, keys.signers("p", keys.task("p", "review")));

        assertThat(outcome.held()).as("nothing held").isEmpty();
        assertThat(outcome.delivered())
                .singleElement()
                .satisfies(delivered -> assertThat(delivered.peer()).isEqualTo("build"));
    }

    @Test
    void aSenderNamedByItsWholePrincipalPassesInItsOwnProjectAndInAnother() throws IOException {
        // A task cannot know which project a message ends in: its whole principal must pass in
        // both, and its plain name passes only where it is that peer's name.
        final CertifiedTaskKeys keys = new CertifiedTaskKeys(dir);
        final SigningKey build = keys.task("p", "build");
        final Mailbox own = mailbox();
        final Mailbox other = new Mailbox(dir.resolve("mail").resolve("porelo-q-review"));
        other.create();
        for (final Mailbox mailbox : java.util.List.of(own, other)) {
            arrive(mailbox, build, "m-1", sent("m-1", "task:p:build"));
            arrive(mailbox, build, "m-2", sent("m-2", "build"));
        }

        final MessageDelivery.Outcome sibling =
                new MessageDelivery().deliver(own, keys.signers("p", keys.task("p", "review")));
        final MessageDelivery.Outcome stranger =
                new MessageDelivery().deliver(other, keys.signers("q", keys.task("q", "review")));

        assertThat(sibling.held()).as("held by a task of its own project").isEmpty();
        assertThat(sibling.delivered()).as("delivered in its own project").hasSize(2);
        assertThat(stranger.delivered())
                .as("in another project, by its whole principal")
                .singleElement()
                .satisfies(
                        delivered -> {
                            assertThat(delivered.message()).isEqualTo("m-1.json");
                            assertThat(delivered.peer()).isEqualTo("task:p:build");
                        });
        assertThat(stranger.held())
                .as("its plain name would pass it off as that project's own task")
                .singleElement()
                .satisfies(held -> assertThat(held.message()).isEqualTo("m-2.json"));
    }

    @Test
    void aSenderNamedByAnotherTasksPrincipalIsHeld() throws IOException {
        final CertifiedTaskKeys keys = new CertifiedTaskKeys(dir);
        final SigningKey build = keys.task("p", "build");
        final Mailbox mailbox = mailbox();
        arrive(mailbox, build, "m-1", sent("m-1", "task:p:test"));
        arrive(mailbox, build, "m-2", sent("m-2", "task:q:build"));

        final MessageDelivery.Outcome outcome =
                new MessageDelivery().deliver(mailbox, keys.signers("p", keys.task("p", "review")));

        assertThat(outcome.delivered()).as("delivered").isEmpty();
        assertThat(outcome.held()).as("both held").hasSize(2);
    }

    private static String sent(final String id, final String from) {
        return "{\"messageId\":\""
                + id
                + "\",\"role\":\"ROLE_AGENT\",\"metadata\":{\"from\":\""
                + from
                + "\",\"to\":\"review\"}}";
    }

    @Test
    void aTaskOfANamedProjectWhoseFileCannotBeReadBelievesNobodyNotWhoStartedIt() throws Exception {
        // Its project's certifiers are unknown; who certified its own key may since have been
        // locked out of the project.
        Assumptions.assumeTrue(KernelKeyring.available(), "no kernel keyring here");
        final PoreloContext context = context();
        final CertifiedTaskKeys person = new CertifiedTaskKeys(dir);
        final SigningKey own = person.task("acme", "review");
        final SigningKey sibling = person.task("acme", "build");
        new TaskCertificateRecords(context).keep("build", "tester", person.certificate(sibling));
        final char[] passphrase = "correct horse battery staple".toCharArray();
        final KernelKeyring keyring = new KernelKeyring(context.paths().vault().vaultKeyringKey());
        try {
            Files.createDirectories(context.vault().path().getParent());
            context.vault().write(Map.<String, VaultEntry>of(), passphrase);
            keyring.store(passphrase);
            new TaskSecrets(context)
                    .keepSigning(
                            "porelo-acme-review",
                            new TaskSecrets.Signing(
                                    own.seedBase64(), person.certificate(own).line()));

            final MessageSigners.Traced traced =
                    new MessageWatch(context, Duration.ZERO)
                            .keysOf("porelo-acme-review")
                            .trace(sibling.keyBlob(), Instant.now());

            assertThat(traced.believed()).as("believed as " + traced.peer()).isFalse();
            assertThat(traced.waits()).as("held, not waiting").isFalse();
        } finally {
            keyring.forget();
        }
    }

    @Test
    void aTaskWithoutAProjectLeavesWhatArrivesWhereItIsWhileTheVaultIsLocked() throws Exception {
        // Its certifier is read from the vault; held now, the message would never be delivered.
        final PoreloContext context = context();
        final CertifiedTaskKeys person = new CertifiedTaskKeys(dir);
        final SigningKey sibling = person.task(MessageSigners.NO_PROJECT, "build");
        new TaskCertificateRecords(context).keep("build", "tester", person.certificate(sibling));
        Files.createDirectories(context.vault().path().getParent());
        context.vault()
                .write(Map.<String, VaultEntry>of(), "correct horse battery staple".toCharArray());
        assertThat(context.opener()).as("the vault is locked").isEmpty();
        final Mailbox mailbox = mailbox();
        arrive(mailbox, sibling, "m-1");

        final MessageDelivery.Outcome outcome =
                new MessageDelivery()
                        .deliver(
                                mailbox, MessageSigners.of(context, "porelo-default-review", null));

        assertThat(outcome.held()).as("nothing held").isEmpty();
        assertThat(outcome.delivered()).isEmpty();
        assertThat(mailbox.inbound().resolve("m-1.json")).as("it waits where it arrived").exists();
        assertThat(mailbox.inbound().resolve("m-1.json.sig")).exists();
    }

    @Test
    void aTaskWithoutAProjectSignsWithItsKeyAndBelievesWhoCertifiedIt() throws Exception {
        Assumptions.assumeTrue(KernelKeyring.available(), "no kernel keyring here");
        final PoreloContext context = context();
        final CertifiedTaskKeys person = new CertifiedTaskKeys(dir);
        final CertifiedTaskKeys other = new CertifiedTaskKeys(dir);
        final SigningKey own = person.task(MessageSigners.NO_PROJECT, "review");
        final SigningKey sibling = person.task(MessageSigners.NO_PROJECT, "build");
        final SigningKey foreign = other.task(MessageSigners.NO_PROJECT, "build");
        final TaskCertificateRecords records = new TaskCertificateRecords(context);
        records.keep("build", "tester", person.certificate(sibling));
        records.keep("build", "other", other.certificate(foreign));
        final char[] passphrase = "correct horse battery staple".toCharArray();
        final KernelKeyring keyring = new KernelKeyring(context.paths().vault().vaultKeyringKey());
        try {
            Files.createDirectories(context.vault().path().getParent());
            context.vault().write(Map.<String, VaultEntry>of(), passphrase);
            keyring.store(passphrase);
            LegacyTaskFixture.record(context, "porelo-default-review", "default", "a".repeat(64));
            new TaskSecrets(context)
                    .keepSigning(
                            "porelo-default-review",
                            new TaskSecrets.Signing(
                                    own.seedBase64(), person.certificate(own).line()));

            final MessageSigners signers =
                    MessageSigners.of(context, "porelo-default-review", null);

            assertThat(signers.own().keyBlob())
                    .as("signs with its own key, read from the vault")
                    .isEqualTo(own.keyBlob());
            assertThat(signers.trace(sibling.keyBlob(), Instant.now()).peer())
                    .as("a task its own person certified")
                    .isEqualTo("build");
            assertThat(signers.trace(foreign.keyBlob(), Instant.now()).refusal())
                    .as("a task another person certified")
                    .contains("no certifier of default");
        } finally {
            keyring.forget();
        }
    }

    /** A task of a person's own project on a machine whose vault is open. */
    private void inJavalibs(final OwnProject test) throws Exception {
        Assumptions.assumeTrue(KernelKeyring.available(), "no kernel keyring here");
        final PoreloContext context = context();
        final CertifiedTaskKeys person = new CertifiedTaskKeys(dir);
        final SigningKey own = person.task("javalibs", "review");
        final char[] passphrase = "correct horse battery staple".toCharArray();
        final KernelKeyring keyring = new KernelKeyring(context.paths().vault().vaultKeyringKey());
        try {
            Files.createDirectories(context.vault().path().getParent());
            context.vault().write(Map.<String, VaultEntry>of(), passphrase);
            keyring.store(passphrase);
            keepSigning(context, person, own);
            test.run(context, person);
        } finally {
            keyring.forget();
        }
    }

    private interface OwnProject {
        void run(PoreloContext context, CertifiedTaskKeys person) throws Exception;
    }

    private static final String REVIEW = "porelo-javalibs-review";

    private static void keepSigning(
            final PoreloContext context, final CertifiedTaskKeys by, final SigningKey own)
            throws Exception {
        LegacyTaskFixture.record(context, REVIEW, "javalibs", "a".repeat(64));
        new TaskSecrets(context)
                .keepSigning(
                        REVIEW,
                        new TaskSecrets.Signing(own.seedBase64(), by.certificate(own).line()));
    }

    /** What the review task makes of a message signed with a key kept on this machine. */
    private MessageSigners.Traced traced(
            final PoreloContext context, final CertifiedTaskKeys by, final SigningKey sender)
            throws Exception {
        new TaskCertificateRecords(context).keep("sender", "tester", by.certificate(sender));
        return review(context).trace(sender.keyBlob(), Instant.now());
    }

    private MessageSigners review(final PoreloContext context) throws Exception {
        final Path file = dir.resolve("javalibs.yml");
        Files.writeString(
                file,
                "project:\n  name: \"javalibs\"\n  security_class: \"offline\"\n"
                        + "image:\n  from: \"ubuntu:24.04\"\n");
        return MessageSigners.of(
                context,
                REVIEW,
                org.fuin.porelo.core.project.file.ProjectReader.plain().read(file));
    }

    // Harm: the tasks of a person's own project cannot talk, every message waits for the person.
    @Test
    void aTaskOfAPersonsOwnProjectBelievesItsSiblingTheSamePersonCertified() throws Exception {
        inJavalibs(
                (context, person) ->
                        assertThat(traced(context, person, person.task("javalibs", "build")))
                                .satisfies(
                                        traced -> {
                                            assertThat(traced.refusal()).isEmpty();
                                            assertThat(traced.waits()).isFalse();
                                            assertThat(traced.peer()).isEqualTo("build");
                                        }));
    }

    // Harm: what one project's task reads steers the task of another.
    @Test
    void aTaskOfAnotherProjectOfThatPersonIsNotBelievedInTheirOwnProject() throws Exception {
        inJavalibs(
                (context, person) -> {
                    for (final String project : List.of("other", MessageSigners.NO_PROJECT)) {
                        assertThat(traced(context, person, person.task(project, "build")).refusal())
                                .as("a task of " + project)
                                .contains("no certifier of javalibs");
                    }
                });
    }

    @Test
    void aTaskSomebodyElseCertifiedIsNotBelievedInAPersonsOwnProject() throws Exception {
        final CertifiedTaskKeys other = new CertifiedTaskKeys(dir);
        inJavalibs(
                (context, person) ->
                        assertThat(
                                        traced(context, other, other.task("javalibs", "build"))
                                                .refusal())
                                .contains("no certifier of javalibs"));
    }

    @Test
    void aCertificateThatEndedIsNotBelievedInAPersonsOwnProject() throws Exception {
        inJavalibs(
                (context, person) ->
                        assertThat(
                                        traced(
                                                        context,
                                                        person,
                                                        person.task("javalibs", "build", "-2d:-1d"))
                                                .refusal())
                                .contains("whose certificate is valid from"));
    }

    // Harm: a key certified for one task lets another one in.
    @Test
    void aReceiverWhoseOwnCertificateIsAnotherTasksBelievesNobody() throws Exception {
        inJavalibs(
                (context, person) -> {
                    keepSigning(context, person, person.task("javalibs", "elsewhere"));
                    assertThat(traced(context, person, person.task("javalibs", "build")).refusal())
                            .contains("no certifier of javalibs");
                });
    }

    // Harm: whoever certified a task of an organization's project speaks for it once locked out.
    @Test
    void aProjectAnOrganizationPlacesIsJudgedByItsCertifiersAlone() throws Exception {
        final CertifiedTaskKeys member = new CertifiedTaskKeys(dir);
        inJavalibs(
                (context, person) -> {
                    final var projects =
                            org.fuin.porelo.app.account.OrganizationProjects.of(context);
                    projects.write(placed(member.certifier()));
                    assertThat(traced(context, person, person.task("javalibs", "build")).refusal())
                            .as("who certified the receiver is no certifier of the project")
                            .contains("no certifier of javalibs");
                    assertThat(traced(context, member, member.task("javalibs", "test")).peer())
                            .as("a certifier's task")
                            .isEqualTo("test");

                    projects.write(placed(null));
                    assertThat(traced(context, person, person.task("javalibs", "build")).refusal())
                            .as("a project whose organization names nobody")
                            .contains("no certifier of javalibs");
                });
    }

    private static org.fuin.porelo.app.account.OrganizationProjects.Placed placed(
            final @org.jspecify.annotations.Nullable String key) {
        return new org.fuin.porelo.app.account.OrganizationProjects.Placed(
                "javalibs",
                "a".repeat(40),
                "https://forge.example.org/acme/javalibs.git",
                null,
                key == null
                        ? List.of()
                        : List.of(
                                new org.fuin.porelo.app.account.OrganizationProjects.Key(
                                        "member",
                                        "developer",
                                        key,
                                        java.time.LocalDate.now(java.time.ZoneOffset.UTC)
                                                .minusDays(2),
                                        java.time.LocalDate.now(java.time.ZoneOffset.UTC)
                                                .plusDays(2),
                                        null)),
                null);
    }

    // Harm: a pass that began before the project was placed lets its former person speak for it.
    @Test
    void aProjectPlacedWhileAPassRunsIsJudgedByItsCertifiersAlone() throws Exception {
        final CertifiedTaskKeys member = new CertifiedTaskKeys(dir);
        inJavalibs(
                (context, person) -> {
                    final SigningKey sender = person.task("javalibs", "build");
                    new TaskCertificateRecords(context)
                            .keep("sender", "tester", person.certificate(sender));
                    final MessageSigners begun = review(context);

                    org.fuin.porelo.app.account.OrganizationProjects.of(context)
                            .write(placed(member.certifier()));

                    assertThat(begun.trace(sender.keyBlob(), Instant.now()).refusal())
                            .contains("no certifier of javalibs");
                });
    }

    // Harm: the pass ends at the first arrival, and nobody ever hears of any.
    @Test
    void aReceiverWhoseOwnCertificateDoesNotReadHoldsWhatArrives() throws Exception {
        inJavalibs(
                (context, person) -> {
                    new TaskSecrets(context)
                            .keepSigning(
                                    REVIEW,
                                    new TaskSecrets.Signing(
                                            person.task("javalibs", "review").seedBase64(),
                                            "no certificate"));

                    final MessageSigners.Traced traced =
                            traced(context, person, person.task("javalibs", "build"));

                    assertThat(traced.refusal()).contains("no certifier of javalibs");
                    assertThat(traced.waits()).as("held, not waiting").isFalse();
                });
    }

    // Harm: a listing that does not read opens an organization's project to whoever started a task.
    @Test
    void aProjectWhoseListingDoesNotReadOrCannotBeLookedUpBelievesNobody() throws Exception {
        inJavalibs(
                (context, person) -> {
                    final Path listing =
                            org.fuin.porelo.app.account.OrganizationProjects.of(context)
                                    .recordOf("javalibs");
                    Files.createDirectories(listing.getParent());
                    Files.writeString(listing, "{");
                    assertThat(traced(context, person, person.task("javalibs", "build")).refusal())
                            .as("a listing that does not read")
                            .contains("no certifier of javalibs");

                    Files.delete(listing);
                    Files.createSymbolicLink(listing, dir.resolve("gone.json"));
                    assertThat(traced(context, person, person.task("javalibs", "build")).refusal())
                            .as("a listing that is a link to nothing")
                            .contains("no certifier of javalibs");
                });
    }

    @Test
    void aTaskOfAPersonsOwnProjectLeavesWhatArrivesWhereItIsWhileTheVaultIsLocked()
            throws Exception {
        final PoreloContext context = context();
        Files.createDirectories(context.vault().path().getParent());
        context.vault()
                .write(Map.<String, VaultEntry>of(), "correct horse battery staple".toCharArray());
        final CertifiedTaskKeys person = new CertifiedTaskKeys(dir);
        assertThat(traced(context, person, person.task("javalibs", "build")).waits()).isTrue();
    }

    private PoreloContext context() {
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_CONFIG_HOME" -> dir.resolve("config").toString();
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        return new PoreloContext(
                        new FakeCommandRunner(),
                        new PoreloPaths(xdg, dir.resolve("bin")),
                        arguments -> 0)
                .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
    }
}
