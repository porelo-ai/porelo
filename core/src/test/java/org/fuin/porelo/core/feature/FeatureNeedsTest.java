package org.fuin.porelo.core.feature;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A process's needs of features, held for real with {@code flock} in a temporary directory. */
class FeatureNeedsTest {

    private static final FeatureNeeds.Kind SCREENS =
            new FeatureNeeds.Kind("screens the messages of", "task", "tasks");

    private static final FeatureNeeds.Kind LENDS =
            new FeatureNeeds.Kind("lends forge tokens to", "task", "tasks");

    @TempDir Path directory;

    private FeatureLocks locks;

    private FeatureNeeds needs;

    @BeforeEach
    void install() throws Exception {
        locks = new FeatureLocks(directory, Path.of("/proc"));
        for (final String feature : List.of("filter", "forge")) {
            Files.createFile(directory.resolve(feature + ".lock"));
            Files.createDirectory(directory.resolve(feature + ".d"));
        }
        needs = new FeatureNeeds(locks, "porelod");
    }

    private FeatureNeeds.Need needed(final String feature, final FeatureNeeds.Kind kind) {
        final FeatureNeeds.Outcome outcome = needs.need(feature, kind);
        assertThat(outcome).isInstanceOf(FeatureNeeds.Needed.class);
        return ((FeatureNeeds.Needed) outcome).need();
    }

    private List<FeatureHolder> holders(final String feature) throws Exception {
        return locks.holders(feature).orElseThrow();
    }

    @Test
    void theFirstNeedHoldsTheFeatureOnceAndTheLastLetsItGo() throws Exception {
        final FeatureNeeds.Need first = needed("filter", SCREENS);
        assertThat(holders("filter"))
                .singleElement()
                .extracting(holder -> holder.record().why(), holder -> holder.record().holder())
                .containsExactly("screens the messages of 1 task", "porelod");

        final FeatureNeeds.Need second = needed("filter", SCREENS);
        assertThat(holders("filter"))
                .as("one descriptor and one record per process")
                .singleElement()
                .extracting(holder -> holder.record().why())
                .isEqualTo("screens the messages of 2 tasks");
        try (var records = Files.list(directory.resolve("filter.d"))) {
            assertThat(records).hasSize(1);
        }

        first.close();
        assertThat(holders("filter"))
                .as("a need ending that was not the last lets nothing go")
                .singleElement()
                .extracting(holder -> holder.record().why())
                .isEqualTo("screens the messages of 1 task");
        assertThat(locks.take("filter")).isInstanceOf(FeatureLocks.HeldBy.class);

        first.close();
        assertThat(holders("filter"))
                .as("closing a need twice ends it once")
                .singleElement()
                .extracting(holder -> holder.record().why())
                .isEqualTo("screens the messages of 1 task");

        second.close();
        assertThat(holders("filter")).isEmpty();
        assertThat(directory.resolve("filter.d")).isEmptyDirectory();
        final var taken = locks.take("filter");
        assertThat(taken).isInstanceOf(FeatureLocks.Taken.class);
        ((FeatureLocks.Taken) taken).lock().close();
    }

    @Test
    void theReasonNamesEveryKindByItsCount() throws Exception {
        final FeatureNeeds.Kind polls =
                new FeatureNeeds.Kind("polls", "conversation", "conversations");
        try (FeatureNeeds.Need lent = needed("forge", LENDS);
                FeatureNeeds.Need polled = needed("forge", polls);
                FeatureNeeds.Need again = needed("forge", polls)) {
            assertThat(holders("forge"))
                    .singleElement()
                    .extracting(holder -> holder.record().why())
                    .isEqualTo("lends forge tokens to 1 task; polls 2 conversations");
            lent.close();
            assertThat(holders("forge"))
                    .singleElement()
                    .extracting(holder -> holder.record().why())
                    .isEqualTo("polls 2 conversations");
        }
        assertThat(holders("forge")).isEmpty();
    }

    @Test
    void eachFeatureIsHeldOnItsOwn() throws Exception {
        try (FeatureNeeds.Need screened = needed("filter", SCREENS)) {
            try (FeatureNeeds.Need lent = needed("forge", LENDS)) {
                assertThat(holders("forge")).hasSize(1);
            }
            assertThat(holders("forge")).isEmpty();
            assertThat(holders("filter")).hasSize(1);
        }
    }

    @Test
    void aNeedOfAFeatureNotInstalledSaysSoAndHoldsNothing() throws Exception {
        assertThat(needs.need("matrix", SCREENS)).isInstanceOf(FeatureNeeds.NotInstalled.class);
        Files.createFile(directory.resolve("matrix.lock"));
        Files.createDirectory(directory.resolve("matrix.d"));
        try (FeatureNeeds.Need later = needed("matrix", SCREENS)) {
            assertThat(holders("matrix")).hasSize(1);
        }
    }

    @Test
    void aNeedDuringARemovalIsRefusedAndTheNextOneHoldsAgain() throws Exception {
        final var taken = (FeatureLocks.Taken) locks.take("filter");
        try (AutoCloseable removal = taken.lock()) {
            assertThat(needs.need("filter", SCREENS))
                    .as("refused at once, never waiting for the removal")
                    .isInstanceOf(FeatureNeeds.BeingTakenOut.class);
        }
        try (FeatureNeeds.Need after = needed("filter", SCREENS)) {
            assertThat(holders("filter"))
                    .singleElement()
                    .extracting(holder -> holder.record().why())
                    .as("the refused need was never counted")
                    .isEqualTo("screens the messages of 1 task");
        }
    }

    @Test
    void aHeldFeatureTakesANewNeedEvenWhileARemovalWaits() throws Exception {
        try (FeatureNeeds.Need first = needed("filter", SCREENS)) {
            assertThat(locks.take("filter")).isInstanceOf(FeatureLocks.HeldBy.class);
            try (FeatureNeeds.Need second = needed("filter", SCREENS)) {
                assertThat(holders("filter"))
                        .singleElement()
                        .extracting(holder -> holder.record().why())
                        .isEqualTo("screens the messages of 2 tasks");
            }
        }
    }

    @Test
    void aRecordThatCannotBeWrittenRefusesTheNeedAndHoldsNothing() throws Exception {
        Files.delete(directory.resolve("filter.d"));
        assertThat(needs.need("filter", SCREENS))
                .isInstanceOf(FeatureNeeds.CannotCheck.class)
                .extracting(outcome -> ((FeatureNeeds.CannotCheck) outcome).reason())
                .asString()
                .isNotBlank();
        assertThat(holders("filter")).isEmpty();
    }

    @Test
    void needsTakenAndEndedOnManyThreadsLeaveTheCountRight() throws Exception {
        final int threads = 8;
        final int each = 25;
        final CountDownLatch go = new CountDownLatch(1);
        final ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            final List<Future<List<FeatureNeeds.Need>>> kept = new ArrayList<>();
            for (int t = 0; t < threads; t++) {
                kept.add(
                        pool.submit(
                                () -> {
                                    go.await();
                                    final List<FeatureNeeds.Need> mine = new ArrayList<>();
                                    for (int i = 0; i < each; i++) {
                                        final FeatureNeeds.Need need = needed("filter", SCREENS);
                                        if (i % 2 == 0) need.close();
                                        else mine.add(need);
                                    }
                                    return mine;
                                }));
            }
            go.countDown();
            final List<FeatureNeeds.Need> open = new ArrayList<>();
            for (final Future<List<FeatureNeeds.Need>> future : kept) open.addAll(future.get());
            assertThat(holders("filter"))
                    .singleElement()
                    .extracting(holder -> holder.record().why())
                    .isEqualTo("screens the messages of " + open.size() + " tasks");
            for (final FeatureNeeds.Need need : open) need.close();
            assertThat(holders("filter")).isEmpty();
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void keptNeedsFollowWhatIsNamedAtEachKeep() throws Exception {
        final FeatureNeeds.Kept kept = needs.kept(SCREENS);
        kept.keep(java.util.Map.of("porelo-a", "filter", "porelo-b", "filter"));
        assertThat(kept.held()).containsExactlyInAnyOrder("porelo-a", "porelo-b");
        assertThat(holders("filter"))
                .singleElement()
                .extracting(holder -> holder.record().why())
                .isEqualTo("screens the messages of 2 tasks");

        kept.keep(java.util.Map.of("porelo-b", "filter"));
        assertThat(holders("filter"))
                .singleElement()
                .extracting(holder -> holder.record().why())
                .isEqualTo("screens the messages of 1 task");

        kept.keep(java.util.Map.of("porelo-b", "forge"));
        assertThat(holders("filter")).as("a key whose feature changed lets the old go").isEmpty();
        assertThat(holders("forge")).hasSize(1);

        kept.keep(java.util.Map.of());
        assertThat(holders("forge")).isEmpty();
        assertThat(kept.held()).isEmpty();
    }

    @Test
    void aKeptNeedRefusedNowIsAskedAgainAtTheNextKeep() throws Exception {
        final FeatureNeeds.Kept kept = needs.kept(SCREENS);
        final var taken = (FeatureLocks.Taken) locks.take("filter");
        try (AutoCloseable removal = taken.lock()) {
            kept.keep(java.util.Map.of("porelo-a", "filter"));
            assertThat(kept.held()).isEmpty();
        }
        kept.keep(java.util.Map.of("porelo-a", "filter"));
        assertThat(kept.held()).containsExactly("porelo-a");
        kept.keep(java.util.Map.of());
    }

    @Test
    void aHoldForOneRequestWritesNoRecordAndIsRefusedDuringARemoval() throws Exception {
        final var request = locks.forRequest("filter");
        assertThat(request).isInstanceOf(FeatureLocks.ForRequest.class);
        try (AutoCloseable lock = ((FeatureLocks.ForRequest) request).lock()) {
            assertThat(directory.resolve("filter.d")).isEmptyDirectory();
            assertThat(locks.take("filter"))
                    .as("a removal is refused while the request holds")
                    .isInstanceOf(FeatureLocks.HeldBy.class);
        }
        final var taken = (FeatureLocks.Taken) locks.take("filter");
        try (AutoCloseable removal = taken.lock()) {
            assertThat(locks.forRequest("filter")).isInstanceOf(FeatureLocks.BeingTakenOut.class);
        }
        assertThat(locks.forRequest("matrix")).isInstanceOf(FeatureLocks.NotInstalled.class);
        assertThat(FeatureLocks.at(directory).installed("filter")).isTrue();
    }

    @Test
    void aKeepThatSwapsOneNameForAnotherNeverLetsTheFeatureGo() throws Exception {
        final FeatureNeeds.Kept kept = needs.kept(SCREENS);
        kept.keep(java.util.Map.of("porelo-a", "filter"));
        // Gone from its path, the feature can no longer be taken again: only a hold that was
        // never let go still holds it.
        Files.delete(directory.resolve("filter.lock"));

        kept.keep(java.util.Map.of("porelo-b", "filter"));

        assertThat(kept.held())
                .as("the new name was taken before the old one let go")
                .containsExactly("porelo-b");
        assertThat(needs.held()).containsEntry("filter", "screens the messages of 1 task");
        kept.keep(java.util.Map.of());
    }

    @Test
    void closingTheNeedsLetsEveryFeatureGoAndRefusesNewNeeds() throws Exception {
        final FeatureNeeds.Kept kept = needs.kept(SCREENS);
        kept.keep(java.util.Map.of("porelo-a", "filter"));
        final FeatureNeeds.Need lent = needed("forge", LENDS);

        needs.close();

        assertThat(holders("filter")).isEmpty();
        assertThat(holders("forge")).isEmpty();
        assertThat(needs.need("filter", SCREENS))
                .as("a closed set holds nothing new")
                .isInstanceOf(FeatureNeeds.CannotCheck.class);
        kept.keep(java.util.Map.of("porelo-b", "filter"));
        assertThat(holders("filter")).isEmpty();
        lent.close();
    }
}
