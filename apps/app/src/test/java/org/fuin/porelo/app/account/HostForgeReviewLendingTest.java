package org.fuin.porelo.app.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.fuin.porelo.build.api.Lending;
import org.fuin.porelo.build.api.LendingRefused;
import org.fuin.porelo.core.feature.FeatureLocks;
import org.fuin.porelo.wire.RootOwnedFile;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class HostForgeReviewLendingTest {

    private static final String API = "http://127.0.0.1:3000";

    @TempDir Path directory;
    private Path conf;
    private FeatureLocks locks;

    @BeforeEach
    void installedForge() throws IOException {
        conf = Files.writeString(directory.resolve("forge.conf"), "git_port=3000\n");
        final Path features = Files.createDirectory(directory.resolve("features"));
        Files.createFile(features.resolve("forge.lock"));
        Files.createDirectory(features.resolve("forge.d"));
        locks = FeatureLocks.at(features);
    }

    private Lending lending() {
        return HostForgeReviewLending.forReview(conf, locks, HostForgeReviewLendingTest::roots);
    }

    private static Map<String, Object> roots(final Path path) throws IOException {
        final int type =
                ((Number) Files.getAttribute(path, "unix:mode", LinkOption.NOFOLLOW_LINKS))
                                .intValue()
                        & 0170000;
        return Map.of("uid", 0, "mode", type | (type == 0040000 ? 0755 : 0644));
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "http://127.0.0.1:3000",
                "http://127.0.0.1:3000/",
                "http://127.0.0.1:3000/o/r/pulls/7",
                "http://127.0.0.1:3000/a@b"
            })
    void theReviewAddressFormsAreHeldUntilClosed(final String address) throws Exception {
        try (Lending.Held held = lending().hold(address)) {
            assertThat(locks.take("forge")).isInstanceOf(FeatureLocks.HeldBy.class);
        }
        assertReleased();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "http://127.0.0.1:3001/",
                " http://127.0.0.1:3000/",
                "http://127.0.0.1:3000/ ",
                "http://127.0.0.1:03000/",
                "http://127.0.0.1:3000?x",
                "http://127.0.0.1:3000/#x",
                "http://localhost:3000/",
                "http://[::1]:3000/",
                "http://example.test:3000/"
            })
    void anotherPortOrAnAddressTheReviewParserRefusesIsWithheld(final String address)
            throws Exception {
        refused(lending(), address, 77, "no token is lent to " + address);
        assertReleased();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "http://u:secret@example.test/o/r",
                "http://u:secret@127.0.0.1:3000/o/r",
                "http:u:secret@example.test/o/r"
            })
    void aRefusedAddressNeverShowsItsUserInformation(final String address) {
        assertThatThrownBy(() -> lending().hold(address))
                .isInstanceOfSatisfying(
                        LendingRefused.class,
                        refused -> assertThat(refused.exitCode()).isEqualTo(77))
                .hasMessageContaining("no token is lent to " + address.replace("u:secret@", ""))
                .satisfies(refused -> assertThat(refused.getMessage()).doesNotContain("secret"));
    }

    @Test
    void aMissingLockNeverReadsThePortOrLends() throws IOException {
        Files.delete(locks.lockFile("forge"));
        final Lending lending =
                HostForgeReviewLending.forReview(
                        conf,
                        locks,
                        path -> {
                            throw new AssertionError("the port must not be read without a hold");
                        });
        refused(lending, API, 77, "no token is lent");
    }

    @Test
    void aMissingForgeFileReleasesTheHoldAndRefuses() throws Exception {
        Files.delete(conf);
        refused(lending(), API, 77, "no token is lent");
        assertReleased();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "",
                "git_port=0\n",
                "git_port=65536\n",
                "git_port=03000\n",
                "git_port=3000\ngit_port=3000\n",
                "git_port=3000\ngit_port=3001\n",
                "git_port=not-a-port\n"
            })
    void exactlyOneValidPortIsRequired(final String text) throws Exception {
        Files.writeString(conf, text);
        refused(lending(), API, 77, "no token is lent");
        assertReleased();
    }

    @ParameterizedTest
    @ValueSource(strings = {"file-owner", "parent-owner", "file-group-write", "parent-other-write"})
    void theFileAndEveryAncestorMustBeRootsAlone(final String problem) throws Exception {
        final RootOwnedFile.Attributes attributes =
                path -> {
                    final Map<String, Object> actual = roots(path);
                    final boolean file = path.equals(conf);
                    final boolean parent = path.equals(conf.getParent());
                    if (problem.equals("file-owner") && file
                            || problem.equals("parent-owner") && parent)
                        return Map.of(
                                "uid",
                                1000,
                                "mode",
                                java.util.Objects.requireNonNull(actual.get("mode")));
                    if (problem.equals("file-group-write") && file
                            || problem.equals("parent-other-write") && parent)
                        return Map.of(
                                "uid",
                                0,
                                "mode",
                                ((Number) java.util.Objects.requireNonNull(actual.get("mode")))
                                                .intValue()
                                        | 0022);
                    return actual;
                };
        refused(
                HostForgeReviewLending.forReview(conf, locks, attributes),
                API,
                77,
                "no token is lent");
        assertReleased();
    }

    @Test
    void aSymbolicLinkIsNotAForgeFile() throws Exception {
        final Path actual = Files.move(conf, directory.resolve("actual"));
        Files.createSymbolicLink(conf, actual);
        refused(lending(), API, 77, "no token is lent");
        assertReleased();
    }

    @Test
    void theFeatureIsHeldBeforeAnyPortFileCheckAndAnOuterHoldSurvivesTheInnerOne()
            throws Exception {
        final AtomicInteger reads = new AtomicInteger();
        final Lending lending =
                HostForgeReviewLending.forReview(
                        conf,
                        locks,
                        path -> {
                            if (path.equals(conf)) {
                                reads.incrementAndGet();
                                assertThat(locks.take("forge"))
                                        .isInstanceOf(FeatureLocks.HeldBy.class);
                            }
                            return roots(path);
                        });
        try (Lending.Held command = lending.hold(API)) {
            try (Lending.Held call = lending.hold(API + "/o/r/pulls/7")) {
                assertThat(locks.take("forge")).isInstanceOf(FeatureLocks.HeldBy.class);
            }
            assertThat(locks.take("forge"))
                    .as("the command still holds it")
                    .isInstanceOf(FeatureLocks.HeldBy.class);
        }
        assertThat(reads).hasValue(2);
        assertReleased();
    }

    @Test
    void removalRefusesBeforeTheForgeFileIsRead() throws Exception {
        final Lending lending =
                HostForgeReviewLending.forReview(
                        conf,
                        locks,
                        path -> {
                            throw new AssertionError("no file is read during removal");
                        });
        final FeatureLocks.Taken removal = (FeatureLocks.Taken) locks.take("forge");
        try (AutoCloseable held = removal.lock()) {
            refused(
                    lending,
                    API,
                    75,
                    "this host's forge is being taken out, so no token of it is lent; try again"
                            + " once that removal has ended");
        }
        assertReleased();
    }

    @Test
    void anUnreadableLockKeepsItsUnavailableReason() throws IOException {
        final Path notDirectory = Files.createFile(directory.resolve("not-directory"));
        refused(
                HostForgeReviewLending.forReview(
                        conf, FeatureLocks.at(notDirectory), HostForgeReviewLendingTest::roots),
                API,
                69,
                "whether this host's forge is being taken out cannot be checked:");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "https://forge.example/"})
    void publicAndHttpsApisReadNoForgeFileAndTakeNoFeatureLock(final String address)
            throws Exception {
        final FeatureLocks.Taken removal = (FeatureLocks.Taken) locks.take("forge");
        final Lending lending =
                HostForgeReviewLending.forReview(
                        conf,
                        locks,
                        path -> {
                            throw new AssertionError("no file check for https or the public API");
                        });
        try (AutoCloseable takingOut = removal.lock();
                Lending.Held held = lending.hold(address)) {
            assertThat(locks.forRequest("forge")).isInstanceOf(FeatureLocks.BeingTakenOut.class);
        }
    }

    private static void refused(Lending lending, String address, int code, String words) {
        assertThatThrownBy(() -> lending.hold(address))
                .isInstanceOfSatisfying(
                        LendingRefused.class,
                        refused -> assertThat(refused.exitCode()).isEqualTo(code))
                .hasMessageContaining(words);
    }

    private void assertReleased() throws Exception {
        final FeatureLocks.TakeOutcome outcome = locks.take("forge");
        assertThat(outcome).isInstanceOf(FeatureLocks.Taken.class);
        ((FeatureLocks.Taken) outcome).lock().close();
    }
}
