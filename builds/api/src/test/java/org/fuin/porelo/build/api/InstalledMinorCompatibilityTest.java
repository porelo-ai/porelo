package org.fuin.porelo.build.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.wire.Json;
import org.fuin.porelo.wire.LimitFactors;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.fuin.porelo.wire.adapter.AdapterDirectory;
import org.fuin.porelo.wire.adapter.AdapterProtocol;
import org.fuin.porelo.wire.adapter.AdapterRefused;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.fuin.porelo.wire.adapter.ServiceContract;
import org.fuin.porelo.wire.adapter.ServiceContract.Function;
import org.fuin.porelo.wire.varlink.Allowed;
import org.fuin.porelo.wire.varlink.VarlinkServer;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Each installed forge client uses an older minor without calling its omitted function. */
class InstalledMinorCompatibilityTest {

    private static final String REPOSITORY = "https://forge.example/o/r";
    private static final ForgeAccess ACCESS = new ForgeAccess("https://forge.example/", "marker");
    private static final Target TARGET = new Target(REPOSITORY, "", "marker");

    @TempDir Path directory;

    private static ServiceContract current(final String service) {
        return ServiceContract.named(ForgeContracts.KNOWN, service).orElseThrow();
    }

    private static String missing(final String service) {
        return switch (service) {
            case "review" -> "open";
            case "build" -> "read-log";
            case "directory" -> "revision";
            case "admin" -> "repository-create";
            default -> throw new IllegalArgumentException(service);
        };
    }

    private static List<String> present(final String service) {
        return switch (service) {
            case "review" -> List.of("read", "account");
            case "build" -> List.of("read-status");
            case "directory" -> List.of("profile");
            case "admin" -> List.of("deploy-keys");
            default -> throw new IllegalArgumentException(service);
        };
    }

    private static List<ServiceContract> later(final String service) {
        final ServiceContract current = current(service);
        final String absent = missing(service);
        final List<Function> functions =
                current.functions().stream()
                        .map(
                                function ->
                                        function.name().equals(absent)
                                                ? Function.optionalSince(
                                                        2,
                                                        function.name(),
                                                        function.methods().toArray(String[]::new))
                                                : function)
                        .toList();
        final ServiceContract later =
                new ServiceContract(
                        current.name(), current.contract(), current.version(), 2, functions);
        return ForgeContracts.HELD.stream()
                .map(contract -> contract.name().equals(service) ? later : contract)
                .toList();
    }

    private InstalledService start(final String service, final Path executable) {
        final AdapterDirectory catalog = Catalogs.of(executable, "fake");
        final Path socket = directory.resolve("f.sock");
        final List<ServiceContract> known = later(service);
        return switch (service) {
            case "review" ->
                    new InstalledReviewReader(
                            "fake",
                            catalog,
                            socket,
                            LimitFactors.DEFAULT,
                            known,
                            address -> () -> {});
            case "build" ->
                    new InstalledBuildReader("fake", catalog, socket, LimitFactors.DEFAULT, known);
            case "directory" ->
                    new InstalledDirectoryReader(
                            "fake", catalog, socket, LimitFactors.DEFAULT, known);
            case "admin" ->
                    new InstalledAdminWriter("fake", catalog, socket, LimitFactors.DEFAULT, known);
            default -> throw new IllegalArgumentException(service);
        };
    }

    @ParameterizedTest
    @ValueSource(strings = {"review", "build", "directory", "admin"})
    void anOlderMinorStartsAndItsMissingFunctionIsNeverCalled(final String service)
            throws IOException {
        final Path executable = fake(service, 1, 1);

        try (InstalledService reader = start(service, executable)) {
            assertThat(reader.description().service(service).orElseThrow().minor()).isEqualTo(1);
            assertThat(reader.serves(missing(service))).isFalse();
            switch (reader) {
                case InstalledReviewReader review -> {
                    assertThat(review.account(ACCESS)).isEqualTo(new ReviewAccount("1", "octo"));
                    assertThatThrownBy(
                                    () ->
                                            review.open(
                                                    ACCESS, REPOSITORY, "topic", null, null, null))
                            .isInstanceOf(FunctionNotSupported.class)
                            .hasMessageContaining("fake")
                            .hasMessageContaining("open")
                            .hasMessageContaining("review");
                }
                case InstalledBuildReader build -> {
                    assertThat(build.head(TARGET, "main")).isEqualTo("a".repeat(40));
                    final Build answer = build.build(TARGET, "a".repeat(40), Build.Logs.ALL);
                    assertThat(answer.verdict()).isEqualTo(Build.SUCCESS);
                    assertThat(answer.jobs()).isEmpty();
                    assertThat(answer.detail()).contains("fake", "read-log");
                }
                case InstalledDirectoryReader directoryReader -> {
                    assertThat(
                                    directoryReader
                                            .profile(new OptionalAccess(ACCESS.api(), null), "octo")
                                            .login())
                            .isEqualTo("octo");
                    assertThatThrownBy(() -> directoryReader.revision(ACCESS, REPOSITORY))
                            .isInstanceOf(FunctionNotSupported.class)
                            .hasMessageContaining("fake")
                            .hasMessageContaining("revision")
                            .hasMessageContaining("directory");
                }
                case InstalledAdminWriter admin -> {
                    assertThat(admin.deployKeys(ACCESS, REPOSITORY)).isEmpty();
                    assertThatThrownBy(() -> admin.createRepository(ACCESS, "org", "new", true))
                            .isInstanceOf(FunctionNotSupported.class)
                            .hasMessageContaining("fake")
                            .hasMessageContaining("repository-create")
                            .hasMessageContaining("admin");
                }
                default -> throw new IllegalArgumentException(reader.service());
            }
        }

        final List<String> expected =
                switch (service) {
                    case "review" -> List.of("catalog-describe", "Describe", "Account");
                    case "build" -> List.of("catalog-describe", "Describe", "Head", "Build:none");
                    case "directory" -> List.of("catalog-describe", "Describe", "Profile");
                    case "admin" -> List.of("catalog-describe", "Describe", "DeployKeys");
                    default -> throw new IllegalArgumentException(service);
                };
        assertThat(Files.readAllLines(directory.resolve("calls.log")))
                .as("all calls received by the fake; the missing function gets none")
                .containsExactlyElementsOf(expected);
    }

    @ParameterizedTest
    @ValueSource(strings = {"review", "build", "directory", "admin"})
    void aHigherMinorIsRefusedByTheCatalogBeforeTheAdapterStarts(final String service)
            throws IOException {
        final Path executable = fake(service, 3, 3);

        assertThatThrownBy(() -> start(service, executable))
                .isInstanceOf(BuildReaderException.class)
                .hasMessageContaining(refusal(service));
        assertThat(Files.readAllLines(directory.resolve("calls.log")))
                .containsExactly("catalog-describe");
        assertThat(directory.resolve("f.sock")).doesNotExist();
    }

    @ParameterizedTest
    @ValueSource(strings = {"review", "build", "directory", "admin"})
    void aHigherMinorInTheStartedAdaptersDescribeIsRefusedAsTooNew(final String service)
            throws IOException {
        final Path executable = fake(service, 1, 3);

        assertThatThrownBy(() -> start(service, executable))
                .isInstanceOf(BuildReaderException.class)
                .hasMessageContaining(refusal(service))
                .cause()
                .isInstanceOfSatisfying(
                        AdapterRefused.class,
                        refused ->
                                assertThat(refused.reason())
                                        .isEqualTo(AdapterRefused.Reason.TOO_NEW));
        assertThat(Files.readAllLines(directory.resolve("calls.log")))
                .containsExactly("catalog-describe", "Describe");
        assertThat(directory.resolve("f.sock")).doesNotExist();
    }

    private static String refusal(final String service) {
        final ServiceContract contract = current(service);
        return "The adapter fake describes "
                + contract.contract()
                + " "
                + contract.version()
                + ".3; this Porelo serves "
                + contract.contract()
                + " "
                + contract.version()
                + ".0 to "
                + contract.version()
                + ".2";
    }

    private Path fake(final String service, final int catalogMinor, final int servingMinor)
            throws IOException {
        final Path executable = directory.resolve("adapter");
        Files.writeString(
                executable,
                "#!/bin/sh\nexec '"
                        + Path.of(System.getProperty("java.home"), "bin", "java")
                        + "' -cp '"
                        + System.getProperty("java.class.path")
                        + "' '"
                        + MinorForge.class.getName()
                        + "' \"$@\" '"
                        + service
                        + "' "
                        + catalogMinor
                        + " "
                        + servingMinor
                        + " '"
                        + directory.resolve("calls.log")
                        + "'\n");
        Files.setPosixFilePermissions(executable, PosixFilePermissions.fromString("rwx------"));
        return executable;
    }

    /** A process that records every request, including requests for functions it leaves out. */
    public static final class MinorForge {

        /**
         * Describes or serves the chosen contract.
         *
         * @param arguments The normal adapter arguments, then service, both minors and the log.
         * @throws IOException When its call log cannot be written.
         */
        public static void main(final String[] arguments) throws IOException {
            final int extra = arguments.length - 4;
            final String service = arguments[extra];
            final ServiceContract contract = current(service);
            final Path log = Path.of(arguments[extra + 3]);
            final boolean catalog = arguments[extra - 1].equals("describe");
            final int minor = Integer.parseInt(arguments[extra + (catalog ? 1 : 2)]);
            final AdapterDescription description =
                    AdapterDescription.of(
                            "fake",
                            List.of(),
                            new AdapterDescription.Service(
                                    service,
                                    contract.contract(),
                                    contract.version(),
                                    minor,
                                    present(service),
                                    List.of("token")));
            if (catalog) {
                record(log, "catalog-describe");
                System.out.println(Json.write(description.asMap()));
                return;
            }
            final Path socket = Path.of(arguments[extra - 1]);
            try (var server = new VarlinkServer(socket, AdapterProtocol.INTERFACE)) {
                server.method(
                        "Describe",
                        Allowed.OWNER,
                        (caller, parameters, replies) -> {
                            record(log, "Describe");
                            replies.last(description.asMap());
                        });
                server.serving(
                        contract.varlinkInterface(), "interface " + contract.varlinkInterface());
                for (final String method :
                        contract.functions().stream()
                                .flatMap(function -> function.methods().stream())
                                .distinct()
                                .toList()) {
                    server.method(
                            contract.varlinkInterface(),
                            method,
                            Allowed.OWNER,
                            (caller, parameters, replies) -> {
                                record(
                                        log,
                                        method.equals("Build")
                                                ? "Build:" + parameters.get("logs")
                                                : method);
                                replies.last(
                                        switch (method) {
                                            case "Account" -> Map.of("id", "1", "login", "octo");
                                            case "Head" -> Map.of("commit", "a".repeat(40));
                                            case "Build" -> new Build(Build.SUCCESS, "").asMap();
                                            case "Profile" ->
                                                    Map.of("login", "octo", "name", "Octo");
                                            case "DeployKeys" -> Map.of("keys", List.of());
                                            default -> Map.of();
                                        });
                            });
                }
                System.out.println("ready " + socket);
                System.out.flush();
                server.run();
            }
        }

        private static void record(final Path log, final String method) throws IOException {
            Files.writeString(
                    log, method + "\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        }
    }
}
