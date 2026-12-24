package org.fuin.porelo.wire;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tests for {@link GrantedNames}, the record of what somebody let a running task reach. */
class GrantedNamesTest {

    @Test
    void withdrawalsOrderQuestionsAndCoverSubdomainsUntilTheSameNameIsWidened(@TempDir Path dir)
            throws IOException {
        final long question = GrantedNames.sequence(dir);
        GrantedNames.withdraw(dir, "example.test");
        assertThat(GrantedNames.sequence(dir)).isGreaterThan(question);
        assertThat(GrantedNames.withdrawnAfter(dir, "api.example.test", question)).isTrue();
        assertThat(GrantedNames.withdrawnAfter(dir, "notexample.test", question)).isFalse();
        assertThat(GrantedNames.withdrawnAfter(dir, "example.test", GrantedNames.sequence(dir)))
                .isFalse();
        GrantedNames.supersede(dir, "example.test");
        assertThat(GrantedNames.withdrawnAfter(dir, "api.example.test", question)).isFalse();
        assertThat(GrantedNames.sequence(dir)).isGreaterThan(question);
    }

    @Test
    void coveredAddressesAreRemovedWithoutRemovingUnrelatedRecords(@TempDir Path dir)
            throws IOException {
        GrantedAddresses.add(dir, "example.test", "192.0.2.1");
        GrantedAddresses.add(dir, "API.Example.Test", "192.0.2.2");
        GrantedAddresses.add(dir, "notexample.test", "192.0.2.3");
        assertThat(GrantedAddresses.forCovered(dir, "example.test", List.of()))
                .containsExactly("192.0.2.1", "192.0.2.2");
        GrantedAddresses.removeCovered(dir, "example.test", List.of());
        assertThat(GrantedAddresses.forCovered(dir, "example.test", List.of())).isEmpty();
        assertThat(GrantedAddresses.forName(dir, "notexample.test")).containsExactly("192.0.2.3");
    }

    @Test
    void aWithdrawalLeavesWhatARemainingGrantCovers(@TempDir Path dir) throws IOException {
        GrantedAddresses.add(dir, "example.test", "192.0.2.1");
        GrantedAddresses.add(dir, "api.example.test", "192.0.2.2");
        GrantedAddresses.add(dir, "cdn.example.test", "192.0.2.3");
        GrantedAddresses.add(dir, "example.test", "192.0.2.4");
        GrantedAddresses.add(dir, "other.test", "192.0.2.4");
        final List<String> remaining = List.of("api.example.test", "other.test");

        assertThat(GrantedAddresses.forCovered(dir, "example.test", remaining))
                .as("neither the granted subdomain's address nor one another grant still covers")
                .containsExactly("192.0.2.1", "192.0.2.3");
        GrantedAddresses.removeCovered(dir, "example.test", remaining);
        assertThat(GrantedAddresses.forName(dir, "example.test")).isEmpty();
        assertThat(GrantedAddresses.forName(dir, "cdn.example.test")).isEmpty();
        assertThat(GrantedAddresses.forName(dir, "api.example.test")).containsExactly("192.0.2.2");
        assertThat(GrantedAddresses.forName(dir, "other.test")).containsExactly("192.0.2.4");
    }

    @Test
    void aParentsWithdrawalDoesNotWithdrawASubdomainStillGranted(@TempDir Path dir)
            throws IOException {
        GrantedNames.add(dir, "api.example.test");
        GrantedNames.add(dir, "example.test");
        final long question = GrantedNames.sequence(dir);
        GrantedNames.withdraw(dir, "example.test");
        GrantedNames.remove(dir, "example.test");

        assertThat(GrantedNames.withdrawnAfter(dir, "api.example.test", question)).isFalse();
        assertThat(GrantedNames.withdrawnAfter(dir, "cdn.example.test", question)).isTrue();
    }

    @Test
    void rewritesReplaceTheFileInsteadOfTruncatingIt(@TempDir Path dir) throws IOException {
        // Truncated and written in place, a crash between the two left an empty file: every grant
        // or every address record gone. Replaced through a sibling, the file is a new one.
        GrantedNames.add(dir, "example.test");
        GrantedNames.add(dir, "other.test");
        GrantedAddresses.add(dir, "example.test", "192.0.2.1");
        GrantedAddresses.add(dir, "other.test", "192.0.2.2");
        final Object names = fileKey(dir.resolve(GrantedNames.FILE));
        final Object addresses = fileKey(dir.resolve(GrantedAddresses.FILE));

        GrantedNames.remove(dir, "example.test");
        GrantedAddresses.removeCovered(dir, "example.test", List.of("other.test"));

        assertThat(fileKey(dir.resolve(GrantedNames.FILE))).isNotEqualTo(names);
        assertThat(fileKey(dir.resolve(GrantedAddresses.FILE))).isNotEqualTo(addresses);
        assertThat(GrantedNames.all(dir)).containsExactly("other.test");
        assertThat(GrantedAddresses.forName(dir, "other.test")).containsExactly("192.0.2.2");
        assertThat(GrantedAddresses.forName(dir, "example.test")).isEmpty();
    }

    private static Object fileKey(Path file) throws IOException {
        return java.util.Objects.requireNonNull(
                Files.readAttributes(file, java.nio.file.attribute.BasicFileAttributes.class)
                        .fileKey());
    }

    @Test
    void remembersWhatWasGranted(@TempDir Path dir) throws IOException {

        GrantedNames.add(dir, "docs.example.test");

        assertThat(GrantedNames.all(dir)).containsExactly("docs.example.test");
        assertThat(GrantedNames.covers(dir, "docs.example.test")).isTrue();
    }

    @Test
    void aGrantCoversWhatIsUnderIt(@TempDir Path dir) throws IOException {

        // Because that is what the resolver does with it: dnsmasq matches server=/example.test/ for
        // cdn.example.test too. A stricter rule here would leave a name resolving and then blocked,
        // which is the one combination the design exists to avoid.
        GrantedNames.add(dir, "example.test");

        assertThat(GrantedNames.covers(dir, "cdn.example.test")).isTrue();
        assertThat(GrantedNames.covers(dir, "a.b.example.test")).isTrue();
    }

    @Test
    void aGrantDoesNotCoverANameThatMerelyEndsSimilarly(@TempDir Path dir) throws IOException {

        // 'notexample.test' is not under 'example.test', however much the strings look alike.
        GrantedNames.add(dir, "example.test");

        assertThat(GrantedNames.covers(dir, "notexample.test")).isFalse();
    }

    @Test
    void coversNothingWhenNothingWasGranted(@TempDir Path dir) {

        // The ordinary case for every task, and the safe direction: the watcher goes on asking.
        assertThat(GrantedNames.all(dir)).isEmpty();
        assertThat(GrantedNames.covers(dir, "example.test")).isFalse();
    }

    @Test
    void twoGrantsAtOnceCannotLoseEachOther(@TempDir Path dir) throws Exception {

        // Appended, never rewritten: a read-modify-write file would drop one of these, and the
        // grant that went missing would look like a grant that was ignored.
        final int writers = 16;
        final java.util.concurrent.CountDownLatch go = new java.util.concurrent.CountDownLatch(1);
        final java.util.List<Thread> threads = new java.util.ArrayList<>();
        for (int i = 0; i < writers; i++) {
            final String name = "host-" + i + ".example.test";
            threads.add(
                    Thread.ofVirtual()
                            .start(
                                    () -> {
                                        try {
                                            go.await();
                                            GrantedNames.add(dir, name);
                                        } catch (InterruptedException ex) {
                                            Thread.currentThread().interrupt();
                                        } catch (IOException ex) {
                                            throw new IllegalStateException(ex);
                                        }
                                    }));
        }
        go.countDown();
        for (final Thread thread : threads) {
            thread.join();
        }

        assertThat(GrantedNames.all(dir)).hasSize(writers);
    }

    @Test
    void grantingTheSameNameTwiceIsStillOneName(@TempDir Path dir) throws IOException {

        // Two people can decide the same thing, and the list is what a watcher reads.
        GrantedNames.add(dir, "example.test");
        GrantedNames.add(dir, "example.test");

        assertThat(GrantedNames.all(dir)).containsExactly("example.test");
    }

    @Test
    void ignoresBlankLinesInAFileSomebodyEdited(@TempDir Path dir) throws IOException {

        Files.writeString(dir.resolve(GrantedNames.FILE), "\n  \nexample.test\n\n");

        assertThat(GrantedNames.all(dir)).containsExactly("example.test");
    }

    @Test
    void theNamesWithdrawnAreThoseNotGrantedAgainAndDamagedRecordsAreAnError(@TempDir Path dir)
            throws Exception {
        // Harm: a program that decides by these records lets a name through that was taken back.
        assertThat(GrantedNames.withdrawn(dir)).isEmpty();
        GrantedNames.withdraw(dir, "a.example.org");
        GrantedNames.withdraw(dir, "b.example.org");
        GrantedNames.add(dir, "a.example.org");
        GrantedNames.supersede(dir, "a.example.org");

        assertThat(GrantedNames.withdrawn(dir)).containsExactly("b.example.org");

        Files.writeString(dir.resolve(GrantedNames.WITHDRAWALS), "marker");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> GrantedNames.withdrawn(dir))
                .isInstanceOf(java.io.IOException.class);
    }

    @Test
    void aNameIsTheSameWithAndWithoutItsLastDot(@TempDir Path dir) throws IOException {
        // Harm: a widening says it worked, and the name stays refused.
        for (final String[] pair :
                new String[][] {{"x.example.org", "X.example.org."}, {"y.test.", "y.test"}}) {
            GrantedNames.withdraw(dir, pair[0]);
            GrantedNames.add(dir, pair[1]);
            GrantedNames.supersede(dir, pair[1]);
            assertThat(GrantedNames.withdrawn(dir)).as(pair[0]).isEmpty();
            assertThat(GrantedNames.covers(dir, pair[0])).as(pair[0]).isTrue();

            GrantedNames.withdraw(dir, pair[0]);
            GrantedNames.withdraw(dir, pair[1]);
            assertThat(GrantedNames.withdrawn(dir)).as("one record").containsExactly(pair[1]);
            GrantedNames.withdraw(dir, pair[0]);
            assertThat(GrantedNames.withdrawnAfter(dir, pair[1], 0))
                    .as("a grant withdrawn in its other form")
                    .isTrue();
            GrantedNames.supersede(dir, pair[1]);
        }
    }
}
