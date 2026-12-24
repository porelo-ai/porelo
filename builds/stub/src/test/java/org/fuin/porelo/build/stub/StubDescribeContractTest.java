package org.fuin.porelo.build.stub;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import org.fuin.porelo.build.api.ForgeContracts;
import org.fuin.porelo.build.api.contract.AdapterDescribeContract;
import org.fuin.porelo.wire.adapter.AdapterDescription.Service;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The stub held to the contract every forge adapter's own test runs. It runs as an executable here,
 * a script that starts {@link StubReader} on the test's class path as the packaged stub is started,
 * so its {@code describe} mode and its socket are both the real ones.
 */
class StubDescribeContractTest {

    @TempDir Path directory;

    @Test
    void theStubDescribesAndServesWhatItsAnswersSayItDoes() throws IOException {
        final Path answers =
                Files.writeString(directory.resolve("answers.json"), "{}", StandardCharsets.UTF_8);

        assertThat(new StubReader(answers).describe().services())
                .extracting(Service::name, Service::version, Service::minor)
                .containsExactly(
                        tuple(
                                "review",
                                ForgeContracts.REVIEW.major(),
                                ForgeContracts.REVIEW.minor()),
                        tuple("build", ForgeContracts.BUILD.major(), ForgeContracts.BUILD.minor()),
                        tuple(
                                "directory",
                                ForgeContracts.DIRECTORY.major(),
                                ForgeContracts.DIRECTORY.minor()),
                        tuple("admin", ForgeContracts.ADMIN.major(), ForgeContracts.ADMIN.minor()));
        AdapterDescribeContract.check(stub(answers), new StubReader(answers).describe(), directory);
    }

    @Test
    void theStubLeavingFunctionsOutAnswersNotSupportedForThem() throws IOException {
        final Path answers =
                Files.writeString(
                        directory.resolve("answers.json"),
                        "{\"leaveOut\": [\"thread-resolve\", \"open\", \"read-log\", \"reachable\"]}",
                        StandardCharsets.UTF_8);

        AdapterDescribeContract.check(stub(answers), new StubReader(answers).describe(), directory);
    }

    @Test
    void aHostTheAnswersNameIsDescribedAsTheForgesAndTheContractStillHolds() throws IOException {
        // Harm: a scenario that needs a forge's host had to rely on a real forge's adapter being
        // installed, and passed or failed by the machine it ran on.
        final Path answers =
                Files.writeString(
                        directory.resolve("answers.json"),
                        "{\"knownHosts\": [{\"host\": \"codeberg.org\", \"label\": \"Stub forge\"}]}",
                        StandardCharsets.UTF_8);

        final org.fuin.porelo.wire.adapter.AdapterDescription described =
                new StubReader(answers).describe();

        org.assertj.core.api.Assertions.assertThat(described.facts().knownHosts())
                .containsExactly(
                        new org.fuin.porelo.wire.adapter.ForgeFacts.KnownHost(
                                "codeberg.org", "Stub forge"));
        AdapterDescribeContract.check(stub(answers), described, directory);
    }

    @Test
    void whatOnlyAForgeKnowsIsDescribedWithValuesNoRealForgeHasUnlessLeftOut() throws IOException {
        // Harm: with a real forge's values here, Porelo assuming that forge would pass every test.
        final Path answers =
                Files.writeString(directory.resolve("answers.json"), "{}", StandardCharsets.UTF_8);
        final org.fuin.porelo.wire.adapter.ForgeFacts facts =
                new StubReader(answers).describe().facts();

        org.assertj.core.api.Assertions.assertThat(facts.pullRequestRef(7))
                .contains("refs/proposed/7/tip");
        org.assertj.core.api.Assertions.assertThat(facts.accountKeysPage("alice"))
                .contains("people/alice/ssh-keys");
        org.assertj.core.api.Assertions.assertThat(facts.deployKeysPage("acme", "app"))
                .contains("acme/app/access/deploy-keys");
        org.assertj.core.api.Assertions.assertThat(facts.gitUserName())
                .isEqualTo("stub-forge-token");
        org.assertj.core.api.Assertions.assertThat(facts.displayName()).isEqualTo("Stub Forge");

        Files.writeString(answers, "{\"leaveOut\": [\"pullRequestRef\"]}", StandardCharsets.UTF_8);
        org.assertj.core.api.Assertions.assertThat(
                        new StubReader(answers).describe().facts().pullRequestRef(7))
                .isEmpty();
    }

    private Path stub(final Path answers) throws IOException {
        final Path file = directory.resolve(StubReader.FORGE);
        Files.writeString(
                file,
                "#!/bin/sh\n"
                        + StubReader.ANSWERS
                        + "='"
                        + answers
                        + "' exec '"
                        + Path.of(System.getProperty("java.home"), "bin", "java")
                        + "' -Xmx256m -cp '"
                        + System.getProperty("java.class.path")
                        + "' '"
                        + StubReader.class.getName()
                        + "' \"$@\"\n");
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwx------"));
        return file;
    }
}
