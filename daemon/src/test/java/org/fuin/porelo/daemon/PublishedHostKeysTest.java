package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.fuin.porelo.app.account.HostKeys;
import org.junit.jupiter.api.Test;

/**
 * Which offered key is said to be the forge's own. Harm: a person trusts a stranger's key because
 * it is marked, or a start hangs on a forge that does not answer.
 */
class PublishedHostKeysTest {

    private static final Duration PATIENT = Duration.ofSeconds(30);

    private final AtomicLong now = new AtomicLong();

    private final AtomicInteger calls = new AtomicInteger();

    private final Map<String, List<String>> published = new ConcurrentHashMap<>();

    private final PublishedHostKeys keys =
            new PublishedHostKeys(
                    host -> {
                        calls.incrementAndGet();
                        final List<String> answer = published.get(host);
                        if (answer == null) {
                            throw new IllegalStateException("no forge at " + host);
                        }
                        return answer;
                    },
                    now::get,
                    PATIENT);

    private static String key(final String what) {
        return "ssh-ed25519 "
                + Base64.getEncoder().encodeToString(what.getBytes(StandardCharsets.UTF_8));
    }

    private static String fingerprint(final String what) {
        return HostKeys.fingerprintOf(key(what).split(" ")[1]);
    }

    private Boolean marked(final String host, final String what) {
        return keys.asking().published(host, fingerprint(what));
    }

    @Test
    void onlyAKeyAmongThePublishedOnesIsMarked() {
        published.put("forge.example", List.of(key("own"), key("second")));

        assertThat(marked("forge.example", "own")).isTrue();
        assertThat(marked("Forge.Example", "second")).isTrue();
        assertThat(marked("forge.example", "stranger")).isFalse();
        assertThat(marked("forge.example:22", "own")).as("the port written out").isTrue();
        assertThat(calls).as("one host is asked once").hasValue(1);
    }

    @Test
    void nothingIsSaidWithoutAFullAnswerForThisVeryHostAndPort() {
        published.put("empty.example", List.of());
        published.put("mangled.example", List.of(key("own"), "ssh-ed25519 not*base64"));
        published.put("bare.example", List.of(key("own"), "no-key"));
        published.put("forge.example", List.of(key("own")));

        for (final String host :
                List.of(
                        "empty.example",
                        "mangled.example",
                        "bare.example",
                        "absent.example",
                        "forge.example:2222")) {
            assertThat(marked(host, "own")).as(host).isNull();
        }
        assertThat(keys.asking().published("forge.example", "")).as("no fingerprint").isNull();
    }

    @Test
    void aKeyOneForgePublishesIsNeverMarkedAtAnotherHost() {
        published.put("stranger.example", List.of(key("stranger")));
        published.put("forge.example", List.of(key("own")));

        assertThat(marked("stranger.example", "stranger")).isTrue();
        assertThat(marked("forge.example", "stranger")).isFalse();
    }

    @Test
    void aWithdrawnKeyStopsBeingMarkedAndAFailureIsAskedAgainSooner() {
        published.put("forge.example", List.of(key("old")));
        assertThat(marked("forge.example", "old")).isTrue();
        published.put("forge.example", List.of(key("new")));

        now.addAndGet(PublishedHostKeys.KEPT.toNanos() - 1);
        assertThat(marked("forge.example", "old")).as("within the hour").isTrue();
        now.incrementAndGet();
        assertThat(marked("forge.example", "old")).as("after it").isFalse();

        published.remove("forge.example");
        now.addAndGet(PublishedHostKeys.KEPT.toNanos());
        assertThat(marked("forge.example", "new")).as("an old answer not read anew").isNull();
        published.put("forge.example", List.of(key("new")));
        assertThat(marked("forge.example", "new")).as("a failure is kept a while").isNull();
        now.addAndGet(PublishedHostKeys.KEPT_FAILURE.toNanos());
        assertThat(marked("forge.example", "new")).isTrue();
    }

    @Test
    void forgesThatHangAreNotAskedWithoutEnd() {
        final CountDownLatch answers = new CountDownLatch(1);
        final AtomicInteger asked = new AtomicInteger();
        final PublishedHostKeys hanging =
                new PublishedHostKeys(
                        host -> {
                            asked.incrementAndGet();
                            try {
                                answers.await();
                            } catch (final InterruptedException ex) {
                                throw new IllegalStateException(ex);
                            }
                            return List.of();
                        },
                        now::get,
                        Duration.ofMillis(20));
        try {
            for (int each = 0; each < 5 * PublishedHostKeys.AT_ONCE; each++) {
                assertThat(hanging.asking().published("h" + each + ".example", fingerprint("own")))
                        .isNull();
            }
            assertThat(asked.get()).isLessThanOrEqualTo(PublishedHostKeys.AT_ONCE);
        } finally {
            answers.countDown();
        }
    }

    @Test
    void aForgeThatHangsHoldsUpNoAnswerAndIsNotAskedTwice() throws Exception {
        final CountDownLatch answers = new CountDownLatch(1);
        final AtomicInteger asked = new AtomicInteger();
        final PublishedHostKeys hanging =
                new PublishedHostKeys(
                        host -> {
                            asked.incrementAndGet();
                            try {
                                answers.await();
                            } catch (final InterruptedException ex) {
                                throw new IllegalStateException(ex);
                            }
                            return List.of(key("own"));
                        },
                        now::get,
                        Duration.ofSeconds(1));
        try {
            final PublishedHostKeys.Asking one = hanging.asking();
            final long begun = System.nanoTime();
            for (final String host : List.of("a.example", "b.example", "c.example", "a.example")) {
                assertThat(one.published(host, fingerprint("own"))).as(host).isNull();
            }
            assertThat(Duration.ofNanos(System.nanoTime() - begun))
                    .as("the four questions share one limit")
                    .isGreaterThanOrEqualTo(Duration.ofSeconds(1))
                    .isLessThan(Duration.ofSeconds(3));
            assertThat(asked.get()).as("no forge is asked once the time is used up").isEqualTo(1);
        } finally {
            answers.countDown();
        }
        assertThat(
                        new PublishedHostKeys(host -> List.of(key("own")), now::get, PATIENT)
                                .asking()
                                .published("a.example", fingerprint("own")))
                .isTrue();
    }

    /** A forge that answers only when told, and how each question to it ended. */
    private static final class Held {

        private final CountDownLatch answers = new CountDownLatch(1);

        private final CountDownLatch asked = new CountDownLatch(1);

        private final CountDownLatch interrupted = new CountDownLatch(1);

        private final AtomicInteger questions = new AtomicInteger();

        private List<String> keys(final String host) {
            questions.incrementAndGet();
            asked.countDown();
            try {
                answers.await();
            } catch (final InterruptedException ex) {
                interrupted.countDown();
                throw new IllegalStateException(ex);
            }
            return List.of(key("own"));
        }
    }

    private static boolean within(final CountDownLatch latch) throws InterruptedException {
        return latch.await(10, java.util.concurrent.TimeUnit.SECONDS);
    }

    // Harm: each check of a window leaves a thread and an adapter's process behind.
    @Test
    void aClosedAnswerEndsTheQuestionItsTimeRanOutFor() throws Exception {
        final Held forge = new Held();
        final PublishedHostKeys hanging =
                new PublishedHostKeys(forge::keys, now::get, Duration.ofMillis(50));

        try (PublishedHostKeys.Asking one = hanging.asking()) {
            assertThat(one.published("a.example", fingerprint("own"))).isNull();
        }

        assertThat(within(forge.interrupted)).as("the question was ended").isTrue();
        forge.answers.countDown();
        assertThat(hanging.asking().published("a.example", fingerprint("own")))
                .as("a forge that did not answer is left alone for a minute")
                .isNull();
        assertThat(forge.questions).hasValue(1);
    }

    @Test
    void aQuestionAnotherAnswerWaitsForGoesOn() throws Exception {
        final Held forge = new Held();
        final PublishedHostKeys keyed = new PublishedHostKeys(forge::keys, now::get, PATIENT);
        final java.util.concurrent.atomic.AtomicReference<Boolean> second =
                new java.util.concurrent.atomic.AtomicReference<>();
        final PublishedHostKeys.Asking other = keyed.asking();
        final Thread waiting =
                Thread.ofVirtual()
                        .start(() -> second.set(other.published("a.example", fingerprint("own"))));
        assertThat(within(forge.asked)).isTrue();

        calledOff(keyed);
        forge.answers.countDown();
        waiting.join(Duration.ofSeconds(10));

        assertThat(second).as("the other's answer").hasValue(true);
        assertThat(forge.questions).hasValue(1);
    }

    // Harm: a check called off says for a minute that a forge publishes nothing.
    @Test
    void aQuestionBrokenOffWithItsCallIsAskedAgain() throws Exception {
        final Held forge = new Held();
        final PublishedHostKeys keyed = new PublishedHostKeys(forge::keys, now::get, PATIENT);

        calledOff(keyed);

        assertThat(within(forge.interrupted)).as("the question was ended").isTrue();
        forge.answers.countDown();
        assertThat(keyed.asking().published("a.example", fingerprint("own"))).isTrue();
        assertThat(forge.questions).hasValue(2);
    }

    /** Asks as a check does whose caller has gone. */
    private static void calledOff(final PublishedHostKeys keyed) {
        try (PublishedHostKeys.Asking one = keyed.asking()) {
            Thread.currentThread().interrupt();
            assertThat(one.published("a.example", fingerprint("own"))).isNull();
        } finally {
            Thread.interrupted();
        }
    }

    // Harm: an answer given long ago keeps a forge's hanging adapter alive past every check.
    @Test
    void anAnswerWhoseTimeRanOutKeepsNoQuestionAlive() throws Exception {
        final Held forge = new Held();
        final PublishedHostKeys hanging =
                new PublishedHostKeys(forge::keys, now::get, Duration.ofMillis(50));
        final PublishedHostKeys.Asking left = hanging.asking();
        assertThat(left.published("a.example", fingerprint("own"))).isNull();

        try (PublishedHostKeys.Asking one = hanging.asking()) {
            assertThat(one.published("a.example", fingerprint("own"))).isNull();
        }

        assertThat(within(forge.interrupted)).as("the question was ended").isTrue();
    }

    @Test
    void aClosedAnswerAsksNothingMore() {
        final Held forge = new Held();
        forge.answers.countDown();
        final PublishedHostKeys keyed = new PublishedHostKeys(forge::keys, now::get, PATIENT);
        final PublishedHostKeys.Asking one = keyed.asking();
        one.close();

        assertThat(one.published("a.example", fingerprint("own"))).isNull();
        assertThat(forge.questions).hasValue(0);
    }
}
