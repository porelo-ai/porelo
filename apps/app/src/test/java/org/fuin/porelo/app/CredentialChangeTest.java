package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.io.PrintWriter;
import java.io.Writer;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloPaths;
import org.fuin.porelo.app.model.CredentialLifetime;
import org.fuin.porelo.app.model.ProviderCredentials;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.app.model.TaskSecrets;
import org.fuin.porelo.app.vault.CredentialChange;
import org.fuin.porelo.app.vault.VaultAuthorizing;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.vault.VaultEntry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tests for {@link CredentialChange}. */
class CredentialChangeTest {

    private static final char[] PASSPHRASE = "correct horse battery staple".toCharArray();

    private static final String VALUE = "secret-value-3b9f";

    @TempDir Path dir;

    private PoreloContext context;

    private void openVault(final Map<String, VaultEntry> entries) {
        context =
                new PoreloContext(
                                new FakeCommandRunner(),
                                new PoreloPaths(XdgPaths.of(name -> null, dir), dir.resolve("bin")),
                                arguments -> 0)
                        .asking(prompt -> PASSPHRASE.clone());
        context.vault().write(entries, PASSPHRASE);
        assertThat(context.openerAsking(false, new PrintWriter(Writer.nullWriter())))
                .as("the fixture opens its own vault")
                .isPresent();
    }

    @AfterEach
    void forgetThePassphrase() {
        PoreloContext.forgetAsked();
    }

    private static TaskInventory.Task task(
            final String name,
            final boolean running,
            final String agent,
            final Map<String, String> credentials) {
        return TaskInventory.Task.builder()
                .name(name)
                .project("uc")
                .securityClass("guarded")
                .state(running ? "Up 4 minutes" : "Exited")
                .running(running)
                .helpers(1)
                .agent(agent)
                .mode("AGENT")
                .prompt(null)
                .branch(null)
                .since("2026-11-08T12:00:00Z")
                .activity(TaskInventory.Activity.WORKING)
                .waitingFor(null)
                .clearance(null)
                .label(null)
                .waiting(0)
                .startAction("RUNNING")
                .startDetail("")
                .credentials(credentials)
                .build();
    }

    /** The same task, its provider named. */
    private static TaskInventory.Task withProvider(
            final TaskInventory.Task t, final String provider) {
        return TaskInventory.Task.builder()
                .name(t.name())
                .project(t.project())
                .securityClass(t.securityClass())
                .state(t.state())
                .running(t.running())
                .helpers(t.helpers())
                .agent(t.agent())
                .mode(t.mode())
                .prompt(t.prompt())
                .branch(t.branch())
                .since(t.since())
                .activity(t.activity())
                .waitingFor(t.waitingFor())
                .clearance(t.clearance())
                .label(t.label())
                .waiting(t.waiting())
                .startAction(t.startAction())
                .startDetail(t.startDetail())
                .repository(t.repository())
                .commit(t.commit())
                .derived(t.derived())
                .credentials(t.credentials())
                .grants(t.grants())
                .provider(provider)
                .agentEnded(t.agentEnded())
                .handIns(t.handIns())
                .builds(t.builds())
                .parameters(t.parameters())
                .phase(t.phase())
                .lastWrote(t.lastWrote())
                .inboxWaiting(t.inboxWaiting())
                .forgeBranch(t.forgeBranch())
                .certified(t.certified())
                .certifiedUntil(t.certifiedUntil())
                .build();
    }

    @Test
    void anEntryUnderTheProvidersNameIsBorrowedByATaskServedByIt() {
        openVault(Map.of("provider-a", VaultEntry.of(VALUE)));
        final CredentialChange change =
                new CredentialChange(
                        context,
                        () ->
                                List.of(
                                        withProvider(
                                                task(
                                                        "porelo-uc-shell-1",
                                                        true,
                                                        "example",
                                                        Map.of()),
                                                "provider-a")));

        final CredentialChange.Refused refused =
                catchThrowableOfType(
                        CredentialChange.Refused.class, () -> change.remove("provider-a"));

        assertThat(refused)
                .as("a remove of what a running task borrows is refused")
                .isNotNull()
                .extracting(CredentialChange.Refused::reason)
                .isEqualTo(CredentialChange.Reason.BORROWED);
        assertThat(context.vault().read(PASSPHRASE))
                .as("the entry stays")
                .containsKey("provider-a");
    }

    private void grant(final String refresh, final String access, final java.time.Duration ends) {
        PoreloContext.forgetAsked();
        context = GrantedProvider.open(dir, "http://127.0.0.1:9", true);
        assertThat(
                        VaultAuthorizing.of(context)
                                .keepGranted(
                                        GrantedProvider.NAME,
                                        new org.fuin.porelo.supervisor.DeviceGrant.Outcome(
                                                "granted", refresh, access, ends))
                                .kept())
                .isTrue();
    }

    @Test
    void aProvidersRemoveForgetsItsRecordsAlthoughAPlainEntryIsUnderItsName() {
        // Harm: with a plain entry under the name, only that entry went and the records stayed
        // lent.
        context = GrantedProvider.open(dir, "http://127.0.0.1:9", false);
        context.vault()
                .update(
                        context.opener().orElseThrow(),
                        entries -> {
                            entries.put(GrantedProvider.NAME, VaultEntry.of(VALUE));
                            return entries;
                        });
        try {
            new ProviderCredentials(context)
                    .store(
                            GrantedProvider.provider(context),
                            ProviderCredentials.Signed.of(
                                    ProviderCredentials.API_KEY,
                                    "key-marker",
                                    null,
                                    null,
                                    Map.of(),
                                    null),
                            context.opener().orElseThrow());
        } catch (java.io.IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        }
        assertThat(GrantedProvider.records(context)).hasSize(1);

        new CredentialChange(context, List::of).remove(GrantedProvider.NAME);

        assertThat(GrantedProvider.records(context)).as("the records are forgotten").isEmpty();
        assertThat(context.vault().read(PASSPHRASE))
                .as("the plain entry and the secrets they bound are gone")
                .isEmpty();
    }

    @Test
    void aProvidersRemoveOfWhatIsNotThereIsRefused() {
        context = GrantedProvider.open(dir, "http://127.0.0.1:9", false);

        assertThat(
                        catchThrowableOfType(
                                        CredentialChange.Refused.class,
                                        () ->
                                                new CredentialChange(context, List::of)
                                                        .remove(GrantedProvider.NAME))
                                .reason())
                .isEqualTo(CredentialChange.Reason.NO_SUCH_CREDENTIAL);
    }

    @Test
    void aProvidersRenewableGrantIsRefusedSinceItsServiceIsToldFirst() {
        grant("rt-marker", "at-marker", java.time.Duration.ofHours(1));

        final CredentialChange.Refused refused =
                catchThrowableOfType(
                        CredentialChange.Refused.class,
                        () -> new CredentialChange(context, List::of).remove(GrantedProvider.NAME));

        assertThat(refused.reason()).isEqualTo(CredentialChange.Reason.GRANTED);
        assertThat(refused.getMessage()).doesNotContain("rt-marker", "at-marker");
        assertThat(GrantedProvider.records(context)).as("the record stays").hasSize(1);
        assertThat(context.vault().read(PASSPHRASE))
                .as("the client and the secret stay")
                .hasSize(2);
    }

    @Test
    void aProvidersGrantThatNeverEndsIsRefusedSinceNothingHereCanRevokeIt() {
        grant(null, "at-marker", null);

        final CredentialChange.Refused refused =
                catchThrowableOfType(
                        CredentialChange.Refused.class,
                        () -> new CredentialChange(context, List::of).remove(GrantedProvider.NAME));

        assertThat(refused.reason()).isEqualTo(CredentialChange.Reason.GRANTED);
        assertThat(GrantedProvider.records(context)).hasSize(1);
    }

    @Test
    void aProvidersOwnSignInWithoutAGrantClientIsForgottenWithoutTheService() {
        context = GrantedProvider.open(dir, "http://127.0.0.1:9", false);
        try {
            new ProviderCredentials(context)
                    .store(
                            GrantedProvider.provider(context),
                            ProviderCredentials.Signed.of(
                                    ProviderCredentials.OAUTH,
                                    "at-marker",
                                    "rt-marker",
                                    null,
                                    Map.of(ProviderCredentials.TOKEN_URL, "https://idp.example/t"),
                                    java.time.Instant.now().plusSeconds(3600)),
                            context.opener().orElseThrow());
        } catch (java.io.IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        }

        new CredentialChange(context, List::of).remove(GrantedProvider.NAME);

        assertThat(GrantedProvider.records(context)).isEmpty();
    }

    @Test
    void aBorrowedProviderIsRefusedBeforeItsRecordsAreForgotten() {
        context = GrantedProvider.open(dir, "http://127.0.0.1:9", false);
        try {
            new ProviderCredentials(context)
                    .store(
                            GrantedProvider.provider(context),
                            ProviderCredentials.Signed.of(
                                    ProviderCredentials.API_KEY,
                                    "key-marker",
                                    null,
                                    null,
                                    Map.of(),
                                    null),
                            context.opener().orElseThrow());
        } catch (java.io.IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        }
        final CredentialChange change =
                new CredentialChange(
                        context,
                        () ->
                                List.of(
                                        withProvider(
                                                task(
                                                        "porelo-uc-shell-1",
                                                        true,
                                                        "example",
                                                        Map.of()),
                                                GrantedProvider.NAME)));

        assertThat(
                        catchThrowableOfType(
                                        CredentialChange.Refused.class,
                                        () -> change.remove(GrantedProvider.NAME))
                                .reason())
                .isEqualTo(CredentialChange.Reason.BORROWED);
        assertThat(GrantedProvider.records(context)).hasSize(1);
    }

    @Test
    void aBlankValueIsRefusedForAnEntryWithAGrantsKind() {
        // A grant's entry reads "-" for "no secret"; a blank replace must not quietly become that.
        openVault(Map.of("svc", new VaultEntry(VALUE, "oauth-code")));
        final CredentialChange change = new CredentialChange(context, List::of);

        final CredentialChange.Refused refused =
                catchThrowableOfType(
                        CredentialChange.Refused.class, () -> change.replace("svc", "  \n"));

        assertThat(refused)
                .as("refused as no value")
                .isNotNull()
                .extracting(CredentialChange.Refused::reason)
                .isEqualTo(CredentialChange.Reason.NO_VALUE);
        assertThat(context.vault().read(PASSPHRASE).get("svc").value())
                .as("the client secret stays")
                .isEqualTo(VALUE);
    }

    @Test
    void aShutVaultIsRefusedWithoutAskingAnybody() {
        context =
                new PoreloContext(
                                new FakeCommandRunner(),
                                new PoreloPaths(XdgPaths.of(name -> null, dir), dir.resolve("bin")),
                                arguments -> 0)
                        .asking(
                                prompt -> {
                                    throw new AssertionError("a daemon has nobody to ask");
                                });
        context.vault().write(Map.of("forge", VaultEntry.of(VALUE)), PASSPHRASE);
        final CredentialChange change = new CredentialChange(context, List::of);

        assertThat(
                        catchThrowableOfType(
                                        CredentialChange.Refused.class,
                                        () -> change.remove("forge"))
                                .reason())
                .as("shut, and said so")
                .isEqualTo(CredentialChange.Reason.VAULT_LOCKED);
    }

    @Test
    void noVaultIsSaid() {
        context =
                new PoreloContext(
                        new FakeCommandRunner(),
                        new PoreloPaths(XdgPaths.of(name -> null, dir), dir.resolve("bin")),
                        arguments -> 0);
        final CredentialChange change = new CredentialChange(context, List::of);

        assertThat(
                        catchThrowableOfType(
                                        CredentialChange.Refused.class,
                                        () -> change.replace("forge", "x"))
                                .reason())
                .as("nothing to change")
                .isEqualTo(CredentialChange.Reason.NO_VAULT);
    }

    @Test
    void anEntryARunningTaskBorrowsIsRefusedAndNamesTheTask() {
        openVault(Map.of("forge", VaultEntry.of(VALUE)));
        final CredentialChange change =
                new CredentialChange(
                        context,
                        () ->
                                List.of(
                                        task(
                                                "porelo-uc-shell-1",
                                                true,
                                                "example",
                                                Map.of("forge", "https://forge.example"))));

        final CredentialChange.Refused refused =
                catchThrowableOfType(
                        CredentialChange.Refused.class, () -> change.replace("forge", "other"));

        assertThat(refused.reason())
                .as("a borrowed entry is refused by name")
                .isEqualTo(CredentialChange.Reason.BORROWED);
        assertThat(refused.tasks())
                .as("the refusal names the task that borrows it")
                .containsExactly("porelo-uc-shell-1");
        assertThat(context.vault().read(PASSPHRASE).get("forge").value())
                .as("the value stays as it was")
                .isEqualTo(VALUE);
    }

    @Test
    void aStoppedTaskBorrowsNothingAndAnAgentNameBorrowsNothing() {
        final List<TaskInventory.Task> tasks =
                List.of(
                        task("porelo-uc-shell-1", false, "example", Map.of("forge", "x")),
                        task("porelo-uc-shell-2", true, "example", Map.of()));

        assertThat(CredentialChange.borrowing("forge", tasks))
                .as("a stopped task holds no credential")
                .isEmpty();
        assertThat(CredentialChange.borrowing("example", tasks))
                .as("the agent's name answers nothing for a provider, so nothing is borrowed by it")
                .isEmpty();
    }

    @Test
    void anEntryWithAGrantIsRefusedSinceItsServiceIsToldFirst() {
        openVault(
                Map.of(
                        "svc",
                        new VaultEntry("-", "oauth-device"),
                        TaskSecrets.GRANT_PREFIX + "svc",
                        new VaultEntry(VALUE, CredentialLifetime.HELD)));
        final CredentialChange change = new CredentialChange(context, List::of);

        final CredentialChange.Refused refused =
                catchThrowableOfType(CredentialChange.Refused.class, () -> change.remove("svc"));

        assertThat(refused.reason())
                .as("a grant is revoked at its service, at the machine")
                .isEqualTo(CredentialChange.Reason.GRANTED);
        assertThat(refused.getMessage()).as("the refusal carries no value").doesNotContain(VALUE);
        assertThat(context.vault().read(PASSPHRASE))
                .as("the entry and its grant stay")
                .containsKeys("svc", TaskSecrets.GRANT_PREFIX + "svc");
    }

    @Test
    void removingTakesTheClientSecretASignInLeftBeside() {
        openVault(
                Map.of(
                        "forge",
                        VaultEntry.of(VALUE),
                        TaskSecrets.CLIENT_SECRET_PREFIX + "forge",
                        VaultEntry.of("client-secret")));

        new CredentialChange(context, List::of).remove("forge");

        assertThat(context.vault().read(PASSPHRASE))
                .as("the entry goes with what was kept for it, as 'vault remove' does")
                .isEmpty();
    }

    @Test
    void anEmptyValueIsRefusedAndNeverStored() {
        openVault(Map.of("forge", VaultEntry.of(VALUE)));

        final CredentialChange.Refused refused =
                catchThrowableOfType(
                        CredentialChange.Refused.class,
                        () -> new CredentialChange(context, List::of).replace("forge", "  \n"));

        assertThat(refused.reason())
                .as("an empty value is refused by name")
                .isEqualTo(CredentialChange.Reason.NO_VALUE);
        assertThat(refused.toString()).as("nothing of the old value is said").doesNotContain(VALUE);
    }
}
