package org.fuin.porelo.app.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.fuin.porelo.app.account.ProjectPaths;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.SubtreeSources.Build;
import org.fuin.porelo.app.model.SubtreeSources.Kept;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.gate.SourceInputs;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Isolated;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Tests for {@link SubtreeSources}: a person's confirmation of an address is neither lost, nor read
 * for another checkout, nor shown to anyone else, and a record that does not read confirms nothing.
 */
// The umask is the process's: no other test may make a file while the mode test runs.
@Isolated
class SubtreeSourcesTest {

    private static final String PRIVATE = "https://forge.example/secret-customer/lib.git";

    private static final Kept LIB = new Kept("vendor/lib", PRIVATE, "main", false, null);

    @TempDir Path dir;

    private Path checkout;

    private SubtreeSources sources;

    @BeforeEach
    void aCheckout() throws IOException {
        checkout = Files.createDirectory(dir.resolve("app")).toRealPath();
        sources = sources(dir);
    }

    private static ProjectPaths paths(final Path root) {
        return new PoreloPaths(
                        new XdgPaths(
                                root.resolve("config"),
                                root.resolve("data"),
                                root.resolve("state"),
                                root.resolve("run"),
                                root),
                        root.resolve("bin"))
                .projects();
    }

    private static SubtreeSources sources(final Path root) {
        return new SubtreeSources(new SubtreeSources.Parts(() -> paths(root)));
    }

    private Path record() {
        return paths(dir).subtreeSources();
    }

    @Test
    void aKeptSourceReadsBackWhole() {
        final Kept made =
                new Kept(
                        "docs",
                        "git@forge.example:you/docs.git",
                        "release/1",
                        true,
                        new Build("forge-a", "https://ci.example", null, "ci-entry", null));

        sources.keep(checkout, LIB);
        sources.keep(checkout, made);

        assertThat(sources(dir).kept(checkout, "vendor/lib")).isEqualTo(LIB);
        assertThat(sources(dir).all(checkout)).containsExactly(made, LIB);
        assertThat(sources.kept(checkout, "other")).isNull();
    }

    // Harm: an address the person took for the entry is replaced by another checkout's, so work is
    // pushed elsewhere.
    @Test
    void whatIsTakenOverFillsOnlyWhatIsMissing() {
        final Path entry = dir.resolve("mirror/default/app.git");
        final Path other = dir.resolve("other");
        final Build build = new Build("forge-a", "https://ci.example", null, "ci-entry", null);
        final Kept docs = new Kept("docs", "https://forge.example/docs.git", "main", true, build);
        final Kept own =
                new Kept("Vendor/Lib", "https://forge.example/own.git", "main", false, null);
        sources.keep(checkout, LIB);
        sources.keep(checkout, docs);
        sources.keep(entry, own);

        sources.takeOver(checkout, entry);
        sources.takeOver(other, entry);

        assertThat(sources(dir).all(entry)).containsExactlyInAnyOrder(own, docs);
        assertThat(sources(dir).all(checkout)).containsExactlyInAnyOrder(LIB, docs);
        assertThat(sources(dir).all(other)).isEmpty();
    }

    @Test
    void anotherKeepReplacesWhatWasKeptWhateverTheDirectorysCase() {
        final Kept moved =
                new Kept("Vendor/Lib", "https://forge.example/you/new.git", "main", false, null);

        sources.keep(checkout, LIB);
        sources.keep(checkout, moved);

        assertThat(sources.all(checkout)).containsExactly(moved);
        assertThat(sources.kept(checkout, "vendor/LIB")).isEqualTo(moved);
    }

    @Test
    void aLinkToACheckoutIsThatCheckoutAndNoOther() throws IOException {
        final Path link = Files.createSymbolicLink(dir.resolve("link"), checkout);
        final Path other = Files.createDirectory(dir.resolve("other"));
        sources.keep(link, LIB);

        assertThat(sources.kept(checkout, "vendor/lib")).isEqualTo(LIB);

        // The link names another repository now: what was confirmed for the first is not its own.
        Files.delete(link);
        Files.createSymbolicLink(link, other);
        assertThat(sources.kept(link, "vendor/lib")).isNull();
        assertThat(sources.kept(checkout, "vendor/lib")).isEqualTo(LIB);
    }

    @Test
    void aPlaceNotMadeYetIsTheSameOneOnceItIsThere() throws IOException {
        final Path folder = Files.createDirectory(dir.resolve("mirrors"));
        final Path link = Files.createSymbolicLink(dir.resolve("linked"), folder);
        sources.keep(link.resolve("default/web.git"), LIB);

        Files.createDirectories(folder.resolve("default/web.git"));

        assertThat(sources.kept(link.resolve("default/web.git"), "vendor/lib")).isEqualTo(LIB);
        assertThat(sources.kept(folder.resolve("default/web.git"), "vendor/lib")).isEqualTo(LIB);
    }

    @Test
    void forgettingOneLeavesTheOthers() throws IOException {
        final Path other = Files.createDirectory(dir.resolve("other"));
        final Kept docs = new Kept("docs", "/srv/docs.git", "main", false, null);
        sources.keep(checkout, LIB);
        sources.keep(checkout, docs);
        sources.keep(other, LIB);

        assertThat(sources.forget(checkout, "Vendor/lib")).isTrue();
        assertThat(sources.forget(checkout, "vendor/lib")).as("nothing is left of it").isFalse();

        assertThat(sources.all(checkout)).containsExactly(docs);
        assertThat(sources.all(other)).containsExactly(LIB);
    }

    @Test
    void aCheckoutThatIsGoneIsForgottenWhole() throws IOException {
        final Path other = Files.createDirectory(dir.resolve("other"));
        sources.keep(checkout, LIB);
        sources.keep(checkout, new Kept("docs", "/srv/docs.git", "main", true, null));
        sources.keep(other, LIB);
        Files.delete(checkout);

        assertThat(sources.forgetAll(checkout)).isTrue();

        assertThat(sources.all(checkout)).isEmpty();
        assertThat(sources.all(other)).containsExactly(LIB);
    }

    @Test
    void askingAndForgettingWithNothingKeptMakesNoFile() {
        assertThat(sources.kept(checkout, "vendor/lib")).isNull();
        assertThat(sources.forget(checkout, "vendor/lib")).isFalse();
        assertThat(sources.forgetAll(checkout)).isFalse();

        assertThat(record().getParent()).doesNotExist();
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 2, 0022})
    void theRecordIsTheOwnersAloneWhateverTheUmask(final int umask) throws Exception {
        Umask.under(umask, () -> sources.keep(checkout, LIB));

        assertTheOwnersAlone();
    }

    @Test
    void aFolderAndALockOpenToOthersAreClosed() throws Exception {
        Files.createDirectories(record().getParent());
        final Path lock = Files.createFile(record().resolveSibling(".sources.lock"));
        Files.setPosixFilePermissions(lock, PosixFilePermissions.fromString("rw-rw-rw-"));
        Files.setPosixFilePermissions(
                record().getParent(), PosixFilePermissions.fromString("rwxrwxrwx"));

        sources.keep(checkout, LIB);

        assertTheOwnersAlone();
    }

    private void assertTheOwnersAlone() throws IOException {
        assertThat(mode(record().getParent())).isEqualTo("rwx------");
        try (var files = Files.list(record().getParent())) {
            assertThat(files.toList())
                    .as("the record and its lock, and no staged file left")
                    .hasSize(2)
                    .allSatisfy(file -> assertThat(mode(file)).isEqualTo("rw-------"));
        }
    }

    private static String mode(final Path file) throws IOException {
        return PosixFilePermissions.toString(Files.getPosixFilePermissions(file));
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "",
                "{\"version\":1,\"sources\":[",
                "[]",
                "{\"version\":2,\"sources\":[]}",
                "{\"version\":1}",
                "{\"version\":1,\"sources\":[\"x\"]}",
                "{\"version\":1,\"sources\":[{\"checkout\":\"/a\",\"directory\":\"lib\","
                        + "\"branch\":\"main\",\"made\":false}]}",
                "{\"version\":1,\"sources\":[{\"checkout\":\"/a\",\"directory\":\"lib\","
                        + "\"address\":\"\",\"branch\":\"main\",\"made\":false}]}",
                "{\"version\":1,\"sources\":[{\"checkout\":\"/a\",\"directory\":\"lib\","
                        + "\"address\":\"ext::secret-customer\",\"branch\":\"main\",\"made\":false}]}",
                "{\"version\":1,\"sources\":[{\"checkout\":\"/a\",\"directory\":\"../lib\","
                        + "\"address\":\"https://forge.example/secret-customer/lib.git\","
                        + "\"branch\":\"main\",\"made\":false}]}",
                "{\"version\":1,\"sources\":[{\"checkout\":\"/a\",\"directory\":\"lib\","
                        + "\"address\":\"https://forge.example/secret-customer/lib.git\","
                        + "\"branch\":\"main\",\"made\":false,\"build\":{\"adapter\":\"a\"}}]}"
            })
    void aRecordThatDoesNotReadIsRefusedByEveryQuestionAndStaysAsItIs(final String text)
            throws IOException {
        Files.createDirectories(record().getParent());
        Files.writeString(record(), text);

        for (final org.assertj.core.api.ThrowableAssert.ThrowingCallable asked :
                List.<org.assertj.core.api.ThrowableAssert.ThrowingCallable>of(
                        () -> sources.kept(checkout, "lib"),
                        () -> sources.all(checkout),
                        () -> sources.keep(checkout, LIB),
                        () -> sources.forget(checkout, "lib"),
                        () -> sources.forgetAll(checkout))) {
            assertThatThrownBy(asked)
                    .isInstanceOf(SubtreeSources.Unusable.class)
                    .hasNoCause()
                    .hasMessageContaining(record().toString())
                    .hasMessageNotContaining("secret-customer");
        }
        assertThat(record()).hasContent(text);
    }

    @Test
    void aRecordThatCannotBeOpenedIsRefused() throws IOException {
        Files.createDirectories(record());

        assertThatThrownBy(() -> sources.kept(checkout, "lib"))
                .isInstanceOf(SubtreeSources.Unusable.class);
    }

    @Test
    void whatGitIsNotToldIsNotKept() {
        for (final Kept refused :
                List.of(
                        new Kept("../lib", PRIVATE, "main", false, null),
                        new Kept("lib", "ext::sh -c x", "main", false, null),
                        new Kept(
                                "lib", "https://me:word@forge.example/lib.git", "main", true, null),
                        new Kept("lib", PRIVATE, "-x", false, null))) {
            assertThatThrownBy(() -> sources.keep(checkout, refused))
                    .isInstanceOf(SourceInputs.NotAllowed.class);
        }
        assertThat(record()).doesNotExist();
    }

    @Test
    void noAddressIsInWhatTheValuesSayOfThemselves() {
        final Build build =
                new Build("forge-a", "https://secret-customer.example", null, "e", null);

        assertThat(new Kept("lib", PRIVATE, "main", false, build).toString())
                .contains("lib")
                .doesNotContain("secret-customer");
        assertThat(build.toString()).doesNotContain("secret-customer");
    }

    @Test
    void twoProcessesWritingLoseNothingAndAReaderSeesOnlyWholeRecords() throws Exception {
        final int each = 25;
        sources.keep(checkout, LIB);
        final List<Process> writers = new ArrayList<>();
        try {
            for (final String name : List.of("one", "two")) {
                writers.add(
                        new ProcessBuilder(
                                        Path.of(System.getProperty("java.home"), "bin", "java")
                                                .toString(),
                                        "-XX:-UsePerfData",
                                        "-cp",
                                        System.getProperty(
                                                "surefire.test.class.path",
                                                System.getProperty("java.class.path")),
                                        SubtreeSourcesTest.class.getName(),
                                        dir.toString(),
                                        checkout.toString(),
                                        name,
                                        Integer.toString(each))
                                .redirectErrorStream(true)
                                .redirectOutput(dir.resolve(name + ".out").toFile())
                                .start());
            }
            while (writers.stream().anyMatch(Process::isAlive)) {
                assertThat(sources.kept(checkout, "vendor/lib")).isEqualTo(LIB);
            }
            for (final Process writer : writers) {
                assertThat(writer.waitFor(30, TimeUnit.SECONDS)).isTrue();
            }
        } finally {
            writers.forEach(Process::destroyForcibly);
        }
        assertThat(dir.resolve("one.out")).hasContent("");
        assertThat(dir.resolve("two.out")).hasContent("");
        assertThat(sources.all(checkout)).hasSize(2 * each + 1);
    }

    /** Keeps sources as another process of the account does. */
    public static void main(final String[] args) {
        final SubtreeSources sources = sources(Path.of(args[0]));
        for (int i = 0; i < Integer.parseInt(args[3]); i++) {
            sources.keep(
                    Path.of(args[1]),
                    new Kept(args[2] + "-" + i, "/srv/" + i + ".git", "main", false, null));
        }
    }
}
