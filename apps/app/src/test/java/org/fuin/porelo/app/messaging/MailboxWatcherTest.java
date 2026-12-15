package org.fuin.porelo.app.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.mailbox.Mailbox;
import org.fuin.porelo.core.config.XdgPaths;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Guards the shared watch service's registration, failures and shutdown. */
class MailboxWatcherTest {
    @TempDir Path dir;

    private PoreloContext context() {
        return new PoreloContext(
                        new TransportTestRunner(),
                        new PoreloPaths(XdgPaths.of(name -> null, dir), dir.resolve("bin")),
                        arguments -> 0)
                .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
    }

    @Test
    void aNewMailboxIsNoticedOnceAndItsInboundDirectoryIsWatched() throws Exception {
        final PoreloContext context = context();
        final List<Path> noticed = new CopyOnWriteArrayList<>();
        final CountDownLatch registered = new CountDownLatch(1);
        try (MessageWatch watch = new MessageWatch(context, Duration.ZERO)) {
            final MailboxWatcher watcher = watch.mailboxWatcher();
            watcher.onNewMailbox(
                    mailbox -> {
                        // The callback retains the production registration and records the root
                        // notice.
                        watcher.watch(mailbox);
                        noticed.add(mailbox);
                        registered.countDown();
                    });
            assertThat(watcher.startNotices()).isTrue();
            final Mailbox mailbox = new Mailbox(context.paths().messaging().mailbox("porelo-p-t"));
            // Build the complete mailbox outside the watched root, then publish it in one step.
            final Mailbox staged = new Mailbox(dir.resolve("staged"));
            staged.create();
            // A message already there is moved by the pass the new mailbox's notice runs; only
            // after it is a later message proof that the inbound directory itself is watched.
            Files.writeString(staged.inbound().resolve("m-0.json"), "{\"messageId\":\"m-0\"}");
            Files.move(staged.root(), mailbox.root());
            assertThat(registered.await(5, TimeUnit.SECONDS)).isTrue();
            awaitHeld(mailbox, "m-0.json");
            Files.writeString(mailbox.inbound().resolve("m-1.json"), "{\"messageId\":\"m-1\"}");
            awaitHeld(mailbox, "m-1.json");
            assertThat(mailbox.hold().resolve("m-1.json")).exists();
            assertThat(noticed).containsExactly(mailbox.root());
        }
    }

    @Test
    void anUnwatchableRootIsReportedWithItsReason() throws Exception {
        final PoreloContext context = context();
        final Path root = context.paths().messaging().mailboxes();
        Files.createDirectories(root.getParent());
        Files.writeString(root, "a file cannot be watched as the mailbox root");
        try (MessageWatch watch = new MessageWatch(context, Duration.ofSeconds(60))) {
            assertThat(watch.mailboxWatcher().startNotices()).isFalse();
            assertThat(watch.mailboxWatcher().unwatched()).containsOnlyKeys(root);
            assertThat(watch.mailboxWatcher().unwatched().get(root)).isNotBlank();
        }
    }

    @Test
    void closeStopsTheNoticeThreadWithinClosing() {
        final MessageWatch watch = new MessageWatch(context(), Duration.ZERO);
        final MailboxWatcher watcher = watch.mailboxWatcher();
        long closed = 0;
        try {
            assertThat(watcher.startNotices()).isTrue();
            assertThat(watcher.noticing()).isTrue();
        } finally {
            closed = System.nanoTime();
            watch.close();
        }
        assertThat(System.nanoTime() - closed).isLessThan(watcher.closing().toNanos());
        assertThat(watcher.closing()).isEqualTo(Duration.ofSeconds(10));
        assertThat(watcher.noticing()).as("close joined the notice thread").isFalse();
    }

    private static void awaitHeld(final Mailbox mailbox, final String name)
            throws InterruptedException {
        final long end = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (!Files.exists(mailbox.hold().resolve(name)) && System.nanoTime() < end) {
            Thread.sleep(20);
        }
    }
}
