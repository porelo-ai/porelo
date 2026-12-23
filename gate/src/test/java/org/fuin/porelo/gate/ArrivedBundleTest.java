package org.fuin.porelo.gate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.zip.DeflaterOutputStream;
import org.junit.jupiter.api.Test;

/** A bundle is measured before git is given it, and refused past the limit. */
class ArrivedBundleTest extends GitGateFixture {

    private static final String HEAD = "a".repeat(40);

    private static final int BLOB = 3;

    private byte[] bundle(final String... arguments) throws IOException {
        final var file = root.resolve("change.bundle");
        final var all = new java.util.ArrayList<>(java.util.List.of("bundle", "create", "-q"));
        all.add(file.toString());
        all.addAll(java.util.List.of(arguments));
        git(work, all.toArray(String[]::new));
        return Files.readAllBytes(file);
    }

    /** One object as a pack holds it: what it says it comes to, and what it holds. */
    private static byte[] object(final int type, final long says, final byte[] holds)
            throws IOException {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        long left = says >> 4;
        out.write((int) (type << 4 | says & 15 | (left > 0 ? 0x80 : 0)));
        size(out, left, false);
        try (DeflaterOutputStream packed = new DeflaterOutputStream(out)) {
            packed.write(holds);
        }
        return out.toByteArray();
    }

    private static void size(final ByteArrayOutputStream out, final long size, final boolean zero) {
        long left = size;
        if (left == 0 && zero) {
            out.write(0);
        }
        while (left > 0) {
            out.write((int) (left & 0x7F | (left > 0x7F ? 0x80 : 0)));
            left >>= 7;
        }
    }

    private static byte[] packed(final byte[]... objects) throws IOException {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(
                ("# v2 git bundle\n" + HEAD + " refs/heads/x\n\nPACK")
                        .getBytes(StandardCharsets.US_ASCII));
        out.write(new byte[] {0, 0, 0, 2, 0, 0, 0, (byte) objects.length});
        for (final byte[] each : objects) {
            out.write(each);
        }
        out.write(new byte[20]);
        return out.toByteArray();
    }

    @Test
    void aBundleGitMadeIsReadWithItsHeadAndWhatItRestsOn() throws IOException {
        git(root, "init", "-q", "-b", "main", work.toString());
        final StringBuilder text = new StringBuilder();
        for (int i = 0; i < 5000; i++) {
            text.append("line ").append(i * 7919).append('\n');
        }
        makeCommit("long", text.toString());
        final String base = git(work, "rev-parse", "HEAD").trimmedOutput();
        // The second version goes as a delta.
        makeCommit("long", text + "one more\n");
        makeCommit("empty", "");
        final String head = git(work, "rev-parse", "HEAD").trimmedOutput();

        assertThat(ArrivedBundle.read("task-1", bundle("main", "^" + base)))
                .isEqualTo(new ArrivedBundle(head, java.util.List.of(base), "sha1"));
        assertThat(ArrivedBundle.read("task-1", bundle("main")).prerequisites()).isEmpty();
    }

    @Test
    void anObjectLargerThanTakenIsRefusedByWhatItSaysAndByWhatItHolds() throws IOException {
        final byte[] zeros = new byte[2048];
        assertThatThrownBy(
                        () ->
                                ArrivedBundle.read(
                                        "task-1", packed(object(BLOB, 2048, zeros)), 1024, 1 << 20))
                .isInstanceOfSatisfying(
                        MergeRefused.TooLarge.class,
                        ex -> {
                            assertThat(ex.bytes()).isEqualTo(2048);
                            assertThat(ex.limit()).isEqualTo(1024);
                        });
        assertThatThrownBy(() -> ArrivedBundle.read("task-1", packed(object(BLOB, 10, zeros))))
                .isInstanceOf(MergeRefused.NotTaken.class);
        assertThatThrownBy(
                        () ->
                                ArrivedBundle.read(
                                        "task-1",
                                        packed(
                                                object(BLOB, 2048, zeros),
                                                object(BLOB, 2048, zeros)),
                                        4096 - 1,
                                        4096 - 1))
                .as("all together")
                .isInstanceOf(MergeRefused.TooLarge.class);
    }

    @Test
    void whatIsNoWholeBundleIsRefusedByItsName() throws IOException {
        git(root, "init", "-q", "-b", "main", work.toString());
        makeCommit("a", "a\n");
        final byte[] whole = bundle("main");
        for (final byte[] each :
                java.util.List.of(
                        new byte[0],
                        "no bundle\n\n".getBytes(StandardCharsets.US_ASCII),
                        ("# v3 git bundle\n@filter=blob:none\n" + HEAD + " x\n\nPACK")
                                .getBytes(StandardCharsets.US_ASCII),
                        Arrays.copyOf(whole, whole.length / 2),
                        Arrays.copyOf(whole, whole.length - 1))) {
            assertThatThrownBy(() -> ArrivedBundle.read("task-1", each))
                    .isInstanceOfSatisfying(
                            MergeRefused.NotTaken.class,
                            ex -> assertThat(ex.parameter()).isEqualTo("bundle"));
        }
    }
}
