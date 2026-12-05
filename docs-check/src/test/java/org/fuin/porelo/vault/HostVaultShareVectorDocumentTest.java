package org.fuin.porelo.vault;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * {@code doc/credentials.md} states the test vector of a host vault's opening share, each step as
 * {@link HostVaultShare} computes it.
 *
 * <p>The key exists for this vector alone: an Ed25519 seed of the bytes 0x00 to 0x1f, never a
 * person's key. Ed25519 signs deterministically, so each step's bytes are fixed.
 */
class HostVaultShareVectorDocumentTest {

    private static final String SEED =
            "000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f";

    private static final String HOST = "SHA256:uNiVztksCsDhcc0u9e8BujQXVUpKZIDTMczCvj3tD2s";

    private static final String LOGIN = "builder";

    private static final HexFormat HEX = HexFormat.of();

    /** The vector's key, recording what it is asked to sign. */
    private static final class Recording implements AgentKey {

        private final SigningKey key = new SigningKey(HEX.parseHex(SEED), "vector-only");

        private final List<byte[]> signed = new ArrayList<>();

        @Override
        public String comment() {
            return key.comment();
        }

        @Override
        public byte[] keyBlob() {
            return key.keyBlob();
        }

        @Override
        public String authorizedKeysLine() {
            return key.authorizedKeysLine();
        }

        @Override
        public byte[] sign(final byte[] data, final int flags) {
            signed.add(data.clone());
            return key.sign(data, flags);
        }
    }

    @Test
    void theDocsStateTheVectorTheCodeComputes() throws IOException {
        final Recording key = new Recording();
        final byte[] share = HostVaultShare.derive(key, HOST, LOGIN);
        assertThat(key.signed).as("one signature").hasSize(1);
        final byte[] blob =
                SshSignature.signBlob(
                        key,
                        ("host=" + HOST + " account=" + LOGIN).getBytes(StandardCharsets.UTF_8),
                        "porelo-vault");
        final String page = Files.readString(Path.of("..", "doc", "credentials.md"));

        assertThat(page)
                .as("the vector in doc/credentials.md")
                .contains(
                        "key seed       " + SEED,
                        "public blob    " + HEX.formatHex(key.keyBlob()),
                        "host           " + HOST,
                        "login          " + LOGIN,
                        "signed data    " + HEX.formatHex(key.signed.getFirst()),
                        "signature blob " + HEX.formatHex(blob),
                        "share          " + HEX.formatHex(share));
    }
}
