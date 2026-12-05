package org.fuin.porelo.build.api;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Set;
import org.fuin.porelo.build.api.contract.AdapterDescribeContract;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tests for the contract an adapter's own test runs against its executable. */
class AdapterDescribeContractTest {

    @TempDir Path directory;

    @Test
    void anAdapterServingEveryFunctionHoldsToTheContract() throws IOException {
        assertThatCode(
                        () ->
                                AdapterDescribeContract.check(
                                        java(FakeReviewReader.class),
                                        new FakeReviewReader().describe(),
                                        directory))
                .doesNotThrowAnyException();
    }

    @Test
    void anAdapterThatLeavesFunctionsOutAnswersNotSupportedForEachAndHoldsToTheContract()
            throws IOException {
        // thread-resolve, open, approve and merge are left out; Post stays served by comment.
        assertThatCode(
                        () ->
                                AdapterDescribeContract.check(
                                        java(InstalledReviewReaderTest.ReadOnlyReview.class),
                                        new FakeReviewReader(
                                                        Set.of(
                                                                "open",
                                                                "thread-resolve",
                                                                "approve",
                                                                "merge"))
                                                .describe(),
                                        directory))
                .doesNotThrowAnyException();
    }

    @Test
    void anAdapterWhoseDescribeIsNotWhatItsTestDeclaresFails() throws IOException {
        assertThatThrownBy(
                        () ->
                                AdapterDescribeContract.check(
                                        java(InstalledReviewReaderTest.ReadOnlyReview.class),
                                        new FakeReviewReader().describe(),
                                        directory))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("in describe mode")
                .hasMessageContaining("its test declares");
    }

    @Test
    void aDeclarationThatIsNoValidDescribeFails() throws IOException {
        final org.fuin.porelo.wire.adapter.AdapterDescription invalid =
                org.fuin.porelo.wire.adapter.AdapterDescription.of(
                        "fake",
                        java.util.List.of(),
                        org.fuin.porelo.wire.adapter.AdapterDescription.Service.of(
                                ForgeContracts.REVIEW, java.util.List.of("token"), "open"));
        assertThatThrownBy(
                        () ->
                                AdapterDescribeContract.check(
                                        java(FakeReviewReader.class), invalid, directory))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("is not a describe Porelo accepts");
    }

    @Test
    void anExecutableThatIsNoAdapterFails() throws IOException {
        final Path nothing = directory.resolve("nothing");
        Files.writeString(nothing, "#!/bin/sh\necho no adapter\nexit 3\n");
        Files.setPosixFilePermissions(nothing, PosixFilePermissions.fromString("rwx------"));
        assertThatThrownBy(
                        () ->
                                AdapterDescribeContract.check(
                                        nothing, new FakeReviewReader().describe(), directory))
                .isInstanceOf(AssertionError.class);
    }

    private Path java(final Class<?> main) throws IOException {
        final Path file = directory.resolve("adapter-" + System.nanoTime());
        Files.writeString(
                file,
                "#!/bin/sh\nexec '"
                        + Path.of(System.getProperty("java.home"), "bin", "java")
                        + "' -cp '"
                        + System.getProperty("java.class.path")
                        + "' '"
                        + main.getName()
                        + "' \"$@\"\n");
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwx------"));
        return file;
    }
}
