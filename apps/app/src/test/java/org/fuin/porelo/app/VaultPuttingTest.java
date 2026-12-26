package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.UnaryOperator;
import org.fuin.porelo.app.account.VaultNames;
import org.fuin.porelo.app.model.CredentialLifetime;
import org.fuin.porelo.app.model.TaskSecrets;
import org.fuin.porelo.app.vault.VaultPutting;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.vault.VaultEntry;
import org.fuin.porelo.vault.VaultException;
import org.fuin.porelo.vault.VaultFile;
import org.junit.jupiter.api.Test;

/** The put use case without a command, an encrypted file or a terminal. */
class VaultPuttingTest {

    @Test
    void replacementDropsTheOldClientSecretAndAnIdenticalPutWritesNothing() {
        final MemoryVault vault = new MemoryVault();
        final String value = UUID.randomUUID().toString();
        vault.entries.put(TaskSecrets.CLIENT_SECRET_PREFIX + "service", VaultEntry.of(value));
        final VaultPutting putting = putting(vault);
        final VaultPutting.Request request =
                new VaultPutting.Request("service", value, "api-key", Map.of(), null);

        assertThat(putting.put(request, message -> {}).written()).isTrue();
        assertThat(vault.entries.containsKey(TaskSecrets.CLIENT_SECRET_PREFIX + "service"))
                .isFalse();
        assertThat(vault.entries.get("service").value().equals(value)).isTrue();
        assertThat(putting.put(request, message -> {}).written()).isFalse();
        assertThat(vault.writes).isEqualTo(1);
    }

    @Test
    void reservedNamesAndPublicFilesAreRefusedBeforeOpeningTheVault() {
        final MemoryVault vault = new MemoryVault();
        final VaultPutting putting = putting(vault);
        for (final String name :
                new String[] {
                    TaskSecrets.PREFIX + "task", VaultNames.HOST_IDENTITY_PREFIX + "host"
                }) {
            assertThatThrownBy(
                            () ->
                                    putting.put(
                                            new VaultPutting.Request(
                                                    name, "", null, Map.of(), null),
                                            message -> {}))
                    .isInstanceOf(VaultPutting.Invalid.class);
        }
        assertThatThrownBy(
                        () ->
                                putting.put(
                                        new VaultPutting.Request(
                                                "service", "", null, Map.of(), "key.pub"),
                                        message -> {}))
                .isInstanceOf(VaultPutting.Invalid.class)
                .hasMessageContaining("public key");
        assertThat(vault.updates).isZero();
        assertThat(vault.opens).isZero();
    }

    @Test
    void anUnreadablePrivateKeyNeverReachesTheVault() {
        final MemoryVault vault = new MemoryVault();
        final String malformed = "-----BEGIN PRIVATE KEY-----\n-----END PRIVATE KEY-----\n";

        assertThatThrownBy(
                        () ->
                                putting(vault)
                                        .put(
                                                new VaultPutting.Request(
                                                        "service", malformed, null, Map.of(), null),
                                                message -> {}))
                .isInstanceOf(VaultException.class);
        assertThat(vault.updates).isZero();
        assertThat(vault.opens).isZero();
    }

    @Test
    void aReadablePrivateKeyGetsItsKindAndReadNoticeBeforeStorage() throws Exception {
        final MemoryVault vault = new MemoryVault();
        final var generator = java.security.KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        final String key =
                "-----BEGIN PRIVATE KEY-----\n"
                        + java.util.Base64.getEncoder()
                                .encodeToString(
                                        generator.generateKeyPair().getPrivate().getEncoded())
                        + "\n-----END PRIVATE KEY-----\n";
        final java.util.List<VaultPutting.Read> notices = new java.util.ArrayList<>();

        final VaultPutting.Result result =
                putting(vault)
                        .put(
                                new VaultPutting.Request("service", key, null, Map.of(), null),
                                message -> {
                                    assertThat(vault.updates).isZero();
                                    notices.add(message);
                                });

        assertThat(result.entry().type()).isEqualTo("ssh-key");
        assertThat(result.entry().value().equals(key.strip())).isTrue();
        assertThat(notices).containsExactly(new VaultPutting.Read("ssh-rsa", false));
        assertThat(vault.writes).isEqualTo(1);
    }

    @Test
    void malformedLifetimeSettingsAreRefusedBeforeOpeningTheVault() {
        final MemoryVault vault = new MemoryVault();

        assertThatThrownBy(
                        () ->
                                putting(vault)
                                        .put(
                                                new VaultPutting.Request(
                                                        "service",
                                                        UUID.randomUUID().toString(),
                                                        null,
                                                        Map.of(
                                                                CredentialLifetime.EXPIRES_AT,
                                                                "later"),
                                                        null),
                                                message -> {}))
                .isInstanceOf(VaultPutting.Invalid.class)
                .hasMessageContaining("nothing was stored");
        assertThat(vault.opens).isZero();
        assertThat(vault.updates).isZero();
    }

    @Test
    void fileInputIsNormalizedAndRequestAndResultNeverDescribeTheValue() {
        final MemoryVault vault = new MemoryVault();
        final String value = UUID.randomUUID().toString();
        final VaultPutting.Request request =
                new VaultPutting.Request("service", value + "\n", null, Map.of(), "token");
        final VaultPutting.Result result = putting(vault).put(request, message -> {});

        assertThat(vault.entries.get("service").value().equals(value)).isTrue();
        assertThat(request.toString().contains(value)).isFalse();
        assertThat(result.toString().contains(value)).isFalse();
    }

    @Test
    void everyKindOfRefusalNamesItsProblem() {
        final MemoryVault vault = new MemoryVault();
        final String value = UUID.randomUUID().toString();

        assertThat(
                        problemOf(
                                vault,
                                new VaultPutting.Request(
                                        TaskSecrets.PREFIX + "x", value, null, Map.of(), null)))
                .isEqualTo(VaultPutting.Problem.NAME);
        assertThat(
                        problemOf(
                                vault,
                                new VaultPutting.Request(
                                        "service", value, null, Map.of(), "key.pub")))
                .isEqualTo(VaultPutting.Problem.PUBLIC_KEY);
        assertThat(problemOf(vault, new VaultPutting.Request("service", "", null, Map.of(), null)))
                .isEqualTo(VaultPutting.Problem.EMPTY);
        assertThat(
                        problemOf(
                                vault,
                                new VaultPutting.Request(
                                        "service",
                                        value,
                                        null,
                                        Map.of(CredentialLifetime.EXPIRES_AT, "later"),
                                        null)))
                .isEqualTo(VaultPutting.Problem.SETTINGS);
        assertThat(vault.updates).isZero();
    }

    @Test
    void aRefusedNameComesBeforeTheValueIsProcessed() {
        final MemoryVault vault = new MemoryVault();
        final String malformed = "-----BEGIN PRIVATE KEY-----\n-----END PRIVATE KEY-----\n";

        // Processed first, this value would end in a VaultException and a conversion run.
        final VaultPutting putting =
                new VaultPutting(
                        vault,
                        () -> VaultFile.Opener.passphrase(new char[0]),
                        command -> {
                            throw new AssertionError("the value was processed");
                        });

        assertThatThrownBy(
                        () ->
                                putting.put(
                                        new VaultPutting.Request(
                                                VaultNames.HOST_IDENTITY_PREFIX + "host",
                                                malformed,
                                                null,
                                                Map.of(),
                                                null),
                                        message -> {
                                            throw new AssertionError("the value was processed");
                                        }))
                .isInstanceOfSatisfying(
                        VaultPutting.Invalid.class,
                        ex -> assertThat(ex.problem()).isEqualTo(VaultPutting.Problem.NAME));
        assertThat(vault.updates).isZero();
    }

    @Test
    void anOpenSshKeyIsConvertedOnACopyThatIsGoneAfterwards() throws Exception {
        final MemoryVault vault = new MemoryVault();
        final String converted = rsaPem();
        final java.util.List<Path> copies = new java.util.ArrayList<>();
        final java.util.List<VaultPutting.Read> notices = new java.util.ArrayList<>();
        final VaultPutting putting =
                new VaultPutting(
                        vault,
                        () -> VaultFile.Opener.passphrase(new char[0]),
                        command -> {
                            final Path copy = Path.of(command.arguments().getLast());
                            copies.add(copy);
                            assertThat(command.program()).isEqualTo("ssh-keygen");
                            try {
                                java.nio.file.Files.writeString(copy, converted);
                            } catch (java.io.IOException ex) {
                                throw new AssertionError("the copy cannot be written");
                            }
                            return new CommandResult(command, 0, "", "");
                        });

        final VaultPutting.Result result =
                putting.put(
                        new VaultPutting.Request(
                                "service", unreadableOpenSshKey(), null, Map.of(), null),
                        notices::add);

        assertThat(notices)
                .containsExactly(
                        new VaultPutting.Read("", true), new VaultPutting.Read("ssh-rsa", false));
        assertThat(result.entry().type()).isEqualTo("ssh-key");
        assertThat(result.entry().value().equals(converted.strip())).isTrue();
        assertThat(copies).hasSize(1);
        assertThat(copies.getFirst().getParent()).doesNotExist();
    }

    @Test
    void aFailedConversionIsAVaultExceptionAndLeavesNoCopy() throws Exception {
        final MemoryVault vault = new MemoryVault();
        final java.util.List<Path> copies = new java.util.ArrayList<>();
        final java.util.List<VaultPutting.Read> notices = new java.util.ArrayList<>();
        final VaultPutting putting =
                new VaultPutting(
                        vault,
                        () -> VaultFile.Opener.passphrase(new char[0]),
                        command -> {
                            copies.add(Path.of(command.arguments().getLast()));
                            return new CommandResult(command, 1, "", "conversion refused\n");
                        });

        assertThatThrownBy(
                        () ->
                                putting.put(
                                        new VaultPutting.Request(
                                                "service",
                                                unreadableOpenSshKey(),
                                                null,
                                                Map.of(),
                                                null),
                                        notices::add))
                .isInstanceOf(VaultException.class)
                .hasMessageContaining("converting it here failed")
                .hasMessageContaining("conversion refused");
        assertThat(notices).isEmpty();
        assertThat(copies).hasSize(1);
        assertThat(copies.getFirst().getParent()).doesNotExist();
        assertThat(vault.updates).isZero();
    }

    private static VaultPutting.Problem problemOf(
            final MemoryVault vault, final VaultPutting.Request request) {
        try {
            putting(vault).put(request, message -> {});
        } catch (VaultPutting.Invalid ex) {
            return ex.problem();
        }
        throw new AssertionError("the request was accepted");
    }

    /** An unencrypted OpenSSH key file of a kind this cannot use, so it needs converting. */
    private static String unreadableOpenSshKey() throws java.io.IOException {
        final java.io.ByteArrayOutputStream inner = new java.io.ByteArrayOutputStream();
        final java.io.DataOutputStream secret = new java.io.DataOutputStream(inner);
        secret.writeInt(0);
        secret.writeInt(0);
        sshString(secret, "ssh-rsa".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        final java.io.ByteArrayOutputStream outer = new java.io.ByteArrayOutputStream();
        final java.io.DataOutputStream blob = new java.io.DataOutputStream(outer);
        blob.write("openssh-key-v1\0".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        sshString(blob, "none".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        sshString(blob, "none".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        sshString(blob, new byte[0]);
        blob.writeInt(1);
        sshString(blob, new byte[0]);
        sshString(blob, inner.toByteArray());
        return "-----BEGIN OPENSSH PRIVATE KEY-----\n"
                + java.util.Base64.getEncoder().encodeToString(outer.toByteArray())
                + "\n-----END OPENSSH PRIVATE KEY-----\n";
    }

    private static void sshString(final java.io.DataOutputStream out, final byte[] bytes)
            throws java.io.IOException {
        out.writeInt(bytes.length);
        out.write(bytes);
    }

    private static String rsaPem() throws Exception {
        final var generator = java.security.KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        return "-----BEGIN PRIVATE KEY-----\n"
                + java.util.Base64.getEncoder()
                        .encodeToString(generator.generateKeyPair().getPrivate().getEncoded())
                + "\n-----END PRIVATE KEY-----\n";
    }

    private static VaultPutting putting(final MemoryVault vault) {
        return new VaultPutting(
                vault,
                () -> {
                    vault.opens++;
                    return VaultFile.Opener.passphrase(new char[0]);
                },
                command -> {
                    throw new AssertionError("no conversion is needed");
                });
    }

    /** In-memory storage; assertions inspect verdicts so failure output contains no value. */
    static final class MemoryVault extends VaultFile {
        final Map<String, VaultEntry> entries = new LinkedHashMap<>();
        int updates;
        int writes;
        int opens;
        boolean present;
        boolean accepted = true;
        boolean failUpdate;
        boolean failWrite;

        MemoryVault() {
            super(Path.of("target", "unused-vault"));
        }

        @Override
        public boolean update(
                final Opener opener, final UnaryOperator<Map<String, VaultEntry>> change) {
            updates++;
            if (failUpdate) {
                throw new VaultException("write refused");
            }
            final Map<String, VaultEntry> before = new LinkedHashMap<>(entries);
            final Map<String, VaultEntry> after = change.apply(new LinkedHashMap<>(entries));
            final boolean changed = !before.equals(after);
            entries.clear();
            entries.putAll(after);
            if (changed) {
                writes++;
            }
            return changed;
        }

        @Override
        public void write(final Map<String, VaultEntry> given, final char[] passphrase) {
            if (failWrite) {
                throw new VaultException("write refused");
            }
            entries.clear();
            entries.putAll(given);
            present = true;
            writes++;
        }

        @Override
        public boolean exists() {
            return present;
        }

        @Override
        public boolean hasPassphrase() {
            return present;
        }

        @Override
        public boolean accepts(final char[] passphrase) {
            return accepted;
        }
    }
}
