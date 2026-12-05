package org.fuin.porelo.app.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.Mailbox;
import org.fuin.porelo.core.project.Mail;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Test for {@link Talking} over fakes: saying and telling, without a transport or a filter. */
class TalkingTest {

    @TempDir Path dir;

    @Test
    void aTaskWithoutAMailboxIsGoneAndNothingIsWritten() throws Exception {
        final Fake parts = new Fake(dir.resolve("none"));

        assertThat(new Talking(parts).reachable("t")).isFalse();
        assertThat(new Talking(parts).say("t", "reviewer", "question", null, "hi"))
                .isEqualTo(new Talking.Gone("t"));
        assertThat(new Talking(parts).tell("t", "hi")).isEqualTo(new Talking.Gone("t"));
        assertThat(parts.calls).isEmpty();
    }

    @Test
    void aPeerNothingWouldCarryIsRefusedBeforeAnythingIsWritten() throws Exception {
        final Fake parts = new Fake(mailbox());

        final Talking.Said said = new Talking(parts).say("t", "nobody", "question", null, "hi");

        assertThat(said).isInstanceOf(Talking.NoSuchPeer.class);
        assertThat(((Talking.NoSuchPeer) said).detail()).contains("no peer 'nobody'");
        assertThat(parts.calls).isEmpty();
    }

    @Test
    void aMessageToAPeerIsWrittenAsGiven() throws Exception {
        final Fake parts = new Fake(mailbox());
        parts.peers = new Mail(List.of(), Map.of("matrix", Map.of()), false);

        assertThat(new Talking(parts).say("t", "reviewer", "question", "c1", "hi"))
                .isEqualTo(new Talking.Written("m1"));
        assertThat(parts.calls).containsExactly("say reviewer question c1 hi");
    }

    @Test
    void aMailboxRemovedWhileWrittenToIsGoneAndNotMadeAgain() throws Exception {
        final Path mailbox = mailbox();
        final Fake parts = new Fake(mailbox);
        parts.peers = new Mail(List.of(), Map.of("matrix", Map.of()), false);
        parts.removing = true;

        assertThat(new Talking(parts).say("t", "reviewer", "question", null, "hi"))
                .isEqualTo(new Talking.Gone("t"));
        Files.createDirectories(mailbox);
        parts.removing = true;
        assertThat(new Talking(parts).tell("t", "hi")).isEqualTo(new Talking.Gone("t"));
        assertThat(parts.calls).as("no wake for a note that never landed").doesNotContain("wake t");
    }

    @Test
    void aWriteThatFailsWhileTheMailboxStaysIsThrown() throws Exception {
        final Fake parts = new Fake(mailbox());
        parts.missing = true;

        assertThatThrownBy(() -> new Talking(parts).tell("t", "hi"))
                .isInstanceOf(NoSuchFileException.class);
    }

    @Test
    void aNoteIsDeliveredAndItsAgentAtRestWoken() throws Exception {
        final Fake parts = new Fake(mailbox());
        parts.woken = true;

        assertThat(new Talking(parts).tell("t", "look"))
                .isEqualTo(new Talking.Delivered("n1", true));
        assertThat(parts.calls).containsExactly("tell look", "wake t");
    }

    private Path mailbox() throws IOException {
        final Path root = dir.resolve("mailbox");
        Files.createDirectories(root);
        return root;
    }

    /** A mailbox at a path, and every call recorded in order. */
    private static final class Fake implements Talking.Parts {

        private final Path root;
        private final List<String> calls = new ArrayList<>();
        private Mail peers = Mail.none();
        private boolean removing;
        private boolean missing;
        private boolean woken;

        Fake(final Path root) {
            this.root = root;
        }

        @Override
        public Mailbox mailbox(final String container) {
            return new Mailbox(root);
        }

        @Override
        public Mail peersOf(final String container) {
            return peers;
        }

        @Override
        public String say(
                final Mailbox mailbox,
                final String peer,
                final String kind,
                final @Nullable String contextId,
                final String text)
                throws IOException {
            failing();
            calls.add("say " + peer + " " + kind + " " + contextId + " " + text);
            return "m1";
        }

        @Override
        public String tell(final Mailbox mailbox, final String text) throws IOException {
            failing();
            calls.add("tell " + text);
            return "n1";
        }

        @Override
        public boolean wake(final Mailbox mailbox, final String container) {
            calls.add("wake " + container);
            return woken;
        }

        private void failing() throws IOException {
            if (removing) {
                removing = false;
                Files.delete(root);
                throw new NoSuchFileException(root.toString());
            }
            if (missing) {
                throw new NoSuchFileException(root.resolve("outbox").toString());
            }
        }
    }
}
