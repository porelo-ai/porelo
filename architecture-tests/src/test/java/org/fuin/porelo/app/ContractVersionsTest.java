package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.fuin.porelo.agent.api.AgentContracts;
import org.fuin.porelo.build.api.ForgeContracts;
import org.fuin.porelo.ecosystem.api.EcosystemContracts;
import org.fuin.porelo.wire.adapter.ServiceContract;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/** Every adapter IDL is compared with the last release before its kit can ship. */
class ContractVersionsTest {

    private static final String BASELINES =
            "architecture-tests/src/test/resources/contract-baselines";

    private record ContractFile(ServiceContract contract, String directory) {
        Path source(Path root) {
            return root.resolve(directory).resolve(contract.varlinkInterface() + ".varlink");
        }

        Path baseline(Path root) {
            // The baseline keeps its identity when a new major renames the current interface.
            return root.resolve(BASELINES).resolve(contract.contract() + ".varlink");
        }

        @Override
        public String toString() {
            return contract.varlinkInterface();
        }
    }

    static Stream<ContractFile> contracts() {
        return Stream.of(
                        AgentContracts.KNOWN.stream()
                                .map(
                                        contract ->
                                                new ContractFile(
                                                        contract,
                                                        "agents/api/src/main/resources/org/fuin/porelo/agent/api")),
                        EcosystemContracts.KNOWN.stream()
                                .map(
                                        contract ->
                                                new ContractFile(
                                                        contract,
                                                        "ecosystems/api/src/main/resources/org/fuin/porelo/ecosystem/api")),
                        ForgeContracts.KNOWN.stream()
                                .map(
                                        contract ->
                                                new ContractFile(
                                                        contract,
                                                        "builds/api/src/main/resources/org/fuin/porelo/build/api")))
                .flatMap(stream -> stream);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("contracts")
    void eachReleasedContractHasTheVersionItsChangesRequire(ContractFile file) throws IOException {
        final Path root = RepositoryFiles.root();
        final Path source = file.source(root);
        ContractCompatibility.verify(
                ContractCompatibility.Baseline.read(Files.readString(file.baseline(root))),
                source.getFileName().toString(),
                Files.readString(source),
                file.contract());
    }

    @Test
    void theCheckCoversEveryContractAndBaseline() throws IOException {
        final Path root = RepositoryFiles.root();
        final List<ContractFile> files = contracts().toList();
        assertThat(files.stream().map(file -> file.contract().contract()))
                .as("the reference set includes the six adapter contracts")
                .containsExactlyInAnyOrder(
                        "Agent", "Ecosystem", "Build", "Review", "Directory", "Admin");
        final Set<Path> expectedBaselines =
                files.stream().map(file -> file.baseline(root)).collect(Collectors.toSet());
        try (Stream<Path> baselines = Files.list(root.resolve(BASELINES))) {
            assertThat(baselines.toList())
                    .as("no released contract may be silently left out of the check")
                    .containsExactlyInAnyOrderElementsOf(expectedBaselines);
        }
        for (final ContractFile file : files) {
            assertThat(file.source(root))
                    .as("the active interface file exists for %s", file.contract().contract())
                    .isRegularFile();
            final VarlinkContract parsed =
                    VarlinkContract.read(Files.readString(file.source(root)));
            assertThat(
                            file.contract().functions().stream()
                                    .flatMap(function -> function.methods().stream())
                                    .collect(Collectors.toSet()))
                    .as(
                            "every IDL method is mapped to a function and every mapped method"
                                    + " exists: %s",
                            file)
                    .containsExactlyInAnyOrderElementsOf(parsed.methods().keySet());
        }
        requireSourceCoverage(root, files);
    }

    @Test
    void refusesAnIdlNotNamedByTheContractTables(@TempDir Path root) throws IOException {
        final ContractFile file = new ContractFile(AgentContracts.AGENT, "contracts");
        Files.createDirectory(root.resolve("contracts"));
        Files.writeString(file.source(root), "interface " + file.contract().varlinkInterface());
        requireSourceCoverage(root, List.of(file));
        Files.writeString(root.resolve("contracts/Unlisted.varlink"), "unknown syntax");
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> requireSourceCoverage(root, List.of(file)))
                .as("an extra IDL cannot ship without a baseline and a reader")
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("Unlisted.varlink");
    }

    private static void requireSourceCoverage(Path root, List<ContractFile> files)
            throws IOException {
        final Set<Path> expected =
                files.stream().map(file -> file.source(root)).collect(Collectors.toSet());
        final Set<String> directories =
                files.stream().map(ContractFile::directory).collect(Collectors.toSet());
        final java.util.ArrayList<Path> discovered = new java.util.ArrayList<>();
        for (final String directory : directories) {
            try (Stream<Path> sources = Files.list(root.resolve(directory))) {
                discovered.addAll(
                        sources.filter(path -> path.getFileName().toString().endsWith(".varlink"))
                                .toList());
            }
        }
        assertThat(discovered)
                .as("every adapter IDL file is read and compared with a released baseline")
                .containsExactlyInAnyOrderElementsOf(expected);
    }
}
